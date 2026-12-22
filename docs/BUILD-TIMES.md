# Build time

Measured from GitHub Actions logs on 22 December 2026 (UTC). "APK ready" is from the start of the job to the uploaded file.

| | Before (0.4.0, run 51127634692) | Now |
|---|---|---|
| APK after a code change | 11 m 42 s job, one after the other | **3 m 36 s** to the APK, 4 m 05 s job (run 51176581434) |
| APK, nothing to compile | not measured | 1 m 11 s to 1 m 33 s job (runs 51176173541, 51175758270) |
| APK with no Gradle cache yet | not measured | 4 m 36 s job, plus 3 m 48 s once for the encryption library (run 51143976008) |
| Encryption library | 1 m 58 s to 3 m, every time | 5 s when its source is unchanged |
| Everything, with emulators | 23 m 30 s | up to about 30 m for four emulator runs side by side; nobody has to wait for them to get the APK |

A 46-minute build does not appear in this repository's runs. The longest complete run seen here was 23 m 30 s.

## Where the time goes after a code change (run 51176581434)

| | Time | Cache |
|---|---|---|
| Restoring dependencies and caches | 17 s | hit |
| Rust | 0 s | hit |
| Gradle start and configuration | 12 s | |
| Kotlin and KSP | 30 s | 42 of 124 tasks from the cache |
| R8 (shrinks and optimises the app) | 137 s | runs again for every code change |
| Dex, resources, packaging | 6 s | partly |
| Saving the cache | 26 s | after the APK is uploaded |
| Server tests / engine and encryption tests | 36 s / 69 s | in their own jobs |

## What changed
Rust is compiled and attack-tested only when its source, lock file or toolchain changes. Independent jobs run side by side. The consumer APK holds only the two phone architectures. Android lint, licences and advisories run in their own jobs and still fail the build. The build got more memory. No test or check was removed.
