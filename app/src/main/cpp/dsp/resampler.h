#pragma once

#include <cstdint>
#include <string>
#include <vector>

struct SRC_STATE_tag;

namespace onedrop::dsp {

// libsamplerate's band-limited sinc converters (third_party/libsamplerate, BSD). Its documentation:
// all three have a worst-case SNR of 97 dB, and keep 97 % (Best), 90 % (Medium) or 80 % (Fast) of
// the lower rate's band; each is several times faster than the one before.
enum class ResampleQuality { Best, Medium, Fast };

// Sample-rate conversion of interleaved float audio, fed in pieces. The output is aligned with the
// input (output frame k is input time k / outRate: no delay to remove) and, once the last piece
// is in, exactly outputFrames(all input frames) long: ceil(in * outRate / inRate), the output
// frames that fall within the input's span.
//
// Uses in the app: the download (Opus decodes at 48 kHz) to 44.1 kHz for the separation; the
// stems back to 48 kHz for their Opus files; the mix to mono 22050 Hz for the chord recognizer.
class Resampler {
public:
    Resampler() = default;
    Resampler(const Resampler&) = delete;
    Resampler& operator=(const Resampler&) = delete;
    ~Resampler();

    // Returns "" or an error message.
    std::string init(int channels, int inRate, int outRate, ResampleQuality quality = ResampleQuality::Best);

    // Converts `frames` more input frames and appends the output to `out`. `last`: this is the
    // end of the input (it may be empty): the converter's tail is flushed. Returns "" or an error.
    std::string process(const float* in, int64_t frames, bool last, std::vector<float>& out);

    int64_t framesIn() const { return in_; }
    int64_t framesOut() const { return out_; }
    static int64_t outputFrames(int64_t inFrames, int inRate, int outRate);

private:
    SRC_STATE_tag* state_ = nullptr;
    int channels_ = 0, inRate_ = 0, outRate_ = 0;
    double ratio_ = 1;
    int64_t in_ = 0, out_ = 0;
    std::vector<float> buffer_;
};

// A whole buffer at once. Returns "" or an error message.
std::string resample(const float* in, int64_t frames, int channels, int inRate, int outRate, std::vector<float>& out,
                     ResampleQuality quality = ResampleQuality::Best);

// The same, each channel on its own thread (libsamplerate runs on one core): about twice as fast
// for stereo. For the song's 48 -> 44.1 kHz, which the separation waits for.
std::string resampleParallel(const float* in, int64_t frames, int channels, int inRate, int outRate,
                             std::vector<float>& out, ResampleQuality quality = ResampleQuality::Best);

// Stereo to mono (the mean of the two channels, as librosa's to_mono) at another rate: the chord
// recognizer's input (44100 Hz stereo -> 22050 Hz mono). Returns "" or an error message.
std::string resampleToMono(const float* stereo, int64_t frames, int inRate, int outRate, std::vector<float>& out,
                           ResampleQuality quality = ResampleQuality::Best);

}  // namespace onedrop::dsp
