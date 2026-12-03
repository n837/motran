plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.example.myapplication"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.example.myapplication"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // whisper.cpp 네이티브 빌드: 64비트 ARM 폰(S21, S25)만, 디버그 빌드에서도 최적화
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release") }
        }
    }

    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }

    // llama.cpp가 기기별 CPU 백엔드(.so)를 폴더에서 찾아 로드하므로 압축 해제해서 설치
    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    buildTypes {
        // 폰에 설치하는 APK(디버그 서명)도 최적화된 상태로 실행되게: 디버깅 기능을 끄면
        // 안드로이드가 앱 코드를 미리 기계어로 최적화해 소리 처리 등이 빨라짐
        debug {
            isDebuggable = false
            isJniDebuggable = false
        }
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    // 앱 내 플레이어 (미리 처리 자막용): 재생 + HLS/DASH + 화면
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.8.0")
    implementation("androidx.media3:media3-ui:1.8.0")
    // 번역: ML Kit 온디바이스 (일본어→한국어)
    implementation("com.google.mlkit:translate:17.0.3")
    // 번역: 온디바이스 LLM (llama.cpp, 별도 모듈)
    implementation(project(":llm"))
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}