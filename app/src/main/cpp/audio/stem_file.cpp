#include "audio/stem_file.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cstdio>
#include <memory>

#include <opusfile.h>

namespace onedrop::audio {

StemFile::~StemFile() {
    if (map_) munmap(map_, mapSize_);
}

std::string StemFile::decode(const std::string& opusPath, const std::string& pcmPath) {
    int error = 0;
    std::unique_ptr<OggOpusFile, decltype(&op_free)> file(op_open_file(opusPath.c_str(), &error), &op_free);
    if (!file) return "can't open " + opusPath + " (opusfile error " + std::to_string(error) + ")";

    const std::string part = pcmPath + ".part";
    std::unique_ptr<FILE, decltype(&fclose)> out(fopen(part.c_str(), "wb"), &fclose);
    if (!out) return "can't write " + part;
    std::vector<opus_int16> buffer(kChannels * 5760 * 4);  // 4 x 120 ms, Opus's largest frame
    for (;;) {
        int n = op_read_stereo(file.get(), buffer.data(), int(buffer.size()));
        if (n == OP_HOLE) continue;  // a gap in the stream: skip it
        if (n < 0) {
            out.reset();
            remove(part.c_str());
            return "decoding " + opusPath + " failed (opusfile error " + std::to_string(n) + ")";
        }
        if (n == 0) break;
        if (fwrite(buffer.data(), sizeof(opus_int16) * kChannels, size_t(n), out.get()) != size_t(n)) {
            out.reset();
            remove(part.c_str());
            return "can't write " + part + " (disk full?)";
        }
    }
    if (fflush(out.get()) != 0) return "can't write " + part;
    out.reset();
    if (rename(part.c_str(), pcmPath.c_str()) != 0) return "can't rename " + part;
    decodedNow_ = true;
    return "";
}

std::string StemFile::open(const std::string& opusPath, const std::string& pcmPath, int peakCount) {
    struct stat st {};
    if (stat(pcmPath.c_str(), &st) != 0) {
        std::string error = decode(opusPath, pcmPath);
        if (!error.empty()) return error;
        if (stat(pcmPath.c_str(), &st) != 0) return "no " + pcmPath + " after decoding";
    }
    frames_ = st.st_size / int64_t(sizeof(int16_t) * kChannels);
    if (frames_ > 0) {
        int fd = ::open(pcmPath.c_str(), O_RDONLY | O_CLOEXEC);
        if (fd < 0) return "can't open " + pcmPath;
        mapSize_ = size_t(st.st_size);
        map_ = mmap(nullptr, mapSize_, PROT_READ, MAP_SHARED, fd, 0);
        ::close(fd);  // the mapping keeps the file
        if (map_ == MAP_FAILED) {
            map_ = nullptr;
            return "can't map " + pcmPath;
        }
        data_ = static_cast<const int16_t*>(map_);
    }
    computePeaks(peakCount);
    return "";
}

// As the desktop's audio/peaks.ts: min and max of each bucket, here of (L + R) / 2.
void StemFile::computePeaks(int count) {
    peaks_.assign(size_t(count) * 2, 0.f);
    if (frames_ == 0 || count <= 0) return;
    const double bucket = double(frames_) / count;
    for (int b = 0; b < count; ++b) {
        int64_t from = int64_t(b * bucket);
        int64_t to = std::min<int64_t>(frames_, int64_t((b + 1) * bucket));
        int lo = 0, hi = 0;
        for (int64_t i = from; i < to; ++i) {
            int v = (int(data_[2 * i]) + int(data_[2 * i + 1])) / 2;
            lo = std::min(lo, v);
            hi = std::max(hi, v);
        }
        peaks_[2 * b] = lo / 32768.f;
        peaks_[2 * b + 1] = hi / 32767.f;
    }
}

}  // namespace onedrop::audio
