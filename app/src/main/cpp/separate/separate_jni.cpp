// JNI for the separation, for a Kotlin class (suggested; tools/separate/README.md, "Integration"):
//
//   package tn.onedropmusic.app.separate
//   class NativeSeparator(part0: String, part1: String, threads: Int = 0) : AutoCloseable {
//       interface Listener { fun onProgress(done: Int, total: Int) }
//       class Result(@JvmField val error: String, @JvmField val bpm: Double, @JvmField val chordInput: FloatArray?)
//       private var handle = nativeCreate(part0, part1, threads)
//       fun process(inputOpus: String, outDir: String, bitrate: Int, listener: Listener) =
//           nativeProcess(handle, inputOpus, outDir, bitrate, listener)
//       fun cancel() = nativeCancel(handle)
//       override fun close() { nativeDestroy(handle); handle = 0 }
//       private external fun nativeProcess(handle: Long, inputOpus: String, outDir: String, bitrate: Int, listener: Listener): Result
//       private external fun nativeCancel(handle: Long)
//       private external fun nativeDestroy(handle: Long)
//       companion object {
//           init { System.loadLibrary("onedrop_core") }
//           @JvmStatic private external fun nativeCreate(part0: String, part1: String, threads: Int): Long
//       }
//   }

#include <jni.h>

#include <atomic>
#include <memory>
#include <string>
#include <vector>

#include <opusfile.h>

#include "separate/ort_env.h"
#include "separate/separator.h"
#include "separate/song_pipeline.h"

namespace {

using namespace onedrop::separate;

// One per process: it holds ONNX Runtime's environment (one per process, see ort_env.h) and the
// loaded model (~0.6 GB resident).
struct Handle {
    std::unique_ptr<Ort::Env> env;
    Separator separator;
    std::atomic<bool> cancel{false};
};

std::string utf8(JNIEnv* env, jstring s) {
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string result = chars ? chars : "";
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return result;
}

// The download, as opusfile gives it: 48 kHz stereo floats.
std::string decode(const std::string& path, std::vector<float>& out) {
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

}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_tn_onedropmusic_app_separate_NativeSeparator_nativeCreate(
    JNIEnv* env, jclass, jstring part0, jstring part1, jint threads) {
    auto handle = std::make_unique<Handle>();
    const int n = threads > 0 ? threads : fastCores();
    std::string error;
    handle->env = makeOrtEnv(n, &error);
    if (handle->env) error = handle->separator.load(*handle->env, utf8(env, part0), utf8(env, part1), n);
    if (!error.empty()) {
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(handle.release());
}

// Blocks for the whole song (minutes): call it from the foreground service's worker thread. The
// listener is called on that same thread after each segment.
extern "C" JNIEXPORT jobject JNICALL Java_tn_onedropmusic_app_separate_NativeSeparator_nativeProcess(
    JNIEnv* env, jobject, jlong ptr, jstring inputOpus, jstring outDir, jint bitrate, jobject listener) {
    auto* handle = reinterpret_cast<Handle*>(ptr);
    handle->cancel = false;
    SongResult result;
    std::vector<float> song48;
    std::string error = decode(utf8(env, inputOpus), song48);
    if (error.empty()) {
        SongSettings settings;
        settings.outDir = utf8(env, outDir);
        if (bitrate > 0) settings.bitrate = bitrate;
        jmethodID onProgress = env->GetMethodID(env->GetObjectClass(listener), "onProgress", "(II)V");
        error = processSong(handle->separator, std::move(song48), settings, result,
                            [&](int done, int total) {
                                env->CallVoidMethod(listener, onProgress, jint(done), jint(total));
                                if (env->ExceptionCheck()) handle->cancel = true;  // thrown in Kotlin: stop
                            },
                            &handle->cancel);
    }
    if (env->ExceptionCheck()) return nullptr;  // the listener's exception goes on to the caller

    jfloatArray chords = nullptr;
    if (error.empty()) {
        chords = env->NewFloatArray(jsize(result.chordInput.size()));
        if (!chords) return nullptr;  // OutOfMemoryError pending
        env->SetFloatArrayRegion(chords, 0, jsize(result.chordInput.size()), result.chordInput.data());
    }
    jclass resultClass = env->FindClass("tn/onedropmusic/app/separate/NativeSeparator$Result");
    jmethodID init = env->GetMethodID(resultClass, "<init>", "(Ljava/lang/String;D[F)V");
    return env->NewObject(resultClass, init, env->NewStringUTF(error.c_str()), jdouble(result.bpm), chords);
}

extern "C" JNIEXPORT void JNICALL Java_tn_onedropmusic_app_separate_NativeSeparator_nativeCancel(JNIEnv*, jobject,
                                                                                                jlong ptr) {
    if (ptr) reinterpret_cast<Handle*>(ptr)->cancel = true;
}

extern "C" JNIEXPORT void JNICALL Java_tn_onedropmusic_app_separate_NativeSeparator_nativeDestroy(JNIEnv*, jobject,
                                                                                                 jlong ptr) {
    delete reinterpret_cast<Handle*>(ptr);
}
