cmake_minimum_required(VERSION 3.22)
project(onedrop_core LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# DSP code is unusable at -O0, which is what debug builds get: optimize always,
# so debug and release measure the same.
set(ONEDROP_OPT -O3 -DNDEBUG)

find_package(oboe REQUIRED CONFIG)

# ---- Opus, Ogg, opusfile (third_party/*/VERSION.txt) ----
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_DRED OFF CACHE BOOL "" FORCE)
set(OPUS_OSCE OFF CACHE BOOL "" FORCE)
add_subdirectory(third_party/opus EXCLUDE_FROM_ALL)
target_compile_options(opus PRIVATE ${ONEDROP_OPT})

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(INSTALL_DOCS OFF CACHE BOOL "" FORCE)
set(INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(INSTALL_CMAKE_PACKAGE_MODULE OFF CACHE BOOL "" FORCE)
add_subdirectory(third_party/ogg EXCLUDE_FROM_ALL)
target_compile_options(ogg PRIVATE ${ONEDROP_OPT})

# opusfile has no CMake build: its decoder sources (no HTTP: the app reads local files).
add_library(opusfile STATIC
    third_party/opusfile/src/info.c
    third_party/opusfile/src/internal.c
    third_party/opusfile/src/opusfile.c
    third_party/opusfile/src/stream.c
)
target_include_directories(opusfile PUBLIC third_party/opusfile/include)
target_link_libraries(opusfile PUBLIC opus ogg)
target_compile_options(opusfile PRIVATE ${ONEDROP_OPT} -Wno-unused-parameter)

# ---- libsamplerate 0.2.2 (third_party/libsamplerate/VERSION.txt) ----
add_library(samplerate STATIC
    third_party/libsamplerate/src/samplerate.c
    third_party/libsamplerate/src/src_sinc.c
    third_party/libsamplerate/src/src_linear.c
    third_party/libsamplerate/src/src_zoh.c
)
target_include_directories(samplerate PUBLIC third_party/libsamplerate/include)
target_compile_definitions(samplerate PRIVATE
    ENABLE_SINC_BEST_CONVERTER ENABLE_SINC_MEDIUM_CONVERTER ENABLE_SINC_FAST_CONVERTER HAVE_STDBOOL_H
    PACKAGE=\"libsamplerate\" VERSION=\"0.2.2\")
target_compile_options(samplerate PRIVATE ${ONEDROP_OPT})

# ---- ONNX Runtime 1.31.1: its AAR has no prefab; Gradle extracts its headers and library to ORT_DIR.
# The library itself goes into the APK with the AAR (the Java API's dependency): the same file. ----
add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES
    IMPORTED_LOCATION ${ORT_DIR}/jni/${ANDROID_ABI}/libonnxruntime.so
    INTERFACE_INCLUDE_DIRECTORIES ${ORT_DIR}/headers)

# ---- The app's native code ----
add_library(onedrop_core SHARED
    audio/stem_file.cpp
    audio/player.cpp
    jni/player_jni.cpp
    audio/metronome.cpp
    jni/metronome_jni.cpp
    # The separation (tools/separate/README.md) and the chords (tools/chords/README.md)
    separate/spectrogram.cpp
    separate/separator.cpp
    separate/ort_env.cpp
    separate/song_pipeline.cpp
    dsp/resampler.cpp
    dsp/bpm.cpp
    encode/opus_writer.cpp
    chords/cqt.cpp
    chords/hmm.cpp
    chords/chords.cpp
    jni/separate_jni.cpp
    bench/player_bench.cpp
    bench/jni_bench.cpp
)

target_include_directories(onedrop_core PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    third_party/signalsmith-stretch/include
    third_party/signalsmith-linear/include
)

target_compile_options(onedrop_core PRIVATE ${ONEDROP_OPT} -Wall)

target_link_libraries(onedrop_core PRIVATE opusfile samplerate onnxruntime oboe::oboe log android)

# ---- The video player's tempo (video/Tempo.kt): Signalsmith Stretch in ExoPlayer's audio. Its own
# small library too, for the same reason: the video player has no use for ONNX Runtime. ----
add_library(tempo SHARED audio/tempo_stream.cpp jni/tempo_jni.cpp)
target_include_directories(tempo PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    third_party/signalsmith-stretch/include
    third_party/signalsmith-linear/include
)
target_compile_options(tempo PRIVATE ${ONEDROP_OPT} -Wall)

# ---- Media3's libopus decoder for the music player (java/androidx/media3/decoder/opus/README.md):
# float output, where Android's own decoder gives 16-bit. Its own small library, not onedrop_core:
# that one loads ONNX Runtime (34 MB), which the music player doesn't need. ----
add_library(opusV2JNI SHARED media3_opus/opus_jni.cc)
target_compile_options(opusV2JNI PRIVATE ${ONEDROP_OPT})
target_link_libraries(opusV2JNI PRIVATE opus log)
