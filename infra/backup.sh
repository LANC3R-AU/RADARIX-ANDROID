#!/bin/sh
set -eu
umask 077
cd "$(dirname "$0")"
dir="${BACKUP_DIR:?Set an absolute protected backup path}/$(date -u +%Y%m%dT%H%M%SZ)"
mkdir -p "$dir"
for db in radarix identity_service; do
    docker compose exec -T database pg_dump -U postgres -Fc "$db" > "$dir/$db.dump"
    docker compose exec -T database pg_restore -l < "$dir/$db.dump" >/dev/null
done
cd "$dir"
sha256sum ./*.dump > SHA256SUMS
