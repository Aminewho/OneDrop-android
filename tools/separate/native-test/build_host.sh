#!/bin/sh
# Builds the same test program for the PC (MinGW g++ from MSYS2, Python's onnxruntime.dll) into
# tools/separate/native-test/build/host/: to check the code's logic without the phone. Timings
# from it say nothing about the phone.
#   sh tools/separate/native-test/build_host.sh
#   PATH="/c/msys64/ucrt64/bin:$PATH" tools/separate/native-test/build/host/separate_test.exe ...
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-$LOCALAPPDATA/Android/Sdk}"
CMAKE_BIN="$SDK/cmake/3.31.6/bin"
MINGW="${MINGW:-/c/msys64/ucrt64/bin}"
DLL="$HERE/../../.venv/Lib/site-packages/onnxruntime/capi/onnxruntime.dll"
[ -f "$HERE/build/ort/headers/onnxruntime_cxx_api.h" ] || sh "$HERE/build.sh"  # extracts the headers

PATH="$MINGW:$PATH" "$CMAKE_BIN/cmake" -S "$HERE" -B "$HERE/build/host" -G Ninja \
    -DCMAKE_MAKE_PROGRAM="$CMAKE_BIN/ninja.exe" \
    -DCMAKE_C_COMPILER="$MINGW/gcc.exe" -DCMAKE_CXX_COMPILER="$MINGW/g++.exe" \
    -DCMAKE_BUILD_TYPE=Release -DORT_DLL="$(cd "$(dirname "$DLL")" && pwd -W)/onnxruntime.dll"
PATH="$MINGW:$PATH" "$CMAKE_BIN/cmake" --build "$HERE/build/host"
cp "$DLL" "$HERE/build/host/"
