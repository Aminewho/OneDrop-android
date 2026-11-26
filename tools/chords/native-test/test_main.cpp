// The phone's chord code (app/src/main/cpp/chords) against the NumPy reference (tools/chords/reference.py).
//
//   chords_test check <dir> [model.onnx]
//       <dir> from make_check.py: mix22050.f32, tuning.txt, cqt.f32, probs.f32, ids.i32.
//       Each step on its own: the tuning, the CQT (from the reference's tuning), the network (on our
//       CQT; skipped without a model or in the PC build), the HMM (on the reference's
//       probabilities, then on ours), each compared with the reference's.
//   chords_test run <mix22050.f32> <model.onnx> [chords.txt]
//       recognizeChords() alone, as the app runs it: time per step, peak memory (VmHWM), and the
//       chords (first frame, end frame, label per line).
//   chords_test run44 <stereo44100.f32> <model.onnx> [chords.txt]
//       The same from the stems' stereo mix at 44.1 kHz, through the app's resampler first.
//   chords_test json <ids.i32> <out.json>
//       The reference's chord per frame through chordSegments() and chordsJson(): the JSON the app
//       stores, to compare with the desktop's (compare_phone.py --json).
//
// Built for the phone by build.sh (with ONNX Runtime), and for this PC by build_host.sh (no ONNX
// Runtime: CHORDS_NO_ORT, the "check" steps but the network).

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "chords/cqt.h"
#include "chords/hmm.h"
#ifndef CHORDS_NO_ORT
#include <onnxruntime_cxx_api.h>
#include "chords/chords.h"
#include "dsp/resampler.h"
#include "separate/ort_env.h"
#endif

using namespace onedrop::chords;

