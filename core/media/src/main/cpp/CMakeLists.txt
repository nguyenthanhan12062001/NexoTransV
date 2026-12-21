cmake_minimum_required(VERSION 3.22.1)
project(nexo_edit LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

option(NEXO_EDIT_HOST_TEST "Build host-side unit tests for plan/ and dsp/ without Android SDK" OFF)

set(NEXO_EDIT_COMMON_SOURCES
    src/plan/timeline_math.cpp
    src/plan/edit_plan.cpp
    src/plan/anim_eval.cpp
    src/plan/lut_loader.cpp
    src/dsp/wav_io.cpp
    src/dsp/gain_fade.cpp
    src/dsp/resampler.cpp
    src/dsp/wsola.cpp
    src/dsp/peaks.cpp
    src/dsp/mixer.cpp
    src/dsp/audio_fx.cpp
)

if(NEXO_EDIT_HOST_TEST)
    enable_testing()
    add_executable(nexo_edit_host_tests
        ${NEXO_EDIT_COMMON_SOURCES}
        test/host_tests.cpp
    )
    target_include_directories(nexo_edit_host_tests PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/include
        ${CMAKE_CURRENT_SOURCE_DIR}/src
    )
    target_compile_options(nexo_edit_host_tests PRIVATE -Wall -Wextra -Wpedantic)
    add_test(NAME nexo_edit_host_tests COMMAND nexo_edit_host_tests)
    return()
endif()

if(ANDROID)
    if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "x86_64")
        add_library(nexo_edit SHARED
            ${NEXO_EDIT_COMMON_SOURCES}
            src/media/media_helpers.cpp
            src/gl/frame_compositor.cpp
            src/render/audio_timeline_renderer.cpp
            src/render/video_timeline_renderer.cpp
            src/render/thumb_strip.cpp
            src/render/preview_compositor_jni.cpp
            src/edit_jni.cpp
        )
        target_link_libraries(nexo_edit PRIVATE
            mediandk
            android
            log
            EGL
            GLESv3
            dl
        )
        target_compile_definitions(nexo_edit PRIVATE NEXO_EDIT_ENABLED=1)
    else()
        add_library(nexo_edit SHARED
            src/edit_unavailable.cpp
        )
        target_link_libraries(nexo_edit PRIVATE log)
        target_compile_definitions(nexo_edit PRIVATE NEXO_EDIT_ENABLED=0)
    endif()

    target_include_directories(nexo_edit PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/include
        ${CMAKE_CURRENT_SOURCE_DIR}/src
    )
    target_compile_options(nexo_edit PRIVATE -O2 -Wall -Wextra)
    # 16 KB ELF segment alignment for Android 15+ devices.
    target_link_options(nexo_edit PRIVATE "-Wl,-z,max-page-size=16384")
endif()
