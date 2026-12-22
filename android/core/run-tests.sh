#!/usr/bin/env bash
# Compiles core with plain kotlinc and runs its tests against the REAL server and a temporary PostgreSQL.
# Needs KOTLINC (compiler folder), LIBS (classpath with coroutines, serialization-json, junit). Gradle users: ./gradlew :core:test
set -euo pipefail
cd "$(dirname "$0")"; OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT
"$KOTLINC/bin/kotlinc" -jvm-target 17 -cp "$LIBS" -d "$OUT/main" $(find src/main -name '*.kt')
"$KOTLINC/bin/kotlinc" -jvm-target 17 -cp "$LIBS:$OUT/main" -d "$OUT/olm" $(find ../olm/src/main -name '*.kt')
(cd ../olm/native && cargo build --release --locked -q); export SO="$PWD/../olm/native/target/release"
"$KOTLINC/bin/kotlinc" -jvm-target 17 -Xfriend-paths="$OUT/main" -cp "$LIBS:$OUT/main:$OUT/olm" -d "$OUT/test" $(find src/test -name '*.kt')
export CP="$LIBS:$OUT/main:$OUT/olm:$OUT/test"
cd ../../backend; npm run -s build
bash test/with-postgres.sh bash -c '
  export DATABASE_URL=$TEST_PG/postgres DATA_DIR=$(mktemp -d) PORT=4977 ADMIN_PORT=4978 RATE_SCALE=1000 LOG_SILENT=1
  node dist/cli.js migrate; node dist/main.js & P=$!; trap "kill $P" EXIT
  for i in $(seq 50); do curl -sf 127.0.0.1:$PORT/health >/dev/null && break; sleep .1; done
  MEHAR_TEST_URL=http://127.0.0.1:$PORT MEHAR_TEST_CLI="node dist/cli.js" java -Xcheck:jni -Djava.library.path="$SO" -cp "$CP" org.junit.runner.JUnitCore com.mehar.chat.core.CoreTest com.mehar.chat.core.RealServerTest com.mehar.chat.core.OlmTest'
