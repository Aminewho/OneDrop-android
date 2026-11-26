#pragma once

#include <cstdint>

namespace onedrop::dsp {

// The desktop's BPM (OneDrop/src/main/java/com/music/OneDrop/Service/BpmDetector.java), ported so
// that the same samples give the same number: the RMS of every 10 ms of the first 60 s, the
// autocorrelation of that envelope over lags of 0.16-2 s, the best lag folded into 60-180 BPM,
// rounded to 0.1. Returns -1 when there is less than a second of audio (as the Java).
//
// The desktop reads a 16-bit WAV of the song (ffmpeg's or yt-helper's, 44.1 kHz stereo) through
// Java Sound, which makes it mono in single-precision floats: that step is copied exactly too.

// Interleaved 16-bit samples, `channels` per frame: what the desktop's WAV holds.
double detectBpm16(const int16_t* samples, int64_t frames, int channels, int sampleRate);

// Interleaved floats in [-1, 1]: first rounded to 16 bits as ffmpeg's pcm_s16le does
// (lrintf(x * 32768), clipped), so the app's decoded song gives what the desktop's WAV gives.
double detectBpm(const float* samples, int64_t frames, int channels, int sampleRate);

}  // namespace onedrop::dsp
