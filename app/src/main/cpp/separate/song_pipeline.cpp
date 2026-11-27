#include "separate/song_pipeline.h"

#if defined(__linux__)
#include <sched.h>
#endif

#include <chrono>
#include <cstdio>
#include <condition_variable>
#include <deque>
#include <functional>
#include <limits>
#include <memory>
#include <mutex>
#include <thread>

#include "dsp/bpm.h"
#include "encode/opus_writer.h"
#include "separate/ort_env.h"

namespace onedrop::separate {

namespace {

const char* kStemFiles[kSources] = {"drums.opus", "bass.opus", "other.opus", "vocals.opus", "guitar.opus", "piano.opus"};
constexpr int kBass = 1, kOther = 2, kGuitar = 4, kPiano = 5;  // the model's order

using Clock = std::chrono::steady_clock;
double secondsSince(Clock::time_point t) { return std::chrono::duration<double>(Clock::now() - t).count(); }

// Keeps the calling thread on these CPUs (none: anywhere).
void pinTo(const std::vector<int>& cpus) {
#if defined(__linux__)
    if (cpus.empty()) return;
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int c : cpus) CPU_SET(c, &set);
    sched_setaffinity(0, sizeof set, &set);  // 0: the calling thread
#else
    (void)cpus;  // the PC build (tests): no pinning
#endif
}

// A thread that does `work` on pieces of audio, in order, as the separation hands them out; the
// last call has last = true (and maybe an empty piece). With start(cpus, true), at most two
// pieces wait (~5 MB each), then push() blocks.
class PieceWorker {
public:
    using Work = std::function<std::string(const std::vector<float>& piece, bool last)>;

    explicit PieceWorker(Work work) : work_(std::move(work)) {}
    ~PieceWorker() { stop(true); }

    void start(std::vector<int> cpus, bool bounded) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (thread_.joinable()) return;
        cpus_ = std::move(cpus);
        bound_ = bounded ? 2 : std::numeric_limits<size_t>::max();
        thread_ = std::thread([this] { loop(); });
    }

    void push(std::vector<float> piece) {
        std::unique_lock<std::mutex> lock(mutex_);
        // A failed worker takes nothing more (its thread is gone): don't wait for it.
        changed_.wait(lock, [&] { return queue_.size() < bound_ || abort_ || !error_.empty(); });
        if (abort_ || !error_.empty()) return;
        queue_.push_back(std::move(piece));
        changed_.notify_all();
    }

    std::string error() {
        std::lock_guard<std::mutex> lock(mutex_);
        return error_;
    }

    // Lets the work finish (abandon: stops it), waits for the thread. Returns its error.
    std::string stop(bool abandon) {
        {
            std::lock_guard<std::mutex> lock(mutex_);
            (abandon ? abort_ : done_) = true;
            if (abandon) queue_.clear();
            changed_.notify_all();
        }
        if (thread_.joinable()) thread_.join();
        return error_;
    }

private:
    void loop() {
        pinTo(cpus_);
        for (;;) {
            std::vector<float> piece;
            bool last = false;
            {
                std::unique_lock<std::mutex> lock(mutex_);
                changed_.wait(lock, [&] { return !queue_.empty() || done_ || abort_; });
                if (abort_) return;
                if (queue_.empty()) {
                    last = true;  // done_ and nothing left
                } else {
                    piece = std::move(queue_.front());
                    queue_.pop_front();
                    changed_.notify_all();
                }
            }
            std::string e = work_(piece, last);
            if (!e.empty()) {
                std::lock_guard<std::mutex> lock(mutex_);
                error_ = e;
                changed_.notify_all();
                return;
            }
            if (last) return;
        }
    }

    const Work work_;
    std::vector<int> cpus_;
    size_t bound_ = std::numeric_limits<size_t>::max();  // until start()
    std::mutex mutex_;
    std::condition_variable changed_;
    std::deque<std::vector<float>> queue_;
    bool done_ = false, abort_ = false;
    std::string error_;
    std::thread thread_;
};

// One stem's way to its file: 44.1 -> 48 kHz, then Opus. Encoded after the model, the stem first
// waits in a raw file next to its .opus: in memory, the four stems (4 x 85 MB for 4 minutes)
// would add to the separation's peak, and a 10-minute song would pass 1.5 GB.
struct StemFile {
    static constexpr int64_t kPiece = 1 << 18;  // frames read back at a time (6 s)

    dsp::Resampler resampler;
    encode::OpusWriter writer;  // abandoned (its .part removed) unless finished
    std::vector<float> out;
    double resampleSeconds = 0, encodeSeconds = 0;
    std::string keptPath;
    FILE* kept = nullptr;

    ~StemFile() {
        if (kept) fclose(kept);
        if (!keptPath.empty()) remove(keptPath.c_str());
    }

    std::string open(const std::string& path, const SongSettings& settings) {
        encode::OpusSettings opus;
        opus.bitrate = settings.bitrate;
        opus.tags = {"ENCODER=OneDrop"};
        std::string e = resampler.init(2, kSampleRate, 48000, settings.quality);
        if (e.empty()) e = writer.open(path, 2, opus);
        if (e.empty() && !settings.encodeAlongside) {
            keptPath = path + ".f32.tmp";
            kept = fopen(keptPath.c_str(), "w+b");
            if (!kept) e = "can't write " + keptPath;
        }
        return e;
    }

    std::string add(const float* stereo, int64_t frames, bool last) {
        auto t = Clock::now();
        out.clear();
        std::string e = resampler.process(stereo, frames, last, out);
        resampleSeconds += secondsSince(t);
        t = Clock::now();
        if (e.empty()) e = writer.write(out.data(), int64_t(out.size() / 2));
        if (e.empty() && last) e = writer.finish();
        encodeSeconds += secondsSince(t);
        return e;
    }

