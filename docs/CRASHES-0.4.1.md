# Crashes found in 0.4.0

## 1. The app closes after a profile photo is uploaded, and again at every start
**Cause:** `ChatRuntime.photo()` saved a downloaded photo through `File.createTempFile("p", …)`. Android refuses a name shorter than three letters with `IllegalArgumentException: Prefix string too short`. Nothing caught it, so the app stopped. The photo was asked for again at every start, so every start ended the same way.

**Both phones:** the photo is also loaded by the *other* person's phone. A crash loop on the second phone, right after a photo was uploaded on the first, is what this error produces. That phone's own log was never available, so for that phone this is a strong conclusion, not a reading of its log.

**Why no test found it:** no earlier test used a profile photo.

**Reproduced** on an Android 14 emulator with the unfixed code, in both builds (run 51143976008, `ChatRuntime.kt:191`). **Fixed** by a longer name. The same test now passes, and another one chooses, crops and uploads a photo by touching the screen and restarts the app.

## 2. A "Performance test" screen
The file handed out for testing was the internal `perf` build, which holds that screen and had its own launcher icon. That was a mistake in what was handed out, not in navigation. The consumer app is now a separate build, and CI fails if it holds a second launcher icon or anything named "perf".

## 3. One failure could stop the whole app
Background work and taps now run under a handler that records a problem and lets the app go on. This is a safety net and does not replace fixing causes.

## Finding the next one
After a crash the app offers to send a report to your own server. It holds class names, methods, line numbers, phone model and Android version; no exception text, because that could contain a message or number. Read them with `mehar-chat crashes`. Native crashes and "not responding" are included on Android 11 and newer.
