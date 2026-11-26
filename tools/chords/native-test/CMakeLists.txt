# The chord test program for the phone: the app's chord code (app/src/main/cpp/chords) with ONNX
# Runtime 1.31.1, built with the NDK, run with adb shell. tools/chords/native-test/build.sh
# configures and builds it into build/android/.
cmake_minimum_required(VERSION 3.22)
project(chords_test LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

get_filename_component(APP_CPP ${CMAKE_CURRENT_SOURCE_DIR}/../../../app/src/main/cpp ABSOLUTE)
# ONNX Runtime's headers and arm64 library, from the app's Maven package (build.sh extracts them).
set(ORT_DIR ${CMAKE_CURRENT_SOURCE_DIR}/build/ort CACHE PATH "headers/ and jni/arm64-v8a/ of onnxruntime-android-1.31.1.aar")
set(ONEDROP_OPT -O3 -DNDEBUG)

add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES
    IMPORTED_LOCATION ${ORT_DIR}/jni/arm64-v8a/libonnxruntime.so
    INTERFACE_INCLUDE_DIRECTORIES ${ORT_DIR}/headers)

# The lines the app's CMakeLists.txt needs too (with separate/ort_env.cpp, which the app has already).
add_library(onedrop_chords STATIC
    ${APP_CPP}/chords/cqt.cpp
    ${APP_CPP}/chords/hmm.cpp
    ${APP_CPP}/chords/chords.cpp
    ${APP_CPP}/separate/ort_env.cpp
)
target_include_directories(onedrop_chords PUBLIC ${APP_CPP} ${APP_CPP}/third_party/signalsmith-linear/include)
target_compile_options(onedrop_chords PRIVATE ${ONEDROP_OPT} -Wall)
target_link_libraries(onedrop_chords PUBLIC onnxruntime)

# The test's "run44" mode also goes through the app's resampler (dsp/, libsamplerate), as the app will.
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

add_executable(chords_test test_main.cpp ${APP_CPP}/dsp/resampler.cpp)
target_include_directories(chords_test PRIVATE ${APP_CPP})
target_compile_options(chords_test PRIVATE ${ONEDROP_OPT} -Wall)
target_link_libraries(chords_test PRIVATE onedrop_chords samplerate log)
