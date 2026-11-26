#include "separate/spectrogram.h"

#include <algorithm>
#include <cmath>

namespace onedrop::separate {

namespace {

// HTDemucs._spec pads the segment by 3/2 hops on each side, plus enough on the right to make whole
// hops: 1536 left, 1620 right (reference.py: `pad + le * HOP - length`).
constexpr int kPad = kHop / 2 * 3;
constexpr int kPadRight = kPad + kFrames * kHop - kSegment;
constexpr int kPadded = kSegment + kPad + kPadRight;  // 347136

// torch.stft(center=True) pads that again by n_fft/2 and makes 340 frames, of which the model keeps
// 2..337. Those 336 frames lie inside the first padding, so the second one never shows: frame k
// (k = 0..335) is padded[k * kHop, k * kHop + kNfft).
static_assert(kPadded == (kFrames - 1) * kHop + kNfft, "the kept frames span the padded segment exactly");

// Inverse: the frames overlap-add into y (torch.istft), y starts at frame 0 of the 340, and the
// sound is y[n_fft/2 + kPad ...]: 3584 samples in.
constexpr int kOutStart = kNfft / 2 + kPad;

// numpy's "reflect" mode: the edge sample isn't repeated (x[-1] = x[1]).
void reflectPad(const double* x, int length, int left, int right, double* out) {
    std::copy(x, x + length, out + left);
    for (int k = 1; k <= left; ++k) out[left - k] = x[k];
    for (int k = 1; k <= right; ++k) out[left + length - 1 + k] = x[length - 1 - k];
}

}  // namespace

Spectrogram::Spectrogram()
    : fft_(kNfft), window_(kNfft), envelope_(kHop), padded_(kPadded), time_(kNfft), freq_(kNfft / 2),
      overlap_(kPadded) {
    // torch.hann_window(4096) is periodic.
    for (int n = 0; n < kNfft; ++n) window_[n] = 0.5 - 0.5 * std::cos(2 * M_PI * n / kNfft);
    // Where the sound is taken, every position has all 4 overlapping frames (hop = n_fft / 4), so
    // the window envelope repeats every hop. Summed in the reference's order (frame by frame, so
    // the window's later quarters first).
    for (int r = 0; r < kHop; ++r) {
        double env = 0;
        for (int m = 3; m >= 0; --m) env += window_[r + m * kHop] * window_[r + m * kHop];
        envelope_[r] = env;
    }
}

void Spectrogram::forward(const double* segment, float* mag) {
    reflectPad(segment, kSegment, kPad, kPadRight, padded_.data());
    const double scale = 1.0 / std::sqrt(double(kNfft));  // normalized=True
    float* re = mag;
    float* im = mag + kBins * kFrames;
    for (int k = 0; k < kFrames; ++k) {
        const double* frame = padded_.data() + k * kHop;
        for (int n = 0; n < kNfft; ++n) time_[n] = frame[n] * window_[n];
        fft_.fft(time_.data(), freq_.data());
        // Signalsmith packs the Nyquist bin into bin 0's imaginary part; the model drops Nyquist,
        // and the DC bin of a real signal has no imaginary part.
        re[k] = float(freq_[0].real() * scale);
        im[k] = 0.f;
        for (int f = 1; f < kBins; ++f) {
            re[f * kFrames + k] = float(freq_[f].real() * scale);
            im[f * kFrames + k] = float(freq_[f].imag() * scale);
        }
    }
}

void Spectrogram::inverse(const float* spec, double* out) {
    const float* re = spec;
    const float* im = spec + kBins * kFrames;
    // numpy's irfft(z * sqrt(n)) is the unnormalized inverse times sqrt(n) / n.
    const double scale = std::sqrt(double(kNfft)) / kNfft;
    std::fill(overlap_.begin(), overlap_.end(), 0.0);
    for (int k = 0; k < kFrames; ++k) {
        // The Nyquist bin is zero (the model's padding), and an inverse real FFT ignores the DC
        // bin's imaginary part, as numpy's irfft does.
        freq_[0] = {double(re[k]), 0.0};
        for (int f = 1; f < kBins; ++f) freq_[f] = {double(re[f * kFrames + k]), double(im[f * kFrames + k])};
        fft_.ifft(freq_.data(), time_.data());
        double* frame = overlap_.data() + k * kHop;
        for (int n = 0; n < kNfft; ++n) frame[n] += time_[n] * scale * window_[n];
    }
    // overlap_ starts at frame 2 of torch's 340 (y index 2048), so the sound is kPad samples in.
    for (int j = 0; j < kSegment; ++j) out[j] = overlap_[kPad + j] / envelope_[(kOutStart + j) % kHop];
}

}  // namespace onedrop::separate
