import os, time, uuid, secrets, hashlib, logging, json, re, asyncio
from contextlib import asynccontextmanager
from datetime import timedelta
from pathlib import Path
from typing import Literal, Annotated
import jwt, redis
from fastapi import FastAPI, Depends, HTTPException, Request, Response
from fastapi.security import HTTPBearer, HTTPAuthorizationCredentials
from livekit import api
from pydantic import BaseModel, Field, HttpUrl, model_validator
from sqlalchemy import create_engine, text
from sqlalchemy.exc import IntegrityError
from prometheus_client import Counter, generate_latest, CONTENT_TYPE_LATEST
from gateway.adapters import Interface, ENABLED


def setting(name):
    file = os.getenv(name + "_FILE")
    return Path(file).read_text().strip() if file else os.environ[name]


def now():
    return int(time.time())


def uid():
    return uuid.uuid4().hex


def digest(token):
    return hashlib.sha256(token.encode()).hexdigest()


def require(condition, status=403):
    if not condition:
        raise HTTPException(status, "Request denied")


def sql(db, statement, **params):
    return db.execute(text(statement), params)


def rows(db, statement, **params):
    return list(sql(db, statement, **params).mappings())


def one(db, statement, **params):
    row = sql(db, statement, **params).mappings().first()
    require(row is not None, 404)
    return row


def migrate(engine):
    with engine.begin() as db:
        if engine.dialect.name == "postgresql":
            sql(db, "SELECT pg_advisory_xact_lock(31727)")
        sql(db, "CREATE TABLE IF NOT EXISTS migrations (file TEXT PRIMARY KEY)")
        for path in sorted(
            (Path(__file__).resolve().parents[1] / "migrations").glob("*.sql")
        ):
            if sql(db, "SELECT 1 FROM migrations WHERE file=:f", f=path.name).first():
                continue
            for stmt in path.read_text().split(";"):
                if stmt.strip():
                    sql(db, stmt)
            sql(db, "INSERT INTO migrations VALUES(:f)", f=path.name)


@asynccontextmanager
async def lifespan(app):
    app.state.engine = create_engine(setting("DATABASE_URL"), pool_pre_ping=True)
    app.state.cache = redis.Redis.from_url(setting("REDIS_URL"), socket_timeout=3)
    app.state.cache.ping()
    migrate(app.state.engine)
    app.state.issuer = setting("ISSUER").rstrip("/")
    require(app.state.issuer.startswith("https://"))
    app.state.keys = jwt.PyJWKClient(
        app.state.issuer + "/protocol/openid-connect/certs", timeout=5
    )
    app.state.lk_key = setting("LIVEKIT_KEY")
    app.state.lk_secret = setting("LIVEKIT_SECRET")
    app.state.lk_url = setting("LIVEKIT_URL")
    require(len(app.state.lk_secret) >= 32 and app.state.lk_url.startswith("wss://"))
    yield
    app.state.engine.dispose()
    app.state.cache.close()


app = FastAPI(
    title="RADARIX",
    version="1.0.0-rc.2",
    lifespan=lifespan,
    docs_url=None,
    redoc_url=None,
)
requests = Counter("radarix_requests", "API requests", ["status"])
log = logging.getLogger("uvicorn.error")


