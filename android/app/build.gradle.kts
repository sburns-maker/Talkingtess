import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingProps = Properties().apply {
    val f = rootProject.file("signing.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

android {
    namespace = "com.talkingtess.avatar"
    compileSdk = 35
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "com.talkingtess.avatar"
        minSdk = 26
        targetSdk = 35
        versionCode = 20600
        versionName = "2.6.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables {
            useSupportLibrary = true
        }
        ndk {
            abiFilters += (project.findProperty("tessAbis") as String? ?: "arm64-v8a").split(",")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DCMAKE_BUILD_TYPE=Release"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("TESS_KEYSTORE_PATH")
                ?: signingProps.getProperty("storeFile")
            if (!ksPath.isNullOrBlank() && file(ksPath).isFile) {
                storeFile = file(ksPath)
                storePassword = System.getenv("TESS_KEYSTORE_PASSWORD")
                    ?: signingProps.getProperty("storePassword", "")
                keyAlias = System.getenv("TESS_KEY_ALIAS")
                    ?: signingProps.getProperty("keyAlias", "")
                keyPassword = System.getenv("TESS_KEY_PASSWORD")
                    ?: signingProps.getProperty("keyPassword", "")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val rel = signingConfigs.getByName("release")
            if (rel.storeFile != null) {
                signingConfig = rel
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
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
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    androidResources {
        noCompress += listOf("glb", "ktx", "filamat")
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            isReturnDefaultValues = true
        }
    }
}

val filamentVersion = "1.70.0"

// Verified official sherpa-onnx v2.0.4 Android AAR (static-linked ONNX Runtime, Apache-2.0 / MIT).
// Downloaded once into android/.gradle/sherpa-onnx/ and verified via SHA-256 before compiling.
val sherpaOnnxAarFile = file("$rootDir/.gradle/sherpa-onnx/sherpa-onnx-static-link-onnxruntime-2.0.4.aar")
val sherpaOnnxAarUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/sherpa-onnx-static-link-onnxruntime-2.0.4.aar"
val sherpaOnnxAarSha256 = "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087"

fun sha256Hex(file: File): String {
    val md = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
    }
    return md.digest().joinToString("") { "%02x".format(it) }
}

if (!sherpaOnnxAarFile.isFile || !sha256Hex(sherpaOnnxAarFile).equals(sherpaOnnxAarSha256, ignoreCase = true)) {
    sherpaOnnxAarFile.parentFile.mkdirs()
    val tmp = File(sherpaOnnxAarFile.parentFile, "${sherpaOnnxAarFile.name}.tmp")
    URI(sherpaOnnxAarUrl).toURL().openStream().use { input ->
        tmp.outputStream().use { output -> input.copyTo(output) }
    }
    val actual = sha256Hex(tmp)
    if (!actual.equals(sherpaOnnxAarSha256, ignoreCase = true)) {
        tmp.delete()
        throw GradleException("sherpa-onnx AAR SHA-256 mismatch: expected $sherpaOnnxAarSha256, got $actual")
    }
    if (sherpaOnnxAarFile.exists()) sherpaOnnxAarFile.delete()
    tmp.renameTo(sherpaOnnxAarFile)
}

dependencies {
    // Google Filament PBR 3D Rendering + glTF 2.0 + KTX/Math utilities
    implementation("com.google.android.filament:filament-android:$filamentVersion")
    implementation("com.google.android.filament:gltfio-android:$filamentVersion")
    implementation("com.google.android.filament:filament-utils-android:$filamentVersion")

    // Offline neural TTS (Kokoro 82M via sherpa-onnx v2.0.4, Apache-2.0) + streaming tar.bz2 extraction
    implementation(files(sherpaOnnxAarFile))
    implementation("org.apache.commons:commons-compress:1.27.1")

    // Jetpack Compose + Material 3 Video-Call UI
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")

    // On-demand, local camera scene labels (no image upload).
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("com.google.mlkit:image-labeling:17.0.9")

    // Networking & Async Coroutines (Local Ollama / TalkingTess Gateway / OpenAI-compatible)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Unit Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
