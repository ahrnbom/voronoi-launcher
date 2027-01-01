plugins {
    id("com.android.application")
}

android {
    namespace = "dev.voronoi.launcher"
    compileSdk = 35
    defaultConfig {
        applicationId = "dev.voronoi.launcher"
        minSdk = 35
        targetSdk = 35
        versionCode = 10
        versionName = "0.4.3"
    }

    // Release signing only when a keystore is provided (CI). F-Droid builds unsigned and signs itself.
    val keystore = System.getenv("VORONOI_KEYSTORE")
    signingConfigs {
        if (keystore != null) create("release") {
            storeFile = file(keystore)
            storePassword = System.getenv("VORONOI_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("VORONOI_KEY_ALIAS")
            keyPassword = System.getenv("VORONOI_KEY_PASSWORD")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (keystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    // No Google-encrypted dependency metadata blob in the APK (F-Droid asks for this).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}
// No dependencies besides the Kotlin stdlib: everything is plain framework Views.
