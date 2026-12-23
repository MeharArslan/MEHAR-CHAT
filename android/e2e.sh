#!/usr/bin/env bash
# Started by backend/test/with-postgres.sh with an emulator already running.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
export DATABASE_URL=$TEST_PG/postgres DATA_DIR=$(mktemp -d) HOST=0.0.0.0 PORT=4977 ADMIN_PORT=4978 CLI="node $ROOT/backend/dist/cli.js"
$CLI migrate
node "$ROOT/backend/dist/main.js" > "$ROOT/server.log" 2>&1 & P=$!; trap 'kill $P' EXIT
sleep 2
adb install -r "$(ls "$ROOT"/e2e-apks/debug/*.apk)"; adb install -r "$(ls "$ROOT"/e2e-apks/$([ "${E2E_PART:-}" = push ] && echo push || echo perf)/*.apk)"
cd "$ROOT" && python3 android/e2e.py || { tail -30 server.log; exit 1; }
