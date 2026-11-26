// JNI for tn.onedropmusic.app.separate.NativeSeparator: a song's whole native job, from its
// downloaded (or imported) audio to its four Opus stems, BPM, chords and the key's input.
//
//   1. the input to 48 kHz stereo floats: an Ogg Opus file (opusfile; YouTube's Opus, remuxed
//      from WebM by the app), or raw 16-bit PCM at any rate (what Android's decoders give for the
//      rest: AAC downloads, imported files), resampled;
//   2. separate::processSong (separate/song_pipeline.h): the stems' files, the BPM, the chords'
//      input (bass + other, mono 22050 Hz);
//   3. the separation model unloaded (0.6 GB), then the chord model loaded and run
//      (chords/chords.h), and unloaded.
//
// One NativeSeparator per song: it loads the separation model (1.2-1.8 s) and gives it back after.
// ONNX Runtime's environment is the process's, made once (sharedEnv): the first environment sets
// the thread pool for every session, and the separation's sessions need a global pool.

#include <jni.h>

#include <android/log.h>

#include <atomic>
#include <cstdio>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include <opusfile.h>

#include "chords/chords.h"
#include "chords/hmm.h"
#include "dsp/resampler.h"
#include "separate/ort_env.h"
#include "separate/separator.h"
#include "separate/song_pipeline.h"

#define LOG_TAG "OneDropSeparate"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

using namespace onedrop;

Ort::Env* sharedEnv(std::string* error) {
    static std::mutex mutex;
    static std::unique_ptr<Ort::Env> env;
    std::lock_guard<std::mutex> lock(mutex);
    if (!env) env = separate::makeOrtEnv(0, error);  // 0: the fast cores
    return env.get();
}

struct Handle {
    separate::Separator separator;
    std::atomic<bool> cancel{false};
};

std::string utf8(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string result = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return result;
}

// An Ogg Opus file, as opusfile gives it: 48 kHz stereo floats.
std::string decodeOpus(const std::string& path, std::vector<float>& out) {
    int error = 0;
    std::unique_ptr<OggOpusFile, decltype(&op_free)> file(op_open_file(path.c_str(), &error), &op_free);
    if (!file) return "can't open " + path + " (opusfile error " + std::to_string(error) + ")";
    const ogg_int64_t total = op_pcm_total(file.get(), -1);
    if (total > 0) out.reserve(size_t(total) * 2);
    std::vector<float> buffer(2 * 5760 * 4);  // 4 x 120 ms, Opus's largest frame
    for (;;) {
        const int n = op_read_float_stereo(file.get(), buffer.data(), int(buffer.size()));
        if (n == OP_HOLE) continue;  // a gap in the stream: skip it
        if (n < 0) return "decoding " + path + " failed (opusfile error " + std::to_string(n) + ")";
        if (n == 0) return "";
        out.insert(out.end(), buffer.begin(), buffer.begin() + 2 * n);
    }
}

// Raw interleaved 16-bit PCM (1 or 2 channels, any rate) to 48 kHz stereo floats.
std::string readPcm(const std::string& path, int rate, int channels, std::vector<float>& out) {
    if (channels < 1 || channels > 2 || rate < 8000) return "unsupported audio: " + std::to_string(channels) +
                                                             " channels at " + std::to_string(rate) + " Hz";
    std::unique_ptr<FILE, decltype(&fclose)> file(fopen(path.c_str(), "rb"), &fclose);
    if (!file) return "can't open " + path;
    std::vector<float> stereo;
    std::vector<int16_t> buffer(size_t(channels) * 65536);
    for (;;) {
        const size_t n = fread(buffer.data(), sizeof(int16_t) * channels, 65536, file.get());
        for (size_t i = 0; i < n; ++i) {
            const float l = buffer[i * channels] / 32768.f;
            const float r = channels == 2 ? buffer[i * channels + 1] / 32768.f : l;
            stereo.push_back(l);
            stereo.push_back(r);
        }
        if (n < 65536) break;
    }
    if (rate == 48000) {
        out = std::move(stereo);
        return "";
    }
    return dsp::resampleParallel(stereo.data(), int64_t(stereo.size() / 2), 2, rate, 48000, out);
}

