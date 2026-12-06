#pragma once

#include <cstdint>
#include <vector>

#include "signalsmith-stretch/signalsmith-stretch.h"

namespace onedrop::audio {

// A stream played slower or faster at the same pitch, with Signalsmith Stretch as the stem player:
// the video player's ExoPlayer runs it as an audio processor (video/Tempo.kt). 16-bit interleaved
// in, the same out, one speed for the stream's life (ExoPlayer makes a new one on a seek or a new
// speed).
//
// The stretch's latency is taken out: the first outputSeekLength() frames prime it (outputSeek),
// so output frame k is input frame k × speed from the start, which is what ExoPlayer's clock
// assumes (media time = time played × speed). At the end, the rest comes out (flush): the output
// has round(input / speed) frames, so the video stays in step with the sound.
class TempoStream {
public:
    TempoStream(int channels, int sampleRate, double speed);

    void queue(const int16_t* interleaved, int frames);
    void end();  // no more input: the rest of the output
    int pending() const { return int((fifo_.size() - fifoRead_) / size_t(channels_)); }
    int read(int16_t* interleaved, int maxFrames);  // frames written

private:
    static constexpr int kChunk = 1024;  // input frames per process() call

    void pump(bool final);
    void emit(int frames);  // out_ (per channel) → the output FIFO, as 16-bit
    int64_t outputBefore(int64_t consumed) const;  // output frames due once `consumed` were fed
    void ensureOut(int frames);

    const int channels_;
    const double speed_;
    signalsmith::stretch::SignalsmithStretch<float> stretch_{42};  // fixed seed: the same sound each time
    int seekLength_ = 0;
    std::vector<std::vector<float>> in_;   // per channel, unread from inRead_
    size_t inRead_ = 0;
    std::vector<std::vector<float>> out_;  // scratch, per channel
    std::vector<int16_t> fifo_;            // interleaved output not read yet, from fifoRead_
    size_t fifoRead_ = 0;
    bool primed_ = false;
    bool ended_ = false;
    int64_t queued_ = 0;    // input frames received
    int64_t consumed_ = 0;  // input frames given to the stretch (the priming included)
    int64_t produced_ = 0;  // output frames
};

}  // namespace onedrop::audio
