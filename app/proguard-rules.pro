# ONNX Runtime binds Java classes to native JNI methods by name.
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
