import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing (SECURITY-REVIEW-2 F1): the private keystore lives
// OUTSIDE this project tree. The build learns where it is — and reads
// the password — only from the environment at build time:
//   ORIEN_KEYSTORE_PATH          absolute path to the .jks
//   ORIEN_KEYSTORE_PASSWORD_FILE absolute path to a file whose contents
//                                are the keystore/key password
// No password is ever written into this file or anywhere in the tree.
// build-release-apk.sh (project root) sets both variables.
val releaseKeystorePath: String? = System.getenv("ORIEN_KEYSTORE_PATH")
val releasePasswordFile: String? = System.getenv("ORIEN_KEYSTORE_PASSWORD_FILE")

android {
    namespace = "id.wiie.orienwallet"
    compileSdk = 34

    defaultConfig {
        applicationId = "id.wiie.orienwallet"
        minSdk = 26
        targetSdk = 34
        versionCode = 35
        versionName = "0.9.11"
    }

    signingConfigs {
        create("release") {
            if (releaseKeystorePath != null && releasePasswordFile != null) {
                storeFile = File(releaseKeystorePath)
                val pw = File(releasePasswordFile).readText().trim()
                storePassword = pw
                keyAlias = "orien-release"
                keyPassword = pw
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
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
    // QR decoding for the Send screen's Scan QR (ScanActivity),
    // and — since §23 (v0.5.2) — generation again for the QR
    // screen's My QR (QrPixels, the v0.3.1 design restored).
    // Same jar, no new dependency.
    implementation("com.google.zxing:core:3.5.3")
}
