#include "encode/opus_writer.h"

#include <ogg/ogg.h>
#include <opus.h>

#include <algorithm>
#include <cstring>
#include <random>

namespace onedrop::encode {

namespace {

void putLe16(std::vector<unsigned char>& b, unsigned v) {
    b.push_back(v & 0xff);
    b.push_back((v >> 8) & 0xff);
}
void putLe32(std::vector<unsigned char>& b, uint32_t v) {
    for (int i = 0; i < 4; ++i) b.push_back((v >> (8 * i)) & 0xff);
}
void putBytes(std::vector<unsigned char>& b, const std::string& s) { b.insert(b.end(), s.begin(), s.end()); }

}  // namespace

struct OpusWriter::Ogg {
    ogg_stream_state stream{};
    int64_t pendingGranule = 0;
};

OpusWriter::~OpusWriter() { abandon(); }

void OpusWriter::abandon() {
    if (encoder_) opus_encoder_destroy(encoder_);
    encoder_ = nullptr;
    if (ogg_) {
        ogg_stream_clear(&ogg_->stream);
        delete ogg_;
        ogg_ = nullptr;
    }
    if (file_) {
        fclose(file_);
        file_ = nullptr;
        remove(partPath_.c_str());
    }
}

std::string OpusWriter::open(const std::string& path, int channels, const OpusSettings& settings) {
    abandon();
    if (channels != 1 && channels != 2) return "Opus files here are mono or stereo";
    path_ = path;
    partPath_ = path + ".part";
    channels_ = channels;
    framesIn_ = encoded_ = packetNo_ = 0;
    filled_ = 0;
    hasPending_ = false;
    frame_.assign(size_t(kFrame) * channels, 0.f);

    int error = 0;
    encoder_ = opus_encoder_create(48000, channels, OPUS_APPLICATION_AUDIO, &error);
    if (!encoder_) return std::string("can't start the Opus encoder: ") + opus_strerror(error);
    opus_encoder_ctl(encoder_, OPUS_SET_BITRATE(settings.bitrate));
    opus_encoder_ctl(encoder_, OPUS_SET_VBR(1));
    opus_encoder_ctl(encoder_, OPUS_SET_VBR_CONSTRAINT(0));
    opus_encoder_ctl(encoder_, OPUS_SET_COMPLEXITY(settings.complexity));
    opus_encoder_ctl(encoder_, OPUS_SET_SIGNAL(OPUS_SIGNAL_MUSIC));
    opus_int32 lookahead = 0;
    opus_encoder_ctl(encoder_, OPUS_GET_LOOKAHEAD(&lookahead));
    preSkip_ = int(lookahead);

    file_ = fopen(partPath_.c_str(), "wb");
    if (!file_) {
        abandon();
        return "can't write " + partPath_;
    }
    ogg_ = new Ogg;
    ogg_stream_init(&ogg_->stream, int(std::random_device{}() & 0x7fffffff));

    // OpusHead (RFC 7845 5.1): version 1, channel mapping family 0 (mono or stereo).
    std::vector<unsigned char> head;
    putBytes(head, "OpusHead");
    head.push_back(1);
    head.push_back(static_cast<unsigned char>(channels));
    putLe16(head, unsigned(preSkip_));
    putLe32(head, uint32_t(settings.originalRate));
    putLe16(head, 0);  // output gain
    head.push_back(0);
    // OpusTags (5.2).
    std::vector<unsigned char> tags;
    putBytes(tags, "OpusTags");
    const std::string vendor = opus_get_version_string();
    putLe32(tags, uint32_t(vendor.size()));
    putBytes(tags, vendor);
    putLe32(tags, uint32_t(settings.tags.size()));
    for (const auto& t : settings.tags) {
        putLe32(tags, uint32_t(t.size()));
        putBytes(tags, t);
    }
    // Each header on its own page, and the audio from a new page (5: "MUST").
    for (auto* packet : {&head, &tags}) {
        ogg_packet p{};
        p.packet = packet->data();
        p.bytes = long(packet->size());
        p.b_o_s = packetNo_ == 0;
        p.granulepos = 0;
        p.packetno = packetNo_++;
        ogg_stream_packetin(&ogg_->stream, &p);
        std::string e = writePages(true);
        if (!e.empty()) {
            abandon();
            return e;
        }
    }
    return "";
}

std::string OpusWriter::writePages(bool flush) {
    ogg_page page;
    while (flush ? ogg_stream_flush(&ogg_->stream, &page) : ogg_stream_pageout(&ogg_->stream, &page)) {
        if (fwrite(page.header, 1, size_t(page.header_len), file_) != size_t(page.header_len) ||
            fwrite(page.body, 1, size_t(page.body_len), file_) != size_t(page.body_len))
            return "can't write " + partPath_ + " (disk full?)";
    }
    return "";
}

// The packet before the newest one goes to the stream: only at the end do we know which one is
// last, and the last one carries the end-trimmed granule position.
std::string OpusWriter::flushPending(bool last) {
    if (!hasPending_) return "";
    ogg_packet p{};
    p.packet = pending_.data();
    p.bytes = long(pending_.size());
    p.e_o_s = last;
    // A packet's granule position counts every sample decoded through it, pre-skip included.
    p.granulepos = last ? framesIn_ + preSkip_ : ogg_->pendingGranule;
    p.packetno = packetNo_++;
    ogg_stream_packetin(&ogg_->stream, &p);
    hasPending_ = false;
    return writePages(last);
}

std::string OpusWriter::encodeFrame(const float* frame) {
    unsigned char packet[4000];  // 1275 bytes is the most a 20 ms frame takes
    const int n = opus_encode_float(encoder_, frame, kFrame, packet, sizeof packet);
    if (n < 0) return std::string("Opus encoding failed: ") + opus_strerror(n);
    encoded_ += kFrame;
    std::string e = flushPending(false);
    if (!e.empty()) return e;
    pending_.assign(packet, packet + n);
    ogg_->pendingGranule = encoded_;
    hasPending_ = true;
    return "";
}

std::string OpusWriter::write(const float* samples, int64_t frames) {
    if (!encoder_) return "the Opus file isn't open";
    framesIn_ += frames;
    while (frames > 0) {
        const int n = int(std::min<int64_t>(kFrame - filled_, frames));
        std::memcpy(frame_.data() + size_t(filled_) * channels_, samples, sizeof(float) * size_t(n) * channels_);
        filled_ += n;
        samples += size_t(n) * channels_;
        frames -= n;
        if (filled_ == kFrame) {
            filled_ = 0;
            std::string e = encodeFrame(frame_.data());
            if (!e.empty()) return e;
        }
    }
    return "";
}

std::string OpusWriter::finish() {
    if (!encoder_) return "the Opus file isn't open";
    // The decoder's output lags the input by the pre-skip: encode silence until it has given out
    // the input's last sample.
    const int64_t needed = framesIn_ + preSkip_;
    std::string e;
    if (filled_ > 0) {
        std::fill(frame_.begin() + size_t(filled_) * channels_, frame_.end(), 0.f);
        filled_ = 0;
        e = encodeFrame(frame_.data());
    }
    while (e.empty() && encoded_ < needed) {
        std::fill(frame_.begin(), frame_.end(), 0.f);
        e = encodeFrame(frame_.data());
    }
    if (e.empty()) e = flushPending(true);
    if (e.empty() && fflush(file_) != 0) e = "can't write " + partPath_;
    if (!e.empty()) {
        abandon();
        return e;
    }
    const bool closed = fclose(file_) == 0;
    file_ = nullptr;
    abandon();
    if (!closed) {
        remove(partPath_.c_str());
        return "can't write " + partPath_;
    }
    if (rename(partPath_.c_str(), path_.c_str()) != 0) return "can't rename " + partPath_;
    return "";
}

}  // namespace onedrop::encode
