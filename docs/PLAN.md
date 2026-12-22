# Technical plan

## Architecture
- **Phone**: Kotlin, Jetpack Compose, MVVM, Room, Retrofit/OkHttp, Socket.IO client, WorkManager, FCM, and an approved encryption library behind one interface. Readable messages exist only here.
- **Server**: one Node.js process (Express 5 + Socket.IO 4) and PostgreSQL. It stores accounts, public keys, encrypted envelopes and encrypted files.
- **nginx**: HTTPS on a new subdomain, forwarding to `127.0.0.1`. Must set `X-Real-IP`, `X-Forwarded-For` and WebSocket upgrade headers.
- **Admin**: a separate port bound to `127.0.0.1` (SSH tunnel) and a command line tool. Never public.

## Design decisions
| Topic | Decision | Why |
|---|---|---|
| Redis | Not used | One process does not need it, and the VPS is small and shared |
| Group prevention | A conversation is a `(user_a, user_b)` pair; triggers reject a third member | Enforced by the database, not only the app |
| Duplicates | Message ID is created on the phone and is the primary key | A retry returns the first result |
| Ordering | Per-conversation sequence number assigned under a row lock | No gaps or swaps when both write together |
| Catch-up | Per-user event feed with a cursor, plus waiting envelopes | Ticks and deletes survive being offline |
| Ciphertext lifetime | Erased when the receiving device confirms it | The server cannot leak what it no longer has |
| `encryption_sessions` table | Lives in the phone's Room database, not on the server | Session state on the server would break E2EE |
| Android modules | `core` and `olm` (pure Kotlin + native) < `data` (Room, network, push) < `ui` (Compose) < `app` | MEHAR FINANCE can take `ui` as a library; `ChatRuntime` is the single entry point |
| Crash safety | New key state and the message are saved in one transaction | A crash cannot lose a message or reuse a key |
| Message paging | By position in the index, never OFFSET | The oldest page costs the same as the newest |
| Login | PIN **and** a secret held by the activated phone | A leaked PIN alone opens nothing |
| New phone / forgotten PIN | One-time code from the admin | No paid SMS |

## Phases
| # | Phase | State |
|---|---|---|
| 1 | VPS inspection | Script ready; needs to be run on the VPS |
| 2 | Architecture and database | Done |
| 3 | Authentication, users, admin | Done, tested locally |
| 4 | Real-time messaging | Server side done, tested locally |
| 5 | End-to-end encryption | Olm integrated and attack-tested on the build machine. Phone builds and two-phone test pending |
| 6 | Android app | Core engine compiled and tested against the real server. Database, network, push and first screens written but **not yet compiled**. Contacts, search in chat, profile, privacy and security screens pending |
| 7 | Media and voice | Encrypted file server done; Android side pending |
| 8 | Push | Server side tested against a local stand-in for FCM; real FCM pending |
| 9 | Privacy and security | Server rules done; app lock, biometrics and screens pending |
| 10 | Two-phone integration tests | Not started |
| 11 | Deployment | Not started; depends on phase 1 |
| 12 | Signed APK | Not started; built by GitHub Actions |

## Waiting for the owner
Deployment approval, after the VPS inspection report.
