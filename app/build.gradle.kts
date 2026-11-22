plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

fun buildOption(propName: String, envName: String): Provider<String> =
    providers.gradleProperty(propName).orElse(providers.environmentVariable(envName))

fun enumOption(
    propName: String,
    envName: String,
    default: String,
    allowed: Set<String>,
): Provider<String> = buildOption(propName, envName)
    .map { raw ->
        val normalized = raw.trim().uppercase()
        require(normalized in allowed) {
            "$propName / $envName must be one of $allowed, got '$raw'"
        }
        normalized
    }
    .orElse(default)

fun intRangeOption(
    propName: String,
    envName: String,
    default: Int,
    validator: (Int) -> Boolean,
    ruleDesc: String,
): Provider<Int> = buildOption(propName, envName)
    .map { raw ->
        val parsed = raw.trim().toIntOrNull()
        require(parsed != null && validator(parsed)) {
            "$propName / $envName $ruleDesc, got '$raw'"
        }
        parsed
    }
    .orElse(default)

fun booleanOption(propName: String, envName: String, default: Boolean): Provider<Boolean> =
    buildOption(propName, envName)
        .map { raw ->
            when (raw.trim().lowercase()) {
                "true", "1", "yes" -> true
                "false", "0", "no" -> false
                else -> throw IllegalArgumentException("$propName / $envName must be boolean, got '$raw'")
            }
        }
        .orElse(default)

fun String.toBuildConfigLiteral(): String =
    "\"${replace("\\", "\\\\").replace("\"", "\\\"")}\""

val VALID_APPLICATION_ID_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

val appIdProvider = buildOption("mydv.applicationId", "MYDV_APPLICATION_ID")
    .map { raw ->
        val cleaned = raw.trim()
        require(VALID_APPLICATION_ID_REGEX.matches(cleaned)) {
            "mydv.applicationId / MYDV_APPLICATION_ID must be a valid Android applicationId, got '$raw'"
        }
        cleaned
    }
    .orElse("com.github.mytv.dv.v2")

val appVersionCodeProvider = intRangeOption(
    "mydv.versionCode",
    "MYDV_VERSION_CODE",
    251,
    { it > 0 },
    "must be a positive integer",
)

val appVersionNameProvider = buildOption("mydv.versionName", "MYDV_VERSION_NAME")
    .orElse("2.5.1")

val appLabelProvider = buildOption("mydv.appLabel", "MYDV_APP_LABEL")
    .map { raw ->
        val cleaned = raw.trim()
        require(
            cleaned.isNotEmpty() &&
                !cleaned.startsWith("@") &&
                !cleaned.startsWith("?") &&
                cleaned.none { it.isISOControl() || it in "<>&$\"'\\" },
        ) {
            "mydv.appLabel / MYDV_APP_LABEL must be a non-empty plain display name, got '$raw'"
        }
        cleaned
    }
    .orElse("抖映")

val defaultBrowseModeProvider = enumOption(
    "mydv.defaultBrowseMode",
    "MYDV_DEFAULT_BROWSE_MODE",
    "DIRECT_FEED",
    setOf("DIRECT_FEED", "GRID_LIST"),
)

val defaultDecoderStrategyProvider = enumOption(
    "mydv.defaultDecoderStrategy",
    "MYDV_DEFAULT_DECODER_STRATEGY",
    "H264_FIRST",
    setOf("H264_FIRST", "SMART", "HARDWARE_FIRST", "SOFTWARE_FIRST", "FORCE_H264", "FORCE_HEVC"),
)

val defaultVideoQualityProvider = enumOption(
    "mydv.defaultVideoQuality",
    "MYDV_DEFAULT_VIDEO_QUALITY",
    "AUTO",
    setOf("AUTO", "P480", "P720", "P1080"),
)

val defaultPreloadCountProvider = intRangeOption(
    "mydv.defaultPreloadCount",
    "MYDV_DEFAULT_PRELOAD_COUNT",
    5,
    { it in setOf(1, 3, 5, 10) },
    "must be one of 1, 3, 5, 10",
)

val defaultShowPlayerClockProvider = booleanOption(
    "mydv.defaultShowPlayerClock",
    "MYDV_DEFAULT_SHOW_PLAYER_CLOCK",
    true,
)

val diskCacheOverrideMbProvider = intRangeOption(
    "mydv.diskCacheOverrideMb",
    "MYDV_DISK_CACHE_OVERRIDE_MB",
    0,
    { it == 0 || it in 32..4096 },
    "must be 0 (auto tier) or 32..4096 MB",
)

val targetBufferOverrideMbProvider = intRangeOption(
    "mydv.targetBufferOverrideMb",
    "MYDV_TARGET_BUFFER_OVERRIDE_MB",
    0,
    { it == 0 || it in 4..256 },
    "must be 0 (auto tier) or 4..256 MB",
)

