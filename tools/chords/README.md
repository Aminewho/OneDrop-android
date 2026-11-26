# Chords and the key on the phone

The desktop recognizes chords with lv_chordia 1.1.0 (MIT): the bass and other stems mixed, librosa's
hybrid CQT, 5 ChordNet models (CNN + bidirectional LSTM) averaged, an HMM. The phone does the same
steps in C++ (`app/src/main/cpp/chords/`) around one ONNX model, and gets **the same chords**.
The key comes from the chords as on the desktop (`ChordKey.kt`, `KeyDetector.kt` as the fallback).

## Results (2026-11-25)

| | Result |
|---|---|
| ONNX model vs lv_chordia's PyTorch (6 songs) | probabilities within **1.2e-5**, chords **identical** on all 6 |
| NumPy reference (`reference.py`) vs fresh lv_chordia **and** the desktop's database | chords **identical** on all 6 songs (3.6-9.8 min) |
| Its CQT vs librosa's | same tuning on all 6; error ≤ 5.4e-4 of the frame's largest value (target 1e-3), 6e-7 overall |
| Another 44.1 → 22.05 kHz resampler than librosa's soxr | chords still identical on all 6 |
| C++ vs NumPy (PC build: 6 songs; phone: 1) | same tuning, CQT within 4e-5, HMM identical; on the phone probabilities within 4e-6, chords identical |
| C++ `chordsJson()` (PC build, 6 songs) | parses to exactly the desktop's chord list (lv_chordia's and the database's) |
| Input: all 4 stems (the song) instead of bass + other | only 63.1-91.6 % of the time the desktop's chord (6 songs; bass + other mixed the same way: 98.4-100 %): the input must be bass + other |
| Phone, chords vs desktop | identical on both songs run there (4.8 and 9.8 min) |
| Phone, the app's path: stems' stereo mix at 44.1 kHz → `dsp::resampleToMono` (libsamplerate) → chords | 3.6-min song: the same 99 chords as the desktop, 5 boundaries 1-2 frames (23-46 ms) off: **99.94 %** of the time the same. Resampling 3.9 s, chords 12.7 s, peak 425 MB |
| Phone time, Galaxy A56, 4 fast cores | 4.8-min song **20.6 s** (network 18.4, CQT 1.9, tuning 0.3, HMM 0.03); 9.8-min song **51 s** (network 44.4, CQT 5.7) |
| Phone peak memory (VmHWM, whole test process) | **539 MB** (4.8 min), **1,009 MB** (9.8 min): about 95 MB per minute of audio |
| Model size | `chordnet.onnx` **9.57 MB** (float32: none of the weights is exact in float16) |
| Fewer models (report only) | the chord of 4 of the 5 models agrees with all 5 on 90 % of the time on average (worst 75 %), 3 models 85 %, 1 model 68 %: all 5 are needed |
| Key from the chords (`ChordKey.kt`) | the desktop's key on all 6 songs (checked with a copy of the algorithm); its 10 tests pass (Kotlin 2.4.21, JUnit 4, compiled and run outside Gradle) |
| The network on pieces of the song (for long recordings; report only) | 4-min pieces with 30 s of context each side: 77-95 % of the time the same chord as the desktop; 2-min pieces: 75-97 %. Far from identical: see "Long recordings" |

Where the memory goes: each model reads the whole song at once. After each of its 10 convolutions
comes an InstanceNorm over the whole song (per channel, all frames and bins), and the LSTM reads it
both ways, so the network can't be run on pieces of a song without changing its output. Its first
layers are 16 channels × 252 bins per frame; two of them alive at once make about 32 KB per frame
(43 frames a second), i.e. ~85 MB per minute. See "Long recordings" below.

## How it works (the steps, as `reference.py` writes them)

1. **Input**: bass + other, mono, 22050 Hz (desktop: ffmpeg `amix` then `librosa.load(sr=22050)`;
   the app: the stems mixed, `dsp::resampleToMono(…, 44100, 22050, …)`). The scale doesn't matter
   (the network normalizes).
2. **Tuning** (`librosa.estimate_tuning`): spectral peaks 150-4000 Hz, their offsets from the
   36-per-octave grid, the most common one in 0.01-bin steps. librosa moves the CQT's lowest
   frequency by it, so the filters are built per song (milliseconds).
