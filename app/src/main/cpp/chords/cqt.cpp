// The hybrid CQT and the tuning estimate, as tools/chords/reference.py (the spec) computes them,
// itself a port of librosa 1.0 (ISC License, Copyright (c) 2013--2026, librosa development team; NOTICE.txt).
// Each step keeps the precision librosa uses (float32 where it stores float32), so the result
// matches librosa's rather than only resembling it.

#include "chords/cqt.h"

#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdint>

#include <signalsmith-linear/fft.h>

namespace onedrop::chords {
namespace {

constexpr double kPi = 3.141592653589793;  // np.pi
const double kFmin = 440.0 * std::pow(2.0, (18 - 69.0) / 12.0);  // F#0, librosa.note_to_hz("F#0")
constexpr double kHannBandwidth = 1.50018310546875;               // librosa.filters.WINDOW_BANDWIDTHS["hann"]
constexpr float kSparsity = 0.01f;  // each filter's spectrum drops its smallest values, 1 % of its L1 mass

using cfloat = std::complex<float>;

// Complex products written out: std::complex's operator* checks for infinities (a library call).
inline cfloat mul(cfloat a, cfloat b) {
    return {a.real() * b.real() - a.imag() * b.imag(), a.real() * b.imag() + a.imag() * b.real()};
}

// scipy.signal.get_window("hann", n, fftbins=True), computed as scipy does (0.5 + 0.5 cos over
// np.linspace(-pi, pi, n + 1), last point dropped).
std::vector<double> hann(size_t n) {
    std::vector<double> w(n);
    const double step = (kPi - -kPi) / double(n);
    for (size_t j = 0; j < n; ++j) w[j] = 0.5 + 0.5 * std::cos(double(j) * step + -kPi);
    return w;
}

// librosa.stft's frames (center=True, zeros around the signal): frame f starts at f*hop - nFft/2.
// Like librosa, a frame is windowed and transformed in double, its spectrum kept as complex float.
class Stft {
public:
    Stft(size_t nFft, std::vector<double> window) : nFft_(nFft), window_(std::move(window)), fft_(nFft), time_(nFft), freq_(nFft / 2) {}

    static size_t frames(size_t n, size_t hop) { return 1 + n / hop; }  // n_fft even
    size_t bins() const { return nFft_ / 2 + 1; }

