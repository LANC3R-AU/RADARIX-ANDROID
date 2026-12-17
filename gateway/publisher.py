"""Push an approved operator PCM pipe into a single receive-only gateway grant."""

import asyncio, os, sys
from pathlib import Path
import httpx
from livekit import rtc


def encrypted(key):
    if len(key) != 32:
        raise ValueError("Expected 32 random key bytes")
    return rtc.RoomOptions(
        encryption=rtc.E2EEOptions(
            key_provider_options=rtc.KeyProviderOptions(
                shared_key=key, key_derivation_function=rtc.KeyDerivationFunction.HKDF
            )
        )
    )


async def publish(room, read):
    source = rtc.AudioSource(48000, 1)
    track = rtc.LocalAudioTrack.create_audio_track("Approved input", source)
    publication = await room.local_participant.publish_track(
        track, rtc.TrackPublishOptions(source=rtc.TrackSource.SOURCE_MICROPHONE)
    )
    try:
        while True:
            data = await read(1920)
            if not data:
                break
            if len(data) != 1920:
                raise ValueError("Truncated PCM frame")
            await source.capture_frame(rtc.AudioFrame(data, 48000, 1, 960))
        await source.wait_for_playout()
    finally:
        await room.local_participant.unpublish_track(publication.sid)
        await source.aclose()


async def main():
    origin = httpx.URL(os.environ["RADARIX_ORIGIN"])
    if origin.scheme != "https" or origin.userinfo:
        raise ValueError("HTTPS required")
    token = Path(os.environ["GATEWAY_TOKEN_FILE"]).read_text().strip()
    key = bytes.fromhex(Path(os.environ["CHANNEL_KEY_FILE"]).read_text().strip())
    async with httpx.AsyncClient(
        base_url=origin, headers={"Authorization": "Bearer " + token}, trust_env=False
    ) as client:

        async def request(operation):
            r = await client.post("/api/gateway/" + operation)
            r.raise_for_status()
            return r.json()

        grant = await request("publish")
        if not grant["url"].startswith("wss://"):
            raise ValueError("Secure signalling required")
        room = rtc.Room()
        await room.connect(grant["url"], grant["token"], options=encrypted(key))

        async def check():
            while True:
                await asyncio.sleep(15)
                await request("heartbeat")

        async def read(n):
            return await asyncio.to_thread(sys.stdin.buffer.read, n)

        try:
            jobs = [
                asyncio.create_task(check()),
                asyncio.create_task(publish(room, read)),
            ]
            done, pending = await asyncio.wait(
                jobs, return_when=asyncio.FIRST_COMPLETED
            )
            for job in pending:
                job.cancel()
            for job in done:
                job.result()
        finally:
            await room.disconnect()


if __name__ == "__main__":
    asyncio.run(main())
