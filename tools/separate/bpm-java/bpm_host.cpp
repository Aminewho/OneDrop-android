// The C++ BPM (app/src/main/cpp/dsp/bpm.cpp) on the PC, on 16-bit WAVs, to compare with the
// desktop's Java (run.sh) on many inputs quickly. The phone runs the same code (separate_test bpm).
//   g++ -O2 -std=c++20 -I app/src/main/cpp tools/separate/bpm-java/bpm_host.cpp app/src/main/cpp/dsp/bpm.cpp -o <exe>
//   <exe> a.wav b.wav ...

#include <cstdio>
#include <cstring>
#include <vector>

#include "dsp/bpm.h"

int main(int argc, char** argv) {
    for (int i = 1; i < argc; ++i) {
        FILE* f = fopen(argv[i], "rb");
        if (!f) {
            printf("can't read %s\n", argv[i]);
            return 1;
        }
        std::vector<unsigned char> bytes;
        unsigned char buf[65536];
        for (size_t n; (n = fread(buf, 1, sizeof buf, f)) > 0;) bytes.insert(bytes.end(), buf, buf + n);
        fclose(f);
        // RIFF chunks: "fmt " for the channels and rate, "data" for the samples (16-bit PCM only).
        int channels = 0, rate = 0;
        const int16_t* data = nullptr;
        size_t dataBytes = 0;
        for (size_t p = 12; p + 8 <= bytes.size();) {
            uint32_t size;
            memcpy(&size, &bytes[p + 4], 4);
            if (!memcmp(&bytes[p], "fmt ", 4)) {
                channels = bytes[p + 10] | bytes[p + 11] << 8;
                memcpy(&rate, &bytes[p + 12], 4);
            } else if (!memcmp(&bytes[p], "data", 4)) {
                data = reinterpret_cast<const int16_t*>(&bytes[p + 8]);
                dataBytes = std::min<size_t>(size, bytes.size() - p - 8);
                break;
            }
            p += 8 + size + (size & 1);
        }
        if (!data || channels <= 0) {
            printf("not a 16-bit WAV: %s\n", argv[i]);
            return 1;
        }
        const int64_t frames = int64_t(dataBytes / 2 / channels);
        printf("C++ BPM %.1f  %s\n", onedrop::dsp::detectBpm16(data, frames, channels, rate), argv[i]);
    }
    return 0;
}
