#include "audio/tempo_stream.h"

#include <algorithm>
#include <cmath>

namespace onedrop::audio {

TempoStream::TempoStream(int channels, int sampleRate, double speed)
    : channels_(channels), speed_(speed), in_(size_t(channels)), out_(size_t(channels)) {
    stretch_.presetDefault(channels, float(sampleRate));
    seekLength_ = stretch_.outputSeekLength(float(speed));
}

void TempoStream::queue(const int16_t* interleaved, int frames) {
    if (ended_ || frames <= 0) return;
    for (int c = 0; c < channels_; ++c) {
        auto& ch = in_[size_t(c)];
        const size_t at = ch.size();
        ch.resize(at + size_t(frames));
        for (int i = 0; i < frames; ++i) ch[at + size_t(i)] = interleaved[i * channels_ + c] / 32768.0f;
    }
    queued_ += frames;
    pump(false);
}

void TempoStream::end() {
    if (ended_) return;
    ended_ = true;
    pump(true);
}

int64_t TempoStream::outputBefore(int64_t consumed) const {
    return std::max<int64_t>(0, int64_t(std::floor(double(consumed - seekLength_) / speed_)));
}

void TempoStream::ensureOut(int frames) {
    for (auto& ch : out_) {
        if (int(ch.size()) < frames) ch.resize(size_t(frames));
    }
}

void TempoStream::pump(bool final) {
    size_t available = in_[0].size() - inRead_;
    float* ins[2] = {};
    float* outs[2] = {};
    if (!primed_) {
        if (int(available) < seekLength_ && !final) return;
        if (int(available) < seekLength_) {  // a stream shorter than the priming: silence after it
            for (auto& ch : in_) ch.resize(inRead_ + size_t(seekLength_), 0.0f);
            available = size_t(seekLength_);
        }
        for (int c = 0; c < channels_; ++c) ins[c] = in_[size_t(c)].data() + inRead_;
        stretch_.outputSeek(ins, seekLength_);
        inRead_ += size_t(seekLength_);
        consumed_ = seekLength_;
        available -= size_t(seekLength_);
        primed_ = true;
    }
    while (available >= size_t(kChunk) || (final && available > 0)) {
        const int n = int(std::min(available, size_t(kChunk)));
        const int m = int(outputBefore(consumed_ + n) - outputBefore(consumed_));
        ensureOut(std::max(m, 1));
        for (int c = 0; c < channels_; ++c) {
            ins[c] = in_[size_t(c)].data() + inRead_;
            outs[c] = out_[size_t(c)].data();
        }
        stretch_.process(ins, n, outs, m);
        emit(m);
        inRead_ += size_t(n);
        consumed_ += n;
        produced_ += m;
        available -= size_t(n);
    }
    // Drop what was read, now and then (not on every call: it moves the whole buffer).
    if (inRead_ > (1u << 16)) {
        for (auto& ch : in_) ch.erase(ch.begin(), ch.begin() + std::ptrdiff_t(inRead_));
        inRead_ = 0;
    }
    if (final) {
        const int rest = int(std::llround(double(queued_) / speed_) - produced_);
        if (rest > 0) {
            ensureOut(rest);
            for (int c = 0; c < channels_; ++c) outs[c] = out_[size_t(c)].data();
            stretch_.flush(outs, rest, float(speed_));
            emit(rest);
            produced_ += rest;
        }
    }
}

void TempoStream::emit(int frames) {
    if (fifoRead_ > 0 && fifoRead_ == fifo_.size()) {
        fifo_.clear();
        fifoRead_ = 0;
    }
    const size_t at = fifo_.size();
    fifo_.resize(at + size_t(frames) * size_t(channels_));
    for (int i = 0; i < frames; ++i) {
        for (int c = 0; c < channels_; ++c) {
            // The stretch can overshoot a little on loud masters: clipped here rather than wrapped.
            const float s = std::clamp(out_[size_t(c)][size_t(i)], -1.0f, 1.0f);
            fifo_[at + size_t(i * channels_ + c)] = int16_t(std::lrint(s * 32767.0f));
        }
    }
}

int TempoStream::read(int16_t* interleaved, int maxFrames) {
    const int frames = std::min(maxFrames, pending());
    const size_t samples = size_t(frames) * size_t(channels_);
    std::copy_n(fifo_.begin() + std::ptrdiff_t(fifoRead_), samples, interleaved);
    fifoRead_ += samples;
    if (fifoRead_ == fifo_.size()) {
        fifo_.clear();
        fifoRead_ = 0;
    } else if (fifoRead_ > (1u << 16)) {
        fifo_.erase(fifo_.begin(), fifo_.begin() + std::ptrdiff_t(fifoRead_));
        fifoRead_ = 0;
    }
    return frames;
}

}  // namespace onedrop::audio