    void frame(const float* y, size_t n, size_t hop, size_t f, cfloat* out) {
        const int64_t start = int64_t(f * hop) - int64_t(nFft_ / 2);
        for (size_t j = 0; j < nFft_; ++j) {
            const int64_t i = start + int64_t(j);
            time_[j] = (i >= 0 && i < int64_t(n)) ? window_[j] * double(y[i]) : 0.0;
        }
        fft_.fft(time_.data(), freq_.data());
        out[0] = cfloat(float(freq_[0].real()), 0.f);  // DC and Nyquist come packed in bin 0
        out[nFft_ / 2] = cfloat(float(freq_[0].imag()), 0.f);
        for (size_t k = 1; k < nFft_ / 2; ++k) out[k] = cfloat(float(freq_[k].real()), float(freq_[k].imag()));
    }

private:
    size_t nFft_;
    std::vector<double> window_;
    signalsmith::linear::RealFFT<double> fft_;
    std::vector<double> time_;
    std::vector<std::complex<double>> freq_;
};

// ---------------------------------------------------------------- the filters

std::vector<double> cqtFrequencies(int n, double fmin) {
    std::vector<double> f(n);
    for (int i = 0; i < n; ++i) f[i] = fmin * std::pow(2.0, double(i) / kBinsPerOctave);
    return f;
}

// librosa.filters._relative_bandwidth: the same for every bin of an even grid, but computed per bin
// (and differently at the ends) as librosa does, since the filter lengths follow from it.
std::vector<double> relativeBandwidth(const std::vector<double>& freqs) {
    const size_t n = freqs.size();
    std::vector<double> logf(n), alpha(n);
    for (size_t i = 0; i < n; ++i) logf[i] = std::log2(freqs[i]);
    for (size_t i = 0; i < n; ++i) {
        const double bpo = i == 0 ? 1 / (logf[1] - logf[0])
                         : i == n - 1 ? 1 / (logf[n - 1] - logf[n - 2])
                                      : 2 / (logf[i + 1] - logf[i - 1]);
        alpha[i] = (std::pow(2.0, 2 / bpo) - 1) / (std::pow(2.0, 2 / bpo) + 1);
    }
    return alpha;
}

// librosa.filters.wavelet_lengths (Hann, filter_scale 1, gamma 0).
std::vector<double> filterLengths(const std::vector<double>& freqs, const std::vector<double>& alpha, double sr) {
    std::vector<double> lengths(freqs.size());
    for (size_t i = 0; i < freqs.size(); ++i) lengths[i] = (1.0 / alpha[i]) * sr / freqs[i];
    return lengths;
}

double highestCutoff(const std::vector<double>& freqs, const std::vector<double>& alpha) {
    double cutoff = 0;
    for (size_t i = 0; i < freqs.size(); ++i) cutoff = std::max(cutoff, freqs[i] * (1 + 0.5 * kHannBandwidth / (1.0 / alpha[i])));
    return cutoff;
}

size_t pow2Above(double x) { return size_t(std::pow(2.0, std::ceil(std::log2(x)))); }

// One CQT bin's filter spectrum after sparsification: the FFT bins kept and their values.
struct Kernel {
    std::vector<uint32_t> index;
    std::vector<cfloat> value;
};

struct FilterBank {
    size_t nFft = 0;
    std::vector<Kernel> rows;
};

// librosa.util.sparsify_rows(quantile=0.01) on one row, in float as librosa computes it: drop the
// smallest magnitudes whose running share of the row's L1 norm stays below 1 %.
Kernel sparsify(const std::vector<cfloat>& row) {
    const size_t n = row.size();
    std::vector<float> mags(n);
    double sum = 0;
    for (size_t k = 0; k < n; ++k) {
        mags[k] = std::abs(row[k]);
        sum += mags[k];
    }
    const float norm = float(sum);
    std::vector<float> sorted = mags;
    std::sort(sorted.begin(), sorted.end());
    size_t idx = 0;  // np.argmin of "cumulative < 0.01": the first index where it isn't (0 if never)
    float cumulative = 0.f;
    for (size_t i = 0; i < n; ++i) {
        cumulative += sorted[i] / norm;
        if (!(cumulative < kSparsity)) {
            idx = i;
            break;
        }
    }
    const float thresh = sorted[idx];
    Kernel kernel;
    for (size_t k = 0; k < n; ++k) {
        if (mags[k] >= thresh) {
            kernel.index.push_back(uint32_t(k));
            kernel.value.push_back(row[k]);
        }
    }
    return kernel;
}

// librosa's __vqt_filter_fft: each filter a Hann-windowed complex sinusoid of unit L1 norm, centred
// in a frame of the next power of 2 above the longest filter, stored as complex float, scaled by
// length/n_fft; the non-negative half of its spectrum (n_fft at least minNfft, zero-padded at the
// end as scipy.fft.fft(n=...) does), sparsified; then times `gain`.
FilterBank filterBank(const std::vector<double>& freqs, const std::vector<double>& alpha, double sr, size_t minNfft, double gain) {
    const std::vector<double> lengths = filterLengths(freqs, alpha, sr);
    const size_t padTo = pow2Above(*std::max_element(lengths.begin(), lengths.end()));
    FilterBank bank;
    bank.nFft = std::max(padTo, minNfft);
    signalsmith::linear::FFT<float> fft(bank.nFft);
    std::vector<cfloat> time(bank.nFft), freq(bank.nFft), half(bank.nFft / 2 + 1);
    for (size_t r = 0; r < freqs.size(); ++r) {
        const double ilen = lengths[r];
        const double lo = std::floor(-ilen / 2), hi = std::floor(ilen / 2);  // np.arange(-ilen // 2, ilen // 2)
        const size_t len = size_t(hi - lo);
        const std::vector<double> window = hann(len);
        std::vector<std::complex<double>> sig(len);
        double l1 = 0;
        for (size_t i = 0; i < len; ++i) {
            const double angle = (lo + double(i)) * 2 * kPi * freqs[r] / sr;
            sig[i] = {std::cos(angle) * window[i], std::sin(angle) * window[i]};
            l1 += std::hypot(sig[i].real(), sig[i].imag());
        }
        std::fill(time.begin(), time.end(), cfloat());
        const size_t lpad = (padTo - len) / 2;
        const double scale = lengths[r] / double(bank.nFft);
        for (size_t i = 0; i < len; ++i) {
            const cfloat stored(float(sig[i].real() / l1), float(sig[i].imag() / l1));  // complex64
            time[lpad + i] = cfloat(float(double(stored.real()) * scale), float(double(stored.imag()) * scale));
        }
        fft.fft(time.data(), freq.data());
        std::copy(freq.begin(), freq.begin() + half.size(), half.begin());
        Kernel kernel = sparsify(half);
        if (gain != 1.0) {
            for (cfloat& v : kernel.value) v = cfloat(float(double(v.real()) * gain), float(double(v.imag()) * gain));
        }
        bank.rows.push_back(std::move(kernel));
    }
    return bank;
}

// ---------------------------------------------------------------- halving the sample rate

// reference.halfband_filter: a Kaiser-windowed sinc (431 taps, beta 14), its transition between
// 91.3 % and 100 % of the new Nyquist like soxr "HQ"'s, unit gain at DC; symmetric.
double besselI0(double x) {
    double sum = 1, term = 1;
    for (int k = 1; k < 200; ++k) {
        term *= (x / (2 * k)) * (x / (2 * k));
        sum += term;
        if (term < sum * 1e-18) break;
    }
    return sum;
}

std::vector<float> makeHalfband() {
    constexpr int kTaps = 431;
    constexpr double kCutoff = 0.9565 * 0.25;  // cycles per input sample
    constexpr double kBeta = 14.0;
    const int c = kTaps / 2;
    std::vector<double> h(kTaps);
    double sum = 0;
    for (int i = 0; i < kTaps; ++i) {
        const double n = i - c;
        const double x = 2 * kCutoff * n;
        const double sinc = n == 0 ? 1.0 : std::sin(kPi * x) / (kPi * x);
        const double r = (i - c) / double(c);  // np.kaiser
        h[i] = 2 * kCutoff * sinc * besselI0(kBeta * std::sqrt(std::max(0.0, 1 - r * r))) / besselI0(kBeta);
        sum += h[i];
    }
    std::vector<float> half(c + 1);  // h[c], h[c+1], ... (h[c-j] == h[c+j])
    for (int j = 0; j <= c; ++j) half[j] = float(h[c + j] / sum);
    return half;
}

const std::vector<float>& halfband() {
    static const std::vector<float> h = makeHalfband();
    return h;
}

// ---------------------------------------------------------------- the tuning

struct Peak {
    float pitch, mag;
};

}  // namespace

std::vector<float> decimate2(const float* y, size_t n) {
    const std::vector<float>& h = halfband();
    const int64_t c = int64_t(h.size()) - 1;
    const int64_t len = int64_t(n);
    std::vector<float> out((n + 1) / 2);
    const float gain = float(1.0 / std::sqrt(0.5));
    for (int64_t m = 0; m < int64_t(out.size()); ++m) {
        const int64_t centre = 2 * m;
        float acc = h[0] * y[centre];
        if (centre - c >= 0 && centre + c < len) {
            const float* left = y + centre;
            for (int64_t j = 1; j <= c; ++j) acc += h[j] * (left[-j] + left[j]);
        } else {
            for (int64_t j = 1; j <= c; ++j) {
                const float a = centre - j >= 0 ? y[centre - j] : 0.f;
                const float b = centre + j < len ? y[centre + j] : 0.f;
                acc += h[j] * (a + b);
            }
        }
        out[m] = acc * gain;
    }
    return out;
}

double estimateTuning(const float* y, size_t n) {
    // librosa.piptrack (n_fft 2048, hop 512, Hann, 150-4000 Hz, threshold 0.1) frame by frame,
    // keeping only the peaks; then estimate_tuning's median and pitch_tuning's histogram.
    constexpr size_t nFft = 2048, hop = nFft / 4, nb = nFft / 2 + 1;
    Stft stft(nFft, hann(nFft));
    const double binHz = 1.0 / (double(nFft) * (1.0 / kSampleRate));  // np.fft.rfftfreq
    size_t kLo = nb, kHi = 0;
    for (size_t k = 0; k < nb; ++k) {
        const double f = double(k) * binHz;
        if (150.0 <= f && f < 4000.0) {
            kLo = std::min(kLo, k);
            kHi = std::max(kHi, k);
        }
    }
    std::vector<cfloat> spec(nb);
    std::vector<float> S(nb), shift(nb), x(nb);
    std::vector<Peak> peaks;
    const size_t frames = Stft::frames(n, hop);
    for (size_t f = 0; f < frames; ++f) {
        stft.frame(y, n, hop, f, spec.data());
        float maxS = 0;
        for (size_t k = 0; k < nb; ++k) {
            S[k] = std::abs(spec[k]);
            maxS = std::max(maxS, S[k]);
        }
        // Parabolic interpolation (librosa's numba stencil, whose integer constants make it
        // compute in double from float sums).
        shift[0] = shift[nb - 1] = 0.f;
        for (size_t k = 1; k + 1 < nb; ++k) {
            const double a = double(S[k + 1] + S[k - 1]) - 2 * double(S[k]);
            const double b = double(S[k + 1] - S[k - 1]) / 2;
            shift[k] = std::abs(b) >= std::abs(a) ? 0.f : float(-b / a);
        }
        const float ref = 0.1f * maxS;
        for (size_t k = 0; k < nb; ++k) x[k] = S[k] > ref ? S[k] : 0.f;
        for (size_t k = kLo; k <= kHi; ++k) {
            const bool localMax = k + 1 < nb ? (k > 0 && x[k] > x[k - 1] && x[k] >= x[k + 1]) : x[k] > x[k - 1];
            if (!localMax) continue;
            const float avg = k == 0 ? S[1] - S[0] : k == nb - 1 ? S[k] - S[k - 1] : (S[k + 1] - S[k - 1]) / 2.0f;  // np.gradient
            const float dskew = 0.5f * avg * shift[k];
            peaks.push_back({float((double(k) + double(shift[k])) * double(kSampleRate) / double(nFft)), S[k] + dskew});
        }
    }
    if (peaks.empty()) return 0.0;

    // np.median of the peaks' magnitudes (float: the mean of the middle two when even).
    std::vector<float> mags(peaks.size());
    for (size_t i = 0; i < peaks.size(); ++i) mags[i] = peaks[i].mag;
    const size_t mid = mags.size() / 2;
    std::nth_element(mags.begin(), mags.begin() + mid, mags.end());
    float threshold = mags[mid];
    if (mags.size() % 2 == 0) {
        const float below = *std::max_element(mags.begin(), mags.begin() + mid);
        threshold = (below + threshold) / 2.0f;
    }

    // pitch_tuning: each strong peak's distance to the grid, in float as NumPy computes it, then
    // np.histogram over 100 bins from -0.5 to 0.5 (edges from np.linspace, NumPy's bin rules).
    double edges[101];
    for (int i = 0; i <= 100; ++i) edges[i] = double(i) * (1.0 / 100) + -0.5;
    edges[100] = 0.5;
    int counts[100] = {};
    for (const Peak& p : peaks) {
        if (!(p.mag >= threshold) || !(p.pitch > 0)) continue;
        float r = std::fmod(float(kBinsPerOctave) * std::log2(p.pitch / 27.5f), 1.0f);
        if (r >= 0.5f) r -= 1.0f;
        const double v = r;
        if (v < -0.5 || v > 0.5) continue;
        int i = int((v - -0.5) / 1.0 * 100);
        if (i == 100) --i;
        if (v < edges[i]) --i;
        if (v >= edges[i + 1] && i != 99) ++i;
        ++counts[i];
    }
    const int best = int(std::max_element(counts, counts + 100) - counts);
    return edges[best];
}

std::vector<float> hybridCqt(const float* y, size_t n, double tuning, size_t& framesOut) {
    const double fmin = kFmin * std::pow(2.0, tuning / kBinsPerOctave);
    const std::vector<double> freqs = cqtFrequencies(kBins, fmin);
    const std::vector<double> lengths = filterLengths(freqs, relativeBandwidth(freqs), kSampleRate);

    // The short filters (whose power-of-2 frame is under two hops) make a "pseudo CQT"; they are
    // the top bins. The others a full CQT.
    int nFull = kBins;
    while (nFull > 0 && std::pow(2.0, std::ceil(std::log2(lengths[nFull - 1]))) < 2 * kHop) --nFull;
    const int nPseudo = kBins - nFull;

    // The full part's octaves: from the top, 36 bins each, the signal halved before the first one
    // (librosa's "early downsampling", once for these settings) and before each next one.
    const std::vector<double> fullFreqs(freqs.begin(), freqs.begin() + nFull);
    const std::vector<double> fullAlpha = relativeBandwidth(fullFreqs);
    const int nOctaves = (nFull + kBinsPerOctave - 1) / kBinsPerOctave;
    const double nyquist = kSampleRate / 2.0;
    const int early1 = std::max(0, int(std::ceil(std::log2(nyquist / highestCutoff(fullFreqs, fullAlpha))) - 1) - 1);
    const int early2 = std::max(0, 9 - nOctaves + 1);  // 512 = 2^9
    const int early = std::min(early1, early2);         // 1 for these settings, whatever the tuning
    const double fullSr = kSampleRate / std::pow(2.0, early);

    // How long each octave's signal is and where its sample rate halves, to know the frame count
    // (the shortest part decides, as librosa's __trim_stack) before computing anything.
    struct Octave {
        int lo, hi;          // bins [lo, hi) of the full part
        double sr;           // its sample rate
        size_t hop, length;  // its hop and signal length
        bool halveAfter;
    };
    std::vector<Octave> octaves;
    size_t length = n;
    for (int e = 0; e < early; ++e) length = (length + 1) / 2;
    double sr = fullSr;
    size_t hop = kHop >> early;
    size_t frames = Stft::frames(n, kHop);  // the pseudo part's
    for (int i = 0; i < nOctaves; ++i) {
        const int hi = nFull - i * kBinsPerOctave, lo = std::max(0, hi - kBinsPerOctave);
        const bool halve = i < nOctaves - 1 && hop % 2 == 0 && fullFreqs[lo - 1] <= sr / 5;
        octaves.push_back({lo, hi, sr, hop, length, halve});
        frames = std::min(frames, Stft::frames(length, hop));
        if (halve) {
            hop /= 2;
            sr /= 2;
            length = (length + 1) / 2;
        }
    }
    framesOut = frames;
    std::vector<float> out(frames * kBins);

    // The pseudo CQT: |filter spectra| on the magnitude of a Hann STFT, divided by sqrt(n_fft).
    {
        const std::vector<double> pf = cqtFrequencies(nPseudo, freqs[nFull]);
        FilterBank bank = filterBank(pf, relativeBandwidth(pf), kSampleRate, 2 << int(std::ceil(std::log2(double(kHop)))), 1.0);
        std::vector<std::vector<float>> mags(bank.rows.size());
        for (size_t r = 0; r < bank.rows.size(); ++r)
            for (const cfloat& v : bank.rows[r].value) mags[r].push_back(std::abs(v));
        Stft stft(bank.nFft, hann(bank.nFft));
        std::vector<cfloat> spec(stft.bins());
        std::vector<float> mag(stft.bins());
        const float norm = float(std::sqrt(double(bank.nFft)));
        for (size_t f = 0; f < frames; ++f) {
            stft.frame(y, n, kHop, f, spec.data());
            for (size_t k = 0; k < mag.size(); ++k) mag[k] = std::abs(spec[k]);
            float* row = out.data() + f * kBins + nFull;
            for (size_t r = 0; r < bank.rows.size(); ++r) {
                const Kernel& kernel = bank.rows[r];
                float acc = 0.f;
                for (size_t j = 0; j < kernel.index.size(); ++j) acc += mags[r][j] * mag[kernel.index[j]];
                row[r] = acc / norm;
            }
        }
    }

    // The full CQT, octave by octave; each bin divided by sqrt(its filter length at fullSr).
    const std::vector<double> fullLengths = filterLengths(fullFreqs, fullAlpha, fullSr);
    std::vector<float> signal;
    for (int e = 0; e < early; ++e) signal = decimate2(e == 0 ? y : signal.data(), e == 0 ? n : signal.size());
    for (const Octave& oct : octaves) {
        const std::vector<double> f(fullFreqs.begin() + oct.lo, fullFreqs.begin() + oct.hi);
        const std::vector<double> a(fullAlpha.begin() + oct.lo, fullAlpha.begin() + oct.hi);
        FilterBank bank = filterBank(f, a, oct.sr, 0, std::sqrt(fullSr / oct.sr));
        Stft stft(bank.nFft, std::vector<double>(bank.nFft, 1.0));
        std::vector<cfloat> spec(stft.bins());
        std::vector<double> norm(f.size());
        for (size_t r = 0; r < f.size(); ++r) norm[r] = std::sqrt(fullLengths[oct.lo + r]);
        for (size_t fr = 0; fr < frames; ++fr) {
            stft.frame(signal.data(), signal.size(), oct.hop, fr, spec.data());
            float* row = out.data() + fr * kBins + oct.lo;
            for (size_t r = 0; r < bank.rows.size(); ++r) {
                const Kernel& kernel = bank.rows[r];
                cfloat acc;
                for (size_t j = 0; j < kernel.index.size(); ++j) acc += mul(kernel.value[j], spec[kernel.index[j]]);
                const cfloat v(float(acc.real() / norm[r]), float(acc.imag() / norm[r]));
                row[r] = std::abs(v);
            }
        }
        if (oct.halveAfter) signal = decimate2(signal.data(), signal.size());
    }
    return out;
}

}  // namespace onedrop::chords
