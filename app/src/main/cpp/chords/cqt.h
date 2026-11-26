#pragma once

#include <cstddef>
#include <vector>

namespace onedrop::chords {

// The features the chord network reads: librosa 1.0's hybrid constant-Q transform as lv_chordia
// asks for it (extractors/cqt.py, CQTV2), of the bass + other mix at 22050 Hz, mono.
// tools/chords/reference.py is the specification this follows step by step (and what
// tools/chords/native-test compares it with); the numbers match librosa's within 1e-3.
constexpr int kSampleRate = 22050;
constexpr int kHop = 512;           // one frame every 23.2 ms
constexpr int kBinsPerOctave = 36;  // a third of a semitone
constexpr int kBins = 288;          // 8 octaves from F#0 (23.1 Hz)

// librosa.estimate_tuning(y, sr=22050, bins_per_octave=36): how far the song's peaks sit from the
// 36-per-octave grid, in bins: a multiple of 0.01 in [-0.5, 0.5). librosa moves the CQT's filters
// by it, so they are built for each song.
double estimateTuning(const float* y, size_t n);

// Halves the sample rate: what librosa asks soxr ("HQ", LGPL, so not used here) for, with our own
// linear-phase filter of the same passband and stopband (reference.decimate2): ceil(n/2) samples,
// times sqrt(2) (librosa's scale=True).
std::vector<float> decimate2(const float* y, size_t n);

// |hybrid CQT| of y (mono, 22050 Hz) for the given tuning: `frames` rows of kBins values (frame
// after frame: the network's input layout). frames is 1 + n/512, or one less.
std::vector<float> hybridCqt(const float* y, size_t n, double tuning, size_t& frames);

}  // namespace onedrop::chords
