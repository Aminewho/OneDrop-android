# A standalone test program for the phone: the separation, the resampler, the Opus writer and the
# BPM, built from the app's sources (app/src/main/cpp) with the NDK, run with adb shell.
# tools/separate/native-test/build.sh configures and builds it into build/android/.
cmake_minimum_required(VERSION 3.22)
project(separate_test LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

get_filename_component(APP_CPP ${CMAKE_CURRENT_SOURCE_DIR}/../../../app/src/main/cpp ABSOLUTE)
# ONNX Runtime 1.31.1's headers and arm64 library, from the app's Maven package (build.sh extracts them).
set(ORT_DIR ${CMAKE_CURRENT_SOURCE_DIR}/build/ort CACHE PATH "headers/ and jni/arm64-v8a/ of onnxruntime-android-1.31.1.aar")
set(ONEDROP_OPT -O3 -DNDEBUG)

# ---- Opus, Ogg, opusfile: as in the app's CMakeLists.txt ----
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_DRED OFF CACHE BOOL "" FORCE)
set(OPUS_OSCE OFF CACHE BOOL "" FORCE)
add_subdirectory(${APP_CPP}/third_party/opus opus EXCLUDE_FROM_ALL)
target_compile_options(opus PRIVATE ${ONEDROP_OPT})

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(INSTALL_DOCS OFF CACHE BOOL "" FORCE)
set(INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(INSTALL_CMAKE_PACKAGE_MODULE OFF CACHE BOOL "" FORCE)
add_subdirectory(${APP_CPP}/third_party/ogg ogg EXCLUDE_FROM_ALL)
target_compile_options(ogg PRIVATE ${ONEDROP_OPT})

add_library(opusfile STATIC
    ${APP_CPP}/third_party/opusfile/src/info.c
    ${APP_CPP}/third_party/opusfile/src/internal.c
    ${APP_CPP}/third_party/opusfile/src/opusfile.c
    ${APP_CPP}/third_party/opusfile/src/stream.c
)
target_include_directories(opusfile PUBLIC ${APP_CPP}/third_party/opusfile/include)
target_link_libraries(opusfile PUBLIC opus ogg)
target_compile_options(opusfile PRIVATE ${ONEDROP_OPT} -Wno-unused-parameter)

# ---- libsamplerate (the lines the app's CMakeLists.txt needs too) ----
add_library(samplerate STATIC
    ${APP_CPP}/third_party/libsamplerate/src/samplerate.c
    ${APP_CPP}/third_party/libsamplerate/src/src_sinc.c
    ${APP_CPP}/third_party/libsamplerate/src/src_linear.c
    ${APP_CPP}/third_party/libsamplerate/src/src_zoh.c
)
target_include_directories(samplerate PUBLIC ${APP_CPP}/third_party/libsamplerate/include)
target_compile_definitions(samplerate PRIVATE
    ENABLE_SINC_BEST_CONVERTER ENABLE_SINC_MEDIUM_CONVERTER ENABLE_SINC_FAST_CONVERTER HAVE_STDBOOL_H
    PACKAGE=\"libsamplerate\" VERSION=\"0.2.2\")
target_compile_options(samplerate PRIVATE ${ONEDROP_OPT})

# ---- ONNX Runtime ----
add_library(onnxruntime SHARED IMPORTED)
if(ANDROID)
    set_target_properties(onnxruntime PROPERTIES
        IMPORTED_LOCATION ${ORT_DIR}/jni/arm64-v8a/libonnxruntime.so
        INTERFACE_INCLUDE_DIRECTORIES ${ORT_DIR}/headers)
else()
    # The PC build (build_host.sh, MinGW): the same 1.31.1, Python's onnxruntime.dll, through its
    # C API (the C++ API is inline over it), so MinGW links the MSVC-built DLL directly.
    set(ORT_DLL "" CACHE FILEPATH "onnxruntime.dll of the tools' Python onnxruntime 1.31.1")
    set_target_properties(onnxruntime PROPERTIES
        IMPORTED_LOCATION ${ORT_DLL} IMPORTED_IMPLIB ${ORT_DLL}
        INTERFACE_INCLUDE_DIRECTORIES ${ORT_DIR}/headers)
endif()

# ---- The code under test ----
add_library(onedrop_separate STATIC
    ${APP_CPP}/separate/spectrogram.cpp
    ${APP_CPP}/separate/separator.cpp
    ${APP_CPP}/separate/ort_env.cpp
    ${APP_CPP}/separate/song_pipeline.cpp
    ${APP_CPP}/dsp/resampler.cpp
    ${APP_CPP}/dsp/bpm.cpp
    ${APP_CPP}/encode/opus_writer.cpp
)
target_include_directories(onedrop_separate PUBLIC ${APP_CPP} ${APP_CPP}/third_party/signalsmith-linear/include)
target_compile_options(onedrop_separate PRIVATE ${ONEDROP_OPT} -Wall)
target_link_libraries(onedrop_separate PUBLIC onnxruntime samplerate opusfile)
if(ANDROID)
    # Compiled here only to check it builds: the test program doesn't call it (Java does).
    target_sources(onedrop_separate PRIVATE ${APP_CPP}/separate/separate_jni.cpp)
endif()

add_executable(separate_test test_main.cpp)
target_compile_options(separate_test PRIVATE ${ONEDROP_OPT} -Wall)
target_link_libraries(separate_test PRIVATE onedrop_separate opusfile)
if(ANDROID)
    target_link_libraries(separate_test PRIVATE log)
endif()
