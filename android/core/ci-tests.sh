#!/usr/bin/env bash
# Runs the app engine's tests through Gradle against the real server. Started by backend/test/with-postgres.sh.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
export DATABASE_URL=$TEST_PG/postgres DATA_DIR=$(mktemp -d) PORT=4977 ADMIN_PORT=4978 RATE_SCALE=1000 LOG_SILENT=1
node "$ROOT/backend/dist/cli.js" migrate; node "$ROOT/backend/dist/main.js" & P=$!; trap 'kill $P' EXIT
for _ in $(seq 50); do curl -sf 127.0.0.1:$PORT/health >/dev/null && break; sleep .1; done
cd "$ROOT/android" && MEHAR_TEST_URL=http://127.0.0.1:$PORT MEHAR_TEST_CLI="node $ROOT/backend/dist/cli.js" ./gradlew --stacktrace :core:test
