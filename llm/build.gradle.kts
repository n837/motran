plugins {
    alias(libs.plugins.android.library)
}

// llama.cpp(온디바이스 LLM 번역) 전용 모듈.
// whisper.cpp와 내부 라이브러리(ggml)가 겹치므로 app 모듈과 분리해서 별도 .so로 빌드한다.
android {
    namespace = "com.example.llm"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        minSdk = 29
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release") }
        }
    }

    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
