cmake_minimum_required(VERSION 3.22)
project(whisperjni C CXX)

# 디버그 빌드여도 Whisper는 최적화해서 빌드 (안 하면 수십 배 느림)
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

set(BUILD_SHARED_LIBS        OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS      OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES   OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER     OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE              OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP              OFF CACHE BOOL "" FORCE)
# S21(스냅드래곤 888/엑시노스 2100), S25 모두 지원하는 ARM 명령어
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)

# whisper.cpp 소스를 빌드 시점에 GitHub에서 받아옴 (버전 고정)
include(FetchContent)
FetchContent_Declare(whisper
    URL https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v1.7.6.tar.gz)
FetchContent_MakeAvailable(whisper)

add_library(whisperjni SHARED jni.cpp)
target_link_libraries(whisperjni PRIVATE whisper log)
