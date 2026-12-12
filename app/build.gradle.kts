plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "dev.kirk.bbqwatch"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.kirk.bbqwatch"
        // Wear OS 3 (API 30) is what the Galaxy Watch 5 Pro shipped with; later
        // Samsung updates (Wear OS 4/5/6) are all above this.
        minSdk = 30
        targetSdk = 36
        versionCode = 13
        versionName = "1.12"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Personal sideload build: sign with the local debug key so the
            // release APK installs over itself without a keystore to manage.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-service:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation("androidx.wear.compose:compose-material3:1.5.4")
    implementation("androidx.wear.compose:compose-foundation:1.5.4")
    implementation("androidx.wear:wear-ongoing:1.1.0")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")

    debugImplementation("androidx.compose.ui:ui-tooling")

    testImplementation("junit:junit:4.13.2")

    // Screenshot tests: render the watch screens on the JVM (no emulator needed).
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
