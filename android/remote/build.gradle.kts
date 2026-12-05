plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Smart Channel Remote: a tiny phone app that finds the TV box on the Wi-Fi and shows its app full screen.
android {
    namespace = "tv.smartchannel.remote"
    compileSdk = 35
    defaultConfig {
        applicationId = "tv.smartchannel.remote"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
