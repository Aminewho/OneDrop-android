#include "separate/separator.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <map>
#include <thread>

#include <onnxruntime_cxx_api.h>

namespace onedrop::separate {

namespace {

// Segments start every 90 % of a segment (overlap 0.1, the desktop's --overlap 0.1).
// reference.py: int((1 - overlap) * SEGMENT), computed the same way.
const int kStride = int((1 - 0.1) * kSegment);

// Demucs's cross-fade: a triangle over the segment, peak 1 (reference.py transition_weight()).
std::vector<double> transitionWeight() {
    const int half = kSegment / 2;
    std::vector<double> w(kSegment);
    for (int i = 0; i < half; ++i) w[i] = i + 1;
    for (int i = half; i < kSegment; ++i) w[i] = kSegment - i;
    const double peak = *std::max_element(w.begin(), w.end());
    for (double& v : w) v /= peak;
    return w;
}

double secondsSince(std::chrono::steady_clock::time_point t) {
    return std::chrono::duration<double>(std::chrono::steady_clock::now() - t).count();
}

// Runs job(j, worker) for j in [0, jobs) on `workers` threads (this one included), each worker
// taking every workers-th job. The spectrogram work is ~5 % of a segment on one core: spread over
// the fast cores (idle between the model's runs) it nearly vanishes.
template <class Job>
void parallelFor(int jobs, int workers, const Job& job) {
    workers = std::max(1, std::min(workers, jobs));
    std::vector<std::thread> threads;
    for (int w = 1; w < workers; ++w)
        threads.emplace_back([&, w] {
            for (int j = w; j < jobs; j += workers) job(j, w);
        });
    for (int j = 0; j < jobs; j += workers) job(j, 0);
    for (auto& t : threads) t.join();
}

}  // namespace

struct Separator::Part {
    Ort::Session session;
    std::vector<std::string> inputs, outputs;
    std::vector<const char*> inputNames, outputNames;

