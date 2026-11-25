// JNI for tn.onedropmusic.app.audio.NativePlayer: a thin shell over audio/player.h.

#include <jni.h>

#include <string>
#include <vector>

#include "audio/player.h"

using onedrop::audio::Player;
using onedrop::audio::StemSpec;

namespace {

Player* player(jlong handle) { return reinterpret_cast<Player*>(handle); }

std::string string(JNIEnv* env, jstring s) {
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

std::vector<std::string> strings(JNIEnv* env, jobjectArray array) {
    std::vector<std::string> out;
    for (jsize i = 0; i < env->GetArrayLength(array); ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(array, i));
        out.push_back(string(env, s));
        env->DeleteLocalRef(s);
    }
    return out;
}

std::vector<bool> booleans(JNIEnv* env, jbooleanArray array) {
    std::vector<jboolean> raw(size_t(env->GetArrayLength(array)));
    env->GetBooleanArrayRegion(array, 0, jsize(raw.size()), raw.data());
    return {raw.begin(), raw.end()};
}

}  // namespace

#define JNI_METHOD(ret, name) extern "C" JNIEXPORT ret JNICALL Java_tn_onedropmusic_app_audio_NativePlayer_##name

JNI_METHOD(jlong, nativeCreate)(JNIEnv*, jobject) { return reinterpret_cast<jlong>(new Player()); }

JNI_METHOD(void, nativeDestroy)(JNIEnv*, jobject, jlong h) { delete player(h); }

JNI_METHOD(jstring, nativeOpen)(JNIEnv* env, jobject, jlong h, jobjectArray opus, jobjectArray pcm, jbooleanArray pitched,
                                jbooleanArray formants) {
    auto opusPaths = strings(env, opus), pcmPaths = strings(env, pcm);
    auto pitch = booleans(env, pitched), formant = booleans(env, formants);
    std::vector<StemSpec> stems;
    for (size_t i = 0; i < opusPaths.size(); ++i) stems.push_back({opusPaths[i], pcmPaths[i], pitch[i], formant[i]});
    std::string error = player(h)->open(stems);
    return error.empty() ? nullptr : env->NewStringUTF(error.c_str());
}

JNI_METHOD(jdouble, nativeDuration)(JNIEnv*, jobject, jlong h) { return player(h)->duration(); }

JNI_METHOD(jfloatArray, nativePeaks)(JNIEnv* env, jobject, jlong h, jint stem) {
    auto peaks = player(h)->peaks(stem);
    jfloatArray out = env->NewFloatArray(jsize(peaks.size()));
    env->SetFloatArrayRegion(out, 0, jsize(peaks.size()), peaks.data());
    return out;
}

JNI_METHOD(void, nativePlay)(JNIEnv*, jobject, jlong h) { player(h)->play(); }
JNI_METHOD(void, nativePause)(JNIEnv*, jobject, jlong h) { player(h)->pause(); }
JNI_METHOD(void, nativeSeek)(JNIEnv*, jobject, jlong h, jdouble seconds) { player(h)->seek(seconds); }
JNI_METHOD(void, nativeSetRate)(JNIEnv*, jobject, jlong h, jdouble rate) { player(h)->setRate(rate); }
JNI_METHOD(void, nativeSetSemitones)(JNIEnv*, jobject, jlong h, jdouble st) { player(h)->setSemitones(st); }
JNI_METHOD(void, nativeSetLoop)(JNIEnv*, jobject, jlong h, jboolean on, jdouble a, jdouble b) { player(h)->setLoop(on, a, b); }
JNI_METHOD(void, nativeSetStemGain)(JNIEnv*, jobject, jlong h, jint i, jfloat g) { player(h)->setStemGain(i, g); }
JNI_METHOD(void, nativeSetStemMuted)(JNIEnv*, jobject, jlong h, jint i, jboolean m) { player(h)->setStemMuted(i, m); }
JNI_METHOD(void, nativeSetStemSolo)(JNIEnv*, jobject, jlong h, jint i, jboolean s) { player(h)->setStemSolo(i, s); }
JNI_METHOD(jdouble, nativePosition)(JNIEnv*, jobject, jlong h) { return player(h)->position(); }
JNI_METHOD(jboolean, nativePlaying)(JNIEnv*, jobject, jlong h) { return player(h)->playing(); }
JNI_METHOD(jstring, nativeStats)(JNIEnv* env, jobject, jlong h) { return env->NewStringUTF(player(h)->stats().c_str()); }
