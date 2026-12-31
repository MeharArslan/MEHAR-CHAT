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

# These match the STANDALONE Mehar Monitor app's proguard-rules.pro exactly — that app runs the identical monitoring
# code + same webrtc-sdk with minify ON and the camera works. The piece missing here was -keepattributes: WebRTC's
# native JNI needs InnerClasses/Signature metadata to resolve its nested classes, otherwise GetStaticMethodID still
# aborts even though the classes are kept. The serialization keeps protect the monitor's @Serializable models.
-keepattributes *Annotation*, InnerClasses, Signature
-keep,includedescriptorclasses class com.mehar.monitor.**$$serializer { *; }
-keepclassmembers class com.mehar.monitor.** { *** Companion; }
-keepclasseswithmembers class com.mehar.monitor.** { kotlinx.serialization.KSerializer serializer(...); }
