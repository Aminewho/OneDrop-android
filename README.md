# OneDrop for Android

OneDrop on Android phones, without login: YouTube/Spotify search, stem separation on the
phone (Demucs htdemucs), the stem player (tempo, key, A-B loop), chords and key, BPM and
metronome. Android 10+, arm64. Distributed as an APK from the website.

**Status: Phase 1, the player** (Phase 0 passed, see below). The app has a library (songs
copied from the desktop with `tools/library/import_desktop_track.py --push`) and the player:
stems decoded once with libopus into a memory-mapped cache, a C++ engine (Oboe, a render thread
ahead of the output, Signalsmith Stretch), tempo, key, A-B loop, mute/solo/volume, the chord
strip. On the Galaxy A56: a 5:44 song's 4 stems decode in 1.65 s (0.02 s once cached), playing
75-90 % tempo and transposed costs 11 % of one core, 0 underruns, 104-135 ms output latency.

The Phase 0 test screen (`BenchActivity`) stays, started with adb, and measures:
- Demucs: time for a 4-minute song (go if ≤ 6 min) and peak memory (go if ≤ 1.5 GB);
- yt-dlp inside the app: search, download, Android's decoder on the result;
- the player: 4 Signalsmith Stretch voices at 75 % tempo, +3 semitones, CPU and dropouts.

## Phase 0 result: go (2026-11-25)

On the user's Samsung Galaxy A56 (Android 16, Exynos 1580: 1 + 3 fast cores, 4 efficient
ones, 8 GB RAM), charging, over wireless debugging:

| | Result | Go if |
|---|---|---|
| Demucs, 4 fast cores | **4-min song in 158 s (2.6 min)**, 4.5 → 4.8 s/segment as it warms ("moderate" throttling) | ≤ 6 min |
| Same as the PC | spectrogram 114.8 dB, wave 128.2 dB SNR | > 60 dB |
| Peak memory | 2.14 GB with the stock ONNX Runtime (buffer reuse on, see below) | ≤ 1.5 GB: needs the app's own ONNX Runtime build |
| Demucs, all 8 cores | 179 s, "severe" throttling: slower | — |
| Demucs, XNNPACK | 354 s, 3.2 GB: much worse | — |
| yt-dlp | search 2.5 s, 3.2 MB Opus download 5.1 s, certificates checked | works |
| MediaCodec Opus decode | 15.5 s for 175 s | too slow: libopus |
| Player | 0 dropouts in 20 s; offline 6.6 % of one core; but 191-frame callbacks, worst one 9× its budget | render thread needed |

Settings to keep: ONNX Runtime's CPU provider, intra-op threads = the fast cores (not the
efficient ones), buffer reuse off (custom build).

### ONNX Runtime: pinned to 1.31.1, model in two parts (2026-11-25)

- Microsoft's `onnxruntime` GitHub repository has returned 404 since about 2026-11-18, with no
  explanation (the packages on PyPI and Maven still work). So no custom build for now, and the
  app and the tools are **pinned to 1.31.1** (2026-10-26), the last release well before that;
  1.32.0 came out on 2026-11-13. Nothing reports 1.32.0 as bad; this is caution.
- Without a custom build, buffer reuse stays on. Instead, `tools/demucs/split.py` cuts the model
  in two (before the first decoder), each part its own session: reuse can't cross sessions.
  On the PC: **0.67 GB instead of 1.68 GB** per segment (arena off), same output; with
  spinning threads off, 13 % slower than whole. The app runs both parts on one shared thread
  pool (`DemucsBench.runSplit`).
- On the Galaxy A56 (cool, plugged in, app in front): **a 4-min song in 150 s (2.5 min), peak
  memory 1,254 MB** (whole model: 158 s and 2,144 MB), same output as the PC (114.8 / 128.2 dB).
  This is the configuration to build on: stock ONNX Runtime 1.31.1, two parts, arena off,
  one shared pool of the fast cores.
- A first try ran while the phone was in use (app in the background, screen off, 3.7 GB of
  swap): 284 s for one segment. A lesson: separation must run in a foreground service, and its
  memory matters.

## Phase 0 findings (2026-11-24, before the phone)

Measured on the development PC (i7-1355U) and the Android emulator.

- **The model.** `htdemucs_fp16w.onnx`, 90.6 MB, gives the desktop model's output within 78 dB
  SNR (i.e. the same). On Android (emulator) ONNX Runtime computes the PC's result within
  114 dB (spectrogram) and 128 dB (wave).
- **Speed.** About 3.8 s per 7.8 s segment on the PC: a 4-minute song in about 2.2 min
  (PyTorch, as on the desktop: 3.1 min).
