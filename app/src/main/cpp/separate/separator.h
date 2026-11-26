#pragma once

#include <atomic>
#include <cstdint>
#include <functional>
#include <memory>
#include <string>
#include <vector>

#include <onnxruntime_cxx_api.h>

#include "separate/spectrogram.h"

namespace onedrop::separate {

// The whole htdemucs separation on the phone, as tools/demucs/reference.py (the spec it follows
// step by step, and what tools/separate/ compares it with): normalization by the song's mono
// mean and deviation, segments of 7.8 s every 90 % with triangular cross-fades, the spectrogram,
// the model in two ONNX Runtime sessions (tools/demucs/split.py: ONNX Runtime's buffer reuse
// stays inside a part, 1.25 GB peak instead of 2.1), the inverse spectrogram plus the time branch.
//
// ONNX Runtime as measured best on the Galaxy A56 (README, "Phase 0 result"): CPU provider, all
// graph optimizations, no CPU arena, no memory pattern, one global pool of the fast cores shared
// by both sessions (separate/ort_env.h), part 0's outputs handed to part 1 as they are.
class Separator {
public:
    // Called with stems as they become final, in order and without gaps: `frames` frames from song
    // frame `first`, stems[s] interleaved stereo (L R L R ...) at 44100 Hz, s in the model's order
    // (drums, bass, other, vocals). The buffers are reused after the call. Return "" to go on, or
    // an error message to stop the separation with it.
    using Sink = std::function<std::string(int64_t first, int64_t frames, const float* const stems[kSources])>;
    // Segments done, out of `total`, after each segment.
    using Progress = std::function<void(int done, int total)>;

    struct Timing {
        double model = 0;        // seconds in ONNX Runtime
        double spectrogram = 0;  // seconds in the STFT, its inverse and the blending
    };

    Separator();
    ~Separator();

    // Loads both parts into `env`, which must have a global thread pool (makeOrtEnv(): the app
    // makes one for all its models) and outlive this. `workers`: threads for the spectrogram work
    // between the model's runs, best the size of env's pool. Returns "" or an error message.
    std::string load(Ort::Env& env, const std::string& part0Path, const std::string& part1Path, int workers);
    // The same from the models' bytes in memory, e.g. uncompressed APK assets mapped with
    // AAsset_getBuffer: no copy to disk. The bytes can go once this returns.
    struct ModelBytes {
        const void* data;
        size_t size;
    };
    std::string load(Ort::Env& env, ModelBytes part0, ModelBytes part1, int workers);
    void unload();  // frees the models (~0.2 GB)

    // stereo: interleaved L R L R at 44100 Hz, `frames` frames. Blocks until done; `cancel` is
    // checked between segments ("cancelled" is returned then). Returns "" or an error message.
    std::string run(const float* stereo, int64_t frames, const Sink& sink, const Progress& progress = {},
                    const std::atomic<bool>* cancel = nullptr);

    // One segment through the model only (inputs and outputs as the model's tensors): for tests.
    // mix (1, 2, kSegment), mag (1, 4, kBins, kFrames) -> spec (1, 4, 4, kBins, kFrames) and
    // wave (1, 4, 2, kSegment).
    std::string runModel(const float* mix, const float* mag, std::vector<float>& spec, std::vector<float>& wave);

    const Timing& timing() const { return timing_; }

    static int segmentCount(int64_t frames);

private:
    struct Part;
    std::string loadWith(int workers, const std::function<Ort::Session(int, const Ort::SessionOptions&)>& make);
    std::string model(const float* mix, const float* mag, const std::function<void(const float* spec, const float* wave)>& use);

    std::vector<std::unique_ptr<Part>> parts_;
    int workers_ = 1;
    Timing timing_;
};

}  // namespace onedrop::separate
