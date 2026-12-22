# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Native JNI bridges & callbacks
-keepclasseswithmembernames class com.nexo.transvideo.nativebridge.** { *; }
-keepclasseswithmembernames class com.nexo.transvideo.core.media.edit.NativeEditBridge { *; }
-keep class com.nexo.transvideo.core.speech.ipc.NativeWorkerService { *; }

# ONNX Runtime Java/JNI bindings
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# kotlinx.serialization
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.nexo.transvideo.**$$serializer { *; }
-keepclassmembers class com.nexo.transvideo.** {
    *** Companion;
}
-keepclasseswithmembers class com.nexo.transvideo.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
