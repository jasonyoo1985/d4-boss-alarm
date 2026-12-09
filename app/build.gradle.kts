plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jaewook.d4timer"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.jaewook.d4timer"
        minSdk = 26
        targetSdk = 36
        versionCode = 69
        versionName = "3.15"
    }

    // A fixed key so each new APK installs over the previous one
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            // R8: shrink + obfuscate code, drop unused resources (Play "DEX optimization" warning)
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    implementation("com.google.android.play:app-update:2.1.0")
    // Play flagged the old androidx.fragment 1.0.0 that app-update pulls in; this pins a current one
    implementation("androidx.fragment:fragment:1.9.1")
    // One-time rating prompt (Play in-app review)
    implementation("com.google.android.play:review:2.0.2")
}
