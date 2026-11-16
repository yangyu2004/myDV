plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val appIdProvider = providers.gradleProperty("mydv.applicationId")
    .orElse(providers.environmentVariable("MYDV_APPLICATION_ID"))
    .orElse("com.github.mytv.dv.v2")

val appVersionCodeProvider = providers.gradleProperty("mydv.versionCode")
    .orElse(providers.environmentVariable("MYDV_VERSION_CODE"))
    .map { raw ->
        val parsed = raw.trim().toIntOrNull()
        require(parsed != null && parsed > 0) {
            "mydv.versionCode / MYDV_VERSION_CODE must be a positive integer, got '$raw'"
        }
        parsed
    }
    .orElse(249)

val appVersionNameProvider = providers.gradleProperty("mydv.versionName")
    .orElse(providers.environmentVariable("MYDV_VERSION_NAME"))
    .orElse("2.4.9")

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
            signingConfig = if (releaseKeystoreFile != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    buildFeatures {
        compose = true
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
