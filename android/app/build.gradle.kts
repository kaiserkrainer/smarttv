plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "tv.smartchannel"
    compileSdk = 35

    defaultConfig {
        applicationId = "tv.smartchannel"
        minSdk = 30          // the Formuler runs Android 11
        targetSdk = 30         // matches the box (Android 11); avoids newer background rules
        versionCode = 1
        versionName = "0.1"
    }

    // Two editions from one codebase:
    //  home    - the household's own box: their IPTV login and tastes are built in (src/home/assets, never committed)
    //  product - for anyone: nothing personal inside; set up from a phone on first start. Its own app id, so both can
    //            sit on one box, and Android 8+ so it runs on older Fire TV Sticks (Fire OS 7 is Android 9).
    flavorDimensions += "edition"
    productFlavors {
        create("home") {
            dimension = "edition"
            buildConfigField("boolean", "PRODUCT", "false")
        }
        create("product") {
            dimension = "edition"
            applicationId = "tv.smartchannel.player"
            minSdk = 26
            buildConfigField("boolean", "PRODUCT", "true")
        }
    }
    buildFeatures { buildConfig = true }

    buildTypes {
        debug { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true   // newer Java library APIs on Android 11, for the Anthropic SDK
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { resources.excludes += setOf("META-INF/*", "META-INF/**/*") }
    // the tablet app's page is shared with the PC version (iptv/web/index.html)
    sourceSets["main"].assets.srcDirs("src/main/assets", "../../web")
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Google's video player, with HLS support for IPTV streams
    implementation("androidx.media3:media3-exoplayer:1.4.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.4.1")
    implementation("androidx.media3:media3-ui:1.4.1")
    // Anthropic's official SDK, for the AI parts (weekly highlights, title details, Lithuanian guide gaps)
    implementation("com.anthropic:anthropic-java:3.8.0")
    // QR codes on the TV's setup screen (scan with a phone to open the setup page)
    implementation("com.google.zxing:core:3.5.3")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")
}
