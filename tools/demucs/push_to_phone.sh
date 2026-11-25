#!/bin/sh
# Copies the model and the check segment into the app's files folder on the
# connected phone (the app must have been installed and opened once).
#   sh tools/demucs/push_to_phone.sh
set -e
# Git Bash on Windows would rewrite /sdcard/... into a Windows path.
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../out"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb}"
DEST=/sdcard/Android/data/tn.onedropmusic.app/files
"$ADB" shell mkdir -p "$DEST"
"$ADB" push htdemucs_fp16w.onnx htdemucs_part*.onnx parts.json check/check_mix.f32 check/check_mag.f32 check/check_spec.f32 check/check_wave.f32 "$DEST/"
