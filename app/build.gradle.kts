plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.nova.cursor"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nova.cursor"
        minSdk = 28
        targetSdk = 34
        // CI passes the run number so every build can be installed over the previous one.
        val vc = (project.findProperty("hcVersionCode") as String?)?.toIntOrNull() ?: 1
        versionCode = vc
        versionName = "0.3.$vc"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Optional fixed key: when app/hybridcursor.keystore exists (CI writes it from a repository
    // secret) every build is signed with it, so a new APK installs over the old one. Without it the
    // default debug key is used and every build has a different signature.
    val hybridKeystore = file("hybridcursor.keystore")
    if (hybridKeystore.exists()) {
        signingConfigs {
            create("hybrid") {
                storeFile = hybridKeystore
                storePassword = "hybridcursor"
                keyAlias = "hybridcursor"
                keyPassword = "hybridcursor"
            }
        }
    }

    buildTypes {
        getByName("debug") {
            if (hybridKeystore.exists()) signingConfig = signingConfigs.getByName("hybrid")
            isDebuggable = false
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    packaging {
        resources {
            excludes += "META-INF/versions/**"
            pickFirsts += setOf("META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/DEPENDENCIES")
        }
    }
}

dependencies {
    // In-app ADB client (wireless debugging pairing + connect). Dual-licensed GPL-3.0-or-later / Apache-2.0.
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    // Self-signed certificate for the ADB key pair.
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
}
