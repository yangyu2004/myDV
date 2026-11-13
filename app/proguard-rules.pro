# ==============================================================================
# myDV-kotlin-rebuild R8 / ProGuard Configuration
# ==============================================================================

-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-renamesourcefileattribute SourceFile

# ==============================================================================
# 1. kotlinx.serialization (@Serializable DTOs, Companion, $$serializer, KSerializer)
# ==============================================================================
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
    <init>(...);
}

-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}

-if @kotlinx.serialization.Serializable class ** {
    public static ** INSTANCE;
}
-keepclassmembers class <1> {
    public static <1> INSTANCE;
    kotlinx.serialization.KSerializer serializer(...);
}

-keepclassmembers public class **$$serializer {
    public static ** INSTANCE;
    private ** descriptor;
    kotlinx.serialization.KSerializer[] typeParametersSerializers();
}

-keep class com.github.mytv.dv.** implements kotlinx.serialization.KSerializer {
    public static ** INSTANCE;
    <init>();
}

-dontnote kotlinx.serialization.**
-dontwarn kotlinx.serialization.internal.ClassValueReferences

# ==============================================================================
# 2. Ktor CIO Server (AtomicFU volatile fields, CIO engine, ServiceLoader ConfigLoader)
# ==============================================================================
-keep class io.ktor.server.cio.** { *; }
-keep class * implements io.ktor.server.engine.ApplicationEngineFactory { *; }
-keep class * implements io.ktor.server.config.ConfigLoader {
    public <init>();
}

# Preserve volatile field names updated reflectively via Atomic*FieldUpdater in Ktor
-keepclassmembers class io.ktor.** {
    volatile <fields>;
}
-keepclassmembernames class io.ktor.** {
    volatile <fields>;
}

# Desktop-only JVM packages optionally referenced by Ktor / Typesafe Config / SLF4J / Jansi
-dontwarn java.beans.**
-dontwarn java.lang.management.**
-dontwarn com.sun.nio.file.**
-dontwarn org.slf4j.**
-dontwarn org.fusesource.jansi.**

# ==============================================================================
# 3. BouncyCastle SM3Digest (retain only SM3 & digest base types; allow R8 to strip unused JCE/PQC)
# ==============================================================================
-keep class org.bouncycastle.crypto.digests.SM3Digest { *; }
-keep class org.bouncycastle.crypto.digests.GeneralDigest { *; }
-keep interface org.bouncycastle.crypto.Digest { *; }
-keep interface org.bouncycastle.crypto.ExtendedDigest { *; }
-keep interface org.bouncycastle.util.Memoable { *; }
-keep class org.bouncycastle.util.Pack { *; }

-dontwarn org.bouncycastle.**
-dontwarn javax.naming.**

# ==============================================================================
# 4. OkHttp3 / Okio
# ==============================================================================
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn javax.annotation.**
-dontwarn okio.**

# ==============================================================================
# 5. AndroidX Media3 & Coil
# ==============================================================================
-keepclasseswithmembers class androidx.media3.exoplayer.hls.HlsMediaSource$Factory {
    <init>(androidx.media3.datasource.DataSource$Factory);
}
-keep class androidx.media3.ui.PlayerView {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

-dontnote androidx.media3.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn org.checkerframework.**

# Preserve global Application ImageLoaderFactory entry point under R8 full mode
-keep class * implements coil.ImageLoaderFactory {
    public <init>();
    public coil.ImageLoader newImageLoader();
}
-dontwarn coil.**
