Now: done; report sent to the coordinator (details in tools/separate/README.md)

# Separation on the phone: progress log

Newest first. Times are local.

- **11-26 12:45** **Making the stems' files after the model is the faster way: 244 s against 257 s**
  for the 3:37 song, both runs from the same cool start (32.8 °C) on battery with the screen off.
  Made alongside, the four encoders keep the efficient cores busy during the whole separation and
  the model runs 30 s slower, more than the 17 s the encoding costs afterwards. Same files either
  way. Cleaned up the test files on the PC and the phone's output folder.

- **11-26 12:31** **The app's whole job on the phone, stems' files after the model: the 3:37 song in
  244 s** (on battery, screen off, cooled first): decoding the download 0.9 s, converting it to
  44.1 kHz 17.7 s, BPM 0.1 s, separation 203 s, then 22 s to make the four Opus files (all four
  at once). Peak memory 1,024 MB. The chords' input (bass + other) was made alongside on the
  efficient cores. Same BPM as the desktop; all four files exactly the right length. The
  resampling is 2-3 times slower than with the screen on: the CPU log shows the fast cores'
  speed dropping often while the screen is off, with no heat throttling.
- **11-26 12:26** The phone is back. Made the phone tests run detached (nohup) so a dropped connection
  no longer kills them.

- **11-26 11:32** Started the timing run of the app's whole job once the phone had cooled to 34 °C
  (it was fast-charging and warm for half an hour); 30 s in, the phone was unplugged and dropped
  off wireless debugging, and the run died with the connection. Waiting for it to come back.

- **11-26 11:05** Made the default way (stems' files after the model) keep the four stems in temporary
  files instead of memory: in memory they would add 4 x 85 MB for a 4-minute song to the peak, and
  a 10-minute song (the library has two) would pass the 1.5 GB limit. Checked on the PC: same
  files as before, temporary files gone after.

- **11-26 11:00** While the phone was away: (1) the chords' input now comes from the separated bass +
  other only, as the chords agent asked (the desktop reads those two stems; the whole mix agrees
  with the desktop's chords only 63-90 % of the time); (2) the stems' files are now made after
  the model by default, one thread per stem, as the coordinator asked (the other way stays as an
  option); (3) a ready-made JNI file for the app (separate/separate_jni.cpp); (4) the same test
  program now also builds on the PC, so logic can be checked without the phone. On the PC, both
  ways give the same files, and the chords' input matches reference.py's bass + other.
  Found on the way: the stems' sound-wave match with the PC is low for drums and bass (8 and
  5 dB) when the input went through Opus first (as YouTube's does): reference.py on the PC does
  exactly the same with that input, so it's the model's reaction to a lossy input (it moves
  low-frequency sound between drums and bass; bass + other together still match at 22 dB), not
  a bug.
- **11-26 10:30** Freed disk on the PC (the test song's 480 MB of data: the phone still has its copy).
- **11-25 16:40** The phone dropped off wireless debugging overnight.

- **16:20** First run of the app's whole job: the 3:37 song in 232 s, everything included (the
  song to 44.1 kHz 11.6 s, the separation with the four Opus files made alongside it 217 s, then
  3.7 s to close the files), peak memory 1,037 MB, BPM 176.5 (the desktop's), the chords' input
  ready. But the separation was 22 s slower than alone, and the phone reached "moderate"
  throttling: the stems' encoding on the efficient cores heats the same chip. The coordinator asked
  instead for the stems to be encoded after the model, all four at once on the fast cores; I made
  that an option and will measure both from a cool phone. Also halved the song's conversion to
  44.1 kHz (one thread per channel).

- **16:14** Wrote the app's whole job as one C++ call (separate/song_pipeline): the song to 44.1 kHz,
  then the separation on the fast cores while the BPM, the chords' input and the four stems'
  Opus files are made alongside on the efficient cores. Running it on the phone now.
- **16:13** **BPM on the phone: the same as the desktop on all 10 inputs** (from the app's float audio,
  rounded to 16 bits as the desktop's WAV is). 0.02 s each.
- **16:12** **Opus files: exact length.** Written by the C++ and read back by the player's decoder
  (opusfile), the audio comes back exactly as long as it went in, for odd lengths (1, 311, 959,
  960, 961, 48007 samples) and for the whole song, and perfectly aligned (0 samples off). At the
  192 kb/s setting the song's file came out at 198 kb/s, 5.4 MB for 3:37; encoding took 2.2 s.
- **16:09** Resampler: sines come out within 136-151 dB of the ideal ones and exactly as long as
  they should, in all three uses. The best quality takes 7.7 s for the song on one core; "Medium"
  1.7 s, "Fast" 0.9 s.

- **16:10** **A whole song separated on the phone matches the PC.** The test song (3:37, 31 segments)
  through the C++ pipeline on the phone against reference.py on the PC: drums 116 dB, bass 110 dB,
  other 125 dB, vocals 129 dB (60 would already mean "the same"). It took 194 s (6.3 s a segment:
  the model 190 s, everything else 4 s), so about 3.6 min for a 4-minute song in these conditions
  (on battery, screen off, run from adb rather than as the app in front: the app's own test did
  4.4 s a segment plugged in with the screen on). Peak memory 917 MB, under the 1.5 GB limit: the
  stems are handed out as each part is finished instead of being kept whole. The phone stayed
  cool enough not to throttle (processor 29 to 52 °C). Next: the resampler and Opus tests.
- **16:05** The desktop's BPM code (its own Java source, compiled as is) and the C++ copy, built
  on the PC, give the same BPM on all 10 inputs tried (the test song, its 4 stems, the first
  minute of the 5 other library songs). The phone check comes next.
- **16:02** reference.py on the PC separated the test song in 8 minutes: the phone will be compared
  with that. Also made the phone code share one ONNX Runtime setup with the chords code (another
  agent's), as ONNX Runtime allows only one per app.

- **16:00** **One segment on the phone matches the PC.** The C++ spectrogram gives the PC's model input
  to 262 dB (i.e. identical), the inverse spectrogram matches reference.py to 152 dB, and the
  model's two parts give the PC's output to 114.8 dB (spectrogram) and 128.2 dB (sound): the same
  numbers the app's Kotlin test measured. One segment took 5.5 s (6.6 s the first time), peak
  memory 905 MB. Note: the phone was on battery with the screen off ("dozing"), and the test runs
  from adb, not as the app in front: the earlier 4.4 s/segment was plugged in, screen on, app in
  front. Next: a whole song.
- **15:55** Wrote the separation code (spectrogram, the model's two parts in ONNX Runtime with the
  settings that won, the segment blending, which hands out finished audio as it goes so a whole
  song's stems never sit in memory twice), the resampler wrapper, the BPM port and the Opus
  file writer, and a test program for the phone. All built with the NDK on the first try after
  one libsamplerate build define.
- **15:45** Vendored libsamplerate 0.2.2 (the resampler, BSD): its checksum matches Homebrew's and
  Arch Linux's, and its signature checks out. Read the desktop's BPM detector and the exact Java
  audio conversion it relies on (stereo to mono in single precision), so the C++ copy can match it
  to the last bit.
- **15:40** Set up: the phone is connected (Galaxy A56, cool: "Thermal Status: 0"), ONNX Runtime
  1.31.1's headers and phone library extracted for a standalone test build. Picked the test song:
  ggGzE5KfCio, 3:37, from the desktop library.
