#!/usr/bin/env bash
# Starts a throwaway PostgreSQL, runs the given command against it, and removes it.
set -euo pipefail
BIN=$(ls -d /usr/lib/postgresql/*/bin | sort -V | tail -1)
D=$(mktemp -d /tmp/mehar-pg.XXXXXX); PORT=${TEST_PG_PORT:-55432}
AS=(); if [ "$(id -u)" = 0 ]; then chown postgres "$D"; AS=(runuser -u postgres --); fi
trap 'cd /; "${AS[@]}" "$BIN/pg_ctl" -D "$D/db" -m immediate stop >/dev/null 2>&1 || true; rm -rf "$D"' EXIT
(cd /; "${AS[@]}" "$BIN/initdb" -D "$D/db" -A trust -U postgres >/dev/null
 "${AS[@]}" "$BIN/pg_ctl" -D "$D/db" -o "-p $PORT -k $D -c listen_addresses=127.0.0.1" -l "$D/log" -w start >/dev/null)
export TEST_PG="postgres://postgres@127.0.0.1:$PORT"
"$@"
