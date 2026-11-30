#include "audio/metronome.h"

#include <android/log.h>

#include <algorithm>
#include <ctime>

#include "audio/metronome_sounds.h"

#define LOG_TAG "OneDropMetronome"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace onedrop::audio {

Metronome::Metronome() {
    for (int i = 0; i < kMaxBeats; ++i) levels_[size_t(i)] = i == 0 ? 2 : 1;  // the desktop's default: accent on 1
}

Metronome::~Metronome() { stop(); }

bool Metronome::start() {
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (stream_) return true;
    wanted_ = true;
    if (!openStreamLocked()) {
        wanted_ = false;
        return false;
    }
    return true;
}

void Metronome::stop() {
    std::shared_ptr<oboe::AudioStream> stream;
    {
        std::lock_guard<std::mutex> lock(streamMutex_);
        wanted_ = false;
        stream = std::move(stream_);
    }
    // Outside the lock: a disconnection's callback may be waiting for it.
    if (stream) {
        stream->stop();
        stream->close();
    }
}

// The output is only open while the metronome runs (an open output keeps the audio path awake).
bool Metronome::openStreamLocked() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)  // a click when the button is pressed
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(2)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    std::shared_ptr<oboe::AudioStream> stream;
    if (auto result = builder.openStream(stream); result != oboe::Result::OK) {
        LOGW("can't open the output: %s", oboe::convertToText(result));
        return false;
    }
    const int rate = stream->getSampleRate();
    if (rate != sampleRate_) {
        for (int sound = 0; sound < 3; ++sound)
            for (int kind = 0; kind < 3; ++kind) clicks_[size_t(sound)][size_t(kind)] = sounds::click(sound, kind, rate);
        sampleRate_ = rate;
    }
    // No callback runs yet: the audio thread's state starts over, on a downbeat, at once.
    seenRestart_ = restartBar_.load();
    tick_ = 0;
    framesToTick_ = 0;
    interval_ = 0;
    voices_ = {};
    marksWritten_ = 0;
    stream_ = stream;
    if (auto result = stream->requestStart(); result != oboe::Result::OK) {
        LOGW("can't start the output: %s", oboe::convertToText(result));
        stream_.reset();
        stream->close();
        return false;
    }
    LOGI("output: %d Hz, %d frames per burst, buffer %d", rate, stream->getFramesPerBurst(), stream->getBufferSizeInFrames());
    return true;
}

void Metronome::onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) {
    // Headphones unplugged, Bluetooth connected...: the output is gone; open the new one.
    LOGW("output closed: %s", oboe::convertToText(error));
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (!wanted_ || stream_.get() != stream) return;
    stream_.reset();
    if (!openStreamLocked()) wanted_ = false;
}

oboe::DataCallbackResult Metronome::onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) {
    auto* out = static_cast<float*>(audioData);
    const int channels = stream->getChannelCount();
    const int64_t first = stream->getFramesWritten();
    if (int r = restartBar_.load(std::memory_order_relaxed); r != seenRestart_) {
        seenRestart_ = r;
        tick_ = 0;
    }
    const double interval = double(stream->getSampleRate()) * 60.0 /
                            (bpm_.load(std::memory_order_relaxed) * std::clamp(subdivision_.load(std::memory_order_relaxed), 1, 4));
    if (interval_ > 0 && interval != interval_) framesToTick_ *= interval / interval_;  // a new tempo, now
    interval_ = interval;
    const float volume = volume_.load(std::memory_order_relaxed);
    for (int i = 0; i < numFrames; ++i) {
        if (framesToTick_ <= 0) {
            tick(first + i);
            framesToTick_ += interval;
        }
        framesToTick_ -= 1;
        float v = 0;
        for (auto& voice : voices_) {
            if (voice.pos < voice.length) v += voice.data[voice.pos++] * voice.gain;
        }
        v *= volume;
        for (int c = 0; c < channels; ++c) out[i * channels + c] = v;
    }
    return oboe::DataCallbackResult::Continue;
}

// The desktop's tick: main beats click at their level; the subdivisions between them click softly,
// unless their beat is silent.
void Metronome::tick(int64_t frame) {
    const int sub = std::clamp(subdivision_.load(std::memory_order_relaxed), 1, 4);
    const int beats = std::clamp(beats_.load(std::memory_order_relaxed), 1, kMaxBeats);
    const bool main = tick_ % sub == 0;
    const int beat = int((tick_ / sub) % beats);
    const int level = levels_[size_t(beat)].load(std::memory_order_relaxed);
    ++tick_;
    if (main) {
        const int64_t n = marksWritten_.load(std::memory_order_relaxed);
        auto& mark = marks_[size_t(n % kMarks)];
        mark.frame.store(frame, std::memory_order_relaxed);
        mark.beat.store(beat, std::memory_order_relaxed);
        marksWritten_.store(n + 1, std::memory_order_release);
    }
    if (level == 0) return;
    const int kind = !main ? sounds::kSub : level == 2 ? sounds::kAccent : sounds::kBeat;
    const auto& click = clicks_[size_t(std::clamp(sound_.load(std::memory_order_relaxed), 0, 2))][size_t(kind)];
    voices_[nextVoice_++ % voices_.size()] = Voice {click.data(), int(click.size()), 0, 1.0f};
}

int Metronome::heardBeat() {
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (!stream_) return -1;
    double heard;
    auto ts = stream_->getTimestamp(CLOCK_MONOTONIC);
    if (ts) {
        timespec now {};
        clock_gettime(CLOCK_MONOTONIC, &now);
        const int64_t nowNs = int64_t(now.tv_sec) * 1000000000 + now.tv_nsec;
        heard = double(ts.value().position) + double(nowNs - ts.value().timestamp) * sampleRate_ / 1e9;
    } else {
        heard = double(stream_->getFramesWritten()) - stream_->getBufferSizeInFrames();
    }
    const int64_t n = marksWritten_.load(std::memory_order_acquire);
    for (int64_t i = n - 1; i >= std::max<int64_t>(0, n - kMarks); --i) {
        const auto& mark = marks_[size_t(i % kMarks)];
        if (double(mark.frame.load(std::memory_order_relaxed)) <= heard) return mark.beat.load(std::memory_order_relaxed);
    }
    return -1;
}

void Metronome::setBpm(double bpm) { bpm_ = std::clamp(bpm, kMinBpm, kMaxBpm); }

void Metronome::setBeats(int beatsPerBar) {
    beats_ = std::clamp(beatsPerBar, 1, kMaxBeats);
    restartBar_.fetch_add(1);
}

void Metronome::setSubdivision(int n) {
    subdivision_ = std::clamp(n, 1, 4);
    restartBar_.fetch_add(1);  // as the desktop: no half-bar out of phase
}

void Metronome::setLevel(int beat, int level) {
    if (beat >= 0 && beat < kMaxBeats) levels_[size_t(beat)] = std::clamp(level, 0, 2);
}

void Metronome::setSound(int sound) { sound_ = std::clamp(sound, 0, 2); }

void Metronome::setVolume(float volume) { volume_ = std::clamp(volume, 0.f, 1.f); }

}  // namespace onedrop::audio
