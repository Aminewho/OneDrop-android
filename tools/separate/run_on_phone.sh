#!/bin/sh
# Pushes the test program and its data to the phone and runs one test (tools/separate/README.md).
#   sh tools/separate/run_on_phone.sh push            the program, ONNX Runtime, the model, the check segment
#   sh tools/separate/run_on_phone.sh push-song       song.f32 and ref_*.f32 (make_reference.py song)
#   sh tools/separate/run_on_phone.sh push-excerpts   excerpt_*.f32 (make_reference.py excerpts)
#   sh tools/separate/run_on_phone.sh segment|song|resample|opus [bitrate]|bpm|pipeline [bitrate] [0 Best|1 Medium|2 Fast] [1: stems encoded alongside the model]
#   sh tools/separate/run_on_phone.sh log <test...>   the log of a test still running or cut off (same arguments)
#   sh tools/separate/run_on_phone.sh clean           removes everything from the phone
# Output goes to the terminal and to tools/out/separate/<test>.log. Tests run detached on the phone
# (nohup, log in /data/local/tmp/separate/<test>.log): wireless debugging drops now and then, and
# a test must survive that. This script follows the log until the test ends.
set -e
export MSYS_NO_PATHCONV=1  # Git Bash would rewrite /data/... into a Windows path
# adb.exe wants Windows paths for local files (pwd -W in Git Bash).
HERE="$(cd "$(dirname "$0")" && (pwd -W 2>/dev/null || pwd))"
OUT="$HERE/../out"
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb}"
DEV=/data/local/tmp/separate

# What Android says about heat and power, from the PC side (the test can't read the thermal zones).
state() {
    "$ADB" shell "dumpsys thermalservice | grep -E 'Thermal Status' ; dumpsys thermalservice | sed -n '/Current temperatures from HAL/,/Current cooling/p' | grep -oE 'mValue=[0-9.]+, mType=[0-9], mName=(AP|BAT|SKIN)' | sed -E 's/mValue=([0-9.]+), mType=[0-9], mName=(.*)/\2 \1 C/' | tr '\n' ' '; echo; dumpsys battery | grep -E '^ +(level|AC powered|USB powered):' | tr -s ' ' | tr '\n' ' '; echo; dumpsys power | grep -E 'mWakefulness='" | tr -d '\r'
}

test_args() {
    case "$1" in
    segment) ARGS="segment ." ;;
    song) ARGS="song . song.f32 ref" ;;
    resample) ARGS="resample song.f32" ;;
    opus) ARGS="opus song.f32 test.opus ${2:-192000}" ;;
    pipeline) ARGS="pipeline . song.f32 ref out ${2:-192000} ${3:-0} ${4:-0}" ;;
    bpm) ARGS="bpm song.f32 ref_drums.f32 ref_bass.f32 ref_other.f32 ref_vocals.f32 \$(ls excerpt_*.f32 2>/dev/null)" ;;
    esac
    NAME="$1${2:+_$2}${3:+_$3}${4:+_$4}"
}

# Follows the phone's log until its end marker; returns 1 if the connection went first.
follow() {
    shown=0
    while :; do
        text=$("$ADB" shell "cat $DEV/$NAME.log 2>/dev/null" | tr -d '\r') || return 1
        printf '%s\n' "$text" | tail -n +$((shown + 1))
        shown=$(printf '%s\n' "$text" | wc -l)
        printf '%s\n' "$text" | grep -q '^== exit' && return 0
        sleep 5
    done
}

case "$1" in
push)
    "$ADB" shell mkdir -p $DEV
    "$ADB" push "$HERE/native-test/build/android/separate_test" "$HERE/native-test/build/ort/jni/arm64-v8a/libonnxruntime.so" \
        "$OUT/htdemucs_part0.onnx" "$OUT/htdemucs_part1.onnx" \
        "$OUT/check/check_mix.f32" "$OUT/check/check_mag.f32" "$OUT/check/check_spec.f32" "$OUT/check/check_wave.f32" \
        "$OUT/separate/check_out.f32" $DEV/
    "$ADB" shell chmod 755 $DEV/separate_test
    ;;
push-bin)
    "$ADB" push "$HERE/native-test/build/android/separate_test" $DEV/
    "$ADB" shell chmod 755 $DEV/separate_test
    ;;
push-song)
    "$ADB" push "$OUT/separate/song.f32" "$OUT/separate/ref_drums.f32" "$OUT/separate/ref_bass.f32" \
        "$OUT/separate/ref_other.f32" "$OUT/separate/ref_vocals.f32" $DEV/
    ;;
push-excerpts)
    "$ADB" push "$OUT"/separate/excerpt_*.f32 $DEV/
    ;;
segment|song|resample|opus|bpm|pipeline)
    test_args "$@"
    "$ADB" shell mkdir -p $DEV/out
    {
        echo "== $NAME, $(date '+%Y-%m-%d %H:%M:%S'); before:"; state
        "$ADB" shell "cd $DEV && rm -f $NAME.log && nohup sh -c 'LD_LIBRARY_PATH=$DEV ./separate_test $ARGS > $NAME.log 2>&1; echo \"== exit \$?\" >> $NAME.log' > /dev/null 2>&1 &"
        if follow; then echo "== after:"; state; else echo "== the connection dropped: the test goes on; later: sh $0 log $*"; fi
    } 2>&1 | tee "$OUT/separate/$NAME.log"
    ;;
log)
    shift
    test_args "$@"
    "$ADB" shell "cat $DEV/$NAME.log" | tr -d '\r' | tee "$OUT/separate/$NAME.phone.log"
    ;;
clean)
    "$ADB" shell rm -rf $DEV
    ;;
*)
    sed -n '2,11p' "$0"
    exit 2
    ;;
esac
