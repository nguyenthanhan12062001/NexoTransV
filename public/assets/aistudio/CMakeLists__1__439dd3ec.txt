cmake_minimum_required(VERSION 3.22.1)
project(nexo_tts LANGUAGES C CXX)

if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_BUILD_TYPE Release CACHE STRING "Release optimization for neural TTS" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

option(NEXO_BUILD_FULL_ENGINES "Fetch and compile sherpa-onnx + llama.cpp Vulkan backends" ON)
option(NEXO_ARM64_DOTPROD "Tune GGML CPU kernels for ARMv8.2-A dotprod+fp16 devices (e.g. SD778G+)" OFF)

if(ANDROID AND NOT ANDROID_ABI STREQUAL "arm64-v8a" AND NOT ANDROID_ABI STREQUAL "x86_64")
    add_library(nexo_tts SHARED src/tts_unavailable.cpp)
    target_link_libraries(nexo_tts PRIVATE log)
    target_link_options(nexo_tts PRIVATE "-Wl,-z,max-page-size=16384")
    return()
endif()

include(FetchContent)

if(NEXO_BUILD_FULL_ENGINES AND ANDROID)
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
    set(EIGEN_BUILD_TESTING OFF CACHE BOOL "" FORCE)
    set(EIGEN_BUILD_DOC OFF CACHE BOOL "" FORCE)
    set(EIGEN_BUILD_BLAS OFF CACHE BOOL "" FORCE)
    set(EIGEN_BUILD_LAPACK OFF CACHE BOOL "" FORCE)
    set(EIGEN_BUILD_PKGCONFIG OFF CACHE BOOL "" FORCE)
    set(EIGEN_BUILD_CMAKE_PACKAGE OFF CACHE BOOL "" FORCE)
    set(EIGEN_BUILD_BTL OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
    set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
    set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS OFF CACHE BOOL "" FORCE)
    set(GGML_AVX OFF CACHE BOOL "" FORCE)
    set(GGML_AVX2 OFF CACHE BOOL "" FORCE)
    set(GGML_FMA OFF CACHE BOOL "" FORCE)
    set(GGML_F16C OFF CACHE BOOL "" FORCE)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(GGML_CPU_KLEIDIAI ON CACHE BOOL "" FORCE)
        if(NEXO_ARM64_DOTPROD)
            set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
        endif()
    else()
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
    endif()
    # Static link mode keeps all GGML backends compiled into libnexo_tts.so directly.
    set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)

    # Vulkan headers + host shader compiler for Adreno / Mali / Immortalis GPUs
    FetchContent_Declare(vulkan_headers
        URL https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/v1.4.363
        URL_HASH SHA256=cbaf687d3c59b9666fe080e7f8396b6b4f4d344a768ee6b337c59852f4526b68)
    FetchContent_Declare(spirv_headers
        URL https://codeload.github.com/KhronosGroup/SPIRV-Headers/tar.gz/vulkan-sdk-1.4.341.0
        URL_HASH SHA256=cab0a654c4917e16367483296b44cdb1d614e3120c721beafcd37e3a8580486c)
    FetchContent_MakeAvailable(vulkan_headers spirv_headers)

    set(Vulkan_INCLUDE_DIR "${vulkan_headers_SOURCE_DIR}/include" CACHE PATH "" FORCE)
    find_library(ANDROID_VULKAN_LIBRARY vulkan REQUIRED)
    set(Vulkan_LIBRARY "${ANDROID_VULKAN_LIBRARY}" CACHE FILEPATH "" FORCE)
    find_program(HOST_GLSLC glslc NO_CMAKE_FIND_ROOT_PATH)
    if(HOST_GLSLC)
        set(Vulkan_GLSLC_EXECUTABLE "${HOST_GLSLC}" CACHE FILEPATH "" FORCE)
        file(MAKE_DIRECTORY "${CMAKE_BINARY_DIR}/spirv-config")
        file(WRITE "${CMAKE_BINARY_DIR}/spirv-config/SPIRV-HeadersConfig.cmake" "set(SPIRV-Headers_FOUND TRUE)\n")
        set(SPIRV-Headers_DIR "${CMAKE_BINARY_DIR}/spirv-config")
        include_directories("${spirv_headers_SOURCE_DIR}/include")
        set(GGML_VULKAN ON CACHE BOOL "" FORCE)
        message(STATUS "NexoTTS: GGML_VULKAN=ON (glslc=${HOST_GLSLC}, kleidiai=${GGML_CPU_KLEIDIAI})")
    else()
        message(WARNING "NexoTTS: glslc not found; disabling GGML_VULKAN for this build.")
        set(GGML_VULKAN OFF CACHE BOOL "" FORCE)
    endif()

    # llama.cpp for VieNeu-TTS v3 Turbo GGUF LLM backbone
    set(LLAMA_REVISION 19cce6919992fdffd92e0ac152caaf1e2b8f254e)
    FetchContent_Declare(llama
        BINARY_DIR "${CMAKE_BINARY_DIR}/llama-${LLAMA_REVISION}"
        URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/19cce6919992fdffd92e0ac152caaf1e2b8f254e
        URL_HASH SHA256=e16c6d1076af7a2bdb351e22176dd4b302f244ac4c3822604e2ec64a8a783d44)
    FetchContent_MakeAvailable(llama)

    if(TARGET ggml-vulkan)
        set(vulkan_source "${llama_SOURCE_DIR}/ggml/src/ggml-vulkan/ggml-vulkan.cpp")
        file(READ "${vulkan_source}" vulkan_original)
        string(REPLACE "    vkGetPhysicalDeviceFeatures2(" "    VULKAN_HPP_DEFAULT_DISPATCHER.vkGetPhysicalDeviceFeatures2(" vulkan_patched "${vulkan_original}")
        if(NOT vulkan_original STREQUAL vulkan_patched)
            file(WRITE "${vulkan_source}" "${vulkan_patched}")
        endif()
    endif()

    # Pre-populate Eigen 3.4.0 before sherpa-onnx/kaldi-decoder and strip unused bench/spbench targets
    # (Eigen 3.4.0 unconditionally adds bench/spbench which requires SuperLU's slu_Cnames.h).
    FetchContent_Declare(eigen
        URL
            https://gitlab.com/libeigen/eigen/-/archive/3.4.0/eigen-3.4.0.tar.gz
            https://hf-mirror.com/csukuangfj/sherpa-onnx-cmake-deps/resolve/main/eigen-3.4.0.tar.gz
        URL_HASH SHA256=8586084f71f9bde545ee7fa6d00288b264a2b7ac3607b974e54d13e7162c1c72)
    FetchContent_GetProperties(eigen)
    if(NOT eigen_POPULATED)
        FetchContent_Populate(eigen)
    endif()
    foreach(_nexo_eigen_unused IN ITEMS "bench/spbench" "bench/btl" "demos" "blas" "lapack")
        if(EXISTS "${eigen_SOURCE_DIR}/${_nexo_eigen_unused}/CMakeLists.txt")
            file(WRITE "${eigen_SOURCE_DIR}/${_nexo_eigen_unused}/CMakeLists.txt" "# Disabled by NexoTTS\n")
        endif()
    endforeach()

    # Prebuilt static ONNX Runtime for Android (required by sherpa-onnx CMake when targeting Android)
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(_ORT_STATIC_URL "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.17.1/onnxruntime-android-arm64-v8a-static_lib-1.17.1.zip")
    else()
        set(_ORT_STATIC_URL "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.17.1/onnxruntime-android-x86_64-static_lib-1.17.1.zip")
    endif()
    FetchContent_Declare(ort_static URL "${_ORT_STATIC_URL}")
    FetchContent_GetProperties(ort_static)
    if(NOT ort_static_POPULATED)
        FetchContent_Populate(ort_static)
    endif()
    if(EXISTS "${ort_static_SOURCE_DIR}/lib/libonnxruntime.a")
        set(_NEXO_ORT_INCLUDE_DIR "${ort_static_SOURCE_DIR}/include")
        set(ENV{SHERPA_ONNXRUNTIME_LIB_DIR} "${ort_static_SOURCE_DIR}/lib")
        set(ENV{SHERPA_ONNXRUNTIME_INCLUDE_DIR} "${ort_static_SOURCE_DIR}/include")
    else()
        set(_NEXO_ORT_INCLUDE_DIR "${ort_static_SOURCE_DIR}/onnxruntime-android-${ANDROID_ABI}-static_lib-1.17.1/include")
        set(ENV{SHERPA_ONNXRUNTIME_LIB_DIR} "${ort_static_SOURCE_DIR}/onnxruntime-android-${ANDROID_ABI}-static_lib-1.17.1/lib")
        set(ENV{SHERPA_ONNXRUNTIME_INCLUDE_DIR} "${ort_static_SOURCE_DIR}/onnxruntime-android-${ANDROID_ABI}-static_lib-1.17.1/include")
    endif()

    # sherpa-onnx for Piper (VITS) and Kokoro (StyleTTS2) + ONNX Runtime
    set(SHERPA_ONNXRUNTIME_USE_PRE_INSTALLED_ONNXRUNTIME_IF_AVAILABLE ON CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_C_API ON CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_TTS ON CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_BINARY OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_WEBSOCKET OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_PYTHON OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_TESTS OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_CHECK OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_PORTAUDIO OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_JNI OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_BUILD_C_API_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_LINK_LIBSTDCPP_STATICALLY OFF CACHE BOOL "" FORCE)
    set(BUILD_PIPER_PHONMIZE_EXE OFF CACHE BOOL "" FORCE)
    set(BUILD_PIPER_PHONMIZE_TESTS OFF CACHE BOOL "" FORCE)
    set(BUILD_ESPEAK_NG_EXE OFF CACHE BOOL "" FORCE)
    set(BUILD_ESPEAK_NG_TESTS OFF CACHE BOOL "" FORCE)

    set(_NEXO_SAVED_ARCHIVE_OUT "${CMAKE_ARCHIVE_OUTPUT_DIRECTORY}")
    set(_NEXO_SAVED_LIBRARY_OUT "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
    set(_NEXO_SAVED_RUNTIME_OUT "${CMAKE_RUNTIME_OUTPUT_DIRECTORY}")

    # TODO(Part 1 follow-up): Pin URL_HASH SHA256 for ort_static and sherpa_onnx after verifying local download checksums.
    FetchContent_Declare(sherpa_onnx
        URL https://github.com/k2-fsa/sherpa-onnx/archive/refs/tags/v1.11.5.tar.gz)
    FetchContent_GetProperties(sherpa_onnx)
    if(NOT sherpa_onnx_POPULATED)
        FetchContent_Populate(sherpa_onnx)
        list(APPEND CMAKE_MODULE_PATH
            "${sherpa_onnx_SOURCE_DIR}/cmake/Modules"
            "${sherpa_onnx_SOURCE_DIR}/cmake")
        include_directories("${sherpa_onnx_SOURCE_DIR}")
        add_subdirectory("${sherpa_onnx_SOURCE_DIR}" "${sherpa_onnx_BINARY_DIR}" EXCLUDE_FROM_ALL)
    endif()

    set(CMAKE_ARCHIVE_OUTPUT_DIRECTORY "${_NEXO_SAVED_ARCHIVE_OUT}")
    set(CMAKE_LIBRARY_OUTPUT_DIRECTORY "${_NEXO_SAVED_LIBRARY_OUT}")
    set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${_NEXO_SAVED_RUNTIME_OUT}")
endif()

add_library(nexo_tts SHARED
    src/nexo_tts_jni.cpp
    src/hardware_probe.cpp
    src/sherpa_engine.cpp
    src/vieneu_engine.cpp
)

target_include_directories(nexo_tts PRIVATE include)
if(NEXO_BUILD_FULL_ENGINES AND ANDROID AND DEFINED sherpa_onnx_SOURCE_DIR)
    target_include_directories(nexo_tts PRIVATE "${sherpa_onnx_SOURCE_DIR}")
endif()
if(NEXO_BUILD_FULL_ENGINES AND ANDROID AND DEFINED _NEXO_ORT_INCLUDE_DIR)
    target_include_directories(nexo_tts PRIVATE "${_NEXO_ORT_INCLUDE_DIR}")
    target_compile_definitions(nexo_tts PRIVATE NEXO_HAS_ORT=1)
endif()
target_link_options(nexo_tts PRIVATE "-Wl,-z,max-page-size=16384")

if(ANDROID)
    target_link_libraries(nexo_tts PRIVATE android log dl)
endif()

if(NEXO_BUILD_FULL_ENGINES AND ANDROID)
    target_compile_definitions(nexo_tts PRIVATE NEXO_HAS_LLAMA=1 NEXO_HAS_SHERPA=1)
    target_link_libraries(nexo_tts PRIVATE llama sherpa-onnx-c-api)
    if(TARGET ucd)
        target_link_libraries(nexo_tts PRIVATE ucd)
    elseif(DEFINED espeak_ng_SOURCE_DIR AND EXISTS "${espeak_ng_SOURCE_DIR}/src/ucd-tools/CMakeLists.txt")
        add_subdirectory("${espeak_ng_SOURCE_DIR}/src/ucd-tools" "${CMAKE_BINARY_DIR}/ucd-fallback" EXCLUDE_FROM_ALL)
        if(TARGET ucd)
            target_link_libraries(nexo_tts PRIVATE ucd)
        endif()
    endif()
endif()
