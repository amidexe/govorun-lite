cmake_minimum_required(VERSION 3.22)
project(govorun_prefix_lab LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(SPM_ENABLE_SHARED OFF CACHE BOOL "" FORCE)
set(SPM_BUILD_TEST OFF CACHE BOOL "" FORCE)
set(SPM_ENABLE_TCMALLOC OFF CACHE BOOL "" FORCE)
# Keep compiler diagnostics independent of the build machine.
if(ANDROID AND CMAKE_BUILD_TYPE STREQUAL "Release")
    add_compile_options(
        -g0
        "-ffile-prefix-map=${SPM_ROOT}=sentencepiece"
        "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=keyboard"
        "-ffile-prefix-map=${LLAMA_HEADERS}=include"
        "-ffile-prefix-map=${CMAKE_CURRENT_BINARY_DIR}=build"
        "-ffile-prefix-map=${CMAKE_ANDROID_NDK}=ndk"
    )
endif()
add_subdirectory("${SPM_ROOT}" sentencepiece EXCLUDE_FROM_ALL)

add_library(govorun_prefix_lab SHARED prefix_jni.cpp)
target_include_directories(govorun_prefix_lab PRIVATE "${LLAMA_HEADERS}" "${SPM_ROOT}/src")
target_link_libraries(govorun_prefix_lab PRIVATE sentencepiece-static
    "${LLAMA_LIBS}/libllama.so" "${LLAMA_LIBS}/libggml.so" "${LLAMA_LIBS}/libggml-base.so" log)
target_link_options(govorun_prefix_lab PRIVATE "-Wl,--exclude-libs,ALL")
