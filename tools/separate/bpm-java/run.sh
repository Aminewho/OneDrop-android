#!/bin/sh
# The desktop's BPM detector, compiled from the desktop's source as it is (read-only), run on WAVs:
#   sh tools/separate/bpm-java/run.sh tools/out/separate/*.wav
# ONEDROP_DESKTOP: the main checkout (default: the one this worktree belongs to).
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="${ONEDROP_DESKTOP:-$(cd "$HERE" && git rev-parse --path-format=absolute --git-common-dir)/..}"
SRC="$ROOT/OneDrop/src/main/java/com/music/OneDrop/Service/BpmDetector.java"
javac -d "$HERE/build" "$HERE/stub/org/springframework/stereotype/Service.java" "$SRC" "$HERE/RunBpm.java"
java -cp "$HERE/build" RunBpm "$@"
