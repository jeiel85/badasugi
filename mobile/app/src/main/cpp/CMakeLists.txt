cmake_minimum_required(VERSION 3.22.1)
project(badasugi_whisper C CXX)

# whisper.cpp 소스는 Gradle(downloadWhisper · unpackWhisper)이 고정 태그로 받아 SHA-256 을 확인한 뒤 넘겨준다
if (NOT DEFINED WHISPER_SRC_DIR OR NOT EXISTS "${WHISPER_SRC_DIR}/include/whisper.h")
    message(FATAL_ERROR "whisper.cpp 소스가 없어요: WHISPER_SRC_DIR=${WHISPER_SRC_DIR}")
endif ()

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(WHISPER_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)     # 여러 기기에서 돌아야 하므로 빌드 PC 의 CPU 에 맞추지 않는다
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)     # libomp.so 를 따로 싣지 않도록 ggml 자체 스레드 사용
set(GGML_CCACHE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)

add_subdirectory(${WHISPER_SRC_DIR} whisper-build EXCLUDE_FROM_ALL)

add_library(badasugi_whisper SHARED whisper_jni.cpp)
target_link_libraries(badasugi_whisper PRIVATE whisper log android)
target_compile_options(badasugi_whisper PRIVATE -O3 -fvisibility=hidden)
target_link_options(badasugi_whisper PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