// Steps 2 and 3, then the Kotlin Result.
jobject finish(JNIEnv* env, Handle* handle, std::string error, std::vector<float> song48, jstring outDir,
               jint bitrate, jstring chordModel, jobject listener) {
    separate::SongResult result;
    jclass listenerClass = env->GetObjectClass(listener);
    jmethodID onProgress = env->GetMethodID(listenerClass, "onProgress", "(II)V");
    jmethodID onChords = env->GetMethodID(listenerClass, "onChords", "()V");
    if (error.empty()) {
        separate::SongSettings settings;
        settings.outDir = utf8(env, outDir);
        if (bitrate > 0) settings.bitrate = bitrate;
        error = separate::processSong(handle->separator, std::move(song48), settings, result,
                                      [&](int done, int total) {
                                          env->CallVoidMethod(listener, onProgress, jint(done), jint(total));
                                          if (env->ExceptionCheck()) handle->cancel = true;  // thrown in Kotlin: stop
                                      },
                                      &handle->cancel);
    }
    handle->separator.unload();  // its 0.6 GB, before the chords' model
    if (env->ExceptionCheck()) return nullptr;

    // The chords: if they fail, the song is still there (no chords, the key from the audio).
    std::string chordsJson, chordsError;
    const std::string modelPath = utf8(env, chordModel);
    if (error.empty() && !modelPath.empty() && !result.chordInput.empty()) {
        env->CallVoidMethod(listener, onChords);
        if (env->ExceptionCheck()) return nullptr;
        std::string envError;
        Ort::Env* ort = sharedEnv(&envError);
        chords::ChordNetwork network;
        chordsError = ort ? network.load(*ort, modelPath) : envError;
        std::vector<chords::Chord> found;
        chords::Timing timing;
        if (chordsError.empty()) {
            chordsError = chords::recognizeChords(network, result.chordInput.data(), result.chordInput.size(), found,
                                                  &timing, &handle->cancel);
        }
        network.unload();
        if (chordsError.empty()) {
            chordsJson = chords::chordsJson(found);
            LOGI("chords: %zu in %.1f s (CQT %.1f s, network %.1f s)", found.size(),
                 timing.tuning + timing.cqt + timing.network + timing.decode, timing.cqt, timing.network);
        }
        if (handle->cancel) error = "cancelled";
    }
    LOGI("separated in %.1f s (to 44.1 kHz %.1f s, model %.1f s, stems' files %.1f s); %s",
         result.resampleSeconds + result.separateSeconds + result.finishSeconds, result.resampleSeconds,
         result.separateSeconds, result.finishSeconds, error.empty() ? "ok" : error.c_str());

    jfloatArray keyInput = nullptr;
    if (error.empty()) {
        keyInput = env->NewFloatArray(jsize(result.chordInput.size()));
        if (!keyInput) return nullptr;  // OutOfMemoryError pending
        env->SetFloatArrayRegion(keyInput, 0, jsize(result.chordInput.size()), result.chordInput.data());
    }
    jclass resultClass = env->FindClass("tn/onedropmusic/app/separate/NativeSeparator$Result");
    jmethodID init = env->GetMethodID(resultClass, "<init>", "(Ljava/lang/String;DLjava/lang/String;Ljava/lang/String;[F)V");
    return env->NewObject(resultClass, init, env->NewStringUTF(error.c_str()), jdouble(result.bpm),
                          chordsJson.empty() ? nullptr : env->NewStringUTF(chordsJson.c_str()),
                          chordsError.empty() ? nullptr : env->NewStringUTF(chordsError.c_str()), keyInput);
}

}  // namespace

#define JNI_METHOD(ret, name) extern "C" JNIEXPORT ret JNICALL Java_tn_onedropmusic_app_separate_NativeSeparator_##name

JNI_METHOD(jlong, nativeCreate)(JNIEnv* env, jclass, jstring part0, jstring part1) {
    auto handle = std::make_unique<Handle>();
    std::string error;
    Ort::Env* ort = sharedEnv(&error);
    if (ort) error = handle->separator.load(*ort, utf8(env, part0), utf8(env, part1), separate::fastCores());
    if (!error.empty()) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(handle.release());
}

JNI_METHOD(jobject, nativeProcessOpus)(JNIEnv* env, jobject, jlong ptr, jstring input, jstring outDir, jint bitrate,
                                       jstring chordModel, jobject listener) {
    auto* handle = reinterpret_cast<Handle*>(ptr);
    handle->cancel = false;
    std::vector<float> song48;
    std::string error = decodeOpus(utf8(env, input), song48);
    return finish(env, handle, std::move(error), std::move(song48), outDir, bitrate, chordModel, listener);
}

JNI_METHOD(jobject, nativeProcessPcm)(JNIEnv* env, jobject, jlong ptr, jstring input, jint rate, jint channels,
                                      jstring outDir, jint bitrate, jstring chordModel, jobject listener) {
    auto* handle = reinterpret_cast<Handle*>(ptr);
    handle->cancel = false;
    std::vector<float> song48;
    std::string error = readPcm(utf8(env, input), rate, channels, song48);
    return finish(env, handle, std::move(error), std::move(song48), outDir, bitrate, chordModel, listener);
}

JNI_METHOD(void, nativeCancel)(JNIEnv*, jobject, jlong ptr) {
    if (ptr) reinterpret_cast<Handle*>(ptr)->cancel = true;
}

JNI_METHOD(void, nativeDestroy)(JNIEnv*, jobject, jlong ptr) { delete reinterpret_cast<Handle*>(ptr); }
