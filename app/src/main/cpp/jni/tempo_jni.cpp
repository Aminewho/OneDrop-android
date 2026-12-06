// JNI for tn.onedropmusic.app.video.TempoStream: a thin shell over audio/tempo_stream.h.

#include <jni.h>

#include "audio/tempo_stream.h"

using onedrop::audio::TempoStream;

namespace {
TempoStream* stream(jlong handle) { return reinterpret_cast<TempoStream*>(handle); }
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_tn_onedropmusic_app_video_TempoStream_nativeCreate(JNIEnv*, jclass, jint channels, jint sampleRate, jdouble speed) {
    return reinterpret_cast<jlong>(new TempoStream(channels, sampleRate, speed));
}

JNIEXPORT void JNICALL Java_tn_onedropmusic_app_video_TempoStream_nativeQueue(JNIEnv* env, jclass, jlong handle, jshortArray samples, jint frames) {
    auto* data = env->GetShortArrayElements(samples, nullptr);
    stream(handle)->queue(reinterpret_cast<const int16_t*>(data), frames);
    env->ReleaseShortArrayElements(samples, data, JNI_ABORT);
}

JNIEXPORT void JNICALL Java_tn_onedropmusic_app_video_TempoStream_nativeEnd(JNIEnv*, jclass, jlong handle) {
    stream(handle)->end();
}

JNIEXPORT jint JNICALL Java_tn_onedropmusic_app_video_TempoStream_nativePending(JNIEnv*, jclass, jlong handle) {
    return stream(handle)->pending();
}

JNIEXPORT jint JNICALL Java_tn_onedropmusic_app_video_TempoStream_nativeRead(JNIEnv* env, jclass, jlong handle, jshortArray samples, jint maxFrames) {
    auto* data = env->GetShortArrayElements(samples, nullptr);
    const int frames = stream(handle)->read(reinterpret_cast<int16_t*>(data), maxFrames);
    env->ReleaseShortArrayElements(samples, data, 0);
    return frames;
}

JNIEXPORT void JNICALL Java_tn_onedropmusic_app_video_TempoStream_nativeDestroy(JNIEnv*, jclass, jlong handle) {
    delete stream(handle);
}

}  // extern "C"
