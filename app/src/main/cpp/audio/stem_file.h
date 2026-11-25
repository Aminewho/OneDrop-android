#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace onedrop::audio {

constexpr int kSampleRate = 48000;  // what Opus decodes to, and most phones' native rate
constexpr int kChannels = 2;

// One stem, decoded once from its Ogg Opus file into a cache file of 16-bit
// stereo PCM (interleaved, 48 kHz), then memory-mapped: the audio lives on
// disk and in the page cache, not in the app's heap (4 stems of a 5-minute
// song are 230 MB as 16-bit, twice that as floats).
class StemFile {
public:
    StemFile() = default;
    StemFile(const StemFile&) = delete;
    StemFile& operator=(const StemFile&) = delete;
    ~StemFile();

    // Decodes `opusPath` into `pcmPath` unless that file is already there
    // (decoded into "<pcmPath>.part" first, renamed when complete), maps it and
    // computes the waveform. Returns an error message, or "" on success.
    std::string open(const std::string& opusPath, const std::string& pcmPath, int peakCount);

    int64_t frames() const { return frames_; }
    const int16_t* data() const { return data_; }  // L R L R ...
    // min/max pairs of the mono signal, `peakCount` of them, in [-1, 1].
    const std::vector<float>& peaks() const { return peaks_; }
    bool decodedNow() const { return decodedNow_; }

private:
    std::string decode(const std::string& opusPath, const std::string& pcmPath);
    void computePeaks(int count);

    void* map_ = nullptr;
    size_t mapSize_ = 0;
    const int16_t* data_ = nullptr;
    int64_t frames_ = 0;
    std::vector<float> peaks_;
    bool decodedNow_ = false;
};

}  // namespace onedrop::audio
