#!/bin/sh
# Copies the separation's and the chords' models into the app's models folder on the connected
# phone (until the app downloads them itself). The app must have been installed.
#   sh tools/demucs/push_models.sh
set -e
# Git Bash on Windows would rewrite /sdcard/... into a Windows path.
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../out"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb}"
DEST=/sdcard/Android/data/tn.onedropmusic.app/files/models
"$ADB" shell mkdir -p "$DEST"
"$ADB" push htdemucs_part0.onnx htdemucs_part1.onnx chords/chordnet.onnx "$DEST/"
