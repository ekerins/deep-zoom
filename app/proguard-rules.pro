# The JNI functions in libdeepzoom are looked up by class and method name.
# (The default rules already keep native method names; this also keeps the class.)
-keep class com.ekerins.deepzoom.build.NativeBuilder { *; }

# Library metadata saved as JSON (kotlinx.serialization ships its own rules too).
-keep class com.ekerins.deepzoom.library.PyramidMeta { *; }
-keep class com.ekerins.deepzoom.library.PyramidMeta$$serializer { *; }

# Per-picture display adjustments (view.json).
-keep class com.ekerins.deepzoom.viewer.Adjustments { *; }
-keep class com.ekerins.deepzoom.viewer.Adjustments$$serializer { *; }
