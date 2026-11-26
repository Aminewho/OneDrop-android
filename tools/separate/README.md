# Separation on the phone (Phase 2, native part)

The C++ that turns a decoded song into four Opus stems on the phone, and its tests. The
separation follows `tools/demucs/reference.py` step by step and is checked against it on the PC.

| Code (`app/src/main/cpp/`) | What |
|---|---|
| `separate/spectrogram.*` | HTDemucs's STFT and inverse around the model (reference.py `spec`, `ispec`), in double, with Signalsmith Linear's real FFT (4096) |
| `separate/separator.*` | The whole separation: normalization, 7.8 s segments every 90 %, the model's two parts in ONNX Runtime, the cross-fades. Hands out finished stems as it goes |
| `separate/ort_env.*` | The process's one ONNX Runtime environment (global pool of the fast cores), shared with the chords' model; the CPU clusters |
| `separate/song_pipeline.*` | The app's whole job after the download: 48 → 44.1 kHz, BPM, separation, the chords' input (bass + other, mono 22.05 kHz), stems back to 48 kHz into Opus files |
| `separate/separate_jni.cpp` | A suggested JNI for it (`NativeSeparator`, see Integration); compiled by the test build only to check it builds |
| `dsp/resampler.*` | libsamplerate 0.2.2 (BSD, `third_party/libsamplerate`): 48 → 44.1 kHz, 44.1 → 48 kHz, 44.1 kHz stereo → 22.05 kHz mono |
| `dsp/bpm.*` | The desktop's `BpmDetector.java`, ported to give the same number on the same samples |
| `encode/opus_writer.*` | Ogg Opus files (libopus + libogg): 48 kHz, VBR, pre-skip and end trimming so opusfile decodes exactly the input's length |

| Tools (`tools/separate/`) | What |
|---|---|
| `native-test/` | The phone test program (`build.sh`: NDK 29, arm64, `-O3`; build folder git-ignored). `build_host.sh` builds the same for the PC (MSYS2's MinGW g++, Python's `onnxruntime.dll`): to check logic without the phone |
| `run_on_phone.sh` | Pushes it and its data to `/data/local/tmp/separate`, runs a test, logs to `tools/out/separate/<test>.log` |
| `sample_cpu.sh` | During a run: the CPUs' frequencies, where the test's threads run, the thermal status, every 2 s |
| `make_reference.py` | The PC's side: a desktop track (or its first seconds) as one mix, reference.py's stems for it, the check files |
| `bpm-java/` | The desktop's own `BpmDetector.java` compiled unchanged (a stub for Spring's `@Service`) and run on WAVs; `bpm_host.cpp` runs the C++ port on the PC |
| `PROGRESS.md` | The running log of this work |

## Results (Galaxy A56, 2026-11-25 and 26)

Conditions, unless said otherwise: run from `adb shell` (not the app in front), on battery, the
screen off ("dozing") at the start; "Thermal Status" stayed 0 (no throttling).

### One segment against the PC (`segment`)

The check segment of `tools/demucs/make_check.py` (7.8 s of a real song):

| Step | SNR vs PC |
|---|---|
| C++ spectrogram vs the PC's model input (`mag`) | 262.2 dB |
| C++ inverse spectrogram + time branch vs reference.py (on the PC's model output) | 152.0 dB |
| The model's two parts via the C++ API: `spec` / `wave` | 114.8 / 128.2 dB (the Kotlin bench's numbers exactly) |

5.5 s per segment once warm (6.6 s the first), peak memory 905 MB (VmHWM).

### A whole song against reference.py (`song`)

Track ggGzE5KfCio from the desktop library, 3:37 (217.4 s, 31 segments), the sum of its FLAC
stems as one mix; reference.py with the same two-part model in ONNX Runtime 1.31.1 on the PC.

| Stem | SNR vs PC | Worst segment |
|---|---|---|
| drums | 116.3 dB | 90.1 dB |
| bass | 109.6 dB | 88.6 dB |
| other | 124.6 dB | 118.8 dB |
| vocals | 129.3 dB | 81.5 dB |

