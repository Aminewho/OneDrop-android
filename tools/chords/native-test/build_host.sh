#!/bin/sh
# Builds the chord test for this PC (no ONNX Runtime: the CQT, tuning and HMM checks only) with
# MSYS2's g++, into tools/chords/native-test/build/host/chords_test.exe.
#   sh tools/chords/native-test/build_host.sh
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
APP_CPP="$HERE/../../../app/src/main/cpp"
CXX="${CXX:-/c/msys64/ucrt64/bin/g++}"
mkdir -p "$HERE/build/host"
"$CXX" -std=c++20 -O2 -Wall -DCHORDS_NO_ORT -I"$APP_CPP" -I"$APP_CPP/third_party/signalsmith-linear/include" \
    "$HERE/test_main.cpp" "$APP_CPP/chords/cqt.cpp" "$APP_CPP/chords/hmm.cpp" \
    -static -o "$HERE/build/host/chords_test.exe"
# -static: the shell's PATH may find another MinGW's libstdc++ first (it crashed in ifstream).
echo "built $HERE/build/host/chords_test.exe"
