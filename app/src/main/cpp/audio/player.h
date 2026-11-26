#pragma once

#include <oboe/Oboe.h>

#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include "audio/frame_ring.h"
#include "audio/stem_file.h"
#include "signalsmith-stretch/signalsmith-stretch.h"

namespace onedrop::audio {

struct StemSpec {
    std::string opusPath;
    std::string pcmPath;  // cache file for the decoded audio
    bool pitched = true;  // transposed with the others (not the drums)
    bool formants = false;  // keep its formants when transposed (vocals)
};

// The stem player. Same behavior as the desktop's (OneDropMusic/client/src/audio/, docs/player.md):
// one Signalsmith Stretch voice per stem, tempo on all, transposition on all but the drums,
// formant compensation on the vocals, fades on pause and jumps, an A-B loop.
//
// A render thread runs ahead of the output: it renders blocks into a ring buffer that the audio
// callback only copies from. Signalsmith works in bursts (on the Galaxy A56, the worst 191-frame
// callback took 9x its budget when it rendered in the callback), the ring absorbs them.
//
// The playhead comes from what was rendered: each block records the input position heard at its
// first frame (the stretch's input and output latencies taken out); the frame being heard comes
// from the stream's timestamp.
//
// Threads: the controls (play, seek...) and position() are called from Kotlin; renderLoop() runs on
// its own thread; onAudioReady() on the audio thread.
class Player : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    Player();
    ~Player() override;

    // Decodes the stems that aren't in the cache yet (in parallel), then starts the output. Blocks:
    // call it off the UI thread. Returns an error message, or "".
    std::string open(const std::vector<StemSpec>& stems);

    double duration() const { return double(totalFrames_) / kSampleRate; }
    std::vector<float> peaks(int stem) const;
    int stemCount() const { return int(voices_.size()); }

    void play();
    void pause();
    void seek(double seconds);
    void setRate(double rate);
    void setSemitones(double semitones);
    void setLoop(bool enabled, double fromSeconds, double toSeconds);
    void setStemGain(int stem, float gain);
    void setStemMuted(int stem, bool muted);
    void setStemSolo(int stem, bool solo);

    double position();  // seconds of the song being heard now
    bool playing();
    std::string stats();

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    static constexpr int kBlock = 512;          // frames rendered at a time (10.7 ms)
    static constexpr int kRingFrames = 32768;   // 680 ms: room for Bluetooth's large bursts
    // How far the render thread runs ahead: 85 ms, or 3 of the output's bursts if that's more
    // (Bluetooth asks for audio in much larger, less regular pieces than the speaker).
    static constexpr int kMinAheadFrames = 4096;
    std::atomic<int> aheadFrames_{kMinAheadFrames};
    // A safety limiter at the very end: four stems summed (or stretched, which can overshoot)
    // never go past this; it does nothing below it. Clipping on the way to the earbuds crackles.
    static constexpr float kCeiling = 0.95f;
    float limiterGain_ = 1.0f;
    std::atomic<int> lastUnderrun_{0};  // frames missing in the last underrun (for the log)
    int loggedUnderruns_ = 0;
    static constexpr float kTonalityHz = 8000;  // as the desktop (signalsmith.ts)
    static constexpr double kFadeOut = 0.050, kFadeIn = 0.020;  // seconds, as the desktop
    static constexpr int kLoopCrossfade = 240;  // 5 ms blend into the loop's start, no click at B

    struct Controls {
        bool playing = false;
        double rate = 1;
        double semitones = 0;
        bool loop = false;
        double loopA = 0, loopB = 0;  // frames
        std::vector<float> gain;
        std::vector<char> muted, solo;
        uint64_t seekSerial = 0;
        double seekTo = 0;  // frames
    };

    struct Voice {
        StemFile file;
        signalsmith::stretch::SignalsmithStretch<float> stretch{42};  // fixed seed: the same sound each time
        bool pitched = true, formants = false;
        float gain = 1;  // as applied (ramps towards the target)
        std::vector<float> in[kChannels], out[kChannels], direct[kChannels];
    };

    struct Block {
        int64_t outFrame = 0;
        double inPos = 0;  // input frame heard at outFrame
        double rate = 0;   // input frames per output frame (0: still)
        bool loop = false;
        double loopA = 0, loopB = 0;
    };

    enum class Pending { None, Pause, Seek };

    void renderLoop();
    void renderBlock();
    void start(double at, const Controls& c);  // from `at`: directly, or outputSeek every voice there
    void primeStretch(double at, const Controls& c);  // outputSeek every voice to `at`; fed_ follows
    void stretchBlock(Voice& v, const Controls& c);  // kBlock frames from fed_ into v.out
    // At the original tempo and key the stems play as they are: Signalsmith isn't transparent even
    // then (it always goes through its spectral processing), so it only runs when something changed.
    static bool untouched(const Controls& c) { return c.rate == 1.0 && c.semitones == 0.0; }
    void readInput(const Voice& v, int64_t start, int count, const Controls& c, float* left, float* right) const;
    void applySemitones(double semitones);
    double latencyInFrames(double rate) const;
    double wrap(double pos, const Controls& c) const;
    float targetGain(int i, const Controls& c) const;
    bool openStream();
    void record(const Block& b);

    std::vector<std::unique_ptr<Voice>> voices_;
    int64_t totalFrames_ = 0;

    std::mutex controlsMutex_;
    Controls controls_;

    // Render thread only.
    bool active_ = false;  // the voices are producing sound (playing, or fading out)
    Pending pending_ = Pending::None;
    double pendingSeekTo_ = 0;
    uint64_t appliedSeek_ = 0;
    double fed_ = 0;        // next input frame to feed (in direct mode: the next one played)
    bool wrapped_ = false;  // fed_ went from B back to A less than a latency ago
    bool direct_ = false;   // playing the stems as they are (no Signalsmith)
    double master_ = 0;     // fade gain
    double fadeTarget_ = 0;
    double fadeStep_ = 0;   // per frame
    double rate_ = 1, semitones_ = 0;
    int64_t outFrame_ = 0;  // frames rendered so far
    std::vector<float> mix_ = std::vector<float>(size_t(kBlock) * kChannels);
    // Render cost of the blocks that played (silent ones cost nothing).
    double maxBlockMs_ = 0, busyMs_ = 0;
    int64_t blocks_ = 0;

    // Shared.
    std::atomic<double> stillAt_{0};  // position while nothing plays (seconds)
    std::atomic<bool> sounding_{false};
    std::mutex blocksMutex_;
    std::vector<Block> blocks_ring_ = std::vector<Block>(256);
    int64_t blocksWritten_ = 0;

    FrameRing ring_{kRingFrames};
    std::shared_ptr<oboe::AudioStream> stream_;
    std::mutex streamMutex_;
    std::atomic<bool> restartStream_{false};
    std::atomic<int64_t> cbStreamFrame_{0};    // stream frames written before the last callback
    std::atomic<int64_t> cbRenderedFrame_{0};  // rendered frames handed over before it
    std::atomic<int> underruns_{0};

    std::atomic<bool> running_{false};
    std::thread renderThread_;
};

}  // namespace onedrop::audio
