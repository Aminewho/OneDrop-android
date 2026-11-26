#include "dsp/resampler.h"

#include <samplerate.h>

#include <algorithm>
#include <cmath>
#include <thread>

namespace onedrop::dsp {

namespace {
constexpr long kChunk = 16384;  // input frames per libsamplerate call
}

Resampler::~Resampler() {
    if (state_) src_delete(state_);
}

int64_t Resampler::outputFrames(int64_t inFrames, int inRate, int outRate) {
    return (inFrames * outRate + inRate - 1) / inRate;
}

std::string Resampler::init(int channels, int inRate, int outRate, ResampleQuality quality) {
    if (state_) state_ = src_delete(state_);
    in_ = out_ = 0;
    if (channels < 1 || inRate <= 0 || outRate <= 0) return "bad resampler settings";
    channels_ = channels;
    inRate_ = inRate;
    outRate_ = outRate;
    ratio_ = double(outRate) / inRate;
    const int type = quality == ResampleQuality::Best     ? SRC_SINC_BEST_QUALITY
                     : quality == ResampleQuality::Medium ? SRC_SINC_MEDIUM_QUALITY
                                                          : SRC_SINC_FASTEST;
    int error = 0;
    state_ = src_new(type, channels, &error);
    if (!state_) return std::string("can't start the resampler: ") + src_strerror(error);
    buffer_.resize(size_t(std::ceil(kChunk * ratio_) + 256) * channels);
    return "";
}

std::string Resampler::process(const float* in, int64_t frames, bool last, std::vector<float>& out) {
    if (!state_) return "the resampler isn't initialized";
    const long capacity = long(buffer_.size() / channels_);
    const int64_t target = last ? outputFrames(in_ + frames, inRate_, outRate_) : INT64_MAX;
    int64_t pos = 0;
    for (int guard = 0;; ++guard) {
        SRC_DATA d{};
        const long n = long(std::min<int64_t>(kChunk, frames - pos));
        d.data_in = in + pos * channels_;
        d.input_frames = n;
        d.data_out = buffer_.data();
        d.output_frames = capacity;
        d.end_of_input = last && pos + n == frames;
        d.src_ratio = ratio_;
        if (int error = src_process(state_, &d)) return std::string("resampling failed: ") + src_strerror(error);
        pos += d.input_frames_used;
        const int64_t keep = std::min<int64_t>(d.output_frames_gen, std::max<int64_t>(0, target - out_));
        out.insert(out.end(), buffer_.begin(), buffer_.begin() + keep * channels_);
        out_ += keep;
        if (pos >= frames) {
            if (!last) break;
            // Flushing: libsamplerate wants calls with end_of_input until it gives nothing more.
            if (d.output_frames_gen == 0 || out_ >= target) break;
        }
        if (d.input_frames_used == 0 && d.output_frames_gen == 0 && guard > 4) return "the resampler is stuck";
    }
    in_ += frames;
    if (last && out_ < target) {  // the converter's tail came up short by a frame or so: silence
        out.resize(out.size() + size_t(target - out_) * channels_, 0.f);
        out_ = target;
    }
    return "";
}

std::string resample(const float* in, int64_t frames, int channels, int inRate, int outRate, std::vector<float>& out,
                     ResampleQuality quality) {
    Resampler r;
    std::string error = r.init(channels, inRate, outRate, quality);
    if (!error.empty()) return error;
    out.clear();
    out.reserve(size_t(Resampler::outputFrames(frames, inRate, outRate)) * channels);
    return r.process(in, frames, true, out);
}

std::string resampleParallel(const float* in, int64_t frames, int channels, int inRate, int outRate,
                             std::vector<float>& out, ResampleQuality quality) {
    const int64_t outFrames = Resampler::outputFrames(frames, inRate, outRate);
    out.assign(size_t(outFrames) * channels, 0.f);
    std::vector<std::string> errors(channels);
    std::vector<std::thread> threads;
    for (int c = 0; c < channels; ++c) {
        threads.emplace_back([&, c] {
            // Each thread takes its channel out of the interleaved input a piece at a time and
            // writes its output in place: no whole-song copies.
            constexpr int64_t kPiece = 65536;
            Resampler r;
            std::string e = r.init(1, inRate, outRate, quality);
            std::vector<float> piece(kPiece), got;
            int64_t written = 0;
            for (int64_t pos = 0; e.empty();) {
                const int64_t n = std::min(kPiece, frames - pos);
                for (int64_t i = 0; i < n; ++i) piece[i] = in[(pos + i) * channels + c];
                pos += n;
                got.clear();
                e = r.process(piece.data(), n, pos >= frames, got);
                for (size_t k = 0; k < got.size() && written < outFrames; ++k) out[size_t(written++) * channels + c] = got[k];
                if (pos >= frames) break;
            }
            errors[c] = e;
        });
    }
    for (auto& t : threads) t.join();
    for (const auto& e : errors)
        if (!e.empty()) return e;
    return "";
}

std::string resampleToMono(const float* stereo, int64_t frames, int inRate, int outRate, std::vector<float>& out,
                           ResampleQuality quality) {
    Resampler r;
    std::string error = r.init(1, inRate, outRate, quality);
    if (!error.empty()) return error;
    out.clear();
    out.reserve(size_t(Resampler::outputFrames(frames, inRate, outRate)));
    // In pieces, so the mono copy never holds the whole song.
    constexpr int64_t kPiece = 65536;
    std::vector<float> mono(kPiece);
    for (int64_t pos = 0;;) {
        const int64_t n = std::min(kPiece, frames - pos);
        for (int64_t i = 0; i < n; ++i) mono[i] = (stereo[2 * (pos + i)] + stereo[2 * (pos + i) + 1]) * 0.5f;
        pos += n;
        error = r.process(mono.data(), n, pos >= frames, out);
        if (!error.empty() || pos >= frames) return error;
    }
}

}  // namespace onedrop::dsp
