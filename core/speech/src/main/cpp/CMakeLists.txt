cmake_minimum_required(VERSION 3.22.1)
project(nexo_tts LANGUAGES C CXX)

if(POLICY CMP0135)
    cmake_policy(SET CMP0135 NEW)
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_BUILD_TYPE Release CACHE STRING "Release optimization for neural TTS/ASR/MT" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

option(NEXO_BUILD_FULL_ENGINES "Fetch and compile sherpa-onnx + llama.cpp Vulkan backends" ON)
option(NEXO_ARM64_DOTPROD "Tune GGML CPU kernels for ARMv8.2-A dotprod+fp16 devices (e.g. SD778G+)" OFF)
option(NEXO_TARGET_CORTEX_A78 "Tune nexo_tts binary for Cortex-A78 (Snapdragon 778G / SM7325)" OFF)
option(NEXO_ENABLE_DIARIZATION "Enable sherpa-onnx speaker diarization support (v1.12.10)" ON)
option(NEXO_ENABLE_SOURCE_SEPARATION "Enable sherpa-onnx offline source separation support (requires sherpa-onnx v2.0.2+)" OFF)
set(NEXO_ORT_VERSION "1.17.1" CACHE STRING "Static onnxruntime-android version linked with sherpa-onnx")

if(ANDROID AND NOT ANDROID_ABI STREQUAL "arm64-v8a" AND NOT ANDROID_ABI STREQUAL "x86_64")
    add_library(nexo_tts SHARED src/tts_unavailable.cpp)
    target_link_libraries(nexo_tts PRIVATE log)
    target_link_options(nexo_tts PRIVATE "-Wl,-z,max-page-size=16384")
    return()
endif()

include(FetchContent)

