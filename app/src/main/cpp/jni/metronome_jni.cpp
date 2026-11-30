// JNI for tn.onedropmusic.app.metronome.NativeMetronome: a thin shell over audio/metronome.h.

#include <jni.h>

#include "audio/metronome.h"

using onedrop::audio::Metronome;

namespace {
Metronome* metronome(jlong handle) { return reinterpret_cast<Metronome*>(handle); }
}  // namespace

#define JNI_METHOD(ret, name) extern "C" JNIEXPORT ret JNICALL Java_tn_onedropmusic_app_metronome_NativeMetronome_##name

// Never destroyed: one per process (the output may still call back while it closes).
JNI_METHOD(jlong, nativeCreate)(JNIEnv*, jclass) { return reinterpret_cast<jlong>(new Metronome()); }

JNI_METHOD(jboolean, nativeStart)(JNIEnv*, jclass, jlong h) { return metronome(h)->start(); }
JNI_METHOD(void, nativeStop)(JNIEnv*, jclass, jlong h) { metronome(h)->stop(); }
JNI_METHOD(void, nativeSetBpm)(JNIEnv*, jclass, jlong h, jdouble bpm) { metronome(h)->setBpm(bpm); }
JNI_METHOD(void, nativeSetBeats)(JNIEnv*, jclass, jlong h, jint n) { metronome(h)->setBeats(n); }
JNI_METHOD(void, nativeSetSubdivision)(JNIEnv*, jclass, jlong h, jint n) { metronome(h)->setSubdivision(n); }
JNI_METHOD(void, nativeSetLevel)(JNIEnv*, jclass, jlong h, jint beat, jint level) { metronome(h)->setLevel(beat, level); }
JNI_METHOD(void, nativeSetSound)(JNIEnv*, jclass, jlong h, jint sound) { metronome(h)->setSound(sound); }
JNI_METHOD(void, nativeSetVolume)(JNIEnv*, jclass, jlong h, jfloat volume) { metronome(h)->setVolume(volume); }
JNI_METHOD(jint, nativeHeardBeat)(JNIEnv*, jclass, jlong h) { return metronome(h)->heardBeat(); }
