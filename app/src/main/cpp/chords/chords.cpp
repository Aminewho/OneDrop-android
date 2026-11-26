#include "chords/chords.h"

#include <chrono>

#include <onnxruntime_cxx_api.h>

#include "chords/cqt.h"

namespace onedrop::chords {
namespace {

double seconds(std::chrono::steady_clock::time_point since) {
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - since).count();
}

}  // namespace

ChordNetwork::ChordNetwork() = default;
ChordNetwork::~ChordNetwork() = default;

std::string ChordNetwork::load(Ort::Env& env, const std::string& modelPath) {
    unload();
    try {
        Ort::SessionOptions options;
        options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
        // As the separation (README, "Phase 0 result"): no arena (it keeps freed blocks, which
        // raises the peak), no memory pattern (planned for one input size; ours changes per song).
        options.DisableCpuMemArena();
        options.DisableMemPattern();
        options.DisablePerSessionThreads();
        session_ = std::make_unique<Ort::Session>(env, modelPath.c_str(), options);
    } catch (const std::exception& e) {
        session_.reset();
        return std::string("can't load the chord model: ") + e.what();
    }
    return "";
}

void ChordNetwork::unload() { session_.reset(); }

std::string ChordNetwork::run(const float* cqt, size_t frames, std::vector<float>& probs) {
    if (!session_) return "the chord model isn't loaded";
    if (frames == 0) {
        probs.clear();
        return "";
    }
    try {
        Ort::MemoryInfo cpu = Ort::MemoryInfo::CreateCpu(OrtDeviceAllocator, OrtMemTypeDefault);
        const int64_t shape[2] = {int64_t(frames), kBins};
        Ort::Value input = Ort::Value::CreateTensor<float>(cpu, const_cast<float*>(cqt), frames * kBins, shape, 2);
        const char* inputNames[] = {"cqt"};
        const char* outputNames[] = {"probs"};
        std::vector<Ort::Value> out = session_->Run(Ort::RunOptions{nullptr}, inputNames, &input, 1, outputNames, 1);
        const auto info = out[0].GetTensorTypeAndShapeInfo();
        const std::vector<int64_t> dims = info.GetShape();
        if (dims.size() != 2 || dims[0] != int64_t(frames) || dims[1] != kOutputs) return "the chord model gave an unexpected shape";
        const float* p = out[0].GetTensorData<float>();
        probs.assign(p, p + frames * kOutputs);
    } catch (const std::exception& e) {
        return std::string("chord model: ") + e.what();
    }
    return "";
}

std::string recognizeChords(ChordNetwork& network, const float* mono22050, size_t n, std::vector<Chord>& chords,
                            Timing* timing, const std::atomic<bool>* cancel) {
    chords.clear();
    Timing t;
    auto cancelled = [&] { return cancel && cancel->load(); };
    if (n < size_t(kHop)) return "";  // under a frame: no chords

    auto start = std::chrono::steady_clock::now();
    const double tuning = estimateTuning(mono22050, n);
    t.tuning = seconds(start);
    if (cancelled()) return "cancelled";

    start = std::chrono::steady_clock::now();
    size_t frames = 0;
    std::vector<float> cqt = hybridCqt(mono22050, n, tuning, frames);
    t.cqt = seconds(start);
    if (cancelled()) return "cancelled";

    start = std::chrono::steady_clock::now();
    std::vector<float> probs;
    if (std::string error = network.run(cqt.data(), frames, probs); !error.empty()) return error;
    t.network = seconds(start);
    std::vector<float>().swap(cqt);
    if (cancelled()) return "cancelled";

    start = std::chrono::steady_clock::now();
    chords = chordSegments(decodeChords(probs.data(), frames));
    t.decode = seconds(start);
    if (timing) *timing = t;
    return "";
}

}  // namespace onedrop::chords
