#include "audio/player.h"

#include <android/log.h>
#include <sys/resource.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <ctime>

#define LOG_TAG "OneDropPlayer"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace onedrop::audio {

using Clock = std::chrono::steady_clock;

Player::Player() = default;

Player::~Player() {
    running_ = false;
    if (renderThread_.joinable()) renderThread_.join();
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (stream_) {
        stream_->stop();
        stream_->close();
    }
}

std::string Player::open(const std::vector<StemSpec>& stems) {
    if (!voices_.empty()) return "already open";
    for (const auto& spec : stems) {
        auto v = std::make_unique<Voice>();
        v->pitched = spec.pitched;
        v->formants = spec.formants;
        voices_.push_back(std::move(v));
    }

    // Decode (or just map) the stems in parallel.
    constexpr int kPeaks = 1200;  // as the desktop's waveform
    std::vector<std::string> errors(stems.size());
    std::vector<std::thread> threads;
    auto start = Clock::now();
    for (size_t i = 0; i < stems.size(); ++i) {
        threads.emplace_back([&, i] { errors[i] = voices_[i]->file.open(stems[i].opusPath, stems[i].pcmPath, kPeaks); });
    }
    for (auto& t : threads) t.join();
    for (const auto& e : errors) {
        if (!e.empty()) return e;
    }
    int decoded = 0;
    for (auto& v : voices_) {
        totalFrames_ = std::max(totalFrames_, v->file.frames());
        decoded += v->file.decodedNow();
    }
    LOGI("%zu stems, %.1f s, %d decoded now, ready in %.2f s", voices_.size(), duration(), decoded,
         std::chrono::duration<double>(Clock::now() - start).count());

    for (auto& v : voices_) {
        v->stretch.presetDefault(kChannels, float(kSampleRate));
        v->stretch.setFormantBase(0);  // 0: the library follows the voice's pitch itself (as the desktop)
        for (auto& b : v->out) b.resize(kBlock);
    }
    {
        std::lock_guard<std::mutex> lock(controlsMutex_);
        controls_.gain.assign(voices_.size(), 0.8f);  // the desktop's starting volume
        controls_.muted.assign(voices_.size(), 0);
        controls_.solo.assign(voices_.size(), 0);
    }
    for (auto& v : voices_) v->gain = 0.8f;

    if (!openStream()) return "can't open the audio output";
    running_ = true;
    renderThread_ = std::thread([this] { renderLoop(); });
    return "";
}

bool Player::openStream() {
    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::None)
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(kChannels)
        ->setSampleRate(kSampleRate)
        ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    std::shared_ptr<oboe::AudioStream> stream;
    auto result = builder.openStream(stream);
    if (result != oboe::Result::OK) {
        LOGW("can't open the output: %s", oboe::convertToText(result));
        return false;
    }
    std::lock_guard<std::mutex> lock(streamMutex_);
    stream_ = stream;
    cbStreamFrame_ = 0;
    cbRenderedFrame_ = ring_.totalRead();
    aheadFrames_ = std::min(kRingFrames - 2 * kBlock, std::max(kMinAheadFrames, 3 * stream_->getFramesPerBurst()));
    stream_->requestStart();
    LOGI("output: %d Hz, %d frames per burst, buffer %d, rendering %d frames ahead", stream_->getSampleRate(),
         stream_->getFramesPerBurst(), stream_->getBufferSizeInFrames(), aheadFrames_.load());
    return true;
}

void Player::onErrorAfterClose(oboe::AudioStream*, oboe::Result error) {
    // Headphones unplugged, Bluetooth connected...: the stream is gone; the render thread opens a new one.
    LOGW("output closed: %s", oboe::convertToText(error));
    restartStream_ = true;
}

oboe::DataCallbackResult Player::onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) {
    cbStreamFrame_.store(stream->getFramesWritten(), std::memory_order_relaxed);
    cbRenderedFrame_.store(ring_.totalRead(), std::memory_order_relaxed);
    auto* out = static_cast<float*>(audioData);
    int got = ring_.read(out, numFrames);
    if (got < numFrames) {
        std::fill(out + size_t(got) * kChannels, out + size_t(numFrames) * kChannels, 0.f);
        if (sounding_.load(std::memory_order_relaxed)) {
            lastUnderrun_.store(numFrames - got, std::memory_order_relaxed);
            underruns_.fetch_add(1, std::memory_order_relaxed);
        }
    }
    return oboe::DataCallbackResult::Continue;
}

