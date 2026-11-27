#pragma once

#include <complex>
#include <vector>

#include "signalsmith-linear/fft.h"

namespace onedrop::separate {

constexpr int kSampleRate = 44100;
constexpr int kSegment = 343980;  // int(Fraction(39, 5) * 44100), the model's training length (7.8 s)
constexpr int kNfft = 4096;
constexpr int kHop = 1024;
constexpr int kBins = 2048;    // the model drops the STFT's last (Nyquist) bin
constexpr int kFrames = 336;   // ceil(kSegment / kHop): the frames the model sees
// htdemucs_6s (the user chose 6 stems, 2026-11-27): drums, bass, other, vocals, guitar, piano, the
// model's output order. (The desktop's htdemucs had the first 4; its "other" held guitar and piano.)
constexpr int kSources = 6;
constexpr int kChannels = 2;

// The spectrogram around the htdemucs core, as tools/demucs/reference.py's spec() and ispec()
// (HTDemucs._spec, _magnitude, _mask and _ispec): torch.stft/istft with n_fft 4096, hop 1024, a
// periodic Hann window, normalized, plus the model's own reflect padding and cropping.
//
// Computed in double: it costs little next to the model (a few % of a segment), and keeps this
// code's error far below the 60 dB the phone must reach against the PC.
//
// Not thread-safe: one per thread.
class Spectrogram {
public:
    Spectrogram();

    // segment: kSegment samples of one channel. Writes the model's "mag" input for that channel:
    // real parts at mag[0], imaginary at mag[kBins * kFrames], each (kBins, kFrames), bin-major
    // (mag is (1, 4, 2048, 336) and channel c owns its planes 2c and 2c + 1).
    void forward(const double* segment, float* mag);

    // spec: the model's "spec" output for one source and channel, its real plane (kBins, kFrames)
    // then its imaginary plane right after. Writes kSegment samples of sound to `out`.
    void inverse(const float* spec, double* out);

private:
    signalsmith::linear::RealFFT<double> fft_;
    std::vector<double> window_;
    std::vector<double> envelope_;  // sum of the squared windows overlapping there (period kHop)
    std::vector<double> padded_;       // the segment with the model's reflect padding
    std::vector<double> time_;
    std::vector<std::complex<double>> freq_;
    std::vector<double> overlap_;      // inverse: the overlap-added frames
};

}  // namespace onedrop::separate
