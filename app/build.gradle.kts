plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tvremote.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tvremote.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 11
        versionName = "1.0.10"
    }

    signingConfigs {
        create("fixedSigning") {
            storeFile = file("tvremote-signing.jks")
            storePassword = "tvremote2026"
            keyAlias = "tvremote"
            keyPassword = "tvremote2026"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("fixedSigning")
        }
        debug {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("fixedSigning")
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
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.3")
}