// ---- Controls (Kotlin's threads) ----

void Player::play() {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    controls_.playing = true;
}

void Player::pause() {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    controls_.playing = false;
}

void Player::seek(double seconds) {
    double frames = std::clamp(seconds * kSampleRate, 0.0, double(totalFrames_));
    std::lock_guard<std::mutex> lock(controlsMutex_);
    controls_.seekTo = frames;
    controls_.seekSerial++;
    if (!controls_.playing) stillAt_ = frames / kSampleRate;
}

void Player::setRate(double rate) {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    controls_.rate = std::clamp(rate, 0.25, 2.0);
}

void Player::setSemitones(double semitones) {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    controls_.semitones = std::clamp(semitones, -12.0, 12.0);
}

void Player::setLoop(bool enabled, double fromSeconds, double toSeconds) {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    double a = std::clamp(fromSeconds * kSampleRate, 0.0, double(totalFrames_));
    double b = std::clamp(toSeconds * kSampleRate, 0.0, double(totalFrames_));
    // A loop shorter than the crossfade (or reversed) can't play.
    controls_.loop = enabled && b - a > 4 * kLoopCrossfade && a >= kLoopCrossfade;
    controls_.loopA = a;
    controls_.loopB = b;
}

void Player::setStemGain(int stem, float gain) {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    if (stem >= 0 && stem < int(controls_.gain.size())) controls_.gain[stem] = std::clamp(gain, 0.f, 1.f);
}

void Player::setStemMuted(int stem, bool muted) {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    if (stem >= 0 && stem < int(controls_.muted.size())) controls_.muted[stem] = muted;
}

void Player::setStemSolo(int stem, bool solo) {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    if (stem >= 0 && stem < int(controls_.solo.size())) controls_.solo[stem] = solo;
}

bool Player::playing() {
    std::lock_guard<std::mutex> lock(controlsMutex_);
    return controls_.playing;
}

std::vector<float> Player::peaks(int stem) const {
    if (stem < 0 || stem >= int(voices_.size())) return {};
    return voices_[stem]->file.peaks();
}

// ---- The clock ----

double Player::position() {
    if (!sounding_.load()) return stillAt_.load();

    // The rendered frame being heard: from the stream's timestamp if it has one, else from what
    // the callback took, minus the buffer.
    double heard;
    int64_t cbStream = cbStreamFrame_.load(), cbRendered = cbRenderedFrame_.load();
    {
        std::lock_guard<std::mutex> lock(streamMutex_);
        if (!stream_) return stillAt_.load();
        auto ts = stream_->getTimestamp(CLOCK_MONOTONIC);
        if (ts) {
            timespec now {};
            clock_gettime(CLOCK_MONOTONIC, &now);
            int64_t nowNs = int64_t(now.tv_sec) * 1000000000 + now.tv_nsec;
            double presented = double(ts.value().position) + double(nowNs - ts.value().timestamp) * kSampleRate / 1e9;
            heard = double(cbRendered) + (presented - double(cbStream));
        } else {
            heard = double(cbRendered) - stream_->getBufferSizeInFrames();
        }
    }

    Block b;
    {
        std::lock_guard<std::mutex> lock(blocksMutex_);
        if (blocksWritten_ == 0) return stillAt_.load();
        int64_t oldest = std::max<int64_t>(0, blocksWritten_ - int64_t(blocks_ring_.size()));
        int64_t i = blocksWritten_ - 1;
        while (i > oldest && blocks_ring_[size_t(i % int64_t(blocks_ring_.size()))].outFrame > heard) --i;
        b = blocks_ring_[size_t(i % int64_t(blocks_ring_.size()))];
    }
    double pos = b.inPos + std::max(0.0, heard - double(b.outFrame)) * b.rate;
    if (b.loop) {
        double len = b.loopB - b.loopA;
        while (pos >= b.loopB) pos -= len;
    }
    return std::clamp(pos, 0.0, double(totalFrames_)) / kSampleRate;
}

void Player::record(const Block& b) {
    std::lock_guard<std::mutex> lock(blocksMutex_);
    blocks_ring_[size_t(blocksWritten_ % int64_t(blocks_ring_.size()))] = b;
    blocksWritten_++;
}

