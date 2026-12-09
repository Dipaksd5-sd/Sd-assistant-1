# Keep Kotlin Serialization models for Gemini Live API payloads
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.sdassistant.data.gemini.**$$serializer { *; }
-keepclassmembers class com.sdassistant.data.gemini.** {
    *** Companion;
}
-keepclasseswithmembers class com.sdassistant.data.gemini.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep WebView JavaScript bridge methods
-keepclassmembers class com.sdassistant.presentation.MainActivity$SdWebBridge {
    @android.webkit.JavascriptInterface <methods>;
}

# Keep Room entities & DAOs
-keep class com.sdassistant.data.memory.** { *; }

# Keep ONNX Runtime Mobile JNI classes & speaker profile serialization
-keep class ai.onnxruntime.** { *; }
-keep,includedescriptorclasses class com.sdassistant.speaker.**$$serializer { *; }
-keepclassmembers class com.sdassistant.speaker.** {
    *** Companion;
}
-keepclasseswithmembers class com.sdassistant.speaker.** {
    kotlinx.serialization.KSerializer serializer(...);
}