namespace {

template <class T>
std::vector<T> readFile(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    if (!in) {
        std::fprintf(stderr, "can't read %s\n", path.c_str());
        std::exit(2);
    }
    std::vector<char> bytes((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    std::vector<T> out(bytes.size() / sizeof(T));
    std::memcpy(out.data(), bytes.data(), out.size() * sizeof(T));
    return out;
}

double now() { return std::chrono::duration<double>(std::chrono::steady_clock::now().time_since_epoch()).count(); }

std::string peakMemory() {
    std::ifstream status("/proc/self/status");
    std::string line;
    while (std::getline(status, line))
        if (line.rfind("VmHWM:", 0) == 0) return line;
    return "VmHWM: (not available)";
}

// Errors relative to the largest value of the same frame, and overall.
void compareFrames(const char* what, const float* ours, const float* theirs, size_t frames, size_t width, size_t from = 0,
                   size_t to = 0) {
    if (!to) to = width;
    double worst = 0, errSq = 0, refSq = 0;
    size_t worstFrame = 0;
    for (size_t f = 0; f < frames; ++f) {
        double peak = 0;
        for (size_t k = from; k < to; ++k) peak = std::max(peak, double(std::fabs(theirs[f * width + k])));
        for (size_t k = from; k < to; ++k) {
            const double e = std::fabs(double(ours[f * width + k]) - double(theirs[f * width + k]));
            errSq += e * e;
            refSq += double(theirs[f * width + k]) * theirs[f * width + k];
            if (peak > 0 && e / peak > worst) {
                worst = e / peak;
                worstFrame = f;
            }
        }
    }
    std::printf("  %s: max |diff| / frame max %.2e (frame %zu), overall rms ratio %.2e\n", what, worst, worstFrame,
                std::sqrt(errSq / std::max(refSq, 1e-30)));
}

double maxAbsDiff(const std::vector<float>& a, const std::vector<float>& b) {
    double m = 0;
    for (size_t i = 0; i < std::min(a.size(), b.size()); ++i) m = std::max(m, double(std::fabs(a[i] - b[i])));
    return m;
}

void compareIds(const char* what, const std::vector<int>& ours, const std::vector<int32_t>& theirs) {
    size_t same = 0;
    for (size_t i = 0; i < std::min(ours.size(), theirs.size()); ++i) same += ours[i] == theirs[i];
    std::printf("  %s: %zu of %zu frames the same chord (%.3f %%)%s\n", what, same, theirs.size(),
                100.0 * double(same) / double(theirs.size()), same == theirs.size() && ours.size() == theirs.size() ? ", identical" : "");
}

int check(const std::string& dir, const std::string& model) {
    const std::vector<float> y = readFile<float>(dir + "/mix22050.f32");
    double refTuning = 0;
    if (FILE* f = std::fopen((dir + "/tuning.txt").c_str(), "r")) {
        if (std::fscanf(f, "%lf", &refTuning) != 1) refTuning = 0;
        std::fclose(f);
    }
    const std::vector<float> refCqt = readFile<float>(dir + "/cqt.f32");
    const std::vector<float> refProbs = readFile<float>(dir + "/probs.f32");
    const std::vector<int32_t> refIds = readFile<int32_t>(dir + "/ids.i32");
    std::printf("%s: %.1f s of audio, %zu frames\n", dir.c_str(), double(y.size()) / kSampleRate, refIds.size());

    double t = now();
    const double tuning = estimateTuning(y.data(), y.size());
    std::printf("  tuning %+.2f (reference %+.2f) %s, %.2f s\n", tuning, refTuning,
                std::fabs(tuning - refTuning) < 1e-9 ? "SAME" : "DIFFERENT", now() - t);

    t = now();
    size_t frames = 0;
    const std::vector<float> cqt = hybridCqt(y.data(), y.size(), refTuning, frames);
    std::printf("  CQT: %zu frames (reference %zu), %.2f s\n", frames, refCqt.size() / kBins, now() - t);
    if (frames * kBins != refCqt.size()) return 1;
    compareFrames("CQT, all bins", cqt.data(), refCqt.data(), frames, kBins);
    compareFrames("CQT, the network's bins 18-269", cqt.data(), refCqt.data(), frames, kBins, 18, 270);

    t = now();
    const std::vector<int> idsFromRef = decodeChords(refProbs.data(), frames);
    std::printf("  HMM on the reference's probabilities: %.2f s\n", now() - t);
    compareIds("HMM vs reference HMM", idsFromRef, refIds);

#ifndef CHORDS_NO_ORT
    if (!model.empty()) {
        std::string error;
        auto env = onedrop::separate::makeOrtEnv(0, &error);
        if (!env) {
            std::printf("  ONNX Runtime: %s\n", error.c_str());
            return 1;
        }
        ChordNetwork network;
        if (error = network.load(*env, model); !error.empty()) {
            std::printf("  %s\n", error.c_str());
            return 1;
        }
        t = now();
        std::vector<float> probs;
        if (error = network.run(cqt.data(), frames, probs); !error.empty()) {
            std::printf("  %s\n", error.c_str());
            return 1;
        }
        std::printf("  network (%d threads): %.1f s, probabilities max |diff| %.2e\n", onedrop::separate::fastCores(), now() - t,
                    maxAbsDiff(probs, refProbs));
        compareIds("all of it (our CQT, network, HMM) vs reference", decodeChords(probs.data(), frames), refIds);
    }
#else
    (void)model;
#endif
    std::printf("  %s\n", peakMemory().c_str());
    return 0;
}

#ifndef CHORDS_NO_ORT
// stereo44100: the stems' mix as the app has it, interleaved stereo at 44100 Hz; brought to mono
// 22050 Hz by the app's resampler (dsp/resampler.h, libsamplerate) first, timed too.
int run(const std::string& mixPath, const std::string& model, const std::string& outPath, bool stereo44100 = false) {
    std::vector<float> y = readFile<float>(mixPath);
    std::string error;
    if (stereo44100) {
        const double t = now();
        std::vector<float> mono;
        if (error = onedrop::dsp::resampleToMono(y.data(), int64_t(y.size() / 2), 44100, kSampleRate, mono); !error.empty()) {
            std::printf("resampler: %s\n", error.c_str());
            return 1;
        }
        std::printf("44100 Hz stereo -> 22050 Hz mono (libsamplerate, best): %.2f s\n", now() - t);
        y = std::move(mono);
    }
    auto env = onedrop::separate::makeOrtEnv(0, &error);
    if (!env) {
        std::printf("ONNX Runtime: %s\n", error.c_str());
        return 1;
    }
    double t = now();
    ChordNetwork network;
    if (error = network.load(*env, model); !error.empty()) {
        std::printf("%s\n", error.c_str());
        return 1;
    }
    const double load = now() - t;
    t = now();
    std::vector<Chord> chords;
    Timing timing;
    if (error = recognizeChords(network, y.data(), y.size(), chords, &timing); !error.empty()) {
        std::printf("%s\n", error.c_str());
        return 1;
    }
    const double total = now() - t;
    std::printf("%.1f s of audio: %zu chords in %.1f s (tuning %.2f, CQT %.2f, network %.1f, HMM %.2f; model load %.2f s), %d threads\n",
                double(y.size()) / kSampleRate, chords.size(), total, timing.tuning, timing.cqt, timing.network, timing.decode, load,
                onedrop::separate::fastCores());
    std::printf("%s\n", peakMemory().c_str());
    if (!outPath.empty()) {
        FILE* f = std::fopen(outPath.c_str(), "w");
        for (const Chord& c : chords) std::fprintf(f, "%zu %zu %s\n", c.firstFrame, c.endFrame, c.label.c_str());
        std::fclose(f);
    }
    return 0;
}
#endif

}  // namespace

// The reference's chord per frame (make_check.py's ids.i32) as the app will store them (chordsJson).
int json(const std::string& idsPath, const std::string& outPath) {
    const std::vector<int32_t> ids = readFile<int32_t>(idsPath);
    const std::string text = chordsJson(chordSegments(std::vector<int>(ids.begin(), ids.end())));
    std::ofstream(outPath, std::ios::binary) << text;
    return 0;
}

int main(int argc, char** argv) {
    const std::string mode = argc > 1 ? argv[1] : "";
    if (mode == "check" && argc >= 3) return check(argv[2], argc > 3 ? argv[3] : "");
    if (mode == "json" && argc >= 4) return json(argv[2], argv[3]);
#ifndef CHORDS_NO_ORT
    if (mode == "run" && argc >= 4) return run(argv[2], argv[3], argc > 4 ? argv[4] : "");
    if (mode == "run44" && argc >= 4) return run(argv[2], argv[3], argc > 4 ? argv[4] : "", true);
#endif
    std::fprintf(stderr, "usage: chords_test check <dir> [model.onnx] | json <ids.i32> <out.json>"
                         " | run <mix22050.f32> <model.onnx> [chords.txt] | run44 <stereo44100.f32> <model.onnx> [chords.txt]\n");
    return 2;
}