- **Time: 194.4 s** for the 3:37 song, 6.27 s a segment: the model 189.9 s, the spectrogram, its
  inverse and the blending 4.3 s (spread over the 4 fast cores). A 4-minute song (34 segments):
  about 213 s at that rate. Segments took 5.0-8.0 s; the phone was alone (the other agent
  confirmed no phone use) but the screen woke up during the run.
- The app's Kotlin bench did 4.4 s a segment plugged in, screen on, app in front: the gap is most
  likely the conditions (a process started from adb gets no foreground boost); the app will run
  this in a foreground service, so its own numbers will tell.
- **Peak memory 917 MB** (VmHWM, the song's 77 MB of input included). The stems are handed out as
  each segment finishes (only one segment's length of blend is kept), so a song's four stems
  never sit in memory at once.
- Heat: AP 29.0 → 51.6 °C, battery 25.8 → 28.1 °C, "Thermal Status: 0" before and after.

### Resampler (`resample`)

libsamplerate's Best converter (sinc, 97 % of the band). Sines (3 s, 0.5 amplitude) against the
ideal sine at the output rate, which also shows the alignment (one sample off at 1 kHz would be
17 dB):

| | 100 Hz | 1 kHz | 5 kHz | 9 kHz | 15 kHz | 19 kHz |
|---|---|---|---|---|---|---|
| 48 → 44.1 kHz | 148.4 | 145.5 | 144.3 | 143.7 | 140.2 | 137.3 dB |
| 44.1 → 48 kHz | 149.7 | 149.2 | 147.6 | 144.6 | 139.6 | 136.4 dB |
| 44.1 stereo → 22.05 mono | 150.7 | 150.7 | 147.3 | 141.4 | | |

Output lengths are exactly ceil(in × out / in) in every case. On the whole song (one core):

| Quality | 44.1 → 48 kHz | 48 → 44.1 kHz | → 22.05 mono | Round trip SNR |
|---|---|---|---|---|
| Best | 7.69 s | 7.54 s | 4.06 s | 70.3 dB |
| Medium | 1.71 s | 1.75 s | 1.46 s | 66.6 dB |
| Fast | 0.90 s | 0.87 s | 0.67 s | 61.6 dB |

(The round trip loses what's above the converter's band edge, ~21 kHz for Best: that, not noise,
sets those SNRs.)

### Opus writer (`opus`)

- Decoded length = input length, for 1, 311, 959, 960, 961 and 48007 frames (sines) and for the
  whole song at 48 kHz (10,436,720 frames). Pre-skip 312 (the encoder's lookahead); the decoded
  song lines up with the input at 0 samples (cross-correlation over ±400).
- The song at 192 kb/s VBR: 5.39 MB, 198 kb/s actual; encoded in 2.21 s on one core, decoded by
  opusfile in 1.60 s; waveform SNR 24.3 dB against the input (normal for a perceptual codec: it
  says nothing about what's audible).

### BPM

The desktop's own Java (`bpm-java/run.sh`, JDK 21) on 16-bit WAVs, the C++ port built on the PC
(`bpm_host.cpp`) on the same WAVs, and the C++ on the phone (`bpm`) from the float32 audio the
WAVs were made from (`detectBpm()` rounds to 16 bits as ffmpeg did):

| Input | Java | C++ (PC) | C++ (phone) |
|---|---|---|---|
| ggGzE5KfCio (the test song) | 176.5 | 176.5 | 176.5 |
| its reference stems: drums, bass, other, vocals | 64.2, 93.8, 93.8, 93.8 | same | same |
| first 61 s of EFeouD2IWSA, RtBbinpK5XI, clXS_1NJC_Q, sEhQTjgoTdU, uHFJ9qhR0VM | 69.0, 105.3, 111.1, 93.8, 93.8 | same | same |

0.02 s per input on the phone.

What makes them agree to the bit: Java Sound turns the WAV's stereo into mono in single precision
(JDK 21 `AudioFloatConversion16SL`: x / 32767 if positive, x / 32768 if not; the channels summed
then × 0.5f; back to 16 bits by truncation), the mean is a Kahan sum (`DoubleStream.average`),
and Java never fuses multiply-adds (the C++ file turns clang's FMA contraction off). The app has
floats, not a WAV: `detectBpm()` first rounds them to 16 bits as ffmpeg does when it writes the
desktop's WAV.

### The app's whole job (`pipeline`)

`processSong()` from the decoded download to four Opus files, the BPM and the chords' input.

First run (2026-11-25 16:12, an earlier version: stems encoded alongside the model on the
efficient cores, chords' input from the whole mix, the input resampled on one thread, the
download not simulated): the 3:37 song in **232.1 s**: 48 → 44.1 kHz 11.6 s, separation with the
stems encoded alongside 216.8 s, then 3.7 s to finish the files; peak 1,037 MB. The phone had
run tests just before (AP 36 °C at the start) and ended at "Thermal Status: 2" (moderate): the
separation was 22 s slower than alone (194 s). Stems: drums 4.79 MB (176 kb/s), bass 4.70 (173),
other 5.50 (202), vocals 5.59 (206), each exactly 10,436,721 frames at 48 kHz.

The current version, 2026-11-26 12:26 and 12:36, both runs on battery (80 → 78 % and 78 →
76 %), screen off ("dozing") throughout, the phone cooled to 32.8 °C (skin) before each. The
input: the test song encoded as Opus at 160 kb/s first (as YouTube's), decoded by opusfile
(timed); the model loaded beforehand (1.4-1.6 s, not counted).

**After the model wins: 244 s against 257 s.** Alongside, the four encoders saturate the
efficient cores for the whole separation and the model gets 30 s slower (the cores share the
chip's power and memory bandwidth), more than the 17 s the encoding costs after it.

| Step (wall clock) | Stems after the model (default) | Stems alongside the model |
|---|---|---|
| Decode the download (opusfile) | 0.93 s | 1.28 s |
| 48 → 44.1 kHz (one thread per channel) | 17.67 s | 17.25 s |
| BPM (whole mix) | 0.07 s | 0.08 s |
| Separation (model / spectrogram + blending) | 203.4 s (198.4 / 4.5) | 234.2 s (228.0 / 5.6) |
| After it, until the 4 files are done | 21.8 s | 4.4 s |
| **Total for the 3:37 song** | **244.2 s** | **257.3 s** |
| Peak memory (VmHWM) | 1,024 MB | 1,036 MB |
| Thermal status, skin before → after | 0, 32.8 → 35.5 °C | 0, 32.8 → 35.5 °C |

Inside their threads (not adding up to the wall clock: they overlap):

| | Stems after the model | Stems alongside |
|---|---|---|
| Chords' input (bass + other → 22.05 kHz mono), efficient cores, during the model | 32.7 s | 47.1 s |
| Each stem 44.1 → 48 kHz, then Opus (drums, bass, other, vocals) | 17.1 + 3.0, 17.4 + 3.4, 16.6 + 3.0, 17.0 + 3.8 s (all four at once) | 164.4 + 10.9, 161.4 + 14.2, 167.9 + 11.7, 168.7 + 13.6 s (on the 4 efficient cores, with the chords' thread) |

Outputs (identical in both modes, as on the PC): drums 4.78 MB (176 kb/s), bass 4.69 (172),
other 5.46 (201), vocals 5.57 (205); each exactly 10,436,721 frames at 48 kHz; BPM 176.5 (the
desktop's); chords' input 217.4 s at 22.05 kHz, against reference.py's bass + other 22.5 dB
(against its whole mix: 1.8 dB, so it is bass + other). The stems' waveform SNR against
reference.py (drums 15.4, bass 8.2, other 19.2, vocals 21.6 dB) is the lossy input's doing (next
section).

Why some steps are slow: Best-quality resampling of the song on one big core took 7.5 s with the
screen on (`resample`, 2026-11-25 16:08) but 17.7 s here on two threads, and each stem's took 17 s
with four at once. A CPU log (`sample_cpu.sh`, `tools/out/separate/cpu_after.log`) shows why: with
the screen off, the fast cores' frequency keeps dropping (to 0.5-2.0 GHz for seconds) although the
threads are busy and nothing throttles ("Thermal Status: 0"). See "adb runs and the app" below.

### adb runs and the app

The same model ran 4.4-4.8 s a segment in the app's Kotlin bench (plugged in, screen on, app in
front) and 5.0-8.4 s here. What differs, measured:
- **Screen state.** The same single-threaded resampling of the song (Best, 44.1 → 48 kHz) took
  7.7 s with the screen on and 10.0 s with it off, a few minutes apart and cool; the input's
  48 → 44.1 kHz took 7.5 s screen on, 11.6 s screen off (one thread), 17.7 s screen off (two
  threads, both busy). The CPU log of the screen-off runs shows the fast cores' frequency falling
  to 0.5-2.0 GHz for seconds while the threads are busy, at "Thermal Status: 0".
- **The process's group.** A program started from `adb shell` sits in the root CPU cgroup with the
  "fg" policy and may use all 8 cores (its cpuset is the root one, 0-7). The app in front sits in
  `top-app` (cpuset 0-7, `cpu.uclamp.min` 1.00, the only group with a minimum: the others have
  0.00). Android normally puts a process kept by a foreground service, once the app isn't in
  front, in `foreground`, whose cpuset here is 0-6: **not the 2.91 GHz core** (cpu7). Not yet
  checked with the app.
So the app's own numbers will depend on the same things: with the screen off, expect the adb
numbers here rather than the bench's, and from a foreground service, one fast core fewer (the
pool then shares 3 fast cores). Worth trying in the app: Android's performance hints
(`APerformanceHint_createSession`, API 33+, with the model threads' ids, which ONNX Runtime gives
through `SetGlobalCustomCreateThreadFn`) to keep the fast cores up; and measuring 3 against 4
threads from the service.

### When the input went through Opus first

The pipeline test feeds the separation what the app will get: the song through Opus at 160 kb/s
(like YouTube's format 251), decoded. Against reference.py's stems of the *clean* song, the
stems then match far less: on the first 25 s, drums 7.9 dB, bass 5.3, other 19.0, vocals 23.2.
reference.py on the PC with that same Opus'd input does the same (drums 8.8, bass 5.3, other
20.3, vocals 25.1 dB; the input itself is 23.0 dB from the clean song): the model moves some
low-frequency sound between drums and bass when its input changes a little. Bass + other
together still match at 22.3 dB. Not a bug, and the desktop has the same behavior (its input is
YouTube's lossy audio too); it only says that waveform SNR after a lossy step measures little.

## Integration

### CMake (`app/src/main/cpp/CMakeLists.txt`)

```cmake
# ---- libsamplerate 0.2.2 (third_party/libsamplerate/VERSION.txt) ----
add_library(samplerate STATIC
    third_party/libsamplerate/src/samplerate.c
    third_party/libsamplerate/src/src_sinc.c
    third_party/libsamplerate/src/src_linear.c
    third_party/libsamplerate/src/src_zoh.c
)
target_include_directories(samplerate PUBLIC third_party/libsamplerate/include)
target_compile_definitions(samplerate PRIVATE
    ENABLE_SINC_BEST_CONVERTER ENABLE_SINC_MEDIUM_CONVERTER ENABLE_SINC_FAST_CONVERTER HAVE_STDBOOL_H
    PACKAGE=\"libsamplerate\" VERSION=\"0.2.2\")
target_compile_options(samplerate PRIVATE ${ONEDROP_OPT})

# ---- ONNX Runtime 1.31.1: its AAR has no prefab, so Gradle extracts its headers and library to ORT_DIR ----
add_library(onnxruntime SHARED IMPORTED)
set_target_properties(onnxruntime PROPERTIES
    IMPORTED_LOCATION ${ORT_DIR}/jni/${ANDROID_ABI}/libonnxruntime.so
    INTERFACE_INCLUDE_DIRECTORIES ${ORT_DIR}/headers)

# In add_library(onedrop_core SHARED ...), add:
    separate/spectrogram.cpp
    separate/separator.cpp
    separate/ort_env.cpp
    separate/song_pipeline.cpp
    separate/separate_jni.cpp
    dsp/resampler.cpp
    dsp/bpm.cpp
    encode/opus_writer.cpp
# and link:
target_link_libraries(onedrop_core PRIVATE opusfile samplerate onnxruntime oboe::oboe log android)
```

`opusfile` already brings `opus` and `ogg` (PUBLIC), and `third_party/signalsmith-linear/include`
is already on `onedrop_core`'s include path. `dsp/bpm.cpp` must not get `-ffast-math` (it turns
FMA contraction off itself; fast-math would break the match with Java).

### Gradle (`app/build.gradle.kts`)

```kotlin
// The C++ links the same libonnxruntime.so the Java API uses (the AAR packs it into the APK).
val ortNative by configurations.creating
dependencies { ortNative("com.microsoft.onnxruntime:onnxruntime-android:1.31.1@aar") }  // pinned, never 1.32
val extractOrt by tasks.registering(Copy::class) {
    from({ zipTree(ortNative.singleFile) }) { include("headers/**", "jni/arm64-v8a/libonnxruntime.so") }
    into(layout.buildDirectory.dir("ort"))
}
android.defaultConfig.externalNativeBuild.cmake.arguments +=
    "-DORT_DIR=${layout.buildDirectory.dir("ort").get().asFile.invariantSeparatorsPath}"
tasks.configureEach { if (name.startsWith("configureCMake") || name.startsWith("buildCMake")) dependsOn(extractOrt) }
```

### The model

`tools/out/htdemucs_part0.onnx` (77.0 MB) and `htdemucs_part1.onnx` (13.9 MB), made by
`tools/demucs/split.py` (not in git). Either in the APK as assets stored uncompressed
(`androidResources { noCompress += "onnx" }`) and loaded with `Separator::load(env, ModelBytes,
ModelBytes, workers)` from `AAsset_getBuffer` (no copy to disk; the bytes can go after loading),
or downloaded once into `filesDir` and loaded by path (what `separate_jni.cpp` does). Loading
takes 1.2-1.8 s; the loaded model holds ~0.6 GB until `close()`.

### Kotlin and JNI (`separate/separate_jni.cpp`)

The JNI file is written for this class (the names are its JNI symbols):

```kotlin
package tn.onedropmusic.app.separate

/** The on-device separation. One per process: it holds ONNX Runtime's environment and the model. */
class NativeSeparator(part0: String, part1: String, threads: Int = 0) : AutoCloseable {
    interface Listener { fun onProgress(done: Int, total: Int) }  // segments, after each one (~5-7 s)
    class Result(@JvmField val error: String, @JvmField val bpm: Double, @JvmField val chordInput: FloatArray?)

    private var handle = nativeCreate(part0, part1, threads)  // throws IllegalStateException(message)

    /** Blocks for minutes: call it from the foreground service's worker thread. inputOpus: the
     *  download as Ogg Opus. Writes drums/bass/other/vocals.opus into outDir. error "" = success. */
    fun process(inputOpus: String, outDir: String, bitrate: Int, listener: Listener): Result =
        nativeProcess(handle, inputOpus, outDir, bitrate, listener)

    /** From any thread: process() returns with error "cancelled" before its next segment. */
    fun cancel() = nativeCancel(handle)

    override fun close() { nativeDestroy(handle); handle = 0 }

    private external fun nativeProcess(handle: Long, inputOpus: String, outDir: String, bitrate: Int, listener: Listener): Result
    private external fun nativeCancel(handle: Long)
    private external fun nativeDestroy(handle: Long)
    companion object {
        init { System.loadLibrary("onedrop_core") }
        @JvmStatic private external fun nativeCreate(part0: String, part1: String, threads: Int): Long
    }
}
```

In the foreground service: `NativeSeparator(...)` once per job (or kept while jobs queue up),
`process()` on a worker thread, the notification updated from `onProgress`, `cancel()` from the
notification's action; on any error delete `outDir` (some stems may be complete, never a
half-written one: they're written as `.part` then renamed). `chordInput` (bass + other, mono
22.05 kHz, 5.3 MB a minute) goes to the chord recognizer; it could also be handed over in C++
without the copy through Java.

Things to know:
- **One ONNX Runtime environment per process**, and the first one made sets the thread pool. The
  separation's sessions need a global pool (`DisablePerSessionThreads`): if the Java API
  (`OrtEnvironment`, e.g. the Phase 0 `DemucsBench`) made the environment first in the same
  process, loading fails. Make it with `makeOrtEnv()` first, and give the same `Ort::Env` to the
  chords' model (the chords agent's code takes an `Ort::Env&`).
- **The download's format**: `separate_jni.cpp` decodes Ogg Opus with opusfile. YouTube's Opus
  (format 251) comes in WebM, which opusfile can't read: it needs a demuxer (Android's
  `MediaExtractor` gives the Opus packets) or a remux to Ogg first. `processSong()` itself takes
  48 kHz float PCM, wherever it comes from.
- Threads: the model on the fast cores (the environment's pool); the chords' input on the
  efficient cores during it; the stems' files after it, one thread per stem.
- Cancellation is checked between segments: within ~5-8 s.

## How to run

```sh
tools/.venv/Scripts/python tools/demucs/make_check.py              # once: tools/out/check/
tools/.venv/Scripts/python tools/separate/make_reference.py segment
tools/.venv/Scripts/python tools/separate/make_reference.py song ggGzE5KfCio   # ~8 min on the PC
tools/.venv/Scripts/python tools/separate/make_reference.py excerpts
sh tools/separate/native-test/build.sh
sh tools/separate/run_on_phone.sh push && sh tools/separate/run_on_phone.sh push-song && sh tools/separate/run_on_phone.sh push-excerpts
sh tools/separate/run_on_phone.sh segment     # ~15 s
sh tools/separate/run_on_phone.sh song        # ~3.5 min, 4 fast cores
sh tools/separate/run_on_phone.sh resample
sh tools/separate/run_on_phone.sh opus
sh tools/separate/run_on_phone.sh bpm
sh tools/separate/run_on_phone.sh pipeline    # the app's whole job, stems after the model (~4 min)
sh tools/separate/run_on_phone.sh pipeline 192000 0 1   # the same, stems alongside the model
sh tools/separate/run_on_phone.sh log pipeline     # the phone's log if the connection dropped (same arguments)
sh tools/separate/sample_cpu.sh 280 > tools/out/separate/cpu.log   # alongside a run: frequencies, threads
sh tools/separate/bpm-java/run.sh tools/out/separate/*.wav   # the desktop's Java BPM
sh tools/separate/run_on_phone.sh clean
```

The song's files are big (77 MB per stem as float32): delete `tools/out/separate/` when done.
A short version for quick checks: `make_reference.py song ggGzE5KfCio 25` (25 s, 4 segments),
which `build_host.sh`'s PC build can also run (`separate_test.exe song . separate/song.f32
separate/ref` from `tools/out/`).

## What's left

- The app's own numbers: the separation from the app (foreground service), not adb.
- Decoding YouTube's WebM/Opus download (see Integration).
- The stems' bitrate: 192 kb/s for now; the coordinator is checking quality.