3. **Hybrid CQT** (`librosa.hybrid_cqt`): 288 bins from F#0, 36 per octave, hop 512.
   The top 50 bins are a "pseudo CQT" (filter magnitudes on a 1024-point Hann STFT); the other 238 a
   real CQT, octave by octave, the signal halved in sample rate before each (7 halvings). librosa
   halves with soxr "HQ" (LGPL: not usable). Measured: flat to 91.3 % of the new Nyquist, -138 dB
   from 100 %. Ours: a 431-tap Kaiser-windowed sinc (beta 14, cutoff 95.65 %) with the same edges.
   Shorter filters were worse (201 taps: 9e-3 error; 863 taps with a sharper edge: 7e-4).
4. **Network** (`chordnet.onnx`): CQT bins 18-269 into each of the 5 models; their 6 softmaxes
   (triad 73, bass 13, 7th 4, 9th 4, 11th 3, 13th 3) averaged: 100 values per frame.
   ONNX Runtime's own InstanceNormalization loses precision over a whole song (9e-4 error on
   22,000 frames, probabilities off by 0.04, chords 98.6 % the same), so the export writes the
   normalization out: sums over frequency in float, over time in double, the variance from the
   centred values (ReduceL2), and no more full-size tensors alive than before.
5. **HMM** (lv_chordia's `XHMMDecoder`, no beats): each of 301 chords (`chord_table.json`, made
   from lv_chordia's own decoder by `make_chord_table.py`) scores the sum of the logs of its parts'
   probabilities; Viterbi, changing chord costs 30. In float, as lv_chordia (ties switch).

Everything keeps librosa's and lv_chordia's precision (float32 where they store float32): that is
why the results are identical rather than close.

## Files

| File | What |
|---|---|
| `golden.py` | the desktop's chords, CQT and per-model probabilities for the songs of its library (desktop Python) |
| `make_chord_table.py` | `chord_table.json` and `app/src/main/cpp/chords/chord_table.inc` from lv_chordia's decoder (desktop Python) |
| `export_chordnet.py` | the 5 models → `tools/out/chords/chordnet.onnx`, checked against lv_chordia; `--fewer` for the fewer-models report |
| `reference.py` | the whole recognition in NumPy around the ONNX model: the spec the C++ follows |
| `check_cqt.py` | `reference.py`'s tuning and CQT against librosa's (desktop Python) |
| `make_check.py` | `reference.py` against the desktop's chords; the files `native-test` compares with; `--resampled` (another resampler than soxr), `--stereo` (the stems' 44.1 kHz mix for `run44`) |
| `compare_phone.py` | the C++'s chords (`chords_test run … chords.txt`, or `chords_test json`'s JSON) against the desktop's |
| `native-test/` | the C++ test program (`check`, `run`, `run44`, `json` modes, see `test_main.cpp`): `build.sh` (phone, with ONNX Runtime and the app's resampler), `build_host.sh` (this PC, MSYS2 g++, no network) |
| `PROGRESS.md` | the work log |

`tools/out/chords/` (git-ignored) holds the model and, per song, `golden/<id>/` and `check/<id>/`.
To save disk, only the small files are kept between sessions (the chords, keys, tuning: 10 MB
with the model); `golden.py` and `make_check.py` write the rest again (audio, CQT, probabilities:
~90 MB a song) in about a minute a song.

```sh
D=../OneDrop/tools/python-embed/python.exe   # the desktop's Python, read-only: always -B
export PYTHONDONTWRITEBYTECODE=1 NUMBA_CACHE_DIR="$(pwd -W)/tools/out/chords/numba"
$D -B tools/chords/golden.py [id ...]         # about a minute a song on this PC
$D -B tools/chords/make_chord_table.py
tools/.venv/Scripts/python tools/chords/export_chordnet.py --fewer
$D -B tools/chords/check_cqt.py
tools/.venv/Scripts/python tools/chords/make_check.py --resampled
sh tools/chords/native-test/build_host.sh && tools/chords/native-test/build/host/chords_test.exe check tools/out/chords/check/<id>
tools/chords/native-test/build/host/chords_test.exe json tools/out/chords/check/<id>/ids.i32 x.json
tools/.venv/Scripts/python tools/chords/compare_phone.py x.json <id>
sh tools/chords/native-test/build.sh
adb push tools/chords/native-test/build/android/chords_test tools/chords/native-test/build/ort/jni/arm64-v8a/libonnxruntime.so \
    tools/out/chords/chordnet.onnx /data/local/tmp/chords/      # + a check/<id>/ folder
adb shell "cd /data/local/tmp/chords && LD_LIBRARY_PATH=. ./chords_test check <id> chordnet.onnx"
adb shell "cd /data/local/tmp/chords && LD_LIBRARY_PATH=. ./chords_test run <id>/mix22050.f32 chordnet.onnx <id>/chords.txt"
adb shell "cd /data/local/tmp/chords && LD_LIBRARY_PATH=. ./chords_test run44 <id>/mix44100.f32 chordnet.onnx <id>/chords.txt"
```
(In Git Bash, `export MSYS_NO_PATHCONV=1` first. Tell the separation agent before running on
the phone: the `run` modes use the 4 fast cores for up to a minute.)

## Integration (for the app)

**The input must be the separated bass + other**, not the song. Measured (PC, `reference.py`, the
desktop's stems at 44.1 kHz mixed in float, halved to 22050 Hz), share of the time with the
desktop's chord on the 6 songs: bass + other 99.9, 100, 99.7, 99.9, 99.4, 98.4 %; all 4 stems
(i.e. the song itself) 63.1, 89.6, 64.4, 80.0, 91.6, 80.8 %. (What separates the float mix from
100 % is the mix itself, not our code: from the desktop's own mix, ffmpeg `amix` into a 16-bit
WAV, through the same halving filter, the chords are identical on all 6.) `separate/song_pipeline`'s `SongResult.chordInput` was made from the song: it
should accumulate `(bassL + bassR + otherL + otherR) / 4` (any scale: the network normalizes) from
the separator's sink as the stems come out (model order: drums 0, bass 1, other 2, vocals 3)
through a streaming `dsp::Resampler(1, 44100, 22050)`: 5.3 MB a minute.

1. **CMake** (`app/src/main/cpp/CMakeLists.txt`), in `add_library(onedrop_core SHARED …)`:
   ```cmake
       chords/cqt.cpp
       chords/hmm.cpp
       chords/chords.cpp
       jni/chords_jni.cpp          # to write, see below
   ```
   plus what the separation needs anyway: `separate/ort_env.cpp`, ONNX Runtime 1.31.1 as an
   imported library (headers and `jni/arm64-v8a/libonnxruntime.so` from the AAR, as
   `tools/chords/native-test/CMakeLists.txt` does). The include `third_party/signalsmith-linear/include`
   is already there (the CQT uses its FFT); the chord table is compiled in (`chord_table.inc`).
2. **Model**: `tools/out/chords/chordnet.onnx` (9.57 MB) shipped like the Demucs parts (asset
   copied to `filesDir`, or a release download): `ChordNetwork::load` needs a file path. Its
   licenses: `app/src/main/cpp/chords/NOTICE.txt` (lv_chordia MIT, librosa ISC) belongs in the
   app's open-source notices.
3. **ONNX Runtime**: one environment per process. Today `separate::makeOrtEnv()` returns a new
   one; the app needs one instance for both models, e.g. a `separate::sharedOrtEnv()` that makes it
   once (the separation agent's file). The chord session shares its global pool of the fast cores
   (`DisablePerSessionThreads`), no arena, no memory pattern. Load the model when needed (0.3-0.7 s
   on the phone), `unload()` after.
4. **When**: after the separation (its buffers freed): the chords' peak is ~94 MB per minute of song
   plus ~90 MB (from the two songs measured: 539 MB for 4.8 min, 1.0 GB for 9.8 min), the time
   3.5-5.2 s per minute of song on the A56's 4 fast cores (3 songs measured). Not alongside the
   separation.
5. **Result**: `chords::chordsJson(chords)` gives the desktop's JSON (`[{"start_time": 0.00,
   "end_time": 2.51, "chord": "N"}, …]`, times rounded as Python's `f"{x:.2f}"`): on the 6 songs it
   parses to exactly the desktop's list. It goes into `track.json`'s `"chords"` as is.
6. **Key**: `ChordKey.fromChords(track.chords)` ("Eb major", or null with under 10 s of chords);
   when null, `KeyDetector.detect(chordInput, 22050)` (the desktop's fallback; it names keys with
   sharps; the desktop runs it on its 44.1 kHz mix, so it may differ a little).

Suggested JNI (mine to write if wanted; not done because it needs the shared environment above):
```cpp
// jni/chords_jni.cpp: a thin shell over chords/chords.h, like jni/player_jni.cpp.
JNI_METHOD(jlong, nativeCreate)(JNIEnv*, jobject) { return jlong(new ChordNetwork()); }
JNI_METHOD(void, nativeDestroy)(JNIEnv*, jobject, jlong h) { delete network(h); }
JNI_METHOD(jstring, nativeLoad)(JNIEnv* env, jobject, jlong h, jstring model)        // null or the error
    { auto e = network(h)->load(separate::sharedOrtEnv(), string(env, model)); return e.empty() ? nullptr : env->NewStringUTF(e.c_str()); }
JNI_METHOD(jstring, nativeRecognize)(JNIEnv* env, jobject, jlong h, jfloatArray mono)  // the chords' JSON; throws on error
    { /* GetFloatArrayElements, recognizeChords(*network(h), …, chords, &timing, &cancel), chordsJson(chords) */ }
JNI_METHOD(void, nativeCancel)(JNIEnv*, jobject, jlong h)   // sets the std::atomic<bool> passed as `cancel`
```
```kotlin
/** The chord recognizer (src/main/cpp/chords). recognize() blocks (4-5 s a minute of song): not on the main thread. */
class NativeChords : AutoCloseable {
    private var handle = nativeCreate()
    fun load(model: File): String? = nativeLoad(handle, model.absolutePath)          // null, or what went wrong
    /** [mono]: bass + other at 22050 Hz. lv_chordia's JSON, as track.json stores it. */
    fun recognize(mono: FloatArray): String = nativeRecognize(handle, mono)
    fun cancel() = nativeCancel(handle)                                              // from another thread
    override fun close() { if (handle != 0L) { nativeDestroy(handle); handle = 0 } }
    // external funs as above
}
```
If the separation pipeline keeps `chordInput` native, the simplest is to call `recognizeChords`
right after `processSong` in the same native job and return the JSON with the BPM: no copy of the
audio through Java.

## Long recordings

Memory grows with the song (~94 MB a minute) because the network can't be cut into pieces: in each
model, every one of the 10 convolutions is followed by an InstanceNorm over the **whole song** (per
channel, all frames and bins), and then a bidirectional LSTM reads the whole song both ways.
Measured (PC, `reference.py`'s network on pieces, each with context on both sides, only its middle
kept), share of the time with the desktop's chord:

| Pieces | Songs (3.6-9.8 min) |
|---|---|
| 4 min + 30 s each side | 77.1, 92.4, 94.6, 86.7, 93.6 % (the 3.6-min song fits in one piece) |
| 2 min + 30 s each side | 75.1-96.9 % |
| 2 min + 10 s each side | 75.1-95.1 % |

So pieces change the chords a lot (the normalization of a quiet intro is not the chorus's): the
whole-song run is the one that matches the desktop. Ways to bound memory **exactly**, not done:
- Statistics first, block by block: run each block of the CNN once per normalization in it on
  slices (to collect that normalization's mean and variance over the song), keep only each
  block's pooled output. Computed from the layer sizes (not measured): ~25 MB a minute instead
  of ~94, for about 2.6× the CNN's operations (the network is ~90 % of the 51 s of a 9.8-min song).
- A layer-by-layer executor writing each layer's output to a file (memory-mapped): about the same
  time as now, memory bounded by a slice, but ~800 MB of temporary file for 10 minutes, and
  either its own convolution code or one small ONNX model per layer.
For a very long recording (a concert), the pieces above are the only cheap way, with the accuracy
shown.
