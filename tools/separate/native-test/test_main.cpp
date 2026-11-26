// The phone test of the separation pipeline (tools/separate/README.md). Run by run_on_phone.sh:
//
//   separate_test segment <dir> [threads]      one segment against the PC's (dir/check_*.f32)
//   separate_test song <dir> <song.f32> <ref> [threads]
//                                               a whole song against reference.py (<ref>_<stem>.f32)
//   separate_test resample <song.f32>           alignment and quality on sines, round trip, speed
//   separate_test opus <song.f32> <out.opus> [bitrate]
//                                               encode at 48 kHz, decode with opusfile, compare
//   separate_test bpm <file.f32>...             the BPM of each (stereo float, 44.1 kHz)
//   separate_test pipeline <dir> <song.f32> <ref> <outdir> [bitrate] [quality 0 Best, 1 Medium, 2 Fast] [1: encode alongside]
//                                               the app's whole job (song_pipeline.h), timed, stems checked
//
// Raw files are little-endian float32, interleaved stereo at 44100 Hz unless said otherwise.

#include <dirent.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include <opusfile.h>

#include "dsp/bpm.h"
#include "dsp/resampler.h"
#include "encode/opus_writer.h"
#include "separate/ort_env.h"
#include "separate/separator.h"
#include "separate/song_pipeline.h"

using namespace onedrop;
using separate::kBins;
using separate::kChannels;
using separate::kFrames;
using separate::kSegment;
using separate::kSources;

