# Encryption: Matrix Olm through vodozemac

Status 22 December 2026: conditionally approved for development. Production approval waits for the two-phone test.

## What it is
**vodozemac 0.12.0** (2 December 2026, the newest stable release) is the Matrix project's implementation of **Olm and Megolm**. MEHAR CHAT uses Olm only: authenticated one-to-one sessions with a 3DH handshake and a Double Ratchet. Megolm is for groups and is not used.

- It is **not** the Signal Protocol.
- It is **not** post-quantum.
- Olm v1 messages carry a 64-bit authentication tag. The longer-tag variant is still marked experimental upstream, so it is not used.

## Which binding
The published Kotlin package (`trixnity-vodozemac`) does not say which vodozemac version its native library contains, and we could not confirm it. Versions before 0.11.2 miss security fixes. So MEHAR CHAT has its own binding in `android/olm/native`: about 300 lines that call the official crate and contain no cryptographic algorithm.

- The version is pinned exactly, with the crates.io checksum `141746cd...dc6ce` in `Cargo.lock`.
- The compiled library carries that version and checksum. The build fails if a phone library contains anything else, and Settings > Encryption shows it.

## What our layer adds
| Rule | How |
|---|---|
| Authenticated identity | Each phone's Ed25519 key signs its Curve25519 key |
| Signed pre-keys | Every one-time and fallback key is signed, and bound to its owner and purpose |
| No re-labelling | The encrypted text names sender, recipient, chat, message ID and kind |
| One encoding | Messages with altered but equivalent bytes are refused |
| Verification | Both phones show their keys for comparison; the mark is stored only on the phone |
| Key change | A new key shows a warning. If the contact was verified, nothing is sent until the user accepts |
| Same phone, different key | Refused |
| Key upkeep | One-time keys refilled when low; fallback key replaced weekly; unconfirmed uploads are repeated, not replaced |

## Verified on the build machine
| Check | Result |
|---|---|
| All-zero X25519 output, 14 low-order inputs | Refused in handshake (both directions) and by the raw primitive; upstream tests cover the ratchet |
| Forged, swapped, truncated, weak or re-labelled keys | Refused; every single changed byte of an identity or key |
| Changed, replayed, truncated or misattributed messages | Refused; every single flipped bit of a first message |
| 200,000 random inputs | No crash |
| Two app engines through the real server | All 11 conversation tests and 6 encryption tests pass, using the native library |
| Upstream's own tests | 151 of 157 pass. Five need sample files that the published package leaves out; one compares SAS codes with old libolm and needs an unpublished helper. MEHAR CHAT uses neither |

**Not yet verified:** the phone builds (arm64, arm32), real phones, and an outside review of our binding.

## Licences
- vodozemac: Apache-2.0.
- 78 Rust packages in total (`RUST-DEPENDENCIES.md`): Apache-2.0, MIT, BSD-3-Clause, and one that adds Unicode-3.0. Not all are Apache-2.0, but all are permissive. No GPL, AGPL, LGPL or MPL.
- `cargo-deny` enforces this on every build and also checks known security advisories (none on 22 December 2026).
- Three packages (`jni-sys-macros`, `matrix-pickle`, `matrix-pickle-derive`) declare a permissive licence but ship no licence file; their declared licence is listed instead.
- Duty: show the notices. They are in Settings > Open-source licences.
- Android libraries (AndroidX, OkHttp, Socket.IO, Firebase Messaging) are resolved only when the APK is built. The build saves the full list as `android-dependencies.txt`; it must be reviewed then. Firebase Messaging brings Google Play services parts under Google's own terms, which are not open source but do not require publishing our code.

Not legal advice.

## Rejected
libsignal (AGPL-3.0), Wire core-crypto (GPL-3.0), OpenMLS and mls-rs (no ready Android package or no full audit), Bouncy Castle MLS (critical identity flaw fixed only in October 2026), libolm (deprecated; used only as a test tool on the server).
