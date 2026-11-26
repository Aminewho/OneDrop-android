Now: done; reported to the coordinator. Waiting on the app's integration (README, "Integration").

## Log (newest first)

**2026-11-26**
- The separation agent fixed the input: its pipeline now gives the chords bass + other, taken from the separation as the stems come out (checked on the PC: the right signal).
- **Found an integration bug**: the separation pipeline prepared the chords' input from the whole song. The chords must come from the separated bass + other: from the whole song only 63-92 % of the time the desktop's chord (bass + other: 98.4-100 %, 6 songs). Told the separation agent (with a fix: take bass and other from the separator as they come out) and the coordinator.
- `chordsJson()` added to the C++: the chords as the desktop stores them; on all 6 songs it parses to exactly the desktop's list.
- **Pieces of a song don't work**: the network on 4-min pieces with 30 s of context gives the desktop's chord only 77-95 % of the time (2-min pieces: 75-97 %). The whole-song run stays (README, "Long recordings", with the exact options and their cost).
- Disk: the big test files deleted (tools/out/chords: 1 GB → 10 MB); the tools write them again in about a minute a song. The phone's test folder emptied of song files.
- README: integration steps (CMake lines, model, shared ONNX Runtime environment, suggested JNI and Kotlin API).

**2026-11-25**
- **Through the app's resampler on the phone**: the stems' mix at 44.1 kHz → the separation agent's `resampleToMono` → chords: the desktop's 99 chords, 5 boundaries 1-2 frames off: 99.94 % of the time the same (3.6-min song: resampling 3.9 s, chords 12.7 s, peak 425 MB).
- Memory question from the coordinator: can the network run on slices of the song? **Not exactly**: after each of its 10 convolutions comes a normalization over the whole song, and the LSTM reads the whole song both ways. Measuring how close slices with context come.
- README written (results, how it works, integration steps for the app).
- **Key ported**: `ChordKey.kt` (from the chords) and `KeyDetector.kt` (from the audio, the fallback), with `ChordKeyTest.kt` (the desktop's tests plus 2 for KeyDetector). Compiled with the project's Kotlin (2.4.21) outside Gradle: **all 23 tests pass** (with TransposeTest). The algorithm gives the desktop's key on all 6 songs.
- **On the phone (Galaxy A56): same chords as the desktop.** The C++ gives the reference's tuning, CQT within 2e-5, probabilities within 4e-6, and chords identical frame for frame; compared with lv_chordia and the database: identical on the 2 songs run there. Time: 4.8-min song **20.6 s** (network 18.4 s on the 4 fast cores, CQT 1.9 s, tuning 0.3 s); 9.8-min song **51 s** (network 44 s). Peak memory **539 MB** and **1.0 GB**: about 100 MB per minute of audio, all in the network's first layers (it works on the whole song at once; cutting it would change the result).
- On this PC, the C++ (built with g++, without the network) on all 6 songs: same tuning, CQT within 4e-5 of the reference, HMM identical.
- **NumPy pipeline = desktop: identical chords on all 6 songs**, against a fresh lv_chordia run and against the database. Also identical when the 44.1 → 22.05 kHz step uses another resampler (ours instead of soxr), so the app's resampler shouldn't change the chords.
- C++ written: `app/src/main/cpp/chords/` (CQT + tuning, HMM, the ONNX model) and a test program `tools/chords/native-test/` (builds for this PC without ONNX Runtime, and for the phone).
- **Network export done**, with the fix: max difference from lv_chordia's own PyTorch 1.2e-5, **chords identical on all 6 songs**. 9.57 MB. 8.6-24.6 s per song on this PC (like PyTorch).
- The exported network did not quite match the desktop: probabilities off by up to 0.04, chords 98.6-100 % the same. Cause found: ONNX Runtime's InstanceNormalization loses precision over a whole song (error 9e-4 on 22,000 frames, PyTorch 1e-6). Fix: write the normalization out in the export with careful sums. Re-exporting.
- Network exported: `tools/out/chords/chordnet.onnx`, **9.44 MB** (5 models in one file; the weights are not exactly representable in float16, so they stay float32). Takes the CQT [frames × 288], gives the averaged probabilities [frames × 100]. On this PC: 8-19 s per song.
- Fewer models (report only): 4 of the 5 models give the same chord only 90 % of the time on average (worst 75 %); 3 models 85 %, 1 model 68 %. So all 5 are needed to get the desktop's chords.
- **NumPy CQT = librosa's**: same tuning on all 6 songs; CQT error at most 5.4e-4 of the frame's largest value (overall 6e-7), target was 1e-3. Our own halving filter (431 taps) stands in for soxr.
- Desktop data for the 6 songs (3.6 to 9.8 min): a fresh lv_chordia run gives exactly the chords stored in the desktop's database for all 6, so the target is unambiguous. lv_chordia takes 11-36 s per song on this PC.
- Chord table: the 301 chords lv_chordia's HMM can name, with the network outputs each one adds up, written from lv_chordia itself (`make_chord_table.py`); checked equal to lv_chordia's own scores.
- Measured the desktop's resampler (soxr "HQ", used 7 times inside the CQT): flat to 91.3 % of the new Nyquist, -138 dB from 100 %. soxr is LGPL, so we use our own filter with the same edges.
- Found: librosa estimates each song's tuning (0.01-bin steps) and moves the CQT filters by it, so the phone builds its filters per song (it takes milliseconds).
- Read the desktop code: mix bass+other (ffmpeg amix) → 22050 Hz mono → hybrid CQT (288 bins, 36 per octave) → 5 CNN+LSTM models over the whole song at once, averaged → HMM (changing chord costs 30) → chords.