namespace {

const char* kStemNames[kSources] = {"drums", "bass", "other", "vocals"};

using Clock = std::chrono::steady_clock;
double since(Clock::time_point t) { return std::chrono::duration<double>(Clock::now() - t).count(); }

bool readFloats(const std::string& path, std::vector<float>& out) {
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return false;
    fseek(f, 0, SEEK_END);
    const long bytes = ftell(f);
    fseek(f, 0, SEEK_SET);
    out.resize(size_t(bytes) / sizeof(float));
    const bool ok = fread(out.data(), sizeof(float), out.size(), f) == out.size();
    fclose(f);
    return ok;
}

struct Snr {
    double signal = 0, noise = 0;
    template <class A, class B>
    void add(const A* ref, const B* est, size_t n) {
        for (size_t i = 0; i < n; ++i) {
            const double r = double(ref[i]), d = r - double(est[i]);
            signal += r * r;
            noise += d * d;
        }
    }
    double db() const { return 10 * std::log10(signal / std::max(noise, 1e-30)); }
};

long statusKb(const char* key) {
    FILE* f = fopen("/proc/self/status", "r");
    if (!f) return -1;
    char line[256];
    long kb = -1;
    const size_t n = strlen(key);
    while (fgets(line, sizeof line, f))
        if (strncmp(line, key, n) == 0) kb = atol(line + n + 1);
    fclose(f);
    return kb;
}
long peakMb() { return statusKb("VmHWM") / 1024; }

// The hottest thermal zone we may read, and the CPU's ("cpu" in its type), in degrees.
std::string thermal() {
    std::string result;
    DIR* d = opendir("/sys/class/thermal");
    if (!d) return "thermal zones unreadable";
    double hottest = -1;
    std::string hottestName;
    while (dirent* e = readdir(d)) {
        if (strncmp(e->d_name, "thermal_zone", 12) != 0) continue;
        std::string base = std::string("/sys/class/thermal/") + e->d_name;
        char type[64] = "", temp[32] = "";
        if (FILE* f = fopen((base + "/type").c_str(), "r")) {
            if (!fgets(type, sizeof type, f)) type[0] = 0;
            fclose(f);
        }
        if (FILE* f = fopen((base + "/temp").c_str(), "r")) {
            if (!fgets(temp, sizeof temp, f)) temp[0] = 0;
            fclose(f);
        }
        type[strcspn(type, "\n")] = 0;
        if (!temp[0]) continue;
        const double c = atof(temp) / 1000.0;
        if (c > hottest) {
            hottest = c;
            hottestName = type;
        }
    }
    closedir(d);
    if (hottest < 0) return "thermal zones unreadable";
    char buf[128];
    snprintf(buf, sizeof buf, "hottest zone %s %.1f C", hottestName.c_str(), hottest);
    return buf;
}

int segmentTest(const std::string& dir, int threads) {
    std::vector<float> mix, magPc, specPc, wavePc, outPc;
    for (auto [name, v] : {std::pair{"mix", &mix}, {"mag", &magPc}, {"spec", &specPc}, {"wave", &wavePc}}) {
        if (!readFloats(dir + "/check_" + name + ".f32", *v)) {
            printf("missing %s/check_%s.f32\n", dir.c_str(), name);
            return 1;
        }
    }
    const bool haveOut = readFloats(dir + "/check_out.f32", outPc);
    printf("check files read; peak %ld MB; %s\n", peakMb(), thermal().c_str());

    // 1. The spectrogram, from the same segment as the PC.
    separate::Spectrogram spectrogram;
    std::vector<float> mag(size_t(2 * kChannels) * kBins * kFrames);
    std::vector<double> seg(kSegment);
    auto t = Clock::now();
    for (int c = 0; c < kChannels; ++c) {
        for (int j = 0; j < kSegment; ++j) seg[j] = mix[size_t(c) * kSegment + j];
        spectrogram.forward(seg.data(), mag.data() + size_t(2 * c) * kBins * kFrames);
    }
    const double forwardTime = since(t);
    Snr magSnr;
    magSnr.add(magPc.data(), mag.data(), mag.size());
    printf("spectrogram (mag) vs PC: SNR %.1f dB, %.3f s for both channels\n", magSnr.db(), forwardTime);

    // 2. The inverse, on the PC's model outputs, against reference.py's ispec + wave on the PC.
    if (haveOut) {
        std::vector<double> sound(kSegment);
        Snr all;
        t = Clock::now();
        for (int s = 0; s < kSources; ++s) {
            Snr one;
            for (int c = 0; c < kChannels; ++c) {
                spectrogram.inverse(specPc.data() + size_t(s * 2 * kChannels + 2 * c) * kBins * kFrames, sound.data());
                const float* w = wavePc.data() + size_t(s * kChannels + c) * kSegment;
                for (int j = 0; j < kSegment; ++j) sound[j] += w[j];
                const float* ref = outPc.data() + size_t(s * kChannels + c) * kSegment;
                one.add(ref, sound.data(), kSegment);
                all.add(ref, sound.data(), kSegment);
            }
            printf("  inverse spectrogram + time branch, %s vs PC: SNR %.1f dB\n", kStemNames[s], one.db());
        }
        printf("inverse spectrogram vs PC: SNR %.1f dB, %.3f s for 4 sources x 2 channels\n", all.db(), since(t));
    } else {
        printf("(no check_out.f32: inverse not checked)\n");
    }

    // 3. The model, in its two parts.
    if (threads <= 0) threads = separate::fastCores();
    std::string error;
    auto env = separate::makeOrtEnv(threads, &error);
    if (!env) {
        printf("ERROR %s\n", error.c_str());
        return 1;
    }
    separate::Separator separator;
    t = Clock::now();
    error = separator.load(*env, dir + "/htdemucs_part0.onnx", dir + "/htdemucs_part1.onnx", threads);
    if (!error.empty()) {
        printf("ERROR %s\n", error.c_str());
        return 1;
    }
    printf("model loaded in %.2f s, %d threads; peak %ld MB\n", since(t), threads, peakMb());
    std::vector<float> spec, wave;
    for (int run = 0; run < 2; ++run) {
        t = Clock::now();
        error = separator.runModel(mix.data(), mag.data(), spec, wave);
        if (!error.empty()) {
            printf("ERROR %s\n", error.c_str());
            return 1;
        }
        const double took = since(t);
        Snr specSnr, waveSnr;
        specSnr.add(specPc.data(), spec.data(), spec.size());
        waveSnr.add(wavePc.data(), wave.data(), wave.size());
        printf("RESULT segment run %d: %.2f s; vs PC: spec SNR %.1f dB, wave SNR %.1f dB (above 60 = same); peak %ld MB; %s\n",
               run + 1, took, specSnr.db(), waveSnr.db(), peakMb(), thermal().c_str());
    }
    return 0;
}

int songTest(const std::string& dir, const std::string& songPath, const std::string& refPrefix, int threads) {
    std::vector<float> song;
    if (!readFloats(songPath, song)) {
        printf("can't read %s\n", songPath.c_str());
        return 1;
    }
    const int64_t frames = int64_t(song.size() / 2);
    FILE* refs[kSources];
    for (int s = 0; s < kSources; ++s) {
        std::string path = refPrefix + "_" + kStemNames[s] + ".f32";
        refs[s] = fopen(path.c_str(), "rb");
        if (!refs[s]) {
            printf("can't read %s\n", path.c_str());
            return 1;
        }
    }
    printf("song: %.1f s, %d segments; peak %ld MB; %s\n", frames / 44100.0, separate::Separator::segmentCount(frames),
           peakMb(), thermal().c_str());

    if (threads <= 0) threads = separate::fastCores();
    std::string error;
    auto env = separate::makeOrtEnv(threads, &error);
    if (!env) {
        printf("ERROR %s\n", error.c_str());
        return 1;
    }
    separate::Separator separator;
    auto t = Clock::now();
    error = separator.load(*env, dir + "/htdemucs_part0.onnx", dir + "/htdemucs_part1.onnx", threads);
    if (!error.empty()) {
        printf("ERROR %s\n", error.c_str());
        return 1;
    }
    printf("model loaded in %.2f s, %d threads; peak %ld MB\n", since(t), threads, peakMb());

    Snr stems[kSources];
    double worstChunk[kSources];
    std::fill(worstChunk, worstChunk + kSources, 1e9);
    std::vector<float> ref;
    double sinkTime = 0;
    int64_t received = 0;
    auto sink = [&](int64_t first, int64_t count, const float* const out[kSources]) -> std::string {
        auto ts = Clock::now();
        if (first != received) return "the stems came out of order";
        received += count;
        ref.resize(size_t(count) * 2);
        for (int s = 0; s < kSources; ++s) {
            if (fread(ref.data(), sizeof(float), ref.size(), refs[s]) != ref.size()) return "reference too short";
            Snr chunk;
            chunk.add(ref.data(), out[s], ref.size());
            stems[s].signal += chunk.signal;
            stems[s].noise += chunk.noise;
            if (chunk.signal > 0) worstChunk[s] = std::min(worstChunk[s], chunk.db());
        }
        sinkTime += since(ts);
        return "";
    };
    auto last = Clock::now();
    const auto start = last;
    auto progress = [&](int done, int total) {
        printf("  %d/%d: %.2f s for this segment, %.0f s in all; peak %ld MB; %s\n", done, total, since(last),
               since(start), peakMb(), thermal().c_str());
        fflush(stdout);
        last = Clock::now();
    };
    error = separator.run(song.data(), frames, sink, progress);
    const double took = since(start);
    if (!error.empty()) {
        printf("ERROR %s\n", error.c_str());
        return 1;
    }
    if (received != frames) printf("ERROR received %lld frames of %lld\n", (long long)received, (long long)frames);
    const double work = took - sinkTime;  // without this test's reading of the reference
    printf("RESULT song: %.1f s of audio separated in %.1f s (%.2f s/segment; model %.1f s, spectrogram and blending %.1f s); "
           "a 4-min song (34 segments) would take %.0f s; peak %ld MB\n",
           frames / 44100.0, work, work / separate::Separator::segmentCount(frames), separator.timing().model,
           separator.timing().spectrogram, work / separate::Separator::segmentCount(frames) * 34, peakMb());
    for (int s = 0; s < kSources; ++s)
        printf("RESULT %-6s vs reference.py on the PC: SNR %.1f dB (worst segment %.1f dB)\n", kStemNames[s],
               stems[s].db(), worstChunk[s]);
    for (FILE* f : refs) fclose(f);
    return 0;
}

// Sines through the resampler against the ideal sine at the output rate: the SNR says both how
// clean and how well aligned (a 1-sample shift at 1 kHz would give 17 dB).
double sineSnr(int inRate, int outRate, int channels, bool toMono, double freq, dsp::ResampleQuality q, int64_t* outLen) {
    const int64_t n = int64_t(inRate) * 3;
    std::vector<float> in(size_t(n) * channels);
    for (int64_t i = 0; i < n; ++i)
        for (int c = 0; c < channels; ++c) in[i * channels + c] = float(0.5 * std::sin(2 * M_PI * freq * i / inRate + c));
    std::vector<float> out;
    std::string e = toMono ? dsp::resampleToMono(in.data(), n, inRate, outRate, out, q)
                           : dsp::resample(in.data(), n, channels, inRate, outRate, out, q);
    if (!e.empty()) {
        printf("ERROR %s\n", e.c_str());
        return -1;
    }
    const int outChannels = toMono ? 1 : channels;
    *outLen = int64_t(out.size() / outChannels);
    Snr snr;
    const int64_t edge = outRate / 20;  // the start and end see the silence around the sine
    for (int64_t k = edge; k < *outLen - edge; ++k) {
        for (int c = 0; c < outChannels; ++c) {
            double ideal = toMono ? 0.25 * (std::sin(2 * M_PI * freq * k / outRate) + std::sin(2 * M_PI * freq * k / outRate + 1))
                                  : 0.5 * std::sin(2 * M_PI * freq * k / outRate + c);
            float est = out[k * outChannels + c];
            snr.add(&ideal, &est, 1);
        }
    }
    return snr.db();
}

int resampleTest(const std::string& songPath) {
    const char* qName[] = {"Best", "Medium", "Fast"};
    const dsp::ResampleQuality qs[] = {dsp::ResampleQuality::Best, dsp::ResampleQuality::Medium, dsp::ResampleQuality::Fast};
    struct Case { int in, out, channels; bool mono; };
    for (Case cs : {Case{48000, 44100, 2, false}, Case{44100, 48000, 2, false}, Case{44100, 22050, 2, true}}) {
        for (double f : {100.0, 1000.0, 5000.0, 9000.0, 15000.0, 19000.0}) {
            if (f > 0.45 * std::min(cs.in, cs.out)) continue;
            int64_t len = 0;
            double db = sineSnr(cs.in, cs.out, cs.channels, cs.mono, f, dsp::ResampleQuality::Best, &len);
            const int64_t expected = dsp::Resampler::outputFrames(int64_t(cs.in) * 3, cs.in, cs.out);
            printf("RESULT sine %5.0f Hz, %d -> %d%s: SNR %.1f dB vs the ideal sine; length %lld (expected %lld)\n", f, cs.in,
                   cs.out, cs.mono ? " mono" : "", db, (long long)len, (long long)expected);
        }
    }

    std::vector<float> song;
    if (!readFloats(songPath, song)) {
        printf("can't read %s\n", songPath.c_str());
        return 1;
    }
    const int64_t frames = int64_t(song.size() / 2);
    printf("song: %.1f s\n", frames / 44100.0);
    std::vector<float> best;  // 44.1 -> 48 with Best, to compare the others with
    for (int qi = 0; qi < 3; ++qi) {
        std::vector<float> up, back, mono;
        auto t = Clock::now();
        std::string e = dsp::resample(song.data(), frames, 2, 44100, 48000, up, qs[qi]);
        const double upTime = since(t);
        t = Clock::now();
        if (e.empty()) e = dsp::resample(up.data(), int64_t(up.size() / 2), 2, 48000, 44100, back, qs[qi]);
        const double downTime = since(t);
        t = Clock::now();
        if (e.empty()) e = dsp::resampleToMono(song.data(), frames, 44100, 22050, mono, qs[qi]);
        const double monoTime = since(t);
        if (!e.empty()) {
            printf("ERROR %s\n", e.c_str());
            return 1;
        }
        if (qi == 0) {  // the song's 48 -> 44.1 as the pipeline does it: one thread per channel
            std::vector<float> parallel;
            t = Clock::now();
            e = dsp::resampleParallel(up.data(), int64_t(up.size() / 2), 2, 48000, 44100, parallel, qs[qi]);
            const double parallelTime = since(t);
            Snr same;
            same.add(back.data(), parallel.data(), std::min(back.size(), parallel.size()));
            printf("RESULT Best, 48 -> 44.1 kHz one thread per channel: %.2f s (vs %.2f s), vs one thread: SNR %.1f dB, "
                   "length %s\n",
                   parallelTime, downTime, same.db(), parallel.size() == back.size() ? "same" : "DIFFERENT");
        }
        Snr snr, vsBest;
        snr.add(song.data(), back.data(), std::min(song.size(), back.size()));
        if (qi == 0) best = up;
        vsBest.add(best.data(), up.data(), std::min(best.size(), up.size()));
        // Lengths follow the ceil rule each way: 44.1 -> 48 -> 44.1 can end a frame longer.
        const int64_t upExpected = dsp::Resampler::outputFrames(frames, 44100, 48000);
        const int64_t backExpected = dsp::Resampler::outputFrames(upExpected, 48000, 44100);
        const bool lengthsOk = int64_t(up.size() / 2) == upExpected && int64_t(back.size() / 2) == backExpected &&
                               int64_t(mono.size()) == dsp::Resampler::outputFrames(frames, 44100, 22050);
        printf("RESULT %s: song 44.1 -> 48 kHz in %.2f s, 48 -> 44.1 in %.2f s (round trip SNR %.1f dB), "
               "44.1 stereo -> 22.05 mono in %.2f s; lengths %s; 44.1 -> 48 vs Best: SNR %.1f dB; peak %ld MB\n",
               qName[qi], upTime, downTime, snr.db(), monoTime, lengthsOk ? "as expected" : "WRONG",
               qi == 0 ? INFINITY : vsBest.db(), peakMb());
    }
    return 0;
}

bool decodeOpus(const std::string& path, std::vector<float>& out) {
    int error = 0;
    OggOpusFile* f = op_open_file(path.c_str(), &error);
    if (!f) {
        printf("opusfile can't open %s (%d)\n", path.c_str(), error);
        return false;
    }
    out.clear();
    std::vector<float> buf(2 * 5760 * 4);
    for (;;) {
        int n = op_read_float_stereo(f, buf.data(), int(buf.size()));
        if (n == OP_HOLE) continue;
        if (n < 0) {
            printf("opusfile error %d\n", n);
            op_free(f);
            return false;
        }
        if (n == 0) break;
        out.insert(out.end(), buf.begin(), buf.begin() + 2 * n);
    }
    op_free(f);
    return true;
}

// The best alignment of b against a within +-range samples (mono sums), over a stretch of a.
int bestLag(const std::vector<float>& a, const std::vector<float>& b, int64_t from, int64_t count, int range) {
    double best = -1e300;
    int lag = 0;
    for (int l = -range; l <= range; ++l) {
        double s = 0;
        for (int64_t i = from; i < from + count; ++i) {
            int64_t j = i + l;
            if (j < 0 || 2 * j + 1 >= int64_t(b.size())) continue;
            s += double(a[2 * i] + a[2 * i + 1]) * double(b[2 * j] + b[2 * j + 1]);
        }
        if (s > best) {
            best = s;
            lag = l;
        }
    }
    return lag;
}

int opusTest(const std::string& songPath, const std::string& outPath, int bitrate) {
    // Edge cases first: the decoded length must be the input's, whatever it is.
    for (int64_t len : {int64_t(1), int64_t(311), int64_t(959), int64_t(960), int64_t(961), int64_t(48000 + 7)}) {
        std::vector<float> in(size_t(len) * 2);
        for (int64_t i = 0; i < len; ++i) in[2 * i] = in[2 * i + 1] = float(0.3 * std::sin(2 * M_PI * 440 * i / 48000));
        encode::OpusWriter w;
        std::string e = w.open(outPath, 2, {bitrate});
        if (e.empty()) e = w.write(in.data(), len);
        if (e.empty()) e = w.finish();
        std::vector<float> back;
        if (!e.empty() || !decodeOpus(outPath, back)) {
            printf("ERROR %s\n", e.c_str());
            return 1;
        }
        printf("RESULT Opus length check: %lld frames in, %lld out%s\n", (long long)len, (long long)(back.size() / 2),
               int64_t(back.size() / 2) == len ? "" : "  <-- DIFFERENT");
    }

    std::vector<float> song, song48;
    if (!readFloats(songPath, song)) {
        printf("can't read %s\n", songPath.c_str());
        return 1;
    }
    auto t = Clock::now();
    std::string e = dsp::resample(song.data(), int64_t(song.size() / 2), 2, 44100, 48000, song48);
    const double resampleTime = since(t);
    song.clear();
    song.shrink_to_fit();
    const int64_t frames = int64_t(song48.size() / 2);
    encode::OpusSettings settings;
    settings.bitrate = bitrate;
    settings.tags = {"ENCODER=OneDrop"};
    encode::OpusWriter writer;
    t = Clock::now();
    if (e.empty()) e = writer.open(outPath, 2, settings);
    // In pieces of 7 s, as the stems come out of the separation.
    for (int64_t pos = 0; e.empty() && pos < frames; pos += 309582) e = writer.write(song48.data() + 2 * pos, std::min<int64_t>(309582, frames - pos));
    if (e.empty()) e = writer.finish();
    const double encodeTime = since(t);
    if (!e.empty()) {
        printf("ERROR %s\n", e.c_str());
        return 1;
    }
    FILE* f = fopen(outPath.c_str(), "rb");
    fseek(f, 0, SEEK_END);
    const long bytes = ftell(f);
    fclose(f);
    std::vector<float> back;
    t = Clock::now();
    if (!decodeOpus(outPath, back)) return 1;
    const double decodeTime = since(t);
    Snr snr;
    snr.add(song48.data(), back.data(), std::min(song48.size(), back.size()));
    const int lag = bestLag(song48, back, 48000 * 30, 48000 * 2, 400);
    printf("RESULT Opus %d kb/s: %.1f s of 48 kHz stereo (resampled from 44.1 in %.2f s) encoded in %.2f s, %.2f MB = %.0f kb/s; "
           "pre-skip %d; decoded by opusfile in %.2f s: %lld frames (input %lld: %s), SNR %.1f dB, best alignment at %+d samples\n",
           bitrate / 1000, frames / 48000.0, resampleTime, encodeTime, bytes / 1e6, bytes * 8 / (frames / 48000.0) / 1000,
           writer.preSkip(), decodeTime, (long long)(back.size() / 2), (long long)frames,
           int64_t(back.size() / 2) == frames ? "same" : "DIFFERENT", snr.db(), lag);
    return 0;
}

// The app's whole job after the download, timed step by step: the download decoded (an Opus file
// made from the song first, as YouTube's is, not timed), then separate/song_pipeline.h; then its
// Opus stems decoded and compared with reference.py's (back at 44.1 kHz).
int pipelineTest(const std::string& dir, const std::string& songPath, const std::string& refPrefix,
                 const std::string& outDir, int bitrate, int quality, bool alongside) {
    const std::string download = outDir + "/download.opus";
    {
        std::vector<float> song, song48;
        if (!readFloats(songPath, song)) {
            printf("can't read %s\n", songPath.c_str());
            return 1;
        }
        std::string e = dsp::resample(song.data(), int64_t(song.size() / 2), 2, 44100, 48000, song48);
        encode::OpusWriter w;
        encode::OpusSettings s;
        s.bitrate = 160000;  // about YouTube's Opus (format 251)
        if (e.empty()) e = w.open(download, 2, s);
        if (e.empty()) e = w.write(song48.data(), int64_t(song48.size() / 2));
        if (e.empty()) e = w.finish();
        if (!e.empty()) {
            printf("ERROR %s\n", e.c_str());
            return 1;
        }
    }
    const int threads = separate::fastCores();
    std::string error;
    auto env = separate::makeOrtEnv(threads, &error);
    separate::Separator separator;
    auto t = Clock::now();
    if (env) error = separator.load(*env, dir + "/htdemucs_part0.onnx", dir + "/htdemucs_part1.onnx", threads);
    if (!error.empty()) {
        printf("ERROR %s\n", error.c_str());
        return 1;
    }
    const double loadTime = since(t);

    const auto start = Clock::now();
    std::vector<float> song48;
    if (!decodeOpus(download, song48)) return 1;
    const double decodeTime = since(start);
    separate::SongSettings settings;
    settings.outDir = outDir;
    settings.bitrate = bitrate;
    settings.quality = quality == 1 ? dsp::ResampleQuality::Medium : quality == 2 ? dsp::ResampleQuality::Fast
                                                                                  : dsp::ResampleQuality::Best;
    settings.encodeAlongside = alongside;
    separate::SongResult r;
    const double seconds = song48.size() / 2 / 48000.0;
    auto last = Clock::now();
    error = separate::processSong(separator, std::move(song48), settings, r,
                                  [&](int done, int total) {
                                      if (done % 5 == 0 || done == total)
                                          printf("  %d/%d: %.0f s; last segment %.2f s; peak %ld MB\n", done, total,
                                                 since(start), since(last), peakMb());
                                      last = Clock::now();
                                  });
    const double took = since(start);
    if (!error.empty()) {
        printf("ERROR %s\n", error.c_str());
        return 1;
    }
    const char* qName = quality == 1 ? "Medium" : quality == 2 ? "Fast" : "Best";
    printf("RESULT pipeline (stems encoded %s, %s resampling, %d kb/s): %.1f s song done in %.1f s; peak %ld MB\n",
           alongside ? "alongside the model, efficient cores" : "after the model, one thread each", qName, bitrate / 1000,
           seconds, took, peakMb());
    printf("RESULT   model loaded beforehand in %.2f s (not counted)\n", loadTime);
    printf("RESULT   decode the download (opusfile)   %6.2f s\n", decodeTime);
    printf("RESULT   48 -> 44.1 kHz (2 threads)       %6.2f s\n", r.resampleSeconds);
    printf("RESULT   BPM                              %6.2f s  (%.1f)\n", r.bpmSeconds, r.bpm);
    printf("RESULT   separation                       %6.2f s  (model %.1f s, spectrogram and blending %.1f s)\n",
           r.separateSeconds, separator.timing().model, separator.timing().spectrogram);
    printf("RESULT   after it, stems' files finished  %6.2f s\n", r.finishSeconds);
    printf("RESULT   alongside, efficient cores: chord input (bass + other, %.1f s at 22050 Hz mono) %.2f s\n",
           r.chordInput.size() / 22050.0, r.chordSeconds);
    for (int s = 0; s < kSources; ++s)
        printf("RESULT   %-6s 44.1 -> 48 kHz %5.2f s, Opus %5.2f s (inside its thread)\n", kStemNames[s],
               r.stemResampleSeconds[s], r.stemEncodeSeconds[s]);

    for (int s = 0; s < kSources; ++s) {
        const std::string path = outDir + "/" + kStemNames[s] + ".opus";
        std::vector<float> decoded, back, ref;
        if (!decodeOpus(path, decoded) || !readFloats(refPrefix + "_" + kStemNames[s] + ".f32", ref)) return 1;
        FILE* f = fopen(path.c_str(), "rb");
        fseek(f, 0, SEEK_END);
        const long bytes = ftell(f);
        fclose(f);
        dsp::resample(decoded.data(), int64_t(decoded.size() / 2), 2, 48000, 44100, back);
        Snr snr;
        snr.add(ref.data(), back.data(), std::min(ref.size(), back.size()));
        printf("RESULT %-6s %s: %.2f MB (%.0f kb/s), %lld frames at 48 kHz; decoded and back at 44.1 kHz vs "
               "reference.py: SNR %.1f dB\n",
               kStemNames[s], path.c_str(), bytes / 1e6, bytes * 8 / seconds / 1000, (long long)(decoded.size() / 2),
               snr.db());
    }
    // The chords' input against the same made from reference.py's stems: bass + other (it should
    // match, up to what the download's Opus changed) and all four (it shouldn't).
    std::vector<float> ref[kSources];
    for (int s = 0; s < kSources; ++s)
        if (!readFloats(refPrefix + "_" + kStemNames[s] + ".f32", ref[s])) return 1;
    for (bool all : {false, true}) {
        std::vector<float> mix(ref[0].size());
        for (size_t i = 0; i < mix.size(); ++i)
            mix[i] = all ? ref[0][i] + ref[1][i] + ref[2][i] + ref[3][i] : ref[1][i] + ref[2][i];
        std::vector<float> mono;
        dsp::resampleToMono(mix.data(), int64_t(mix.size() / 2), 44100, 22050, mono);
        // Scale: the pipeline's mono is (bL + bR + oL + oR) / 4, resampleToMono's (L + R) / 2.
        for (float& v : mono) v *= 0.5f;
        Snr snr;
        snr.add(mono.data(), r.chordInput.data(), std::min(mono.size(), r.chordInput.size()));
        printf("RESULT chord input vs reference.py's %s, mono 22050 Hz: SNR %.1f dB\n",
               all ? "4 stems (the whole mix)" : "bass + other", snr.db());
    }
    return 0;
}

int bpmTest(int argc, char** argv) {
    for (int i = 2; i < argc; ++i) {
        std::vector<float> x;
        if (!readFloats(argv[i], x)) {
            printf("can't read %s\n", argv[i]);
            return 1;
        }
        auto t = Clock::now();
        const double bpm = dsp::detectBpm(x.data(), int64_t(x.size() / 2), 2, 44100);
        printf("RESULT BPM %.1f  %s (%.3f s)\n", bpm, argv[i], since(t));
    }
    return 0;
}

}  // namespace

int main(int argc, char** argv) {
    setvbuf(stdout, nullptr, _IOLBF, 0);
    const std::string cmd = argc > 1 ? argv[1] : "";
    if (cmd == "segment" && argc >= 3) return segmentTest(argv[2], argc > 3 ? atoi(argv[3]) : 0);
    if (cmd == "song" && argc >= 5) return songTest(argv[2], argv[3], argv[4], argc > 5 ? atoi(argv[5]) : 0);
    if (cmd == "resample" && argc >= 3) return resampleTest(argv[2]);
    if (cmd == "opus" && argc >= 4) return opusTest(argv[2], argv[3], argc > 4 ? atoi(argv[4]) : 192000);
    if (cmd == "bpm" && argc >= 3) return bpmTest(argc, argv);
    if (cmd == "pipeline" && argc >= 6)
        return pipelineTest(argv[2], argv[3], argv[4], argv[5], argc > 6 ? atoi(argv[6]) : 192000, argc > 7 ? atoi(argv[7]) : 0,
                            argc > 8 && atoi(argv[8]) == 1);  // 1: stems encoded alongside the model
    fprintf(stderr, "usage: see the top of test_main.cpp\n");
    return 2;
}
