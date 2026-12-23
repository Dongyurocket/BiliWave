# =============================================================================
# BiliWave Android R8 / ProGuard Rules
# =============================================================================

# Preserve Kotlin metadata, annotations, and generic signatures needed by
# UniFFI / JNA, kotlinx.serialization, Media3, and Coil.
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, SourceFile, LineNumberTable

# -----------------------------------------------------------------------------
# 1. UniFFI Rust FFI & JNA Runtime
# -----------------------------------------------------------------------------
-keep class uniffi.biliwave_ffi.** { *; }
-keep class uniffi.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    public <fields>;
}
-keepclassmembers class * extends com.sun.jna.Callback {
    <methods>;
}
-dontwarn java.awt.**
-dontwarn com.sun.jna.**

# -----------------------------------------------------------------------------
# 2. kotlinx.serialization (LibraryV1 & FFI JSON payloads)
# -----------------------------------------------------------------------------
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.biliwave.android.**$$serializer { *; }
-keep @kotlinx.serialization.Serializable class com.biliwave.android.** { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.biliwave.android.** {
    *** Companion;
    <fields>;
    <init>(...);
}
-keepclasseswithmembers class com.biliwave.android.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep enum com.biliwave.android.core.QrLoginStatus { *; }

# -----------------------------------------------------------------------------
# 3. AndroidX Media3 (Scoped rules; Media3 AAR ships its own consumer rules)
# -----------------------------------------------------------------------------
-keep class com.biliwave.android.playback.BiliWavePlaybackService { *; }
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory {
    public <init>(androidx.media3.datasource.DataSource$Factory);
}
-keepclassmembers class * extends androidx.media3.session.MediaSessionService {
    public <init>();
}
-dontwarn androidx.media3.**

# -----------------------------------------------------------------------------
# 4. Coil & OkHttp / Okio (Scoped rules; Coil AAR ships its own consumer rules)
# -----------------------------------------------------------------------------
-keep class * implements coil.ImageLoaderFactory {
    public coil.ImageLoader newImageLoader();
}
-keep class com.biliwave.android.BiliWaveApplication { *; }
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement

# -----------------------------------------------------------------------------
# 5. Kotlin Coroutines
# -----------------------------------------------------------------------------
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.android.AndroidExceptionPreHandler {}