def limit(key, quota):
    cache = app.state.cache
    bucket = "rate:" + digest(key) + ":" + str(now() // 60)
    pipe = cache.pipeline()
    count, _ = pipe.incr(bucket).expire(bucket, 120).execute()
    require(count <= quota, 429)


@app.middleware("http")
async def observe(req: Request, call_next):
    try:
        await asyncio.to_thread(limit, req.client.host if req.client else "local", 300)
        result = await call_next(req)
    except HTTPException as exc:
        result = Response(status_code=exc.status_code)
    except redis.RedisError:
        result = Response(status_code=503)
    requests.labels(str(result.status_code)).inc()
    log.info(
        json.dumps(
            {
                "event": "request",
                "route": getattr(req.scope.get("route"), "path", "unknown"),
                "status": result.status_code,
            }
        )
    )
    result.headers["Cache-Control"] = "no-store"
    return result


@app.exception_handler(IntegrityError)
async def conflict(request, exc):
    return Response(status_code=409)


def connection():
    with app.state.engine.begin() as db:
        yield db


DB = Annotated[object, Depends(connection)]
auth = HTTPBearer()
Cred = Annotated[HTTPAuthorizationCredentials, Depends(auth)]


def claims(cred: Cred, db: DB):
    try:
        key = app.state.keys.get_signing_key_from_jwt(cred.credentials).key
        user = jwt.decode(
            cred.credentials,
            key,
            algorithms=["RS256"],
            issuer=app.state.issuer,
            audience="radarix-api",
            options={"require": ["exp", "sub", "iat"]},
        )
    except jwt.PyJWTError:
        raise HTTPException(401, "Invalid or expired token")
    require(
        not sql(db, "SELECT 1 FROM closed_accounts WHERE sub=:s", s=user["sub"]).first()
    )
    limit("user:" + user["sub"], 120)
    return user


def subject(user: Annotated[dict, Depends(claims)]):
    return user["sub"]


def administrator(user: Annotated[dict, Depends(claims)]):
    require("radarix-admin" in user.get("realm_access", {}).get("roles", []))
    return user["sub"]


User = Annotated[str, Depends(subject)]
Admin = Annotated[str, Depends(administrator)]


def audit(db, actor, action, target):
    sql(
        db,
        "INSERT INTO audit VALUES(:i,:t,:s,:a,:v)",
        i=uid(),
        t=now(),
        s=actor,
        a=action,
        v=target,
    )


def member(db, n, s, manage=False):
    role = one(db, "SELECT role FROM members WHERE network=:n AND sub=:s", n=n, s=s)[
        "role"
    ]
    require(not manage or role == "admin")
    return role


class Named(BaseModel):
    name: str = Field(min_length=1, max_length=90, pattern=r"^[^\x00-\x1f<>]+$")


class Role(BaseModel):
    role: Literal["listen", "talk", "admin"]


class Join(BaseModel):
    invitation: str = Field(min_length=32, max_length=100)


class Gateway(Named):
    protocol: Interface
    channel: str
    talkgroup: str = Field(min_length=1, max_length=80)


class Feed(Named):
    region: str = Field(min_length=2, max_length=80)
    category: str = Field(min_length=2, max_length=40)
    provider: str = Field(min_length=2, max_length=80)
    url: HttpUrl
    lat: float | None = Field(None, ge=-90, le=90)
    lon: float | None = Field(None, ge=-180, le=180)
    radius: float | None = Field(None, gt=0, le=1000)
    source: HttpUrl | None = None

    @model_validator(mode="after")
    def safe(self):
        for u in (self.url, self.source):
            if u and (u.scheme != "https" or u.username or u.password or u.query):
                raise ValueError("Use public HTTPS pages")
        geo = (self.lat, self.lon, self.radius, self.source)
        if any(x is not None for x in geo) and not all(x is not None for x in geo):
            raise ValueError("Coverage requires provenance")
        return self


@app.get("/health")
def health(db: DB):
    sql(db, "SELECT 1")
    return {"database": True, "redis": app.state.cache.ping()}


@app.get("/metrics", include_in_schema=False)
def metrics():
    return Response(generate_latest(), media_type=CONTENT_TYPE_LATEST)


@app.get("/api/config")
def config():
    return {
        "issuer": app.state.issuer,
        "client": "radarix-web",
        "protocols": sorted(ENABLED),
    }


@app.get("/api/directory")
def directory(db: DB):
    return rows(db, "SELECT * FROM feeds ORDER BY name LIMIT 500")


@app.post("/api/directory")
def publish(body: Feed, db: DB, s: Admin):
    i = uid()
    sql(
        db,
        "INSERT INTO feeds VALUES(:id,:name,:region,:category,:provider,:url,:lat,:lon,:radius,:source)",
        id=i,
        **body.model_dump(mode="json"),
    )
    audit(db, s, "feed.add", i)
    return {"id": i}


@app.delete("/api/directory/{i}")
def unpublish(i: str, db: DB, s: Admin):
    sql(db, "DELETE FROM feeds WHERE id=:i", i=i)
    audit(db, s, "feed.remove", i)
    return {"removed": i}


@app.get("/api/me")
def me(db: DB, s: User):
    return {
        "id": s,
        "networks": rows(
            db,
            "SELECT n.*,m.role FROM networks n JOIN members m ON m.network=n.id WHERE m.sub=:s",
            s=s,
        ),
        "devices": rows(db, "SELECT * FROM devices WHERE sub=:s AND revoked=0", s=s),
        "history": rows(
            db,
            "SELECT * FROM connections WHERE sub=:s ORDER BY issued DESC LIMIT 50",
            s=s,
        ),
    }


@app.post("/api/devices")
def device(body: Named, db: DB, s: User):
    i = uid()
    sql(db, "INSERT INTO devices(id,sub,name) VALUES(:i,:s,:v)", i=i, s=s, v=body.name)
    audit(db, s, "device.register", i)
    return {"id": i}


@app.post("/api/networks")
def create(body: Named, db: DB, s: User):
    n = uid()
    sql(db, "INSERT INTO networks VALUES(:n,:v,:s)", n=n, v=body.name, s=s)
    sql(db, "INSERT INTO members VALUES(:n,:s,'admin')", n=n, s=s)
    audit(db, s, "network.create", n)
    return {"id": n}


@app.post("/api/networks/{n}/invites")
def invite(n: str, body: Role, db: DB, s: User):
    member(db, n, s, True)
    token = secrets.token_urlsafe(32)
    sql(
        db,
        "INSERT INTO invitations VALUES(:d,:n,:r,:e)",
        d=digest(token),
        n=n,
        r=body.role,
        e=now() + 3600,
    )
    audit(db, s, "invite." + body.role, n)
    return {"invitation": token}


@app.post("/api/join")
def join(body: Join, db: DB, s: User):
    grant = one(
        db,
        "DELETE FROM invitations WHERE digest=:d AND expires>:t RETURNING network,role",
        d=digest(body.invitation),
        t=now(),
    )
    sql(db, "INSERT INTO members VALUES(:network,:s,:role)", s=s, **grant)
    audit(db, s, "network.join", grant["network"])
    return grant


@app.get("/api/networks/{n}")
def detail(n: str, db: DB, s: User):
    role = member(db, n, s)
    result = {
        "role": role,
        "channels": rows(db, "SELECT * FROM channels WHERE network=:n", n=n),
        "gateways": rows(
            db,
            "SELECT id,name,channel,protocol,talkgroup,heartbeat,digest IS NOT NULL AS enabled FROM gateways WHERE network=:n",
            n=n,
        ),
    }
    if role == "admin":
        result["members"] = rows(db, "SELECT * FROM members WHERE network=:n", n=n)
    return result


@app.post("/api/networks/{n}/channels")
def channel(n: str, body: Named, db: DB, s: User):
    member(db, n, s, True)
    i = uid()
    sql(db, "INSERT INTO channels VALUES(:i,:n,:v)", i=i, n=n, v=body.name)
    audit(db, s, "channel.add", i)
    return {"id": i}


@app.post("/api/networks/{n}/gateways")
def gateway(n: str, body: Gateway, db: DB, s: User):
    member(db, n, s, True)
    require(body.protocol in ENABLED, 422)
    one(db, "SELECT id FROM channels WHERE id=:i AND network=:n", i=body.channel, n=n)
    token = secrets.token_urlsafe(48)
    i = uid()
    sql(
        db,
        "INSERT INTO gateways (id,network,channel,name,protocol,talkgroup,digest) VALUES(:i,:n,:channel,:name,:protocol,:talkgroup,:d)",
        i=i,
        n=n,
        d=digest(token),
        **body.model_dump(mode="json"),
    )
    audit(db, s, "gateway.register", i)
    return {"id": i, "credential": token}


def issue(db, channel, sub, device, publish, subscribe):
    i = uid()
    grants = api.VideoGrants(
        room_join=True,
        room=channel,
        can_publish=publish,
        can_subscribe=subscribe,
        can_publish_data=False,
        can_publish_sources=["microphone"] if publish else None,
    )
    token = (
        api.AccessToken(app.state.lk_key, app.state.lk_secret)
        .with_identity(i)
        .with_ttl(timedelta(seconds=60))
        .with_grants(grants)
        .to_jwt()
    )
    sql(
        db,
        "INSERT INTO connections (id,channel,sub,device,issued) VALUES(:i,:c,:s,:d,:t)",
        i=i,
        c=channel,
        s=sub,
        d=device,
        t=now(),
    )
    audit(db, sub, "voice.issue", i)
    return {"session": i, "token": token, "url": app.state.lk_url, "publish": publish}


@app.post("/api/channels/{channel}/voice/{device}")
def voice(channel: str, device: str, s: User, db: DB):
    one(
        db, "SELECT id FROM devices WHERE id=:d AND sub=:s AND revoked=0", d=device, s=s
    )
    n = one(db, "SELECT network FROM channels WHERE id=:c", c=channel)["network"]
    role = member(db, n, s)
    return issue(db, channel, s, device, role != "listen", True)


@app.post("/api/gateway/{operation}")
def agent(operation: Literal["heartbeat", "publish"], cred: Cred, db: DB):
    g = one(
        db,
        "UPDATE gateways SET heartbeat=:t WHERE digest=:d RETURNING id,channel,talkgroup",
        t=now(),
        d=digest(cred.credentials),
    )
    if operation == "heartbeat":
        return g
    return {**g, **issue(db, g["channel"], "gateway:" + g["id"], g["id"], True, False)}


async def disconnect(db, records):
    if not records:
        return
    async with api.LiveKitAPI(
        os.environ["LIVEKIT_INTERNAL"], app.state.lk_key, app.state.lk_secret
    ) as lk:
        for record in records:
            try:
                await lk.room.remove_participant(
                    api.RoomParticipantIdentity(
                        room=record["channel"], identity=record["id"]
                    )
                )
            except api.TwirpError as exc:
                if exc.code != "not_found":
                    raise HTTPException(503, "Voice revocation unavailable")
            sql(db, "UPDATE connections SET revoked=1 WHERE id=:i", i=record["id"])


@app.delete("/api/devices/{device}")
async def revoke_device(device: str, s: User, db: DB):
    require(
        sql(
            db, "UPDATE devices SET revoked=1 WHERE id=:d AND sub=:s", d=device, s=s
        ).rowcount
    )
    await disconnect(
        db,
        rows(db, "SELECT * FROM connections WHERE device=:d AND revoked=0", d=device),
    )
    audit(db, s, "device.revoke", device)
    return {"revoked": device}


@app.delete("/api/networks/{n}/gateways/{i}")
async def revoke_gateway(n: str, i: str, s: User, db: DB):
    member(db, n, s, True)
    require(
        sql(
            db, "UPDATE gateways SET digest=NULL WHERE id=:i AND network=:n", i=i, n=n
        ).rowcount
    )
    await disconnect(
        db, rows(db, "SELECT * FROM connections WHERE device=:i AND revoked=0", i=i)
    )
    audit(db, s, "gateway.revoke", i)
    return {"revoked": i}


@app.delete("/api/networks/{n}/members/{target}")
@app.put("/api/networks/{n}/members/{target}")
async def change_member(
    n: str, target: str, request: Request, s: User, db: DB, body: Role | None = None
):
    member(db, n, s, True)
    require(one(db, "SELECT owner FROM networks WHERE id=:n", n=n)["owner"] != target)
    if request.method == "DELETE":
        sql(db, "DELETE FROM members WHERE network=:n AND sub=:s", n=n, s=target)
    else:
        require(body is not None, 422)
        sql(
            db,
            "UPDATE members SET role=:r WHERE network=:n AND sub=:s",
            r=body.role,
            n=n,
            s=target,
        )
    await disconnect(
        db,
        rows(
            db,
            "SELECT * FROM connections WHERE sub=:s AND revoked=0 AND channel IN(SELECT id FROM channels WHERE network=:n)",
            s=target,
            n=n,
        ),
    )
    audit(db, s, "member." + request.method, target)
    return {"member": target}


@app.delete("/api/networks/{n}")
async def delete_network(n: str, s: User, db: DB):
    require(one(db, "SELECT owner FROM networks WHERE id=:n", n=n)["owner"] == s)
    await disconnect(
        db,
        rows(
            db,
            "SELECT * FROM connections WHERE channel IN(SELECT id FROM channels WHERE network=:n) AND revoked=0",
            n=n,
        ),
    )
    sql(db, "DELETE FROM networks WHERE id=:n", n=n)
    audit(db, s, "network.delete", n)
    return {"deleted": n}


@app.delete("/api/me")
async def delete_account(db: DB, s: User):
    require(not sql(db, "SELECT id FROM networks WHERE owner=:s", s=s).first(), 409)
    await disconnect(
        db, rows(db, "SELECT * FROM connections WHERE sub=:s AND revoked=0", s=s)
    )
    for table in ("members", "devices", "connections"):
        sql(db, f"DELETE FROM {table} WHERE sub=:s", s=s)
    sql(db, "INSERT INTO closed_accounts VALUES(:s)", s=s)
    audit(db, s, "account.close", s)
    return {"closed": True}


@app.get("/api/admin")
async def overview(db: DB, s: Admin):
    async with api.LiveKitAPI(
        os.environ["LIVEKIT_INTERNAL"], app.state.lk_key, app.state.lk_secret
    ) as lk:
        rooms = (await lk.room.list_rooms(api.ListRoomsRequest())).rooms
        active = []
        for room in rooms:
            people = (
                await lk.room.list_participants(
                    api.ListParticipantsRequest(room=room.name)
                )
            ).participants
            active.extend(p.identity for p in people)
    return {
        "health": health(db),
        "active": active,
        "networks": rows(db, "SELECT * FROM networks"),
        "members": rows(db, "SELECT * FROM members"),
        "gateways": rows(db, "SELECT name,network,heartbeat,protocol FROM gateways"),
        "audit": rows(db, "SELECT * FROM audit ORDER BY at_time DESC LIMIT 100"),
    }


@app.delete("/api/admin/sessions/{i}")
async def kick(i: str, db: DB, s: Admin):
    await disconnect(db, [one(db, "SELECT * FROM connections WHERE id=:i", i=i)])
    audit(db, s, "session.revoke", i)
    return {"revoked": i}
