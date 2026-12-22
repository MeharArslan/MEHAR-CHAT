#!/usr/bin/env bash
# Packs the built server into one self-contained script. Usage: make-deploy.sh <output file>
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd); OUT=${1:?output file}; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
(cd "$ROOT/backend" && rm -rf dist && npm run -s build)
mkdir "$T/p" && cp -r "$ROOT"/backend/{dist,migrations,package.json,package-lock.json} "$T/p/" && mkdir "$T/p/deploy" && cp "$ROOT"/deploy/{backup,restore-test}.sh "$T/p/deploy/"
tar -C "$T/p" --sort=name --owner=0 --group=0 --mtime='2026-01-01' -cz . | base64 -w 100 > "$T/b"
V=$(node -p "require('$ROOT/backend/package.json').version")
sed -e "s/@VERSION@/$V/" -e "/^@PAYLOAD@\$/{r $T/b
d}" "$ROOT/deploy/deploy.sh" > "$OUT"
bash -n "$OUT"; echo "$OUT $(wc -c < "$OUT") bytes"
