import os, time, uuid, asyncio, secrets, math, struct
from types import SimpleNamespace
import pytest, jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient
from backend.main import app, migrate
from gateway.publisher import encrypted, publish
from livekit import rtc


@pytest.fixture()
def client():
    with TestClient(app) as t:
        migrate(app.state.engine)
        private = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        app.state.keys = SimpleNamespace(
            get_signing_key_from_jwt=lambda _: SimpleNamespace(key=private.public_key())
        )

        def headers(sub, admin=False, exp=120, scope="radarix-api"):
            claims = dict(
                iss=app.state.issuer,
                sub=sub,
                exp=int(time.time()) + exp,
                iat=int(time.time()),
                aud=scope,
                realm_access={"roles": ["radarix-admin"] if admin else []},
            )
            return {
                "Authorization": "Bearer "
                + jwt.encode(claims, private, algorithm="RS256")
            }

        yield t, headers


def test_permissions(client):
    t, h = client
    assert t.get("/health").json()["database"]
    assert t.get("/api/me").status_code == 401
    assert t.get("/api/me", headers=h("expired", exp=-30)).status_code == 401
    assert t.get("/api/me", headers=h("wrong", scope="other")).status_code == 401
    assert t.get("/api/admin", headers=h("user")).status_code == 403
    assert "active" in t.get("/api/admin", headers=h("operator", True)).json()
    assert (
        t.post(
            "/api/directory",
            json=dict(
                name="Invalid",
                region="AU",
                category="Fire",
                provider="test",
                url="http://example.org",
            ),
            headers=h("operator", True),
        ).status_code
        == 422
    )


def test_membership(client):
    t, h = client
    owner, guest = h(uuid.uuid4().hex), h(uuid.uuid4().hex)
    n = t.post("/api/networks", json={"name": "Integration"}, headers=owner).json()[
        "id"
    ]
    root = "/api/networks/" + n
    assert t.get(root, headers=guest).status_code == 404
    c = t.post(root + "/channels", json={"name": "Test"}, headers=owner).json()["id"]
    invitation = t.post(
        root + "/invites", json={"role": "listen"}, headers=owner
    ).json()
    assert t.post("/api/join", json=invitation, headers=guest).is_success
    assert t.post("/api/join", json=invitation, headers=guest).status_code == 404
    assert (
        t.post(root + "/channels", json={"name": "Other"}, headers=guest).status_code
        == 403
    )
    d = t.post("/api/devices", json={"name": "Browser"}, headers=guest).json()["id"]
    path = f"/api/channels/{c}/voice/{d}"
    grant = t.post(path, headers=guest).json()
    assert not jwt.decode(grant["token"], app.state.lk_secret, algorithms=["HS256"])[
        "video"
    ]["canPublish"]
    assert t.post(path, headers=owner).status_code == 404
    gateway = dict(name="Lab", protocol="TETRA", channel=c, talkgroup="Lab")
    assert t.post(root + "/gateways", headers=owner, json=gateway).status_code == 422
    gateway["protocol"] = "WebRTC"
    g = t.post(root + "/gateways", headers=owner, json=gateway).json()
    auth = {"Authorization": "Bearer " + g["credential"]}
    assert t.post("/api/gateway/heartbeat", headers=auth).json()["channel"] == c
    assert t.delete(root + "/gateways/" + g["id"], headers=owner).is_success
    assert t.post("/api/gateway/publish", headers=auth).status_code == 404
    assert t.delete("/api/devices/" + d, headers=guest).is_success
    assert t.post(path, headers=guest).status_code == 404
    assert t.delete(root, headers=owner).is_success
    assert t.delete("/api/me", headers=guest).is_success
    assert t.get("/api/me", headers=guest).status_code == 403


def test_encrypted_media(client):
    t, h = client
    owner = h(uuid.uuid4().hex)
    root = (
        "/api/networks/"
        + t.post("/api/networks", json={"name": "Private lab"}, headers=owner).json()[
            "id"
        ]
    )
    c = t.post(root + "/channels", json={"name": "Audio QA"}, headers=owner).json()[
        "id"
    ]
    d = t.post("/api/devices", json={"name": "Receiver"}, headers=owner).json()["id"]
    listener = t.post(f"/api/channels/{c}/voice/{d}", headers=owner).json()
    g = t.post(
        root + "/gateways",
        headers=owner,
        json=dict(name="Fixture", protocol="WebRTC", channel=c, talkgroup="Lab"),
    ).json()
    publisher = t.post(
        "/api/gateway/publish", headers={"Authorization": "Bearer " + g["credential"]}
    ).json()

    async def run():
        key = secrets.token_bytes(32)
        rx, tx = rtc.Room(), rtc.Room()
        frame = asyncio.Event()

        async def consume(track):
            async for event in rtc.AudioStream(track):
                if max(event.frame.data) > 500:
                    frame.set()
                    return

        jobs = []

        @rx.on("track_subscribed")
        def received(track, pub, person):
            assert pub.encryption_type == rtc.EncryptionType.GCM
            jobs.append(asyncio.create_task(consume(track)))

        # A controlled test tone stays inside a random isolated room.
        count = 150

        async def read(n):
            nonlocal count
            count -= 1
            return (
                struct.pack(
                    "<960h",
                    *[int(8000 * math.sin(i * math.pi / 48)) for i in range(960)],
                )
                if count
                else b""
            )

        try:
            for room, grant in ((rx, listener), (tx, publisher)):
                await room.connect(
                    os.environ["TEST_VOICE_WS"], grant["token"], options=encrypted(key)
                )
            await publish(tx, read)
            await asyncio.wait_for(frame.wait(), 8)
        finally:
            for job in jobs:
                job.cancel()
            await tx.disconnect()
            await rx.disconnect()

    try:
        asyncio.run(run())
    finally:
        t.delete(root, headers=owner)
