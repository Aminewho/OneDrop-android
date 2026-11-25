// Phase 0 spike: can a phone play 4 stems through Signalsmith Stretch, at a
// changed tempo and key, without dropouts and at a reasonable CPU cost?
//
// Same settings as the desktop player (OneDropMusic/client/src/audio/
// signalsmith.ts, stemEngine.ts): default preset, tonality limit 8000 Hz, every
// stem transposed but the drums, formant compensation on the vocals.
// The stems are synthetic (the spike has no decoder yet): the stretch's cost
// doesn't depend on the content.

#include "bench/player_bench.h"

#include <oboe/Oboe.h>

#include <algorithm>
#include <cstdarg>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <memory>
#include <random>
#include <string>
#include <thread>
#include <vector>

#include "signalsmith-stretch/signalsmith-stretch.h"

namespace onedrop::bench {
namespace {

constexpr int kRate = 44100;
constexpr int kChannels = 2;
constexpr float kTonalityHz = 8000.f;

using Clock = std::chrono::steady_clock;

enum class Stem { Drums, Bass, Other, Vocals };
constexpr Stem kStems[] = {Stem::Drums, Stem::Bass, Stem::Other, Stem::Vocals};

// A few seconds of something stem-like, looped.
std::vector<std::vector<float>> synthesize(Stem stem, int seconds) {
    const int n = seconds * kRate;
    std::vector<std::vector<float>> out(kChannels, std::vector<float>(n));
    std::mt19937 rng(static_cast<unsigned>(stem) + 1);
    std::uniform_real_distribution<float> noise(-1.f, 1.f);
    const double twoPi = 2 * M_PI;
    for (int i = 0; i < n; ++i) {
        double t = double(i) / kRate;
        float v = 0;
        switch (stem) {
            case Stem::Drums: {
                double beat = std::fmod(t, 0.5);
                v = noise(rng) * float(std::exp(-beat * 30)) * 0.5f;
                break;
            }
            case Stem::Bass: {
                double f = (int(t) % 2) ? 55.0 : 73.4;
                v = float(0.4 * std::sin(twoPi * f * t) + 0.1 * std::sin(twoPi * 2 * f * t));
                break;
            }
            case Stem::Other: {
                for (double f : {261.6, 329.6, 392.0}) v += float(0.1 * std::sin(twoPi * f * t) + 0.03 * std::sin(twoPi * 3 * f * t));
                break;
            }
            case Stem::Vocals: {
                double f = 220 * (1 + 0.01 * std::sin(twoPi * 5 * t));
                for (int h = 1; h <= 8; ++h) v += float(0.15 / h * std::sin(twoPi * f * h * t));
                break;
            }
        }
        out[0][i] = v;
        out[1][i] = v * 0.9f;
    }
    return out;
}

struct Voice {
    Stem stem;
    signalsmith::stretch::SignalsmithStretch<float> stretch;
    std::vector<std::vector<float>> input;
    std::vector<std::vector<float>> output;
    size_t pos = 0;
    double inputDebt = 0;

    Voice(Stem s, int seconds, float semitones, int maxBlock) : stem(s), input(synthesize(s, seconds)) {
        stretch.presetDefault(kChannels, float(kRate));
        bool pitched = stem != Stem::Drums;
        stretch.setTransposeSemitones(pitched ? semitones : 0.f, kTonalityHz / kRate);
        stretch.setFormantSemitones(0.f, stem == Stem::Vocals && semitones != 0.f);
        stretch.setFormantBase(0.f);
        output.assign(kChannels, std::vector<float>(maxBlock));
    }

