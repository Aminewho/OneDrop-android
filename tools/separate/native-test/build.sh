#!/bin/sh
# Builds the phone test program (arm64, NDK 29) into tools/separate/native-test/build/android/.
#   sh tools/separate/native-test/build.sh
# First extracts ONNX Runtime 1.31.1's headers and arm64 library from the Gradle cache (the app's
# own dependency: open the project in Android Studio or build it once if it isn't there).
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_SDK_ROOT:-$LOCALAPPDATA/Android/Sdk}"
NDK="$SDK/ndk/29.0.14206865"
CMAKE_BIN="$SDK/cmake/3.31.6/bin"
ORT="$HERE/build/ort"

if [ ! -f "$ORT/jni/arm64-v8a/libonnxruntime.so" ]; then
    AAR=$(ls "$HOME"/.gradle/caches/modules-2/files-2.1/com.microsoft.onnxruntime/onnxruntime-android/1.31.1/*/onnxruntime-android-1.31.1.aar | head -1)
    mkdir -p "$ORT"
    (cd "$ORT" && unzip -o -q "$AAR" 'headers/*' 'jni/arm64-v8a/libonnxruntime.so')
fi

"$CMAKE_BIN/cmake" -S "$HERE" -B "$HERE/build/android" -G Ninja \
    -DCMAKE_MAKE_PROGRAM="$CMAKE_BIN/ninja.exe" \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static \
    -DCMAKE_BUILD_TYPE=Release
"$CMAKE_BIN/cmake" --build "$HERE/build/android"