    std::string keep(const float* stereo, int64_t frames) {
        return fwrite(stereo, sizeof(float) * 2, size_t(frames), kept) == size_t(frames)
                   ? ""
                   : "can't write " + keptPath + " (disk full?)";
    }

    // After the model: the whole stem back from its raw file, a piece at a time.
    std::string encodeKept() {
        if (fflush(kept) != 0 || fseek(kept, 0, SEEK_SET) != 0) return "can't read " + keptPath;
        std::vector<float> piece(size_t(kPiece) * 2);
        for (;;) {
            const size_t n = fread(piece.data(), sizeof(float) * 2, size_t(kPiece), kept);
            const bool last = n < size_t(kPiece);
            if (last && ferror(kept)) return "can't read " + keptPath;
            std::string e = add(piece.data(), int64_t(n), last);
            if (!e.empty() || last) return e;
        }
    }
};

}  // namespace

std::string processSong(Separator& separator, std::vector<float> song48, const SongSettings& settings,
                        SongResult& result, const Separator::Progress& progress, const std::atomic<bool>* cancel) {
    result = {};
    auto t = Clock::now();
    std::vector<float> song;
    std::string error = dsp::resampleParallel(song48.data(), int64_t(song48.size() / 2), 2, 48000, kSampleRate, song,
                                              settings.quality);
    song48 = {};  // freed: the separation is where memory peaks
    if (!error.empty()) return error;
    const int64_t songFrames = int64_t(song.size() / 2);
    result.resampleSeconds = secondsSince(t);

    t = Clock::now();
    result.bpm = dsp::detectBpm(song.data(), songFrames, 2, kSampleRate);  // the whole mix, as the desktop
    result.bpmSeconds = secondsSince(t);

    // The chords' input, small, on the efficient cores while the model runs.
    const std::vector<int> efficient = efficientCpus();
    dsp::Resampler chordResampler;
    error = chordResampler.init(1, kSampleRate, 22050, settings.quality);
    if (!error.empty()) return error;
    result.chordInput.reserve(size_t(dsp::Resampler::outputFrames(songFrames, kSampleRate, 22050)));
    PieceWorker chords([&](const std::vector<float>& mono, bool last) {
        auto tc = Clock::now();
        std::string e = chordResampler.process(mono.data(), int64_t(mono.size()), last, result.chordInput);
        result.chordSeconds += secondsSince(tc);
        return e;
    });
    chords.start(efficient, true);

    StemFile files[kSources];
    std::unique_ptr<PieceWorker> encoders[kSources];  // alongside only
    for (int s = 0; s < kSources; ++s) {
        error = files[s].open(settings.outDir + "/" + kStemFiles[s], settings);
        if (!error.empty()) return error;
        if (settings.encodeAlongside) {
            StemFile* file = &files[s];
            encoders[s] = std::make_unique<PieceWorker>([file](const std::vector<float>& piece, bool last) {
                return file->add(piece.data(), int64_t(piece.size() / 2), last);
            });
            encoders[s]->start(efficient, true);
        }
    }

    t = Clock::now();
    error = separator.run(
        song.data(), songFrames,
        [&](int64_t, int64_t count, const float* const stems[kSources]) -> std::string {
            for (int s = 0; s < kSources; ++s) {
                std::string e;
                if (encoders[s]) {
                    e = encoders[s]->error();
                    if (e.empty()) encoders[s]->push(std::vector<float>(stems[s], stems[s] + count * 2));
                } else {
                    e = files[s].keep(stems[s], count);
                }
                if (!e.empty()) return e;
            }
            std::string e = chords.error();
            if (!e.empty()) return e;
            // The desktop's chords read bass + other of the 4-stem model, whose "other" held guitar
            // and piano too: here bass + other + guitar + piano, in mono. The scale doesn't matter
            // (the chord network normalizes).
            std::vector<float> mono(static_cast<size_t>(count));
            const float* parts[] = {stems[kBass], stems[kOther], stems[kGuitar], stems[kPiano]};
            for (int64_t j = 0; j < count; ++j) {
                float sum = 0;
                for (const float* p : parts) sum += p[2 * j] + p[2 * j + 1];
                mono[j] = sum * 0.25f;
            }
            chords.push(std::move(mono));
            return "";
        },
        progress, cancel);
    result.separateSeconds = secondsSince(t);
    song = {};

    // Alongside: the encoders finish their last pieces. After: the model has left the cores, one
    // thread per stem, where the scheduler likes (the fast cores, now idle).
    t = Clock::now();
    std::string e = chords.stop(!error.empty());
    if (error.empty()) error = e;
    if (settings.encodeAlongside) {
        for (auto& encoder : encoders) {
            e = encoder->stop(!error.empty());
            if (error.empty()) error = e;
        }
    } else if (error.empty()) {
        std::string errors[kSources];
        std::vector<std::thread> threads;
        for (int s = 0; s < kSources; ++s) threads.emplace_back([&, s] { errors[s] = files[s].encodeKept(); });
        for (auto& thread : threads) thread.join();
        for (const auto& es : errors)
            if (error.empty()) error = es;
    }
    for (int s = 0; s < kSources; ++s) {
        result.stemResampleSeconds[s] = files[s].resampleSeconds;
        result.stemEncodeSeconds[s] = files[s].encodeSeconds;
    }
    result.finishSeconds = secondsSince(t);
    return error;
}

}  // namespace onedrop::separate
