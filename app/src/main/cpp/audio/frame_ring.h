#pragma once

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <vector>

namespace onedrop::audio {

// Interleaved stereo float frames from one writer (the render thread) to one
// reader (the audio callback), without locks: the callback must never wait.
class FrameRing {
public:
    explicit FrameRing(int capacityFrames) : buffer_(size_t(capacityFrames) * 2), capacity_(capacityFrames) {}

    int capacity() const { return capacity_; }
    int available() const { return int(write_.load(std::memory_order_acquire) - read_.load(std::memory_order_acquire)); }
    int space() const { return capacity_ - available(); }

    // Writer side. Returns the frames written (all of them if there's room).
    int write(const float* frames, int count) {
        const int64_t w = write_.load(std::memory_order_relaxed);
        count = std::min(count, capacity_ - int(w - read_.load(std::memory_order_acquire)));
        for (int i = 0; i < count; ++i) {
            size_t at = size_t((w + i) % capacity_) * 2;
            buffer_[at] = frames[2 * i];
            buffer_[at + 1] = frames[2 * i + 1];
        }
        write_.store(w + count, std::memory_order_release);
        return count;
    }

    // Reader side. Returns the frames read.
    int read(float* frames, int count) {
        const int64_t r = read_.load(std::memory_order_relaxed);
        count = std::min(count, int(write_.load(std::memory_order_acquire) - r));
        for (int i = 0; i < count; ++i) {
            size_t at = size_t((r + i) % capacity_) * 2;
            frames[2 * i] = buffer_[at];
            frames[2 * i + 1] = buffer_[at + 1];
        }
        read_.store(r + count, std::memory_order_release);
        return count;
    }

    int64_t totalRead() const { return read_.load(std::memory_order_acquire); }

private:
    std::vector<float> buffer_;
    const int capacity_;
    std::atomic<int64_t> write_{0};
    std::atomic<int64_t> read_{0};
};

}  // namespace onedrop::audio
