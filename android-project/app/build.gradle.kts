import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "com.sdassistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sdassistant"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("RELEASE_STORE_FILE")
                ?.takeIf { it.isNotBlank() }
                ?: localProps.getProperty("RELEASE_STORE_FILE", "")
            if (keystorePath.isNotBlank()) {
                storeFile = file(keystorePath)
                storePassword = System.getenv("RELEASE_STORE_PASSWORD")
                    ?.takeIf { it.isNotBlank() }
                    ?: localProps.getProperty("RELEASE_STORE_PASSWORD", "")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                    ?.takeIf { it.isNotBlank() }
                    ?: localProps.getProperty("RELEASE_KEY_ALIAS", "")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
                    ?.takeIf { it.isNotBlank() }
                    ?: localProps.getProperty("RELEASE_KEY_PASSWORD", "")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
            // Optional local development key from untracked local.properties (never embedded in release builds)
            val devKey = localProps.getProperty("GEMINI_API_KEY", "").trim()
            buildConfigField("String", "DEV_GEMINI_API_KEY", "\"$devKey\"")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Security safeguard: never bake a personal API key into public release APKs
            buildConfigField("String", "DEV_GEMINI_API_KEY", "\"\"")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val releaseConfig = signingConfigs.findByName("release")
            if (releaseConfig?.storeFile != null && releaseConfig.storeFile!!.exists()) {
                signingConfig = releaseConfig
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

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    // Core Android & Coroutines
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")

    // Jetpack Compose (minimal host for user's approved UI)
    implementation(platform("androidx.compose:compose-bom:2024.11.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")

    // Networking & Official Gemini Live API WebSocket transport
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Room Persistent Conversation Memory Database
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Android Keystore & Security
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment-ktx:1.8.5")

    // On-Device Speaker Verification (ONNX Runtime Mobile — lightweight for 6GB RAM phones)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
