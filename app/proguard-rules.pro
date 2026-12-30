# SDK keep rules for MuseTrustManager, MuseOpusNative, and MuseWakeWordNative are bundled in
# the muse-gadget-android AAR consumer-rules.pro files. Add app-specific rules here if needed.

# ONNX Runtime looks up its Java classes from native code.
-keep class ai.onnxruntime.** { *; }

# ToolNews compares what Muse reads about the commands, and finds these by name.
-keepclassmembers class jp.nuits.muse.protocol.Command {
    java.lang.String description;
    java.util.Map required;
    java.util.Map optional;
}
