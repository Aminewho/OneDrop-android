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

# ---- The app's native code ----
add_library(onedrop_core SHARED
    audio/stem_file.cpp
    audio/player.cpp
    jni/player_jni.cpp
    bench/player_bench.cpp
    bench/jni_bench.cpp
)

target_include_directories(onedrop_core PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    third_party/signalsmith-stretch/include
    third_party/signalsmith-linear/include
)

target_compile_options(onedrop_core PRIVATE ${ONEDROP_OPT} -Wall)

target_link_libraries(onedrop_core PRIVATE opusfile oboe::oboe log android)
