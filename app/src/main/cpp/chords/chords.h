#pragma once

#include <atomic>
#include <cstddef>
#include <memory>
#include <string>
#include <vector>

#include "chords/hmm.h"

namespace Ort {
struct Env;
struct Session;
}  // namespace Ort

namespace onedrop::chords {

// Chord recognition on the phone, as the desktop's lv_chordia 1.1.0 does it (tools/chords/README.md):
// the |hybrid CQT| of the bass + other mix (cqt.h), the 5 ChordNet models in one ONNX model
// (chordnet.onnx: CQT [frames x 288] in, averaged probabilities [frames x 100] out), the HMM
// (hmm.h). Same chords as the desktop on its 6-song library (tools/chords/reference.py checks that;
// tools/chords/native-test checks this code against reference.py on the phone).

// The model, in an ONNX Runtime session on the process's one environment (separate/ort_env.h:
// made with a global thread pool, which this session shares: DisablePerSessionThreads).
class ChordNetwork {
public:
    ChordNetwork();
    ~ChordNetwork();

    // Returns "" or an error message.
    std::string load(Ort::Env& env, const std::string& modelPath);
    void unload();
    bool loaded() const { return session_ != nullptr; }

    // The whole song at once (the models normalize over all of it and read it both ways):
    // cqt frames x 288 -> probs frames x 100. Returns "" or an error message.
    std::string run(const float* cqt, size_t frames, std::vector<float>& probs);

private:
    std::unique_ptr<Ort::Session> session_;
};

struct Timing {
    double tuning = 0, cqt = 0, network = 0, decode = 0;  // seconds
};

// The chords of a song: mono22050 is the bass + other stems mixed ((bass + other) / 2, or any
// scale: the network doesn't depend on it), mono, at 22050 Hz (dsp/resampler.h's resampleToMono
// from 44100 Hz). `cancel` is looked at between the steps. Returns "" or an error message.
std::string recognizeChords(ChordNetwork& network, const float* mono22050, size_t n, std::vector<Chord>& chords,
                            Timing* timing = nullptr, const std::atomic<bool>* cancel = nullptr);

}  // namespace onedrop::chords
