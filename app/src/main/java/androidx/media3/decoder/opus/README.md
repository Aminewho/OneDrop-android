# Media3's libopus decoder (vendored)

Unchanged copies of `libraries/decoder_opus` from https://github.com/androidx/media at tag
`1.11.1` (the Media3 version the app uses), Apache License 2.0. Google doesn't publish this
extension on Maven, so it's built here:

- `*.java`: this folder, same package (the JNI registers its methods by class name).
- `opus_jni.cc`: `src/main/cpp/media3_opus/`, built into `libopusV2JNI.so` with the libopus
  the app already compiles for the stems (`cpp/CMakeLists.txt`).

Why: Android's own Opus decoder (`c2.android.opus.decoder`) gives 16-bit samples, even when
asked for float. YouTube's loud masters decode up to +1.6 dB past full scale, so thousands of
samples a song were clipped (measured 2026-12-03). libopus decodes to float and the music player
(`MusicService`) turns the song down to its loudness before anything is clipped.

When Media3 is updated, copy these files again from the same tag.