    // Produces `frames` output frames at playback rate `rate` into this->output.
    void render(int frames, float rate) {
        inputDebt += frames * double(rate);
        int inFrames = int(inputDebt);
        inputDebt -= inFrames;
        const size_t len = input[0].size();
        if (pos + inFrames > len) pos = 0;  // loop (a click, fine for a benchmark)
        const float* in[kChannels] = {input[0].data() + pos, input[1].data() + pos};
        float* out[kChannels] = {output[0].data(), output[1].data()};
        stretch.process(in, inFrames, out, frames);
        pos += inFrames;
    }
};

std::vector<std::unique_ptr<Voice>> makeVoices(int seconds, float semitones, int maxBlock) {
    std::vector<std::unique_ptr<Voice>> voices;
    for (Stem s : kStems) voices.push_back(std::make_unique<Voice>(s, seconds, semitones, maxBlock));
    return voices;
}

std::string format(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
std::string format(const char* fmt, ...) {
    char buf[1024];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof buf, fmt, args);
    va_end(args);
    return buf;
}

class LivePlayer : public oboe::AudioStreamDataCallback {
public:
    LivePlayer(float rate, float semitones) : rate_(rate), voices_(makeVoices(30, semitones, 8192)) {}

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream*, void* audioData, int32_t numFrames) override {
        auto start = Clock::now();
        auto* out = static_cast<float*>(audioData);
        std::fill(out, out + numFrames * kChannels, 0.f);
        int frames = std::min(numFrames, 8192);
        for (auto& v : voices_) {
            v->render(frames, rate_);
            for (int i = 0; i < frames; ++i) {
                out[i * 2] += 0.5f * v->output[0][i];
                out[i * 2 + 1] += 0.5f * v->output[1][i];
            }
        }
        double us = std::chrono::duration<double, std::micro>(Clock::now() - start).count();
        double budget = 1e6 * numFrames / sampleRate_;
        callbacks_++;
        busyUs_ += us;
        audioUs_ += budget;
        double load = us / budget;
        if (load > maxLoad_) maxLoad_ = load;
        if (load > 1.0) late_++;
        lastFrames_ = numFrames;
        return oboe::DataCallbackResult::Continue;
    }

    std::string run(double seconds) {
        oboe::AudioStreamBuilder builder;
        builder.setDirection(oboe::Direction::Output)
            ->setPerformanceMode(oboe::PerformanceMode::None)
            ->setSharingMode(oboe::SharingMode::Shared)
            ->setFormat(oboe::AudioFormat::Float)
            ->setChannelCount(kChannels)
            ->setSampleRate(kRate)
            ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
            ->setUsage(oboe::Usage::Media)
            ->setContentType(oboe::ContentType::Music)
            ->setDataCallback(this);
        std::shared_ptr<oboe::AudioStream> stream;
        auto result = builder.openStream(stream);
        if (result != oboe::Result::OK) return format("Oboe: can't open the stream: %s", oboe::convertToText(result));
        sampleRate_ = stream->getSampleRate();
        stream->requestStart();
        std::this_thread::sleep_for(std::chrono::duration<double>(seconds));
        auto xruns = stream->getXRunCount();
        auto latency = stream->calculateLatencyMillis();
        std::string report = format(
            "live %.0f s: %d callbacks of %d frames at %d Hz (device %s), buffer %d frames, latency %.0f ms\n"
            "  CPU in callback: average %.1f %% of the audio thread's time, worst callback %.0f %%, late callbacks %d\n"
            "  xruns (dropouts): %d",
            seconds, int(callbacks_), lastFrames_, sampleRate_,
            stream->getSampleRate() == kRate ? "44100" : "resampled",
            stream->getBufferSizeInFrames(), latency ? latency.value() : -1.0,
            100 * busyUs_ / std::max(audioUs_, 1.0), 100 * maxLoad_, late_,
            xruns ? xruns.value() : -1);
        stream->requestStop();
        stream->close();
        return report;
    }

private:
    float rate_;
    std::vector<std::unique_ptr<Voice>> voices_;
    int sampleRate_ = kRate;
    std::atomic<int> callbacks_{0};
    double busyUs_ = 0, audioUs_ = 0, maxLoad_ = 0;
    int late_ = 0, lastFrames_ = 0;
};

}  // namespace

std::string playerOffline(double seconds, float rate, float semitones) {
    constexpr int kBlock = 512;
    auto setupStart = Clock::now();
    auto voices = makeVoices(30, semitones, kBlock);
    double setup = std::chrono::duration<double>(Clock::now() - setupStart).count();
    const long total = long(seconds * kRate);
    auto start = Clock::now();
    volatile float sink = 0;  // keeps the output observable
    for (long done = 0; done < total; done += kBlock) {
        for (auto& v : voices) {
            v->render(kBlock, rate);
            sink = v->output[0][0];
        }
    }
    (void)sink;
    double wall = std::chrono::duration<double>(Clock::now() - start).count();
    return format(
        "offline: %.0f s of 4 voices at %.0f %% tempo, %+.0f semitones rendered in %.2f s = %.1f %% of one core "
        "(desktop WASM: 12 %%); setup %.2f s",
        seconds, rate * 100, semitones, wall, 100 * wall / seconds, setup);
}

std::string playerLive(double seconds, float rate, float semitones) {
    LivePlayer player(rate, semitones);
    return player.run(seconds);
}

}  // namespace onedrop::bench
