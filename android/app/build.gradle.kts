plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.pocketlink.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.pocketlink.app"
        minSdk = 29
        targetSdk = 35
        testInstrumentationRunner = "com.pocketlink.app.qa.QaRunner"
        versionCode = 61
        versionName = "1.16.30-dev"
    }

    // Instrumentation must compile against the same Kotlin variant as its target.
    if (providers.gradleProperty("qaRelease").orNull == "true") testBuildType = "release"

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
        }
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
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
}
