#pragma once

#include <atomic>
#include <cstdint>
#include <string>
#include <vector>

#include "dsp/resampler.h"
#include "separate/separator.h"

namespace onedrop::separate {

struct SongSettings {
    std::string outDir;     // gets drums, bass, other, vocals, guitar and piano .opus
    int bitrate = 192000;   // per stem, Opus VBR
    dsp::ResampleQuality quality = dsp::ResampleQuality::Best;
    // false (default): after the model is done, one thread per stem on any core (the fast ones are
    // free then); the stems wait meanwhile in raw files next to their .opus (4 x 85 MB of storage
    // for 4 minutes, deleted after), not in memory. true: each stem goes to 48 kHz and Opus as the
    // separation hands it out, on the efficient cores, but the chip runs hotter while the model
    // runs.
    bool encodeAlongside = false;
};

struct SongResult {
    double bpm = -1;  // the desktop's BPM (dsp/bpm.h) of the whole song, -1 if under a second
    // The chord recognizer's input: the separated bass + other + guitar + piano, mono at 22050 Hz
    // (the desktop's chords read its 4-stem model's bass + other, whose "other" held guitar and
    // piano; the whole mix agrees with the desktop only 63-90 % of the time).
    std::vector<float> chordInput;
    // Seconds (wall clock): the input to 44.1 kHz; the BPM; the separation; after it, until the
    // stems' files are done; inside the chords' thread, its resampling; inside each stem's
    // thread, its resampling and its Opus encoding.
    double resampleSeconds = 0, bpmSeconds = 0, separateSeconds = 0, finishSeconds = 0;
    double chordSeconds = 0;
    double stemResampleSeconds[kSources] = {}, stemEncodeSeconds[kSources] = {};
};

// Everything after the download is decoded: song48 is the song as opusfile gives it, 48 kHz
// stereo interleaved, moved in (freed once at 44.1 kHz).
//  1. to 44.1 kHz (the model's rate), one thread per channel; the BPM from it;
//  2. the separation (the model on the fast cores; `separator` loaded by the caller);
//  3. alongside, on the efficient cores: bass + other + guitar + piano, as they come, to the chords' input;
//  4. each stem back to 48 kHz and into its Opus file, one thread per stem (encodeAlongside).
// Blocks: call it from the foreground service's worker thread; `progress` is called on that
// thread after each segment. Returns "" or an error message ("cancelled" if `cancel` was set). On
// error no .opus file is left half-written (OpusWriter writes .part files), but some stems may be
// complete: the caller deletes the song's folder.
std::string processSong(Separator& separator, std::vector<float> song48, const SongSettings& settings,
                        SongResult& result, const Separator::Progress& progress = {},
                        const std::atomic<bool>* cancel = nullptr);

}  // namespace onedrop::separate
