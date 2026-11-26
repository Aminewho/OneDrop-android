#include "dsp/bpm.h"

#include <algorithm>
#include <cmath>
#include <vector>

// Java never fuses a multiply and an add into one rounding; clang on arm64 would (FMA), and the
// envelope's sums and the autocorrelation would then differ in their last bits from the desktop's.
#if defined(__clang__)
#pragma clang fp contract(off)
#endif

namespace onedrop::dsp {

namespace {

constexpr int kAnalysisSeconds = 60;
constexpr int kFrameMs = 10;

// Java Sound's 16-bit little-endian converter (JDK 21, AudioFloatConverter.AudioFloatConversion16SL),
// both ways, in single precision as there.
inline float toFloat(int16_t x) { return x > 0 ? x / 32767.0f : x / 32768.0f; }
inline int16_t toShort(float f) {
    // Java's (short) of a float: to int rounding toward zero, then the low 16 bits.
    const float scaled = f > 0 ? f * 32767 : f * 32768;
    return int16_t(uint16_t(uint32_t(int32_t(scaled))));
}

// Java Sound's channel mixer (AudioFloatFormatConverter.AudioFloatInputStreamChannelMixer): the
// first channel, plus the others one by one, times 1/channels, all in float.
inline int16_t monoSample(const int16_t* frame, int channels) {
    if (channels == 1) return frame[0];  // already the target format: Java passes it through
    float b = toFloat(frame[0]);
    for (int c = 1; c < channels; ++c) b += toFloat(frame[c]);
    b *= 1.0f / float(channels);
    return toShort(b);
}

// DoubleStream.average() (JDK 21): Kahan-compensated, as DoublePipeline and Collectors do it.
double javaAverage(const std::vector<double>& values) {
    double high = 0, low = 0;
    for (double v : values) {
        const double tmp = v - low;
        const double sum = high;
        const double velvel = sum + tmp;
        low = (velvel - sum) - tmp;
        high = velvel;
    }
    return (high - low) / double(values.size());
}

}  // namespace

double detectBpm16(const int16_t* samples, int64_t frames, int channels, int sampleRate) {
    if (channels < 1 || frames <= 0) return -1.0;
    // As the Java: the rate is a float there, and these are its casts.
    const float rate = float(sampleRate);
    const int samplesPerFrame = int(double(rate * kFrameMs) / 1000.0);
    const int maxSamples = int(rate * kAnalysisSeconds);
    if (samplesPerFrame <= 0) return -1.0;

    // 1. RMS energy of each 10 ms. The Java reads 10 ms at a time and checks its 60 s after
    // each read; the last read of a shorter song can be shorter.
    std::vector<double> energy;
    int64_t pos = 0;
    int64_t totalSamples = 0;
    while (pos < frames && totalSamples < maxSamples) {
        const int n = int(std::min<int64_t>(samplesPerFrame, frames - pos));
        double sumSquares = 0;
        for (int i = 0; i < n; ++i) {
            const double normalized = monoSample(samples + (pos + i) * channels, channels) / 32768.0;
            sumSquares += normalized * normalized;
        }
        energy.push_back(std::sqrt(sumSquares / n));
        totalSamples += n;
        pos += n;
    }
    if (energy.size() < 100) return -1.0;

    // 2. Autocorrelation of the envelope. 60-180 BPM is a period of 33-100 frames; the range is
    // widened to catch harmonics, which the folding below brings back.
    const int framesPerMs = 1000 / kFrameMs;
    int lagMin = int(60.0 / 180 * framesPerMs * 1000 / 1000);
    int lagMax = int(60.0 / 60 * framesPerMs * 1000 / 1000);
    lagMin = std::max(10, lagMin / 2);
    const int n = int(energy.size());
    lagMax = std::min(n / 2, lagMax * 2);

    const double mean = javaAverage(energy);
    std::vector<double> e(energy.size());
    for (size_t i = 0; i < energy.size(); ++i) e[i] = energy[i] - mean;

    double bestCorr = -1;
    int bestLag = lagMin;
    for (int lag = lagMin; lag <= lagMax; ++lag) {
        double corr = 0;
        for (int i = 0; i < n - lag; ++i) corr += e[i] * e[i + lag];
        corr /= (n - lag);
        if (corr > bestCorr) {
            bestCorr = corr;
            bestLag = lag;
        }
    }

    // 3. Lag to BPM, folded into 60-180, rounded to 0.1 (Math.round: floor(x + 0.5), exact here).
    const double periodMs = bestLag * kFrameMs;
    double bpm = 60000.0 / periodMs;
    while (bpm < 60) bpm *= 2;
    while (bpm > 180) bpm /= 2;
    return std::floor(bpm * 10.0 + 0.5) / 10.0;
}

double detectBpm(const float* samples, int64_t frames, int channels, int sampleRate) {
    if (channels < 1 || frames <= 0) return -1.0;
    // Only the first minute is read: quantize just what's needed (plus the frame the Java may
    // read past it).
    const int64_t needed = std::min<int64_t>(frames, int64_t(sampleRate) * (kAnalysisSeconds + 1));
    std::vector<int16_t> pcm(size_t(needed) * channels);
    for (size_t i = 0; i < pcm.size(); ++i) {
        // ffmpeg (libswresample): av_clip_int16(lrintf(x * (1 << 15))).
        const long v = std::lrintf(samples[i] * 32768.0f);
        pcm[i] = int16_t(std::clamp<long>(v, -32768, 32767));
    }
    return detectBpm16(pcm.data(), needed, channels, sampleRate);
}

}  // namespace onedrop::dsp
