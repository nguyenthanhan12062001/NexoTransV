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

# Native JNI bridges & service entry point
-keep class com.nexo.transvideo.nativebridge.NativeNexoBridge { *; }
-keep class com.nexo.transvideo.core.media.edit.NativeEditBridge { *; }
-keep class com.nexo.transvideo.core.speech.ipc.NativeWorkerService { *; }

# Native JNI reflection callbacks (invoked via GetMethodID across packages)
-keep interface com.nexo.transvideo.nativebridge.NativeAudioSink { *; }
-keep class * implements com.nexo.transvideo.nativebridge.NativeAudioSink {
    public boolean onPcmChunk(float[], int);
}
-keep interface com.nexo.transvideo.core.media.edit.NativeEditSink { *; }
-keep class * implements com.nexo.transvideo.core.media.edit.NativeEditSink {
    public void onProgress(float, java.lang.String);
    public boolean isCancelled();
}

# ONNX Runtime Java/JNI bindings (incl. QNN EP)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# kotlinx.serialization (R8 Full Mode safe rules for models, JSON configs, and Navigation routes)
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
-if @kotlinx.serialization.Serializable class com.nexo.transvideo.**
-keepclassmembers class <1> {
    static ** INSTANCE;
    static ** values();
    static ** valueOf(java.lang.String);
}

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Apache Commons Compress optional codecs (avoid R8 missing-class errors in release)
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.**
-dontwarn org.osgi.**

# OkHttp optional TLS platform providers (unused on Android; probed at runtime)
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# Room / WorkManager (room-runtime 2.6.1 pulled by work-runtime 2.10.1 omits constructor keep under R8 Full Mode;
# prevents NoSuchMethodException: androidx.work.impl.WorkDatabase_Impl.<init> [] at startup)
-keep class * extends androidx.room.RoomDatabase {
    void <init>();
}

