# Readable crash reports. The app is private and its source is known to its owner, so hiding names would protect nothing.
-dontobfuscate

# WebRTC: its org.webrtc Java classes are referenced ONLY from the native library (via JNI). R8's shrinker sees no
# Java reference and removes them, so when the native lib loads and calls GetStaticMethodID on org.webrtc.* the class
# is null and ART aborts the whole process (SIGABRT: "JNI DETECTED ERROR ... java_class == null ... nativeLoad").
# That is exactly why the camera/mic "did not answer" and the process died the instant a session opened. Keeping the
# classes (and their JNI-called members) prevents the shrinker from stripping them.
-keep class org.webrtc.** { *; }
-keepclassmembers class org.webrtc.** { *; }
-dontwarn org.webrtc.**
