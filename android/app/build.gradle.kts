plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "io.github.csharphuang2024.bgeargaandroid"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.csharphuang2024.bgeargaandroid"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "1.2.0"

        // 只带 arm64：onnxruntime + 量化模型 + sqlite-vec，控制 APK 体积
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (rootProject.file("keystore/debug.keystore").exists()) {
            create("stableDebug") {
                storeFile = rootProject.file("keystore/debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            if (signingConfigs.findByName("stableDebug") != null) {
                signingConfig = signingConfigs.getByName("stableDebug")
            }
        }
        release {
            isMinifyEnabled = false
            if (signingConfigs.findByName("stableDebug") != null) {
                signingConfig = signingConfigs.getByName("stableDebug")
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
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // sqlite-vec 的 .so 需要以文件形式落在 nativeLibraryDir 里，
        // SQLite 的 load_extension() 才能按路径 dlopen 它。
        jniLibs {
            useLegacyPackaging = true
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // 本地 ONNX 推理（BGE small 中文模型）
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    // 支持加载 sqlite-vec 扩展的 SQLite
    implementation("com.github.requery:sqlite-android:3.45.0")
    // PDF 文本抽取
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    // 本地 MCP 服务（HTTP JSON-RPC）
    implementation("org.nanohttpd:nanohttpd:2.3.1")

    testImplementation("junit:junit:4.13.2")
}
