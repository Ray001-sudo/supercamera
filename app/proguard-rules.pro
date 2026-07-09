# Keep JNI entry points reachable after shrinking.
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.supercamera.engine.nativebridge.NativeTracker { *; }

# Compose keeps its own rules via the AGP consumer files; nothing extra needed.
