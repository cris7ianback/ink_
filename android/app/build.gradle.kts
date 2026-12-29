plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.ink.reader"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.cris7ianback.ink"
        minSdk = 26
        targetSdk = 36
        versionCode = (project.findProperty("versionCode")?.toString()?.toIntOrNull())
            ?: (System.getenv("ANDROID_VERSION_CODE")?.toIntOrNull())
            ?: 2
        versionName = (project.findProperty("versionName")?.toString())
            ?: System.getenv("ANDROID_VERSION_NAME")
            ?: "1.0.1"

        val gdriveSecret = System.getenv("GDRIVE_CLIENT_SECRET") ?: ""
        buildConfigField("String", "GDRIVE_CLIENT_SECRET", "\"$gdriveSecret\"")
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            // Google Play Store compliant build: Local files, Google Drive, and user-added OPDS servers
            buildConfigField("Boolean", "INCLUDE_PUBLIC_SOURCES", "false")
        }
        create("full") {
            dimension = "distribution"
            // Direct GitHub build: includes AnzManga and MangaDex connectors
            buildConfigField("Boolean", "INCLUDE_PUBLIC_SOURCES", "true")
        }
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("INK_KEYSTORE_PATH")
            if (!keystorePath.isNullOrBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("INK_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("INK_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("INK_KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            ndk {
                debugSymbolLevel = "FULL"
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (!System.getenv("INK_KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    bundle {
        language {
            enableSplit = false
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.documentfile:documentfile:1.0.1")

    // Room (Biblioteca + Progreso automático)
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Networking, Serialization & Image Loading
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
}
