# OneDrop for Android

OneDrop on Android phones, without login: YouTube/Spotify search, stem separation on the
phone (Demucs htdemucs), the stem player (tempo, key, A-B loop), chords and key, BPM and
metronome. Android 10+, arm64. Distributed as an APK from the website.

**Status: phases 0 to 3 done** (Phase 0 passed, see below). The app separates songs itself
(YouTube or a file, in a foreground service; 4 or 6 stems, the models downloaded and checked by
SHA-256 on the first separation), finds their chords and key as the desktop does, and plays them
in the stem player: stems decoded once with libopus into a memory-mapped cache, a C++ engine
(Oboe, a render thread ahead of the output, Signalsmith Stretch), tempo, key, A-B loop,
mute/solo/volume, the chord strip, playback that goes on with the screen off. Beside it: a
metronome and a music player for YouTube Music's catalog. On the Galaxy A56: a 5:44 song's 4
stems decode in 1.65 s (0.02 s once cached), playing 75-90 % tempo and transposed costs 11 % of
one core, 0 underruns, 104-135 ms output latency. **Built 2026-12-04: practising Instagram and
YouTube videos** (downloaded, looped, slowed down), see below.

The Phase 0 test screen (`BenchActivity`) stays, started with adb, and measures:
- Demucs: time for a 4-minute song (go if ≤ 6 min) and peak memory (go if ≤ 1.5 GB);
- yt-dlp inside the app: search, download, Android's decoder on the result;
- the player: 4 Signalsmith Stretch voices at 75 % tempo, +3 semitones, CPU and dropouts;
- video links (`--es run video`): yt-dlp reads and downloads each Instagram or YouTube link in
  `video-urls.txt` (the app's files folder, `adb push` it), as the video feature would
  (`python/bench_video.py`), then Android opens each file and finds its decoder.

## Practising Instagram and YouTube videos (decided and built 2026-12-04)

To learn a song or a tutorial from an Instagram reel or a YouTube video: download it, watch it,
loop a part, slow it down. No separation: the video is played as it is.

1. **Test first**, on the phone, with no Instagram account: 15 public reels on Wi-Fi (there is
   no mobile data to test with; school networks stay untested until real use). Go if at least 12
   download; below that, stop and decide again. No Instagram login is built without a new
   decision. **Result: go, 14 of 15** (below).
2. **Ways in.** "Share → OneDrop" from Instagram and from YouTube: the download starts at once,
   shows its progress, and the video opens in the player when it's ready. In the Search tab, two
   buttons, **Instagram** and **YouTube**, with their logos: a tap takes the link already copied
   on the phone, else opens a box to paste one. The link decides, not the button: either button
   takes either site's link. Any other link: "Only Instagram and YouTube links". The same link
   twice opens the copy already downloaded.
3. **Download.** The best quality up to 720p (on the short side: an upright reel is 720×1280),
   both sites, no length limit. Both sites serve the video and the sound as two files: they are
   kept as two and played together, nothing is joined (the test found no file with both).
4. **Player.** The video as large as the screen allows; under it the stem player's waveform with
   A/B handles, Loop / Set A / Set B, and tempo. The tempo is slowed by the stem player's engine,
   Signalsmith Stretch, plugged into the video player (its own slow-down, made for speech, sounds
   worse on music), which keeps video and sound in step. No transpose, chords, key or BPM. A tap
   on the video hides the controls. It pauses when the app is left or the screen turns off.
5. **Library.** A "Videos" filter. Each video shows its own cover picture, saved at download
   (Instagram's picture links expire), else a frame of the video; under it **@username** and the
   first line of the caption (Instagram titles are only "Video by …"); a YouTube video keeps its
   title. No renaming. The files stay in the app's own storage (not the phone's gallery) and are
   deleted with their entry. Loop points reset each time, as for songs.

### Test result: go (2026-12-04)

On the Galaxy A56, on Wi-Fi, no account, yt-dlp 2026.10.26 in the app (`--es run video`):

| | Result |
|---|---|
| Instagram | **14 of 15 public reels** downloaded and playable. The 15th: "There is no video in this post" (yt-dlp found none in it). Links as shared (`?igsh=…`), `/reel/`, `/p/` and `/<user>/reel/` all work |
| Instagram, time | reading 2.3-4.4 s, download 0.4-6.9 s; 0.6 to 15.3 MB a reel |
| Instagram, files | always two: video (H.264 or VP9) and sound (HE-AAC), no file with both; the A56 decodes all of them in hardware. 4 of 14 reels are offered only up to 360p without an account, the others up to 720p or 1080p |
| Instagram, details | title always "Video by <username>"; the username, the caption and a cover picture in all 14; **no duration** (read it from the file) |
| YouTube | a 17-min guitar tutorial: 720p H.264 (223 MB) + Opus (17.5 MB) in 2 min, playable. No file with both video and sound (no format 18 offered). A second video: "503 Service Unavailable", after a dozen requests for it from the same network while testing: YouTube refuses for a while (its downloads need a retry and a clear message). About 14 MB a minute at 720p |

What the feature must do, learned from the test:
- **Read and download in one yt-dlp call**, the formats chosen by a function given as `format`
  (`bench_video.py`): a second session gets its YouTube file addresses refused (403).
- **Direct files before HLS** (m3u8) on YouTube: the pieces come from another client and were
  refused (503) where the direct file of the same quality downloaded.
- **Download in a foreground service**, as separation does: with the screen off and locked
  (Doze), an app that only has a screen behind the lock has no network; every name then fails with
  "No address associated with hostname" (the first run lost all 15 reels to it).

### How it's built (2026-12-04)

- `python/onedrop_video.py`: one yt-dlp call, the formats chosen by a function (as in the test),
  direct files before HLS, AAC sound preferred (Android decodes it faster for the waveform). It
  returns the two files' paths and the details (JSON).
- `video/VideoDownloadService.kt`: a foreground service (dataSync) downloads one video at a time
  into `videos/.<id>/`, tries twice more after a 503, a 429 or a cut connection (after 4 s, then
  12 s), then moves it to `videos/<id>/` in the app's files folder: `video.<ext>`,
  `audio.<ext>`, `cover.jpg` (the site's picture, else a frame 1 s in), `video.json`. Its
  progress shows in the notification (with Cancel) and in Library › Videos (`VideoDownloads`). A
  `.<id>` folder left by a download cut short is deleted when the service next starts. Each step
  is in the log (`OneDropVideos`: downloading, cancelled, saved, failed).
- **Cancel** (the card's or the notification's) shows "Cancelled" at once: the job is marked so
  in `VideoDownloads`, and the service never moves a cancelled job back to downloading or on to
  saving. The download itself stops at yt-dlp's next progress report, before each of yt-dlp's
  retries (`retry_sleep_functions`: while a server refuses, no progress comes) and during the
  service's own pauses: about a second. Once the video is being saved, Cancel is gone. Each
  download has its own number (`Job.serial`): the same link shared again right after a Cancel
  is a new download, which the first one, still stopping, can't touch. The service decides that
  its queue has ended on the main thread, where links are added, so a link added at that moment
  isn't left waiting.
- `video/ShareActivity.kt`: "Share → OneDrop" (the sites share the link as text). It has no
  screen of its own and hands the link to `MainActivity`; anything else gets a toast. It runs in
  a task of its own (`taskAffinity=""`): shared as a new task with the app closed, it used to
  become the root of the app's task, and Android then took every later share as "bring that task
  to the front" (it compares the action and the type, not the link) without running it.
- `video/AddVideo.kt`: the two buttons (logos drawn in code), the paste box, and what a link
  does (`VideoActions.add`: opened if downloaded already, else downloaded and opened when ready,
  if the app is in front and no other video is open). An Instagram link typed in the search
  field does the same; a YouTube link there still finds the song, as before.
- `video/VideoPlayer.kt`, `VideoPlayerScreen.kt`: ExoPlayer plays the two files together
  (`MergingMediaSource`). The loop is a message ExoPlayer delivers at B (`PlayerMessage`).
- **Waveform** (`video/Peaks.kt`): made from the sound the first time the video is opened, kept
  as `peaks.f32`, so the download ends sooner. Android's AAC decoder runs in another process:
  each block of sound (23 or 46 ms) handed to it costs about 1.4 ms on the A56, so decoding all of
  an 81 s video took 5-7 s. Only the first 2 blocks of each of 400 slices of time are decoded (at
  most 800 blocks), the others are read past (`advance()`); not sought: YouTube's sound is
  fragmented MP4, where a seek lands on a fragment's start, seconds away. The end is found by
  `sampleTrackIndex < 0`, not by a negative time: Instagram's first block (the encoder's priming)
  is before 0. A file the decoder gave nothing for gets no `peaks.f32` (no flat waveform kept). On
  the A56: 81 s in 1.1-1.4 s; 27 min in 5.5 s, mostly reading past the 70,000 other blocks. To
  measure, every video's waveform made again (debug build): `adb shell am start -n
  tn.onedropmusic.app/.MainActivity --ei video_peaks <blocks per slice, 0: the app's>`, times
  in the log (`OneDropPeaks`).
- **Tempo**: `video/Tempo.kt` replaces ExoPlayer's audio processor chain with a `TempoProcessor`
  that passes the 16-bit sound through Signalsmith Stretch (`cpp/audio/tempo_stream.cpp`, in
  its own small library, `libtempo.so`, so ONNX Runtime isn't loaded for a video). The stretch is
  primed (`outputSeek`) and flushed at the end, so exactly input ÷ speed frames come out, and
  the chain's `getMediaDuration` is the time played × speed. ExoPlayer's clock, which the picture
  follows, therefore stays on the sound. At 100 % the processor is off: the sound is untouched.

To test from the PC, share a link as Instagram or YouTube would:

```sh
adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "'https://www.instagram.com/reel/<code>/'" -n tn.onedropmusic.app/.video.ShareActivity
```

**Checked on the A56 (2026-12-04)**, on Wi-Fi:
- A reel shared with Instagram's own link (`?igsh=…`) downloaded in seconds, behind the lock
  screen, and opened by itself in the player.
- A reel link already copied on the phone was taken by the Instagram button.
- A YouTube video (19 s, 0.7 MB) downloaded in 5 s, with its title and channel.
- In the player: 75 % tempo (4 s of video in 5 s); a 3 s A-B loop going round at 75 %; the
  waveform; @username and caption; the covers and the Instagram mark in Library › Videos.
- A download that ends while the phone is locked doesn't open: it waits in the library.
- The paste box: "That isn't a link"; a TikTok link: "Only Instagram and YouTube links"; an
  Instagram link pasted in the YouTube box opens the reel. A TikTok link shared: the toast.
- Tempo changed while playing (75 %, 50 %); a landscape YouTube video fits the width, a square
  one (720×720) too; a tap hides and shows the controls; Home pauses; Back closes the player.
- The same link shared again (with text around it and `&t=3s`) opens the copy, tempo at 100 %.
- Cancel, from the card and from the notification: "Cancelled" at once, the download stopped
  and its folder gone 1 to 3 s later (3 s from the notification while YouTube was refusing,
  503), the notification gone. Before, the card said "Downloading" for 14 s after the tap. A waiting download
  cancelled; the same link shared again 0.2 s after a Cancel downloaded (log: #1 cancelled, #2
  downloading, #2 saved). Two links shared in a row: the second waits, then downloads.
- Shared twice in a row with the app open, and again after closing the player: each time the
  card is on screen at once (the list scrolls up to it).
- YouTube refusing: 503 for a 27-min album track for about two minutes (three tries, then
  "YouTube is refusing downloads for now: try again in a few minutes"); a quarter of an hour
  later, after a dozen downloads, "Sign in to confirm you're not a bot" for about a minute and a
  half (that message is now worded the same way). Both downloaded later as usual (27 min: 39 MB
  in 18 s).
- Picture and sound in step: `TempoStream` fed clicks in uneven buffers as ExoPlayer does, at
  95, 75, 50 and 25 %: exactly input ÷ speed frames out, each click's energy where it's due
  within 0.2, 0.3, 1.1 and 7.8 ms (a frame lasts 33 ms).

**Not checked yet**: picture and sound in step by ear (the phone was muted), a school's network,
and how often YouTube refuses in daily use (one video at a time, not dozens).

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
| `app/src/main/kotlin/` | Kotlin: the app (`video/`: the Instagram and YouTube videos) and the test screen (`bench/`) |
| `app/src/main/cpp/` | C++ core (CMake). `third_party/`: Signalsmith Stretch 1.4.0 and Linear 0.6.4, unmodified |
| `app/src/main/python/` | yt-dlp in the app (Chaquopy): `onedrop_yt.py` search/download, `onedrop_video.py` Instagram and YouTube videos |
| `tools/demucs/` | htdemucs → ONNX (`export_htdemucs.py`), the NumPy reference of the whole separation (`reference.py`, the spec the C++ follows), benchmarks, the phone check files |

## Build

Needs the Android SDK with NDK 29.0.14206865, CMake 3.31.6, platform 36 and build-tools 36.0.0;
JDK 17+; Python 3.14 (`py -3.14`, Chaquopy builds the Python part with it).

```sh
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug         # onto the connected phone
```

The app needs nothing else. Some tools (the model export, the chord and separation checks, the
icon) use files of the desktop app, which has its own repository: its models and Python
(`OneDrop/pretrained_models/`, `OneDrop/tools/python-embed/`), some of its source, its logo.
Set `ONEDROP_DESKTOP` to a checkout of it; without it, a folder named `OneDrop` next to this
one is tried.

**On this PC, Avast re-signs HTTPS**, so Java (Gradle, sdkmanager) refuses the certificates.
Run them with Windows' certificate store:

```sh
export JAVA_TOOL_OPTIONS=-Djavax.net.ssl.trustStoreType=Windows-ROOT
export SDKMANAGER_OPTS=-Djavax.net.ssl.trustStoreType=Windows-ROOT
```

## The model

```sh
# Once: a Python environment for the tools (torch and demucs come from the desktop repository's .venv)
py -3.14 -m venv tools/.venv
echo "$(cd "$ONEDROP_DESKTOP" && pwd -W)/.venv/Lib/site-packages" > tools/.venv/Lib/site-packages/desktop_venv.pth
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
