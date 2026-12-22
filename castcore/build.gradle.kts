plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

// The reusable casting engine: finds Google Cast and DLNA TVs, sends them a video,
// controls playback, and can share a video file from the phone to the TV.
android {
    namespace = "com.apyaar.castcore"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // The controllers expose Compose state so screens update by themselves.
    api(platform("androidx.compose:compose-bom:2024.12.01"))
    api("androidx.compose.runtime:runtime")

    implementation("com.google.android.gms:play-services-cast-framework:21.5.0")
    implementation("androidx.mediarouter:mediarouter:1.7.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
