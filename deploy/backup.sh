#!/usr/bin/env bash
# Daily backup: PostgreSQL dump + avatars. Needs DATABASE_URL, DATA_DIR, BACKUP_DIR. Keeps KEEP copies (default 7).
# Encrypted attachments are left out on purpose: they expire after 30 days and phones keep their own copies.
set -euo pipefail
: "${DATABASE_URL:?}" "${DATA_DIR:?}" "${BACKUP_DIR:?}"
umask 077; mkdir -p "$BACKUP_DIR"
OUT="$BACKUP_DIR/mehar-chat-$(date -u +%Y%m%dT%H%M%SZ)"
trap 'rm -rf "$OUT.partial"' EXIT
mkdir "$OUT.partial"
pg_dump --format=custom --no-owner --dbname="$DATABASE_URL" --file="$OUT.partial/db.dump"
tar -C "$DATA_DIR" -cf "$OUT.partial/avatars.tar" avatars
(cd "$OUT.partial" && sha256sum db.dump avatars.tar > SHA256SUMS)
mv "$OUT.partial" "$OUT"
ls -1d "$BACKUP_DIR"/mehar-chat-*Z | sort | head -n "-${KEEP:-7}" | xargs -r rm -rf --
echo "$OUT"
