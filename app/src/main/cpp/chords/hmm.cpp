// lv_chordia's chord decoding (extractors/xhmm_ismir.py, MIT License, Copyright (c) 2023 Music X
// Lab; NOTICE.txt), as tools/chords/reference.py writes it out.

#include "chords/hmm.h"

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <limits>

#include "chords/cqt.h"

namespace onedrop::chords {
namespace {

struct ChordDef {
    const char* name;
    int columns[6];  // triad, bass, 7th, 9th, 11th, 13th columns of the outputs; -1: not counted
};

const ChordDef kChords[] = {
#include "chords/chord_table.inc"
};
constexpr int kChordCount = int(sizeof kChords / sizeof kChords[0]);
constexpr float kSwitchPenalty = 30.0f;  // XHMMDecoder's diff_trans_penalty

}  // namespace

int chordCount() { return kChordCount; }
const char* chordName(int id) { return kChords[id].name; }

std::vector<int> decodeChords(const float* probs, size_t frames) {
    std::vector<int> ids(frames);
    if (frames == 0) return ids;
    // Back-pointers: where each chord's best path at frame t came from (stay, or the best chord).
    std::vector<int16_t> pre(frames * kChordCount);
    std::vector<float> dp(kChordCount), obs(kChordCount);
    float logp[kOutputs];

    auto observe = [&](size_t t) {
        // get_chord_tag_obs: log(triad) + log(bass) + log(7th) + log(9th) + log(11th) + log(13th), in
        // that order, each part only where the chord has it.
        const float* p = probs + t * kOutputs;
        for (int k = 0; k < kOutputs; ++k) logp[k] = std::log(p[k]);
        for (int c = 0; c < kChordCount; ++c) {
            const int* col = kChords[c].columns;
            float s = logp[col[0]];
            for (int i = 1; i < 6; ++i)
                if (col[i] >= 0) s += logp[col[i]];
            obs[c] = s;
        }
    };

    // Frame 0: the path starts on "N" (index 0) only.
    observe(0);
    for (int c = 0; c < kChordCount; ++c) dp[c] = c == 0 ? 0.f + obs[0] : -std::numeric_limits<float>::infinity();
    auto argmax = [&]() {
        int best = 0;
        for (int c = 1; c < kChordCount; ++c)
            if (dp[c] > dp[best]) best = c;
        return best;
    };
    int best = argmax();
    for (size_t t = 1; t < frames; ++t) {
        observe(t);
        const float switchFrom = dp[best] - kSwitchPenalty;
        int16_t* back = pre.data() + t * kChordCount;
        for (int c = 0; c < kChordCount; ++c) {
            const bool stay = dp[c] > switchFrom;  // a tie switches, as in lv_chordia
            dp[c] = (stay ? dp[c] : switchFrom) + obs[c];
            back[c] = int16_t(stay ? c : best);
        }
        best = argmax();
    }
    ids[frames - 1] = best;
    for (size_t t = frames - 1; t > 0; --t) ids[t - 1] = pre[t * kChordCount + size_t(ids[t])];
    return ids;
}

std::vector<Chord> chordSegments(const std::vector<int>& ids) {
    const double delta = double(kHop) / kSampleRate;
    std::vector<Chord> out;
    size_t first = 0;
    for (size_t i = 0; i < ids.size(); ++i) {
        if (i + 1 == ids.size() || ids[i + 1] != ids[i]) {
            out.push_back({first, i + 1, double(first) * delta, double(i + 1) * delta, kChords[ids[i]].name});
            first = i + 1;
        }
    }
    return out;
}

std::string chordsJson(const std::vector<Chord>& chords) {
    std::string json = "[";
    char item[160];
    for (size_t i = 0; i < chords.size(); ++i) {
        // Labels come from chord_table.inc: letters, digits, '#', ':', '/', '(', ')': nothing to escape.
        std::snprintf(item, sizeof item, "%s{\"start_time\": %.2f, \"end_time\": %.2f, \"chord\": \"%s\"}", i ? ", " : "",
                      chords[i].start, chords[i].end, chords[i].label.c_str());
        json += item;
    }
    return json + "]";
}

}  // namespace onedrop::chords