val imageCacheOverrideMbProvider = intRangeOption(
    "mydv.imageCacheOverrideMb",
    "MYDV_IMAGE_CACHE_OVERRIDE_MB",
    0,
    { it == 0 || it in 16..1024 },
    "must be 0 (auto tier) or 16..1024 MB",
)

val releaseKeystorePath = providers.gradleProperty("mydv.keystore.file")
    .orElse(providers.environmentVariable("MYDV_KEYSTORE_FILE"))
    .orElse(providers.environmentVariable("MYDV_KEYSTORE"))
    .orNull
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

val releaseStorePassword = providers.gradleProperty("mydv.keystore.password")
    .orElse(providers.environmentVariable("MYDV_KEYSTORE_PASSWORD"))
    .orElse(providers.environmentVariable("MYDV_KS_PASS"))
    .orNull

val releaseKeyAlias = providers.gradleProperty("mydv.key.alias")
    .orElse(providers.environmentVariable("MYDV_KEY_ALIAS"))
    .orElse("mydv")
    .get()

val releaseKeyPassword = providers.gradleProperty("mydv.key.password")
    .orElse(providers.environmentVariable("MYDV_KEY_PASSWORD"))
    .orNull
    ?: releaseStorePassword

val allowDebugSignedReleaseProvider = booleanOption(
    "mydv.allowDebugSignedRelease",
    "MYDV_ALLOW_DEBUG_SIGNED_RELEASE",
    false,
)

val releaseKeystoreFile = releaseKeystorePath?.let { path ->
    rootProject.file(path).also { file ->
        require(file.isFile) { "Configured release keystore does not exist: $file" }
        require(!releaseStorePassword.isNullOrEmpty()) {
            "Release keystore password is required via mydv.keystore.password or MYDV_KEYSTORE_PASSWORD"
        }
    }
}

android {
    namespace = "com.github.mytv.dv"
    compileSdk = 35

    defaultConfig {
        applicationId = appIdProvider.get()
        minSdk = 23
        targetSdk = 35
        versionCode = appVersionCodeProvider.get()
        versionName = appVersionNameProvider.get()
        testInstrumentationRunner = "com.github.mytv.dv.testing.RebuildTestRunner"
        manifestPlaceholders["appLabel"] = appLabelProvider.get()
        buildConfigField("String", "APP_LABEL", appLabelProvider.get().toBuildConfigLiteral())
        buildConfigField("String", "DEFAULT_BROWSE_MODE", defaultBrowseModeProvider.get().toBuildConfigLiteral())
        buildConfigField("String", "DEFAULT_DECODER_STRATEGY", defaultDecoderStrategyProvider.get().toBuildConfigLiteral())
        buildConfigField("String", "DEFAULT_VIDEO_QUALITY", defaultVideoQualityProvider.get().toBuildConfigLiteral())
        buildConfigField("int", "DEFAULT_PRELOAD_COUNT", defaultPreloadCountProvider.get().toString())
        buildConfigField("boolean", "DEFAULT_SHOW_PLAYER_CLOCK", defaultShowPlayerClockProvider.get().toString())
        buildConfigField("int", "DISK_CACHE_OVERRIDE_MB", diskCacheOverrideMbProvider.get().toString())
        buildConfigField("int", "TARGET_BUFFER_OVERRIDE_MB", targetBufferOverrideMbProvider.get().toString())
        buildConfigField("int", "IMAGE_CACHE_OVERRIDE_MB", imageCacheOverrideMbProvider.get().toString())
    }

    signingConfigs {
        create("release") {
            if (releaseKeystoreFile != null) {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = when {
                releaseKeystoreFile != null -> signingConfigs.getByName("release")
                allowDebugSignedReleaseProvider.get() -> {
                    logger.warn(
                        "WARNING: Signing release build with debug keystore because mydv.allowDebugSignedRelease=true. Do not distribute publicly.",
                    )
                    signingConfigs.getByName("debug")
                }
                else -> null
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/versions/*/OSGI-INF/MANIFEST.MF",
                "META-INF/native-image/**",
                "META-INF/services/java.security.Provider",
                "META-INF/maven/**",
                "META-INF/LICENSE*",
                "DebugProbesKt.bin",
                "org/bouncycastle/pqc/**",
                "org/bouncycastle/x509/**",
                "org/fusesource/jansi/internal/native/**",
            )
        }
    }

    lint {
        lintConfig = file("lint.xml")
        textReport = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.okhttp.client)
    implementation(libs.zxing.core)
    implementation(platform(libs.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.media3.exoplayer.core)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.database)
    implementation(libs.media3.datasource)
    implementation(libs.coil.compose)

    debugImplementation(libs.compose.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.test.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
