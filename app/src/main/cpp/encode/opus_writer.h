#pragma once

#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

struct OpusEncoder;

namespace onedrop::encode {

struct OpusSettings {
    int bitrate = 192000;  // bits per second, VBR (unconstrained, as opusenc)
    int complexity = 10;   // libopus's default and best
    // Written in the header for information only (decoders output 48 kHz): the rate the audio
    // had before it was resampled to 48 kHz, 44100 for stems.
    int originalRate = 44100;
    std::vector<std::string> tags;  // "KEY=value" comments for OpusTags
};

// Writes one stem as an Ogg Opus file (RFC 7845): 48 kHz float input, 20 ms frames.
//
// The decoded file is exactly as long as the input and aligned with it: the header's pre-skip is
// the encoder's lookahead (what a decoder drops at the start), the input is padded with silence
// until the encoder has given out all of it, and the last page's granule position stops the
// decoder at the input's last sample (end trimming). opusfile (the player's decoder) honors both.
//
// The file is written as "<path>.part" and renamed when finish() succeeds: a stem cut short by a
// crash or a full disk never looks complete.
class OpusWriter {
public:
    OpusWriter() = default;
    OpusWriter(const OpusWriter&) = delete;
    OpusWriter& operator=(const OpusWriter&) = delete;
    ~OpusWriter();  // without finish(): abandons the file (removes the .part)

    std::string open(const std::string& path, int channels = 2, const OpusSettings& settings = {});
    // Interleaved floats at 48 kHz.
    std::string write(const float* samples, int64_t frames);
    std::string finish();

    int preSkip() const { return preSkip_; }
    int64_t framesIn() const { return framesIn_; }

private:
    static constexpr int kFrame = 960;  // 20 ms at 48 kHz

    std::string encodeFrame(const float* frame);
    std::string flushPending(bool last);
    std::string writePages(bool flush);
    void abandon();

    OpusEncoder* encoder_ = nullptr;
    struct Ogg;
    Ogg* ogg_ = nullptr;
    FILE* file_ = nullptr;
    std::string path_, partPath_;
    int channels_ = 2;
    int preSkip_ = 0;
    int64_t framesIn_ = 0;      // input frames received
    int64_t encoded_ = 0;       // frames encoded so far (input and padding)
    int64_t packetNo_ = 0;
    std::vector<float> frame_;  // the input not yet encoded (less than one frame)
    int filled_ = 0;
    std::vector<unsigned char> pending_;  // the last packet, held until we know whether it ends the stream
    bool hasPending_ = false;
};

}  // namespace onedrop::encode
