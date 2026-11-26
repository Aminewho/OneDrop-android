#pragma once

#include <cstddef>
#include <string>
#include <vector>

namespace onedrop::chords {

// The network's 100 outputs per frame: triad 0-72, bass 73-85, 7th 86-89, 9th 90-93, 11th 94-96,
// 13th 97-99 (each group a softmax, averaged over the 5 models).
constexpr int kOutputs = 100;

// A chord over frames [firstFrame, endFrame) (512 samples at 22050 Hz each), in Harte notation as
// lv_chordia names it ("G:maj", "B:min7", "C:maj/3", "N" for none). start and end in seconds,
// unrounded (lv_chordia's JSON rounds them to 2 decimals).
struct Chord {
    size_t firstFrame = 0, endFrame = 0;
    double start = 0, end = 0;
    std::string label;
};

// lv_chordia's XHMMDecoder (extractors/xhmm_ismir.py) without beats, as reference.py: per frame,
// each of the 301 chords of chord_table.inc scores the sum of the logs of its parts'
// probabilities; Viterbi where changing chord costs 30. In float, as lv_chordia computes it.
// probs: frames x kOutputs. Returns one chord index per frame.
std::vector<int> decodeChords(const float* probs, size_t frames);

// Frames to segments, as decode_to_chordlab.
std::vector<Chord> chordSegments(const std::vector<int>& ids);

// The chords as the desktop stores them (lv_chordia's JSON, track.json's "chords"):
// [{"start_time": 0.00, "end_time": 2.51, "chord": "N"}, ...], times rounded to 2 decimals as
// Python's f"{x:.2f}" rounds them (printf rounds the exact value the same way).
std::string chordsJson(const std::vector<Chord>& chords);

int chordCount();
const char* chordName(int id);

}  // namespace onedrop::chords
