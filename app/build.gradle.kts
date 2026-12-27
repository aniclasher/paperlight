import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

val releaseStorePath: String? =
    keystoreProps.getProperty("storeFile")?.takeIf { it.isNotBlank() }
        ?: System.getenv("PAPERLIGHT_KEYSTORE_PATH")?.takeIf { it.isNotBlank() }

android {
    namespace = "org.paperlight.ereader"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.paperlight.ereader"
        minSdk = 21
        targetSdk = 35
        versionCode = 15
        versionName = "2.0.0"
    }

    signingConfigs {
        // Ensure debug signing enables v1 + v2 + v3 for maximum install compatibility across Android 5-15
        getByName("debug") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
        create("release") {
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            if (releaseStorePath != null && file(releaseStorePath).exists()) {
                storeFile = file(releaseStorePath)
                storePassword = keystoreProps.getProperty("storePassword")
                    ?: System.getenv("PAPERLIGHT_KEYSTORE_PASSWORD")
                    ?: ""
                keyAlias = keystoreProps.getProperty("keyAlias")
                    ?: System.getenv("PAPERLIGHT_KEY_ALIAS")
                    ?: ""
                keyPassword = keystoreProps.getProperty("keyPassword")
                    ?: System.getenv("PAPERLIGHT_KEY_PASSWORD")
                    ?: ""
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isDebuggable = false
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val relCfg = signingConfigs.getByName("release")
            signingConfig = if (relCfg.storeFile != null && relCfg.storeFile!!.exists()) {
                relCfg
            } else {
                logger.warn("WARNING: Release keystore not found; falling back to debug signing config.")
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/*.kotlin_module"
            )
        }
    }
}

dependencies {
    // Intentionally zero third-party dependencies for maximum speed,
    // tiny APK size, ultra-low RAM usage (ideal for 2 GB RAM devices),
    // and zero ads, analytics, or Google Play Services.
}
