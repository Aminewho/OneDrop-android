#include <jni.h>

#include "bench/player_bench.h"

extern "C" JNIEXPORT jstring JNICALL
Java_tn_onedropmusic_app_bench_NativeBench_playerOffline(JNIEnv* env, jobject, jdouble seconds, jfloat rate, jfloat semitones) {
    return env->NewStringUTF(onedrop::bench::playerOffline(seconds, rate, semitones).c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_tn_onedropmusic_app_bench_NativeBench_playerLive(JNIEnv* env, jobject, jdouble seconds, jfloat rate, jfloat semitones) {
    return env->NewStringUTF(onedrop::bench::playerLive(seconds, rate, semitones).c_str());
}