if(NEXO_BUILD_FULL_ENGINES AND ANDROID)
    if(NOT DEFINED NEXO_DEPS_CACHE_DIR OR "${NEXO_DEPS_CACHE_DIR}" STREQUAL "")
        if(DEFINED ENV{NEXO_DEPS_CACHE_DIR} AND NOT "$ENV{NEXO_DEPS_CACHE_DIR}" STREQUAL "")
            set(NEXO_DEPS_CACHE_DIR "$ENV{NEXO_DEPS_CACHE_DIR}")
        elseif(DEFINED ENV{HOME} AND NOT "$ENV{HOME}" STREQUAL "")
            set(NEXO_DEPS_CACHE_DIR "$ENV{HOME}/.cache/nexo-cmake-deps")
        else()
            set(NEXO_DEPS_CACHE_DIR "${CMAKE_BINARY_DIR}/_nexo_deps_cache")
        endif()
    endif()
    file(MAKE_DIRECTORY "${NEXO_DEPS_CACHE_DIR}")

    function(nexo_download_with_retry)
        cmake_parse_arguments(ARG "" "OUT_VAR;FILENAME;EXPECTED_HASH;TIMEOUT;RETRIES" "URLS" ${ARGN})
        if(NOT ARG_OUT_VAR OR NOT ARG_FILENAME OR NOT ARG_URLS)
            message(FATAL_ERROR "nexo_download_with_retry requires OUT_VAR, FILENAME, and URLS.")
        endif()
        set(_timeout "${ARG_TIMEOUT}")
        if(NOT _timeout)
            set(_timeout 180)
        endif()
        set(_retries "${ARG_RETRIES}")
        if(NOT _retries)
            set(_retries 4)
        endif()
        set(_expected_sha "")
        if(ARG_EXPECTED_HASH)
            string(REGEX REPLACE "^[Ss][Hh][Aa]256=" "" _expected_sha "${ARG_EXPECTED_HASH}")
            string(TOLOWER "${_expected_sha}" _expected_sha)
        endif()

        set(_cache_file "${NEXO_DEPS_CACHE_DIR}/${ARG_FILENAME}")
        if(EXISTS "${_cache_file}")
            file(SIZE "${_cache_file}" _cached_size)
            set(_cache_valid TRUE)
            if(_cached_size LESS 512)
                set(_cache_valid FALSE)
            elseif(NOT "${_expected_sha}" STREQUAL "")
                file(SHA256 "${_cache_file}" _actual_sha)
                if(NOT "${_actual_sha}" STREQUAL "${_expected_sha}")
                    set(_cache_valid FALSE)
                endif()
            endif()
            if(_cache_valid)
                message(STATUS "NexoTTS: Using cached ${ARG_FILENAME}")
                set(${ARG_OUT_VAR} "${_cache_file}" PARENT_SCOPE)
                return()
            endif()
            file(REMOVE "${_cache_file}")
        endif()

        set(_tmp_file "${_cache_file}.tmp-${ANDROID_ABI}")
        set(_last_url "")
        set(_last_msg "")

        foreach(_attempt RANGE 1 ${_retries})
            foreach(_url IN LISTS ARG_URLS)
                string(FIND "${_url}" "$" _has_unexpanded_var)
                if(_has_unexpanded_var GREATER -1)
                    continue()
                endif()
                file(REMOVE "${_tmp_file}")
                message(STATUS "NexoTTS: Downloading ${ARG_FILENAME} (attempt ${_attempt}/${_retries}): ${_url}")
                file(DOWNLOAD "${_url}" "${_tmp_file}"
                    TIMEOUT ${_timeout}
                    INACTIVITY_TIMEOUT 60
                    TLS_VERIFY ON
                    STATUS _dl_status
                    LOG _dl_log)
                list(GET _dl_status 0 _dl_code)
                list(GET _dl_status 1 _dl_msg)
                set(_last_url "${_url}")
                set(_last_msg "${_dl_msg}")

                if(_dl_code EQUAL 0 AND EXISTS "${_tmp_file}")
                    file(SIZE "${_tmp_file}" _tmp_size)
                    if(_tmp_size GREATER 511)
                        set(_hash_ok TRUE)
                        if(NOT "${_expected_sha}" STREQUAL "")
                            file(SHA256 "${_tmp_file}" _tmp_sha)
                            if(NOT "${_tmp_sha}" STREQUAL "${_expected_sha}")
                                set(_hash_ok FALSE)
                                set(_last_msg "SHA256 mismatch (got ${_tmp_sha}, expected ${_expected_sha})")
                            endif()
                        endif()
                        if(_hash_ok)
                            file(RENAME "${_tmp_file}" "${_cache_file}")
                            set(${ARG_OUT_VAR} "${_cache_file}" PARENT_SCOPE)
                            return()
                        endif()
                    else()
                        set(_last_msg "Downloaded file too small (${_tmp_size} bytes)")
                    endif()
                endif()
                message(WARNING "NexoTTS: Download failed for ${ARG_FILENAME} from ${_url}: ${_last_msg}")
                file(REMOVE "${_tmp_file}")
            endforeach()
            if(_attempt LESS _retries)
                math(EXPR _backoff_sec "${_attempt} * 5")
                message(STATUS "NexoTTS: Retrying ${ARG_FILENAME} in ${_backoff_sec}s...")
                execute_process(COMMAND "${CMAKE_COMMAND}" -E sleep "${_backoff_sec}")
            endif()
        endforeach()

        message(FATAL_ERROR "NexoTTS: Failed to download ${ARG_FILENAME} after ${_retries} attempts. Last URL=${_last_url}, Error=${_last_msg}")
    endfunction()

    function(nexo_prepare_sherpa_cmake_deps _sherpa_src_dir)
        foreach(_sherpa_dep IN ITEMS
            kaldifst
            openfst
            kaldi-decoder
            kaldi-native-fbank
            simple-sentencepiece
            piper-phonemize
            espeak-ng
            cppinyin
            kissfft
            cargs
            json
        )
            set(_dep_cmake "${_sherpa_src_dir}/cmake/${_sherpa_dep}.cmake")
            if(NOT EXISTS "${_dep_cmake}")
                continue()
            endif()
            file(READ "${_dep_cmake}" _dep_content)
            string(REGEX REPLACE "(^|\n)[ \t]*#[^\n]*" "" _dep_uncommented "${_dep_content}")
            string(REGEX MATCHALL "https://[^\"' \t\r\n)]+\\.(tar\\.gz|tgz|tar\\.bz2|zip)" _raw_urls "${_dep_uncommented}")
            if(NOT _raw_urls)
                continue()
            endif()
            list(REMOVE_DUPLICATES _raw_urls)
            set(_usable_urls "")
            foreach(_u IN LISTS _raw_urls)
                string(FIND "${_u}" "$" _has_var)
                if(_has_var EQUAL -1)
                    list(APPEND _usable_urls "${_u}")
                endif()
            endforeach()
            if(NOT _usable_urls)
                continue()
            endif()
            list(GET _usable_urls 0 _first_url)
            get_filename_component(_archive_name "${_first_url}" NAME)

            nexo_download_with_retry(
                OUT_VAR _cached_dep_archive
                FILENAME "sherpa-${_sherpa_dep}-${_archive_name}"
                URLS ${_usable_urls}
                TIMEOUT 180
                RETRIES 4
            )
            set(_updated_content "${_dep_content}")
            string(REGEX REPLACE "([Ss][Ee][Tt][ \t]*\\([A-Za-z0-9_]+_URL[2-9][ \t\r\n]+)\"?https://[^\"' \t\r\n)]+\"?" "\\1\"\"" _updated_content "${_updated_content}")
            list(LENGTH _usable_urls _url_count)
            math(EXPR _last_url_idx "${_url_count} - 1")
            foreach(_idx RANGE 0 ${_last_url_idx})
                list(GET _usable_urls ${_idx} _u)
                if(_idx EQUAL 0)
                    string(REPLACE "${_u}" "${_cached_dep_archive}" _updated_content "${_updated_content}")
                else()
                    string(REPLACE "\"${_u}\"" "" _updated_content "${_updated_content}")
                    string(REPLACE "${_u}" "" _updated_content "${_updated_content}")
                endif()
            endforeach()
            # Also drop standalone ${*_URL2..9} list entries inside FetchContent_Declare (quoted or unquoted).
            string(REGEX REPLACE "[ \t\r\n]+\"?\\$\\{[A-Za-z0-9_]+_URL[2-9]\\}\"?" "" _updated_content "${_updated_content}")
            if(NOT "${_updated_content}" STREQUAL "${_dep_content}")
                file(WRITE "${_dep_cmake}" "${_updated_content}")
            endif()
        endforeach()
    endfunction()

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
        if(NEXO_ARM64_DOTPROD OR NEXO_TARGET_CORTEX_A78)
            set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
        endif()
    else()
        set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
    endif()
    set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)

    nexo_download_with_retry(
        OUT_VAR _VULKAN_HEADERS_ARCHIVE
        FILENAME "vulkan-headers-v1.4.363.tar.gz"
        URLS https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/v1.4.363
        TIMEOUT 180
        RETRIES 4
    )
    nexo_download_with_retry(
        OUT_VAR _SPIRV_HEADERS_ARCHIVE
        FILENAME "spirv-headers-vulkan-sdk-1.4.341.0.tar.gz"
        URLS https://codeload.github.com/KhronosGroup/SPIRV-Headers/tar.gz/vulkan-sdk-1.4.341.0
        TIMEOUT 180
        RETRIES 4
    )
    FetchContent_Declare(vulkan_headers
        URL "${_VULKAN_HEADERS_ARCHIVE}")
    FetchContent_Declare(spirv_headers
        URL "${_SPIRV_HEADERS_ARCHIVE}")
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

    set(LLAMA_REVISION 19cce6919992fdffd92e0ac152caaf1e2b8f254e)
    set(_LLAMA_SHA256 "SHA256=e16c6d1076af7a2bdb351e22176dd4b302f244ac4c3822604e2ec64a8a783d44")
    nexo_download_with_retry(
        OUT_VAR _LLAMA_ARCHIVE
        FILENAME "llama-${LLAMA_REVISION}.tar.gz"
        URLS "https://codeload.github.com/ggml-org/llama.cpp/tar.gz/${LLAMA_REVISION}"
        EXPECTED_HASH "${_LLAMA_SHA256}"
        TIMEOUT 180
        RETRIES 4
    )
    FetchContent_Declare(llama
        BINARY_DIR "${CMAKE_BINARY_DIR}/llama-${LLAMA_REVISION}"
        URL "${_LLAMA_ARCHIVE}"
        URL_HASH "${_LLAMA_SHA256}")
    FetchContent_MakeAvailable(llama)

    if(TARGET ggml-vulkan)
        set(vulkan_source "${llama_SOURCE_DIR}/ggml/src/ggml-vulkan/ggml-vulkan.cpp")
        file(READ "${vulkan_source}" vulkan_original)
        string(REPLACE "    vkGetPhysicalDeviceFeatures2(" "    VULKAN_HPP_DEFAULT_DISPATCHER.vkGetPhysicalDeviceFeatures2(" vulkan_patched "${vulkan_original}")
        if(NOT vulkan_original STREQUAL vulkan_patched)
            file(WRITE "${vulkan_source}" "${vulkan_patched}")
        endif()
    endif()

    set(_EIGEN_SHA256 "SHA256=8586084f71f9bde545ee7fa6d00288b264a2b7ac3607b974e54d13e7162c1c72")
    nexo_download_with_retry(
        OUT_VAR _EIGEN_ARCHIVE
        FILENAME "eigen-3.4.0.tar.gz"
        URLS
            https://gitlab.com/libeigen/eigen/-/archive/3.4.0/eigen-3.4.0.tar.gz
            https://hf-mirror.com/csukuangfj/sherpa-onnx-cmake-deps/resolve/main/eigen-3.4.0.tar.gz
        EXPECTED_HASH "${_EIGEN_SHA256}"
        TIMEOUT 180
        RETRIES 4
    )
    FetchContent_Declare(eigen
        URL "${_EIGEN_ARCHIVE}"
        URL_HASH "${_EIGEN_SHA256}")
    FetchContent_GetProperties(eigen)
    if(NOT eigen_POPULATED)
        FetchContent_Populate(eigen)
    endif()
    foreach(_nexo_eigen_unused IN ITEMS "bench/spbench" "bench/btl" "demos" "blas" "lapack")
        if(EXISTS "${eigen_SOURCE_DIR}/${_nexo_eigen_unused}/CMakeLists.txt")
            file(WRITE "${eigen_SOURCE_DIR}/${_nexo_eigen_unused}/CMakeLists.txt" "# Disabled by NexoTTS\n")
        endif()
    endforeach()

    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(_ORT_STATIC_URL "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v${NEXO_ORT_VERSION}/onnxruntime-android-arm64-v8a-static_lib-${NEXO_ORT_VERSION}.zip")
    else()
        set(_ORT_STATIC_URL "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v${NEXO_ORT_VERSION}/onnxruntime-android-x86_64-static_lib-${NEXO_ORT_VERSION}.zip")
    endif()
    nexo_download_with_retry(
        OUT_VAR _ORT_STATIC_ARCHIVE
        FILENAME "onnxruntime-android-${ANDROID_ABI}-static_lib-${NEXO_ORT_VERSION}.zip"
        URLS "${_ORT_STATIC_URL}"
        TIMEOUT 180
        RETRIES 4
    )
    FetchContent_Declare(ort_static URL "${_ORT_STATIC_ARCHIVE}")
    FetchContent_GetProperties(ort_static)
    if(NOT ort_static_POPULATED)
        FetchContent_Populate(ort_static)
    endif()
    if(EXISTS "${ort_static_SOURCE_DIR}/lib/libonnxruntime.a")
        set(_NEXO_ORT_INCLUDE_DIR "${ort_static_SOURCE_DIR}/include")
        set(ENV{SHERPA_ONNXRUNTIME_LIB_DIR} "${ort_static_SOURCE_DIR}/lib")
        set(ENV{SHERPA_ONNXRUNTIME_INCLUDE_DIR} "${ort_static_SOURCE_DIR}/include")
    else()
        set(_NEXO_ORT_INCLUDE_DIR "${ort_static_SOURCE_DIR}/onnxruntime-android-${ANDROID_ABI}-static_lib-${NEXO_ORT_VERSION}/include")
        set(ENV{SHERPA_ONNXRUNTIME_LIB_DIR} "${ort_static_SOURCE_DIR}/onnxruntime-android-${ANDROID_ABI}-static_lib-${NEXO_ORT_VERSION}/lib")
        set(ENV{SHERPA_ONNXRUNTIME_INCLUDE_DIR} "${ort_static_SOURCE_DIR}/onnxruntime-android-${ANDROID_ABI}-static_lib-${NEXO_ORT_VERSION}/include")
    endif()

    set(SHERPA_ONNXRUNTIME_USE_PRE_INSTALLED_ONNXRUNTIME_IF_AVAILABLE ON CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_C_API ON CACHE BOOL "" FORCE)
    set(SHERPA_ONNX_ENABLE_TTS ON CACHE BOOL "" FORCE)
    if(NEXO_ENABLE_DIARIZATION)
        set(SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION ON CACHE BOOL "" FORCE)
    else()
        set(SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION OFF CACHE BOOL "" FORCE)
    endif()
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

    nexo_download_with_retry(
        OUT_VAR _SHERPA_ONNX_ARCHIVE
        FILENAME "sherpa-onnx-v1.12.10.tar.gz"
        URLS
            https://github.com/k2-fsa/sherpa-onnx/archive/refs/tags/v1.12.10.tar.gz
            https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/refs/tags/v1.12.10
        TIMEOUT 180
        RETRIES 4
    )
    FetchContent_Declare(sherpa_onnx
        URL "${_SHERPA_ONNX_ARCHIVE}")
    FetchContent_GetProperties(sherpa_onnx)
    if(NOT sherpa_onnx_POPULATED)
        FetchContent_Populate(sherpa_onnx)
        nexo_prepare_sherpa_cmake_deps("${sherpa_onnx_SOURCE_DIR}")
    endif()
    if(NOT TARGET sherpa-onnx-c-api)
        list(APPEND CMAKE_MODULE_PATH
            "${sherpa_onnx_SOURCE_DIR}/cmake/Modules"
            "${sherpa_onnx_SOURCE_DIR}/cmake")
        include_directories("${sherpa_onnx_SOURCE_DIR}")
        add_subdirectory("${sherpa_onnx_SOURCE_DIR}" "${sherpa_onnx_BINARY_DIR}" EXCLUDE_FROM_ALL)
    endif()

    set(_NEXO_SHERPA_C_API_HEADER "${sherpa_onnx_SOURCE_DIR}/sherpa-onnx/c-api/c-api.h")
    if(EXISTS "${_NEXO_SHERPA_C_API_HEADER}")
        file(READ "${_NEXO_SHERPA_C_API_HEADER}" _NEXO_SHERPA_HEADER_CONTENT)
        if(NEXO_ENABLE_SOURCE_SEPARATION)
            string(FIND "${_NEXO_SHERPA_HEADER_CONTENT}" "SherpaOnnxOfflineSourceSeparationConfig" _NEXO_HAS_SS_CFG)
            string(FIND "${_NEXO_SHERPA_HEADER_CONTENT}" "SherpaOnnxCreateOfflineSourceSeparation" _NEXO_HAS_SS_FN)
            if(_NEXO_HAS_SS_CFG EQUAL -1 OR _NEXO_HAS_SS_FN EQUAL -1)
                message(FATAL_ERROR
                    "NEXO_ENABLE_SOURCE_SEPARATION=ON, but ${_NEXO_SHERPA_C_API_HEADER} does not declare "
                    "SherpaOnnxOfflineSourceSeparationConfig / SherpaOnnxCreateOfflineSourceSeparation. "
                    "Pin sherpa-onnx v2.0.2+ (and verify matching ONNX Runtime ABI) or pass -DNEXO_ENABLE_SOURCE_SEPARATION=OFF.")
            endif()
        endif()
        if(NEXO_ENABLE_DIARIZATION)
            string(FIND "${_NEXO_SHERPA_HEADER_CONTENT}" "SherpaOnnxCreateOfflineSpeakerDiarization" _NEXO_HAS_DIAR_FN)
            if(_NEXO_HAS_DIAR_FN EQUAL -1)
                message(WARNING
                    "NEXO_ENABLE_DIARIZATION=ON, but ${_NEXO_SHERPA_C_API_HEADER} does not declare "
                    "SherpaOnnxCreateOfflineSpeakerDiarization; disabling diarization for this build.")
                set(NEXO_ENABLE_DIARIZATION OFF CACHE BOOL "" FORCE)
            endif()
        endif()
    endif()

    set(CMAKE_ARCHIVE_OUTPUT_DIRECTORY "${_NEXO_SAVED_ARCHIVE_OUT}")
    set(CMAKE_LIBRARY_OUTPUT_DIRECTORY "${_NEXO_SAVED_LIBRARY_OUT}")
    set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${_NEXO_SAVED_RUNTIME_OUT}")
