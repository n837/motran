cmake_minimum_required(VERSION 3.22)
project(llamajni C CXX)

set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
# whisper 쪽 ggml과 심볼이 섞이지 않도록 내부 심볼 숨김
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)

# 기기 칩에 맞는 CPU 백엔드를 실행 시점에 골라 쓰기 위해 공유 라이브러리로 빌드
set(BUILD_SHARED_LIBS         ON  CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL           ON  CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS     ON  CACHE BOOL "" FORCE)
set(GGML_CPU_ARM_ARCH         ""  CACHE STRING "" FORCE)
set(LLAMA_CURL                OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS         OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER        OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS         OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON        OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE               OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP               OFF CACHE BOOL "" FORCE)

include(FetchContent)
FetchContent_Declare(llama
    URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/v0.7.0.tar.gz)
FetchContent_MakeAvailable(llama)

add_library(llamajni SHARED jni.cpp)
target_link_libraries(llamajni PRIVATE llama log)
