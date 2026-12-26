cmake_minimum_required(VERSION 3.22.1)
project("tess_llama" LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Resolve llama.cpp source tree (allows override via -DTESS_LLAMA_SRC=...)
if(NOT DEFINED TESS_LLAMA_SRC)
    set(TESS_LLAMA_SRC "${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/llama.cpp")
endif()

# Shared dynamic backend build: disables OpenMP (eliminates libomp.so crashes on Android).
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_HTTPLIB OFF CACHE BOOL "" FORCE)

set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL OFF CACHE BOOL "" FORCE)
set(GGML_CUDA OFF CACHE BOOL "" FORCE)
set(GGML_METAL OFF CACHE BOOL "" FORCE)
set(GGML_SYCL OFF CACHE BOOL "" FORCE)
set(GGML_HIP OFF CACHE BOOL "" FORCE)

option(TESS_BUILD_HOST_TEST "Build standalone Linux host test binary instead of Android JNI lib" OFF)

if(DEFINED ANDROID_ABI)
    message(STATUS "TalkingTess v2.8.0 native llama.cpp build for ANDROID_ABI=${ANDROID_ABI}")
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
        set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
        set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
        # Enable ARM KleidiAI optimized quantized CPU kernels (Snapdragon 865 / 8 Gen 3).
        set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
        set(GGML_CPU_REPACK ON CACHE BOOL "" FORCE)

        # Enable Vulkan GPU backend (public NDK libvulkan.so; Adreno 650 on S20 FE, Adreno 750 on Z Fold 6).
        # NDK 28 ships C Vulkan headers at VK_HEADER_VERSION 275, while ggml-vulkan includes <vulkan/vulkan.hpp>.
        # Fetch matching Khronos Vulkan-Headers v1.3.275 so C++ headers align strictly with NDK libvulkan.so.
        include(FetchContent)
        FetchContent_Declare(
            vulkan_headers
            URL https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/refs/tags/v1.3.275
            DOWNLOAD_EXTRACT_TIMESTAMP TRUE
        )
        FetchContent_MakeAvailable(vulkan_headers)
        find_library(ANDROID_VULKAN_LIB vulkan REQUIRED)
        set(Vulkan_INCLUDE_DIR "${vulkan_headers_SOURCE_DIR}/include" CACHE PATH "" FORCE)
        set(Vulkan_INCLUDE_DIRS "${vulkan_headers_SOURCE_DIR}/include" CACHE PATH "" FORCE)
        set(Vulkan_LIBRARY "${ANDROID_VULKAN_LIB}" CACHE FILEPATH "" FORCE)
        set(Vulkan_LIBRARIES "${ANDROID_VULKAN_LIB}" CACHE FILEPATH "" FORCE)
        set(Vulkan_FOUND TRUE CACHE BOOL "" FORCE)
        set(GGML_VULKAN ON CACHE BOOL "" FORCE)
        set(GGML_VULKAN_SHADERC_SHARED OFF CACHE BOOL "" FORCE)
    elseif(ANDROID_ABI STREQUAL "x86_64")
        set(GGML_SYSTEM_ARCH "x86" CACHE STRING "" FORCE)
        set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
        set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
        set(GGML_SYSTEM_ARCH "ARM" CACHE STRING "" FORCE)
        set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
        set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    else()
        message(FATAL_ERROR "Unsupported ANDROID_ABI: ${ANDROID_ABI}")
    endif()
elseif(TESS_BUILD_HOST_TEST)
    set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
    set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
endif()

add_subdirectory("${TESS_LLAMA_SRC}" "${CMAKE_CURRENT_BINARY_DIR}/build-llama")

if(TESS_BUILD_HOST_TEST)
    add_executable(test_tess_llama_native
        tess_llama_engine.cpp
        "${CMAKE_CURRENT_LIST_DIR}/../../../../../tools/test_tess_llama_native.cpp"
    )
    target_include_directories(test_tess_llama_native PRIVATE
        "${CMAKE_CURRENT_LIST_DIR}"
        "${TESS_LLAMA_SRC}/include"
        "${TESS_LLAMA_SRC}/ggml/include"
    )
    target_link_libraries(test_tess_llama_native PRIVATE llama ggml pthread)
else()
    add_library(tess_llama SHARED
        tess_llama_engine.cpp
        tess_llama_jni.cpp
    )
    target_include_directories(tess_llama PRIVATE
        "${CMAKE_CURRENT_LIST_DIR}"
        "${TESS_LLAMA_SRC}/include"
        "${TESS_LLAMA_SRC}/ggml/include"
    )
    target_link_libraries(tess_llama PRIVATE
        llama
        ggml
        android
        log
    )
    # Guarantee dynamic backend plugin shared libraries are built and packaged into lib/arm64-v8a/.
    if(TARGET ggml-vulkan)
        target_sources(ggml-vulkan PRIVATE "${CMAKE_CURRENT_LIST_DIR}/tess_vulkan_api26_shim.cpp")
        add_dependencies(tess_llama ggml-vulkan)
    endif()
endif()
