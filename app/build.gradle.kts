plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/*
 * Version: from the release tag on GitHub Actions (SAMATV_VERSION=v0.2.0), else the one below.
 * versionCode is derived from it (0.2.0 -> 200) so every release installs over the previous one.
 */
val appVersion = (System.getenv("SAMATV_VERSION") ?: "0.1.0").removePrefix("v")
val appVersionCode = appVersion.split('.').map { it.toIntOrNull() ?: 0 }.let { (it + listOf(0, 0, 0)).take(3) }
    .let { (major, minor, patch) -> major * 10_000 + minor * 100 + patch }

android {
    namespace = "com.perso.samatv"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.perso.samatv"
        minSdk = 23
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        // Updates only install over an app signed with the same key: GitHub Actions gets this key
        // from its secrets (SAMATV_KEYSTORE…); local builds use the Android debug key of the machine.
        create("release") {
            storeFile = file(System.getenv("SAMATV_KEYSTORE") ?: "${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = System.getenv("SAMATV_KEYSTORE_PASSWORD") ?: "android"
            keyAlias = System.getenv("SAMATV_KEY_ALIAS") ?: "androiddebugkey"
            keyPassword = System.getenv("SAMATV_KEY_PASSWORD") ?: "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.all { it.testLogging.showStandardStreams = true }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material.icons)
    implementation(libs.tv.material)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation.compose)
    implementation(libs.coil.compose)
    implementation(libs.okhttp)
    implementation(libs.jsoup)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.lifecycle.process)
    implementation(libs.tvprovider)

    testImplementation(libs.junit)
}
