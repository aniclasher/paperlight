plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "org.paperlight.reader"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.paperlight.reader"
        minSdk = 21
        targetSdk = 35
        versionCode = 6
        versionName = "1.0.0"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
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
    // Intentionally zero third-party dependencies for maximum speed,
    // tiny APK size, ultra-low RAM usage (ideal for 2 GB RAM devices),
    // and zero ads, analytics, or Google Play Services.
}
