plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vlogcam.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.vlogcam.app"
        minSdk = 29
        targetSdk = 34
        versionCode = 21
        versionName = "2.9.1"
    }
    // one permanent key, so a new version installs over the old one and nothing is lost
    signingConfigs {
        getByName("debug") {
            storeFile = file("vlogcam.jks")
            storePassword = "vlogcam123"
            keyAlias = "vlogcam"
            keyPassword = "vlogcam123"
        }
    }
    buildTypes {
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.1")
    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    val media3 = "1.4.1"
    implementation("androidx.media3:media3-common:$media3")
    implementation("androidx.media3:media3-effect:$media3")
    implementation("androidx.media3:media3-transformer:$media3")
    implementation("com.google.guava:guava:33.2.1-android")
}