endif()

add_library(nexo_tts SHARED
    src/nexo_tts_jni.cpp
    src/native_dsp_simd.cpp
    src/hardware_probe.cpp
    src/sherpa_engine.cpp
    src/sherpa_asr_engine.cpp
    src/sherpa_diarization_engine.cpp
    src/sherpa_source_separation_engine.cpp
    src/vieneu_engine.cpp
    src/llama_translator_engine.cpp
)

target_compile_options(nexo_tts PRIVATE -O3)
if(ANDROID AND ANDROID_ABI STREQUAL "arm64-v8a" AND NEXO_TARGET_CORTEX_A78)
    target_compile_options(nexo_tts PRIVATE -mcpu=cortex-a78 -flto=thin)
    target_link_options(nexo_tts PRIVATE "-flto=thin")
endif()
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
    set_property(GLOBAL PROPERTY FIND_LIBRARY_USE_LIB32_PATHS FALSE)
    target_compile_definitions(nexo_tts PRIVATE NEXO_HAS_LLAMA=1 NEXO_HAS_SHERPA=1)
    if(NEXO_ENABLE_DIARIZATION)
        target_compile_definitions(nexo_tts PRIVATE NEXO_HAS_SHERPA_DIARIZATION=1)
    endif()
    if(NEXO_ENABLE_SOURCE_SEPARATION)
        target_compile_definitions(nexo_tts PRIVATE NEXO_HAS_SHERPA_SOURCE_SEP=1)
    endif()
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
