#pragma once

// The desktop metronome's three click sounds (OneDropMusic/client/src/hooks/useMetronome.ts, made
// there with Tone.js synths), synthesized once into short mono buffers:
//  - classic: Tone.MembraneSynth, a sine falling one octave onto its note in 8 ms, 1 ms attack, a
//    60 ms decay; accent C5, beat C6, subdivision G6;
//  - woodblock: Tone.NoiseSynth, white noise through a band-pass at 1100 Hz (Q 1.2), 25 ms decay;
//  - beep: Tone.Synth with a square wave (band-limited here), 40 ms decay; accent A5, else A6.
// Loudness as the desktop's velocities: accent 1, beat 0.6, subdivision 0.35.

#include <cmath>
#include <cstdint>
#include <vector>

namespace onedrop::audio::sounds {

enum Kind { kAccent = 0, kBeat = 1, kSub = 2 };

inline float velocity(int kind) { return kind == kAccent ? 1.0f : kind == kBeat ? 0.6f : 0.35f; }

// Scales so the loudest sample is `peak`.
inline void normalize(std::vector<float>& s, float peak) {
    float max = 0;
    for (float v : s) max = std::fmax(max, std::fabs(v));
    if (max > 0)
        for (float& v : s) v *= peak / max;
}

// 1 ms linear attack, then exponential decay with time constant `tau`; the last 10 ms fade to 0.
inline float envelope(int i, int n, int sampleRate, double tau) {
    double t = double(i) / sampleRate;
    double a = t < 0.001 ? t / 0.001 : std::exp(-(t - 0.001) / tau);
    double tail = double(n - i) / (0.010 * sampleRate);
    return float(a * std::fmin(1.0, tail));
}

inline std::vector<float> classic(int sampleRate, double note, float peak) {
    const int n = int(0.12 * sampleRate);
    std::vector<float> s(size_t(n), 0.f);
    double phase = 0;
    for (int i = 0; i < n; ++i) {
        double t = double(i) / sampleRate;
        double f = note * std::pow(2.0, std::fmax(0.0, 1.0 - t / 0.008));  // one octave down in 8 ms
        phase += 2 * M_PI * f / sampleRate;
        s[size_t(i)] = float(std::sin(phase)) * envelope(i, n, sampleRate, 0.014);
    }
    normalize(s, peak);
    return s;
}

inline std::vector<float> woodblock(int sampleRate, float peak) {
    const int n = int(0.06 * sampleRate);
    std::vector<float> s(size_t(n), 0.f);
    // Band-pass (RBJ cookbook, 0 dB peak) at 1100 Hz, Q 1.2.
    const double w0 = 2 * M_PI * 1100 / sampleRate, alpha = std::sin(w0) / (2 * 1.2), a0 = 1 + alpha;
    const double b0 = alpha / a0, b2 = -alpha / a0, a1 = -2 * std::cos(w0) / a0, a2 = (1 - alpha) / a0;
    double x1 = 0, x2 = 0, y1 = 0, y2 = 0;
    uint32_t seed = 0x2545F491;  // the same click every time
    for (int i = 0; i < n; ++i) {
        seed = seed * 1664525u + 1013904223u;
        double x = (double(seed >> 8) / double(1 << 24)) * 2 - 1;
        double y = b0 * x + b2 * x2 - a1 * y1 - a2 * y2;
        x2 = x1, x1 = x, y2 = y1, y1 = y;
        s[size_t(i)] = float(y) * envelope(i, n, sampleRate, 0.006);
    }
    normalize(s, peak);
    return s;
}

inline std::vector<float> beep(int sampleRate, double note, float peak) {
    const int n = int(0.07 * sampleRate);
    std::vector<float> s(size_t(n), 0.f);
    const double nyquist = sampleRate / 2.0;
    for (int i = 0; i < n; ++i) {
        double t = double(i) / sampleRate, v = 0;
        for (int h = 1; h * note < nyquist * 0.9; h += 2) v += std::sin(2 * M_PI * h * note * t) / h;  // square
        s[size_t(i)] = float(v) * envelope(i, n, sampleRate, 0.010);
    }
    normalize(s, peak);
    return s;
}

// sound: 0 classic, 1 woodblock, 2 beep.
inline std::vector<float> click(int sound, int kind, int sampleRate) {
    const float v = velocity(kind);
    switch (sound) {
        case 1: return woodblock(sampleRate, 0.9f * v);
        case 2: return beep(sampleRate, kind == kAccent ? 880.0 : 1760.0, 0.5f * v);  // a square sounds louder
        default: return classic(sampleRate, kind == kAccent ? 523.25 : kind == kBeat ? 1046.50 : 1567.98, 0.9f * v);
    }
}

}  // namespace onedrop::audio::sounds
