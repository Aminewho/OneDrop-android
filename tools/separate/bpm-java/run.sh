#!/bin/sh
# The desktop's BPM detector, compiled from the desktop's source as it is (read-only), run on WAVs:
#   sh tools/separate/bpm-java/run.sh tools/out/separate/*.wav
# ONEDROP_DESKTOP: a checkout of the desktop's repository (default: a folder named OneDrop next to this one).
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="${ONEDROP_DESKTOP:-$(cd "$HERE/../../../.." && pwd)/OneDrop}"
SRC="$ROOT/OneDrop/src/main/java/com/music/OneDrop/Service/BpmDetector.java"
javac -d "$HERE/build" "$HERE/stub/org/springframework/stereotype/Service.java" "$SRC" "$HERE/RunBpm.java"
java -cp "$HERE/build" RunBpm "$@"