    explicit Part(Ort::Session s) : session(std::move(s)) {
        Ort::AllocatorWithDefaultOptions allocator;
        for (size_t i = 0; i < session.GetInputCount(); ++i)
            inputs.emplace_back(session.GetInputNameAllocated(i, allocator).get());
        for (size_t i = 0; i < session.GetOutputCount(); ++i)
            outputs.emplace_back(session.GetOutputNameAllocated(i, allocator).get());
        for (const auto& s : inputs) inputNames.push_back(s.c_str());
        for (const auto& s : outputs) outputNames.push_back(s.c_str());
    }
};

Separator::Separator() = default;
Separator::~Separator() { unload(); }

void Separator::unload() { parts_.clear(); }

int Separator::segmentCount(int64_t frames) { return int((frames + kStride - 1) / kStride); }

std::string Separator::load(Ort::Env& env, const std::string& part0Path, const std::string& part1Path, int workers) {
    return loadWith(workers, [&](int i, const Ort::SessionOptions& options) {
        // ORTCHAR_T: char here, wchar_t on Windows (where the PC tests of this code build).
        const std::string& path = i == 0 ? part0Path : part1Path;
        return Ort::Session(env, std::basic_string<ORTCHAR_T>(path.begin(), path.end()).c_str(), options);
    });
}

std::string Separator::load(Ort::Env& env, ModelBytes part0, ModelBytes part1, int workers) {
    return loadWith(workers, [&](int i, const Ort::SessionOptions& options) {
        const ModelBytes& m = i == 0 ? part0 : part1;
        return Ort::Session(env, m.data, m.size, options);
    });
}

std::string Separator::loadWith(int workers, const std::function<Ort::Session(int, const Ort::SessionOptions&)>& make) {
    unload();
    workers_ = std::max(1, workers);
    try {
        Ort::SessionOptions options;
        options.SetGraphOptimizationLevel(GraphOptimizationLevel::ORT_ENABLE_ALL);
        // The arena keeps freed blocks for reuse (more memory, no speed gained here), and the
        // memory pattern plans all buffers ahead: both raise the peak.
        options.DisableCpuMemArena();
        options.DisableMemPattern();
        options.DisablePerSessionThreads();  // both parts on the environment's one pool
        for (int i = 0; i < 2; ++i) parts_.push_back(std::make_unique<Part>(make(i, options)));
    } catch (const std::exception& e) {
        unload();
        return std::string("can't load the model: ") + e.what();
    }

    // Each part's inputs must come from the song (mix, mag) or an earlier part.
    std::vector<std::string> known = {"mix", "mag"};
    for (const auto& part : parts_) {
        for (const auto& name : part->inputs) {
            if (std::find(known.begin(), known.end(), name) == known.end()) {
                unload();
                return "the model's parts don't fit together: nothing makes " + name;
            }
        }
        known.insert(known.end(), part->outputs.begin(), part->outputs.end());
    }
    for (const char* name : {"spec", "wave"}) {
        const auto& last = parts_.back()->outputs;
        if (std::find(last.begin(), last.end(), name) == last.end()) {
            unload();
            return std::string("the model's last part has no output ") + name;
        }
    }
    return "";
}

// One segment through the parts. Values pass from part to part by name, each freed once no later
// part reads it; `use` sees spec and wave before they're freed.
std::string Separator::model(const float* mix, const float* mag,
                             const std::function<void(const float* spec, const float* wave)>& use) {
    if (parts_.empty()) return "the model isn't loaded";
    try {
        const OrtApi& api = Ort::GetApi();
        Ort::MemoryInfo cpu = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
        const int64_t mixShape[] = {1, kChannels, kSegment};
        const int64_t magShape[] = {1, 2 * kChannels, kBins, kFrames};
        std::map<std::string, Ort::Value> values;
        // ONNX Runtime only reads its inputs: the const_casts don't let it write.
        values.emplace("mix", Ort::Value::CreateTensor<float>(cpu, const_cast<float*>(mix), size_t(kChannels) * kSegment, mixShape, 3));
        values.emplace("mag", Ort::Value::CreateTensor<float>(cpu, const_cast<float*>(mag), size_t(2 * kChannels) * kBins * kFrames, magShape, 4));

        for (size_t p = 0; p < parts_.size(); ++p) {
            Part& part = *parts_[p];
            std::vector<const OrtValue*> inputs;
            for (const auto& name : part.inputs) inputs.push_back(values.at(name));
            std::vector<OrtValue*> outputs(part.outputs.size(), nullptr);
            Ort::ThrowOnError(api.Run(part.session, nullptr, part.inputNames.data(), inputs.data(), inputs.size(),
                                      part.outputNames.data(), outputs.size(), outputs.data()));
            for (size_t i = 0; i < outputs.size(); ++i) values.insert_or_assign(part.outputs[i], Ort::Value(outputs[i]));
            for (const auto& name : part.inputs) {
                bool later = false;
                for (size_t q = p + 1; q < parts_.size() && !later; ++q)
                    later = std::count(parts_[q]->inputs.begin(), parts_[q]->inputs.end(), name) > 0;
                if (!later) values.erase(name);
            }
        }
        Ort::Value& spec = values.at("spec");
        Ort::Value& wave = values.at("wave");
        const size_t specSize = size_t(kSources) * 2 * kChannels * kBins * kFrames;
        const size_t waveSize = size_t(kSources) * kChannels * kSegment;
        if (spec.GetTensorTypeAndShapeInfo().GetElementCount() != specSize ||
            wave.GetTensorTypeAndShapeInfo().GetElementCount() != waveSize)
            return "the model's outputs don't have the expected shapes";
        use(spec.GetTensorData<float>(), wave.GetTensorData<float>());
    } catch (const std::exception& e) {
        return std::string("the model failed: ") + e.what();
    }
    return "";
}

std::string Separator::runModel(const float* mix, const float* mag, std::vector<float>& spec, std::vector<float>& wave) {
    return model(mix, mag, [&](const float* s, const float* w) {
        spec.assign(s, s + size_t(kSources) * 2 * kChannels * kBins * kFrames);
        wave.assign(w, w + size_t(kSources) * kChannels * kSegment);
    });
}

std::string Separator::run(const float* stereo, int64_t frames, const Sink& sink, const Progress& progress,
                           const std::atomic<bool>* cancel) {
    timing_ = {};
    if (frames < 2) return "the song is too short to separate";
    try {
        auto t = std::chrono::steady_clock::now();
        // 1. Normalize by the whole song's mono mean and (unbiased, as torch's) deviation.
        double sum = 0;
        for (int64_t i = 0; i < frames; ++i) sum += (double(stereo[2 * i]) + double(stereo[2 * i + 1])) / 2;
        const double mean = sum / double(frames);
        double squares = 0;
        for (int64_t i = 0; i < frames; ++i) {
            const double d = (double(stereo[2 * i]) + double(stereo[2 * i + 1])) / 2 - mean;
            squares += d * d;
        }
        const double deviation = std::sqrt(squares / double(frames - 1)) + 1e-8;

        const int workers = std::min(workers_, kSources * kChannels);
        std::vector<std::unique_ptr<Spectrogram>> spectrograms;
        std::vector<std::vector<double>> sounds;
        for (int w = 0; w < workers; ++w) {
            spectrograms.push_back(std::make_unique<Spectrogram>());
            sounds.emplace_back(kSegment);
        }
        const std::vector<double> weight = transitionWeight();
        std::vector<double> segment(size_t(kChannels) * kSegment);  // planar, normalized, padded
        std::vector<float> mix(size_t(kChannels) * kSegment);
        std::vector<float> mag(size_t(2 * kChannels) * kBins * kFrames);
        // The blend of the segments, from song frame `base` on. Segments are 90 % apart, so once
        // one is done, everything before the next one's start is final: it goes to the sink, and
        // only one segment's length is ever kept.
        std::vector<double> blend(size_t(kSources) * kChannels * kSegment, 0.0);
        std::vector<double> weightSum(kSegment, 0.0);
        std::vector<float> out(size_t(kSources) * kChannels * kStride);
        int64_t base = 0;
        timing_.spectrogram += secondsSince(t);

        const int total = segmentCount(frames);
        for (int i = 0; i < total; ++i) {
            if (cancel && cancel->load()) return "cancelled";
            t = std::chrono::steady_clock::now();
            const int64_t offset = int64_t(i) * kStride;
            const int length = int(std::min<int64_t>(kSegment, frames - offset));
            // TensorChunk.padded: a short (last) segment grows around itself, centered, and takes
            // the song's own samples there; zeros only outside the song.
            const int left = (kSegment - length) / 2;
            const int64_t start = offset - left;
            parallelFor(kChannels, workers, [&](int c, int w) {
                double* seg = segment.data() + size_t(c) * kSegment;
                float* m = mix.data() + size_t(c) * kSegment;
                for (int j = 0; j < kSegment; ++j) {
                    const int64_t pos = start + j;
                    seg[j] = pos >= 0 && pos < frames ? (double(stereo[2 * pos + c]) - mean) / deviation : 0.0;
                    m[j] = float(seg[j]);
                }
                spectrograms[w]->forward(seg, mag.data() + size_t(2 * c) * kBins * kFrames);
            });
            timing_.spectrogram += secondsSince(t);

            t = std::chrono::steady_clock::now();
            std::string error = model(mix.data(), mag.data(), [&](const float* spec, const float* wave) {
                auto inModel = std::chrono::steady_clock::now();
                timing_.model += std::chrono::duration<double>(inModel - t).count();
                const int64_t at = offset - base;
                parallelFor(kSources * kChannels, workers, [&](int job, int w) {
                    const int s = job / kChannels, c = job % kChannels;
                    double* sound = sounds[w].data();
                    // Planes 2c (real) and 2c + 1 (imaginary) of source s.
                    spectrograms[w]->inverse(spec + size_t(s * 2 * kChannels + 2 * c) * kBins * kFrames, sound);
                    const float* wv = wave + size_t(s * kChannels + c) * kSegment;
                    double* b = blend.data() + size_t(s * kChannels + c) * kSegment + at;
                    for (int j = 0; j < length; ++j) b[j] += weight[j] * (sound[left + j] + double(wv[left + j]));
                });
                for (int j = 0; j < length; ++j) weightSum[at + j] += weight[j];
                timing_.spectrogram += secondsSince(inModel);
            });
            if (!error.empty()) return error;
            t = std::chrono::steady_clock::now();

            // Hand over what is final, undoing the normalization.
            const int64_t end = i + 1 < total ? offset + kStride : frames;
            const int count = int(end - base);
            const float* stems[kSources];
            for (int s = 0; s < kSources; ++s) {
                float* o = out.data() + size_t(s) * kChannels * kStride;
                stems[s] = o;
                for (int c = 0; c < kChannels; ++c) {
                    const double* b = blend.data() + size_t(s * kChannels + c) * kSegment;
                    for (int j = 0; j < count; ++j) o[2 * j + c] = float(b[j] / weightSum[j] * deviation + mean);
                }
            }
            // The rest of this segment moves to the front of the blend.
            const int kept = int(offset + length - end);
            for (int k = 0; k < kSources * kChannels; ++k) {
                double* b = blend.data() + size_t(k) * kSegment;
                std::memmove(b, b + count, sizeof(double) * std::max(kept, 0));
                std::fill(b + std::max(kept, 0), b + kSegment, 0.0);
            }
            std::memmove(weightSum.data(), weightSum.data() + count, sizeof(double) * std::max(kept, 0));
            std::fill(weightSum.begin() + std::max(kept, 0), weightSum.end(), 0.0);
            timing_.spectrogram += secondsSince(t);

            error = sink(base, count, stems);
            if (!error.empty()) return error;
            base = end;
            if (progress) progress(i + 1, total);
        }
    } catch (const std::bad_alloc&) {
        return "not enough memory to separate";
    } catch (const std::exception& e) {
        return std::string("separation failed: ") + e.what();
    }
    return "";
}

}  // namespace onedrop::separate