// Input frames between the one being fed and the one being heard.
double Player::latencyInFrames(double rate) const {
    const auto& s = voices_[0]->stretch;
    return s.inputLatency() + rate * s.outputLatency();
}

double Player::wrap(double pos, const Controls& c) const {
    if (!c.loop) return pos;
    double len = c.loopB - c.loopA;
    while (pos >= c.loopB) pos -= len;
    return pos;
}

// ---- Render thread ----

void Player::renderLoop() {
    setpriority(PRIO_PROCESS, 0, -16);  // ANDROID_PRIORITY_AUDIO; ignored if not allowed
    while (running_) {
        if (restartStream_.exchange(false)) {
            {
                std::lock_guard<std::mutex> lock(streamMutex_);
                stream_.reset();
            }
            openStream();
        }
        if (const int u = underruns_.load(); u != loggedUnderruns_) {
            LOGW("underrun %d: the output wanted %d frames more than were ready (%d ahead)", u, lastUnderrun_.load(),
                 aheadFrames_.load());
            loggedUnderruns_ = u;
        }
        if (ring_.available() < aheadFrames_.load() && ring_.space() >= kBlock) {
            auto t = Clock::now();
            renderBlock();
            if (active_) {
                double ms = std::chrono::duration<double, std::milli>(Clock::now() - t).count();
                maxBlockMs_ = std::max(maxBlockMs_, ms);
                busyMs_ += ms;
                blocks_++;
            }
        } else {
            std::this_thread::sleep_for(std::chrono::milliseconds(2));
        }
    }
}

float Player::targetGain(int i, const Controls& c) const {
    bool anySolo = std::any_of(c.solo.begin(), c.solo.end(), [](char s) { return s != 0; });
    if (c.muted[i] || (anySolo && !c.solo[i])) return 0;
    return c.gain[i];
}

void Player::applySemitones(double semitones) {
    for (auto& v : voices_) {
        double st = v->pitched ? semitones : 0;
        v->stretch.setTransposeSemitones(float(st), kTonalityHz / kSampleRate);
        // Vocals keep their formants once transposed, so a transposed voice still sounds natural.
        v->stretch.setFormantSemitones(0, v->formants && st != 0);
    }
    semitones_ = semitones;
}

// Input samples [start, start + count) of a stem, looped from B back to A when the loop is on, as
// planar floats. Just before B, the audio is blended into what precedes A (5 ms), so the wrap
// doesn't click.
void Player::readInput(const Voice& v, int64_t start, int count, const Controls& c, float* left, float* right) const {
    const int16_t* data = v.file.data();
    const int64_t frames = v.file.frames();
    auto sample = [&](int64_t p, int ch) -> float {
        return (p >= 0 && p < frames) ? data[2 * p + ch] * (1.f / 32768.f) : 0.f;
    };
    const int64_t a = int64_t(c.loopA), b = int64_t(c.loopB), len = b - a;
    int64_t p = start;
    for (int k = 0; k < count; ++k, ++p) {
        if (c.loop && p >= b) p -= len * ((p - a) / len);
        if (c.loop && p >= b - kLoopCrossfade && p < b) {
            float t = float(p - (b - kLoopCrossfade)) / kLoopCrossfade;
            left[k] = (1 - t) * sample(p, 0) + t * sample(p - len, 0);
            right[k] = (1 - t) * sample(p, 1) + t * sample(p - len, 1);
        } else {
            left[k] = sample(p, 0);
            right[k] = sample(p, 1);
        }
    }
}

void Player::primeStretch(double at, const Controls& c) {
    int length = voices_[0]->stretch.outputSeekLength(float(rate_));
    for (auto& v : voices_) {
        for (auto& b : v->in) b.resize(std::max<size_t>(b.size(), size_t(length)));
        readInput(*v, int64_t(at), length, c, v->in[0].data(), v->in[1].data());
        float* in[kChannels] = {v->in[0].data(), v->in[1].data()};
        v->stretch.outputSeek(in, length);
    }
    fed_ = wrap(at + length, c);
    wrapped_ = c.loop && at + length >= c.loopB;
}

