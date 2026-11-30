#pragma once

#include <oboe/Oboe.h>

#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

namespace onedrop::audio {

// The desktop's metronome (OneDropMusic/client/src/hooks/useMetronome.ts): its own clock, not tied
// to the song (no beat tracking yet), on its own audio output, so it works with or without a song
// playing. Ticks at bpm x subdivision; each main beat has a level (silent, normal, accent); the
// clicks are the desktop's three Tone.js sounds, synthesized once (metronome_sounds.h).
//
// Controls from any thread; the clicks are scheduled on the audio thread to the sample. Lives as
// long as the process (Kotlin's Metronome object): never destroyed while the output may call back.
class Metronome : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    static constexpr int kMaxBeats = 12;
    static constexpr double kMinBpm = 30, kMaxBpm = 300;  // the desktop's range

    Metronome();
    ~Metronome() override;

    // Starts on a downbeat, at once; false if there's no audio output.
    bool start();
    void stop();
    bool running() const { return wanted_.load(); }

    void setBpm(double bpm);
    void setBeats(int beatsPerBar);   // the bar starts again (as the desktop)
    void setSubdivision(int n);       // 1 quarter, 2 eighths, 3 triplets, 4 sixteenths; the bar starts again
    void setLevel(int beat, int level);  // 0 silent, 1 normal, 2 accent
    void setSound(int sound);         // 0 classic, 1 woodblock, 2 beep
    void setVolume(float volume);     // 0..1

    // The main beat being heard now (0-based, the output's latency taken into account), -1 if none.
    int heardBeat();

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* stream, void* audioData, int32_t numFrames) override;
    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;

private:
    struct Voice {
        const float* data = nullptr;
        int length = 0;
        int pos = 0;
        float gain = 0;
    };
    struct BeatMark {
        std::atomic<int64_t> frame {0};
        std::atomic<int> beat {0};
    };

    bool openStreamLocked();
    void tick(int64_t frame);

    std::mutex streamMutex_;
    std::shared_ptr<oboe::AudioStream> stream_;
    std::atomic<bool> wanted_ {false};
    int sampleRate_ = 0;
    // [sound][0 accent, 1 normal, 2 subdivision], mono; rebuilt only with no stream running.
    std::array<std::array<std::vector<float>, 3>, 3> clicks_;

    std::atomic<double> bpm_ {120};
    std::atomic<int> beats_ {4};
    std::atomic<int> subdivision_ {1};
    std::array<std::atomic<int>, kMaxBeats> levels_ {};
    std::atomic<int> sound_ {0};
    std::atomic<float> volume_ {0.5f};
    std::atomic<int> restartBar_ {0};

    // Audio thread only.
    int seenRestart_ = 0;
    int64_t tick_ = 0;
    double framesToTick_ = 0;
    double interval_ = 0;  // frames between ticks, as last used
    std::array<Voice, 4> voices_ {};
    size_t nextVoice_ = 0;

    // Main beats as scheduled (the stream's frame, beat), for heardBeat(): written by the audio
    // thread, emptied when a stream opens (its frames count from 0).
    static constexpr int kMarks = 32;
    std::array<BeatMark, kMarks> marks_ {};
    std::atomic<int64_t> marksWritten_ {0};
};

}  // namespace onedrop::audio
