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
-keepclassmembers class com.biliwave.android.** {
    *** Companion;
}
-keepclasseswithmembers class com.biliwave.android.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.biliwave.android.** { *; }
-keep enum com.biliwave.android.core.QrLoginStatus { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.biliwave.android.** {
    <fields>;
    <init>(...);
}

# -----------------------------------------------------------------------------
# 3. AndroidX Media3 (ExoPlayer, DASH, MediaSessionService, DataSource)
# -----------------------------------------------------------------------------
-keep class androidx.media3.** { *; }
-keep class com.biliwave.android.playback.BiliWavePlaybackService { *; }
-dontwarn androidx.media3.**

# -----------------------------------------------------------------------------
# 4. Coil & OkHttp / Okio
# -----------------------------------------------------------------------------
-keep class coil.** { *; }
-keep class coil3.** { *; }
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
