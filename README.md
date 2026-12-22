# MEHAR CHAT

Private one-to-one messenger, version 0.3.0. **Not usable yet:** the Android screens have not been compiled, no real phone has been tested, and nothing is deployed.

| Folder | What it is |
|---|---|
| `backend/` | Node.js + TypeScript server, database migration, tests |
| `android/` | Native Kotlin app: `core`, `olm` (encryption), `data`, `ui`, `app` |
| `.github/workflows/` | Tests the server and builds the APKs |
| `deploy/` | VPS inspection (read-only), backup, restore check |
| `docs/` | Plan, API, security, encryption library choice, Firebase, domain, two-phone test |

## Run the tests
Needs Node 20.19+ and PostgreSQL 14+ on Linux.

    cd backend && npm ci && npm run build && npm test

The test script starts its own temporary PostgreSQL and removes it afterwards.

Android is built by GitHub Actions (`.github/workflows/android.yml`): encryption library, tests, then the APKs. The `perf` APK is a performance test with generated data; it is never released.

## Admin commands (on the server, with the environment file loaded)

    node dist/cli.js migrate
    node dist/cli.js create-admin <username> owner
    node dist/cli.js create-user 03001234567 Ahmed Khan
    node dist/cli.js code 03001234567 recovery     # new phone or forgotten PIN
    node dist/cli.js                               # full list
