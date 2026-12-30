# Called and filled in from native code by name.
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Called from native code by name as well.
-keep class ai.onnxruntime.** { *; }

# Formats and compressors of commons-compress that this app doesn't use.
-dontwarn org.apache.commons.compress.**
-dontwarn org.objectweb.asm.**
-dontwarn org.tukaani.xz.**
-dontwarn org.brotli.dec.**
-dontwarn com.github.luben.zstd.**