void Player::stretchBlock(Voice& v, const Controls& c) {
    const double fedEnd = fed_ + kBlock * rate_;
    const int64_t first = int64_t(std::floor(fed_));
    const int count = int(int64_t(std::floor(fedEnd)) - first);
    for (auto& b : v.in) {
        if (int(b.size()) < count) b.resize(size_t(count));
    }
    readInput(v, first, count, c, v.in[0].data(), v.in[1].data());
    float* in[kChannels] = {v.in[0].data(), v.in[1].data()};
    float* out[kChannels] = {v.out[0].data(), v.out[1].data()};
    v.stretch.process(in, count, out, kBlock);
}

void Player::start(double at, const Controls& c) {
    rate_ = c.rate;
    direct_ = untouched(c);
    if (direct_) {
        fed_ = wrap(at, c);
        wrapped_ = false;
    } else {
        primeStretch(at, c);
    }
    active_ = true;
    pending_ = Pending::None;
    master_ = 0;
    fadeTarget_ = 1;
    fadeStep_ = 1.0 / (kFadeIn * kSampleRate);
    sounding_ = true;
}

void Player::renderBlock() {
    Controls c;
    {
        std::lock_guard<std::mutex> lock(controlsMutex_);
        c = controls_;
    }
    if (c.semitones != semitones_) applySemitones(c.semitones);

    // What was asked since the last block.
    if (c.seekSerial != appliedSeek_) {
        appliedSeek_ = c.seekSerial;
        if (active_) {
            pending_ = Pending::Seek;
            pendingSeekTo_ = c.seekTo;
            fadeTarget_ = 0;
            fadeStep_ = 1.0 / (kFadeOut * kSampleRate);
        } else {
            stillAt_ = c.seekTo / kSampleRate;
        }
    }
    if (!c.playing && active_ && pending_ == Pending::None) {
        pending_ = Pending::Pause;
        fadeTarget_ = 0;
        fadeStep_ = 1.0 / (kFadeOut * kSampleRate);
    } else if (c.playing && active_ && pending_ == Pending::Pause) {
        pending_ = Pending::None;  // play again during the fade-out
        fadeTarget_ = 1;
        fadeStep_ = 1.0 / (kFadeIn * kSampleRate);
    } else if (c.playing && !active_) {
        double at = stillAt_.load() * kSampleRate;
        if (at >= double(totalFrames_) - kSampleRate * 0.05) at = 0;  // at the end: from the start
        start(c.loop && (at < c.loopA || at >= c.loopB) ? c.loopA : at, c);
    }

    std::fill(mix_.begin(), mix_.end(), 0.f);
    Block block;
    block.outFrame = outFrame_;
    if (!active_) {
        block.inPos = stillAt_.load() * kSampleRate;
        record(block);
        ring_.write(mix_.data(), kBlock);
        outFrame_ += kBlock;
        return;
    }

    rate_ = c.rate;
    const double latency = direct_ ? 0.0 : latencyInFrames(rate_);
    if (!c.loop || fed_ - c.loopA > latency) wrapped_ = false;
    // Right after a wrap, what's heard is still before B: the latency counted back from A.
    const double heardAtStart = [&] {
        double x = fed_ - latency;
        if (wrapped_ && x < c.loopA) x += c.loopB - c.loopA;
        return x;
    }();
    block.inPos = heardAtStart;
    block.rate = rate_;
    block.loop = c.loop;
    block.loopA = c.loopA;
    block.loopB = c.loopB;
    record(block);

    // Into or out of direct play: this block is rendered both ways, from the same position (the
    // one heard at its start), and crossfaded, so the switch neither clicks nor jumps.
    const bool wantDirect = untouched(c);
    const bool switching = wantDirect != direct_;
    double fedEnd;
    if (!switching && direct_) {
        for (auto& v : voices_) readInput(*v, int64_t(std::floor(fed_)), kBlock, c, v->out[0].data(), v->out[1].data());
        fedEnd = fed_ + kBlock;
    } else if (!switching) {
        for (auto& v : voices_) stretchBlock(*v, c);
        fedEnd = fed_ + kBlock * rate_;
    } else {
        for (auto& v : voices_) {
            for (auto& b : v->direct) b.resize(kBlock);
        }
        if (wantDirect) {  // stretched → direct, from what's heard now
            for (auto& v : voices_) stretchBlock(*v, c);
            for (auto& v : voices_) readInput(*v, int64_t(heardAtStart), kBlock, c, v->direct[0].data(), v->direct[1].data());
            fedEnd = heardAtStart + kBlock;
        } else {  // direct → stretched: prime the stretch where the direct play is
            for (auto& v : voices_) readInput(*v, int64_t(std::floor(fed_)), kBlock, c, v->direct[0].data(), v->direct[1].data());
            primeStretch(fed_, c);
            for (auto& v : voices_) stretchBlock(*v, c);
            fedEnd = fed_ + kBlock * rate_;
        }
        for (auto& v : voices_) {
            for (int ch = 0; ch < kChannels; ++ch) {
                float* to = wantDirect ? v->direct[ch].data() : v->out[ch].data();
                float* from = wantDirect ? v->out[ch].data() : v->direct[ch].data();
                for (int k = 0; k < kBlock; ++k) {
                    float t = float(k + 1) / kBlock;
                    v->out[ch][k] = (1 - t) * from[k] + t * to[k];
                }
            }
        }
        direct_ = wantDirect;
        if (direct_) wrapped_ = false;
    }

    for (size_t i = 0; i < voices_.size(); ++i) {
        Voice& v = *voices_[i];
        const float target = targetGain(int(i), c);
        const float step = (target - v.gain) / kBlock;
        for (int k = 0; k < kBlock; ++k) {
            float g = v.gain + step * (k + 1);
            mix_[2 * k] += g * v.out[0][k];
            mix_[2 * k + 1] += g * v.out[1][k];
        }
        v.gain = target;
    }
    for (int k = 0; k < kBlock; ++k) {
        if (master_ != fadeTarget_) {
            master_ = fadeTarget_ > master_ ? std::min(fadeTarget_, master_ + fadeStep_) : std::max(fadeTarget_, master_ - fadeStep_);
        }
        mix_[2 * k] *= float(master_);
        mix_[2 * k + 1] *= float(master_);
        // The limiter: down at once to keep a peak at the ceiling, back up over ~100 ms.
        const float peak = std::max(std::fabs(mix_[2 * k]), std::fabs(mix_[2 * k + 1]));
        const float needed = peak > kCeiling ? kCeiling / peak : 1.0f;
        limiterGain_ = needed < limiterGain_ ? needed : limiterGain_ + (1.0f - limiterGain_) * 0.0002f;
        mix_[2 * k] *= limiterGain_;
        mix_[2 * k + 1] *= limiterGain_;
    }
    if (c.loop && fedEnd >= c.loopB) wrapped_ = true;
    fed_ = wrap(fedEnd, c);
    ring_.write(mix_.data(), kBlock);
    outFrame_ += kBlock;

    const double heardAtEnd = heardAtStart + kBlock * rate_;
    if (master_ == 0 && pending_ != Pending::None) {
        if (pending_ == Pending::Seek) {
            double to = pendingSeekTo_;
            if (c.playing) {
                start(to, c);
            } else {
                active_ = false;
                stillAt_ = to / kSampleRate;
                sounding_ = false;
            }
        } else {
            active_ = false;
            stillAt_ = wrap(heardAtEnd, c) / kSampleRate;
            sounding_ = false;
        }
        pending_ = Pending::None;
    } else if (!c.loop && heardAtEnd >= double(totalFrames_)) {
        // The end: stop there; the next play starts over.
        active_ = false;
        stillAt_ = duration();
        sounding_ = false;
        std::lock_guard<std::mutex> lock(controlsMutex_);
        controls_.playing = false;
    }
}

std::string Player::stats() {
    char buf[512];
    std::lock_guard<std::mutex> lock(streamMutex_);
    double latencyMs = -1;
    int burst = 0, buffer = 0;
    if (stream_) {
        auto l = stream_->calculateLatencyMillis();
        if (l) latencyMs = l.value();
        burst = stream_->getFramesPerBurst();
        buffer = stream_->getBufferSizeInFrames();
    }
    const double blockMs = 1000.0 * kBlock / kSampleRate;
    const double average = blocks_ ? busyMs_ / double(blocks_) : 0.0;
    snprintf(buf, sizeof buf,
             "render: %.0f %% of one core (%.2f ms per %.1f ms block, worst %.1f ms, %lld blocks); underruns %d; "
             "output: burst %d, buffer %d frames, %d rendered ahead, latency %.0f ms",
             100 * average / blockMs, average, blockMs, maxBlockMs_, (long long)blocks_, underruns_.load(), burst, buffer,
             aheadFrames_.load(), latencyMs);
    return buf;
}

}  // namespace onedrop::audio
