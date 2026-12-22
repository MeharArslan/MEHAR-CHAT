#!/usr/bin/env bash
# Proves a backup can be restored: loads it into a NEW database and prints row counts. Never touches the live database.
# Usage: restore-test.sh <backup-folder> <url-of-an-EMPTY-database>
set -euo pipefail
B=${1:?backup folder}; T=${2:?empty database url}
(cd "$B" && sha256sum -c SHA256SUMS)
[ "$(psql "$T" -XAtc "select count(*) from information_schema.tables where table_schema='public'")" = 0 ] || { echo "REFUSED: target database is not empty"; exit 1; }
pg_restore --no-owner --exit-on-error --dbname="$T" "$B/db.dump"
for t in users devices conversations messages message_envelopes audit_logs; do echo "$t $(psql "$T" -XAtc "select count(*) from $t")"; done
