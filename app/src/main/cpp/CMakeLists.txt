cmake_minimum_required(VERSION 3.22)
project(onedrop_core LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)

add_library(onedrop_core SHARED
    bench/player_bench.cpp
    bench/jni_bench.cpp
)

target_include_directories(onedrop_core PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
    third_party/signalsmith-stretch/include
    third_party/signalsmith-linear/include
)

# DSP code is unusable at -O0, which is what debug builds get: optimize always,
# so debug and release measure the same.
target_compile_options(onedrop_core PRIVATE -O3 -DNDEBUG -Wall)

target_link_libraries(onedrop_core PRIVATE oboe::oboe log android)