- **Memory.** Two things inside the model are computed in pieces at export
  (`htdemucs_core.py`), same result: the attention (its score tables were 220 MB each) and the
  decoders' 3×3 convolutions. Then the real cause: **ONNX Runtime's buffer reuse**. One segment
  peaks at 1.8-2.0 GB with it (Windows and Android alike), **0.58 GB without**
  (`tools/demucs/memory.py`), at the same speed. Only the Python API can turn it off; the
  Java/C/C++ APIs can't, so the app needs its own ONNX Runtime build with reuse off (planned
  anyway to keep only the operators used, for size).
- **yt-dlp.** Search 2.3 s; download of a 3 min song (Opus 147 kb/s, 3.2 MB) 3.5 s. yt-dlp's
  **default YouTube clients** must be kept: the desktop's `player_client: ["android", "web"]`
  only gets format 18 (a 360p video with ~96 kb/s AAC). A name lookup that never answers hangs
  yt-dlp: calls need a watchdog. Python + yt-dlp start in 0.7 s (3.5 s the very first time).
- **Decoding.** Android's MediaCodec took 34 s for a 3-min Opus file on the emulator (one call
  per 20 ms packet): use libopus in the app.
- **Player.** 4 voices at 75 %, +3: 8.8 % of one PC core; no dropout in 20 s of live playback,
  but Signalsmith works in bursts (worst callback 4× its budget): render on its own thread,
  ahead of the audio output.
- **APK.** Debug, 2 ABIs: 132 MB. For arm64: ONNX Runtime 36 MB (stock build), Python + yt-dlp
  about 29 MB uncompressed (about 21 MB compressed), C++ player under 2 MB.
- **This PC:** Avast re-signs HTTPS (yt-dlp on the emulator fails on certificates; the test
  screen has a test-only switch, `--ez insecure_tls true`), and the emulator needs
  `-dns-server 8.8.8.8` to resolve names.

## Layout

| Path | What |
|---|---|
| `app/src/main/kotlin/` | Kotlin (the app; for now `bench/`) |
| `app/src/main/cpp/` | C++ core (CMake). `third_party/`: Signalsmith Stretch 1.4.0 and Linear 0.6.4, unmodified |
| `app/src/main/python/` | `onedrop_yt.py`: yt-dlp search/download (Chaquopy) |
| `tools/demucs/` | htdemucs → ONNX (`export_htdemucs.py`), the NumPy reference of the whole separation (`reference.py`, the spec the C++ follows), benchmarks, the phone check files |

## Build

Needs the Android SDK with NDK 29.0.14206865, CMake 3.31.6, platform 36 and build-tools 36.0.0;
JDK 17+; Python 3.14 (`py -3.14`, Chaquopy builds the Python part with it).

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug         # onto the connected phone
```

**On this PC, Avast re-signs HTTPS**, so Java (Gradle, sdkmanager) refuses the certificates.
Run them with Windows' certificate store:

```sh
export JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT
export SDKMANAGER_OPTS=-Djavax.net.ssl.trustStoreType=Windows-ROOT
```

## The model

```sh
# Once: a Python environment for the tools (torch and demucs come from the repo's .venv)
py -3.14 -m venv tools/.venv
echo "$(cd .. && pwd -W)/.venv/Lib/site-packages" > tools/.venv/Lib/site-packages/desktop_venv.pth
tools/.venv/Scripts/python -m pip install onnx onnxscript onnxruntime soundfile

tools/.venv/Scripts/python tools/demucs/export_htdemucs.py --fp16   # tools/out/htdemucs_fp16w.onnx
tools/.venv/Scripts/python tools/demucs/bench.py                    # speed on this PC
```

`htdemucs_fp16w.onnx` (90.6 MB) is the desktop's model (same files,
`OneDrop/pretrained_models/`) without its STFT and inverse STFT, which ONNX can't express and
which the app computes itself (`reference.py` shows exactly how). Its weights are stored in
float16, as in the desktop's file, so nothing is lost; ONNX Runtime turns them back to float32
when it loads the model. Checked: the pipeline around it gives the original model's output
within 78 dB SNR.

The phone uses no random shift (`shifts=0`), so its stems are deterministic. The desktop uses
one (`shifts=1`), which is why two desktop runs differ slightly too.

## Running the spike on a phone

1. Phone: Settings → About → tap "Build number" 7 times; Developer options → USB debugging on.
   Connect it, accept the prompt.
2. `./gradlew installDebug`, open OneDrop once.
3. `tools/.venv/Scripts/python tools/demucs/make_check.py` then `sh tools/demucs/push_to_phone.sh`
   (the model and one real segment with the PC's output, about 160 MB).
4. Tap the buttons, or from the PC:
   `adb shell am start -n tn.onedropmusic.app/.bench.BenchActivity --es run all`.
   The log is also in `/sdcard/Android/data/tn.onedropmusic.app/files/bench-log.txt`
   (`adb pull` it) and in logcat (`adb logcat -s OneDropBench`).
