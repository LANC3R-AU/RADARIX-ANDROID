#!/usr/bin/env bash
set -euo pipefail
name="rx-test-$RANDOM"
export POSTGRES_PASSWORD=$(openssl rand -hex 32)
export LIVEKIT_KEY=$(openssl rand -hex 20)
export LIVEKIT_SECRET=$(openssl rand -hex 32)
export LIVEKIT_KEYS="$LIVEKIT_KEY: $LIVEKIT_SECRET"
export ISSUER=https://issuer.invalid/realms/radarix
export LIVEKIT_URL=wss://voice.invalid
export LIVEKIT_INTERNAL=http://127.0.0.1:17880
export TEST_VOICE_WS=ws://127.0.0.1:17880
export REDIS_URL=redis://127.0.0.1:16379/0
export DATABASE_URL="postgresql+psycopg://postgres:$POSTGRES_PASSWORD@127.0.0.1:15432/postgres"
cleanup(){ docker rm -fv "$name-db" "$name-cache" "$name-voice" >/dev/null 2>&1 || true; }
trap cleanup EXIT
docker run -d --name "$name-db" -e POSTGRES_PASSWORD -p 127.0.0.1:15432:5432 postgres:17-alpine
docker run -d --name "$name-cache" -p 127.0.0.1:16379:6379 redis:7-alpine
docker run -d --name "$name-voice" -e LIVEKIT_KEYS -p 127.0.0.1:17880:7880 -p 127.0.0.1:17881:17881 livekit/livekit-server:v1.14.1 --bind 0.0.0.0 --node-ip 127.0.0.1 --config-body 'rtc: {tcp_port: 17881, force_tcp: true, use_external_ip: false}'
for _ in {1..40}; do
    if docker exec "$name-db" pg_isready -U postgres -h 127.0.0.1 && curl -fsS "$LIVEKIT_INTERNAL"; then break; fi
    sleep 1
done
python -m pytest -q tests
