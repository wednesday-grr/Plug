#include <jni.h>

#include <exception>
#include <memory>
#include <new>

#include "beat_engine.h"

namespace {

constexpr int kHeader = 16;

void throwJava(JNIEnv *env, const char *cls, const char *message) {
    jclass c = env->FindClass(cls);
    if (c != nullptr) env->ThrowNew(c, message);
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_siw_plug_logic_utils_beatgrid_BeatGridNative_nativeCreate(JNIEnv *env, jobject, jint sampleRate) {
    if (sampleRate < 8000 || sampleRate > 96000) {
        throwJava(env, "java/lang/IllegalArgumentException", "Unsupported sample rate");
        return 0;
    }
    try {
        return reinterpret_cast<jlong>(new plug::BeatEngine(sampleRate));
    } catch (const std::bad_alloc &) {
        throwJava(env, "java/lang/OutOfMemoryError", "BeatEngine allocation failed");
    } catch (const std::exception &e) {
        throwJava(env, "java/lang/IllegalStateException", e.what());
    }
    return 0;
}

JNIEXPORT void JNICALL
Java_com_siw_plug_logic_utils_beatgrid_BeatGridNative_nativeFeed(
        JNIEnv *env, jobject, jlong handle, jfloatArray samples, jint count) {
    auto *engine = reinterpret_cast<plug::BeatEngine *>(handle);
    if (engine == nullptr || samples == nullptr || count < 0 || env->GetArrayLength(samples) < count) {
        throwJava(env, "java/lang/IllegalArgumentException", "Invalid feed arguments");
        return;
    }
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    if (data == nullptr) return;
    try {
        engine->feed(data, static_cast<size_t>(count));
    } catch (const std::bad_alloc &) {
        env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
        throwJava(env, "java/lang/OutOfMemoryError", "BeatEngine feed failed");
        return;
    }
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
}

JNIEXPORT jdoubleArray JNICALL
Java_com_siw_plug_logic_utils_beatgrid_BeatGridNative_nativeFinish(JNIEnv *env, jobject, jlong handle) {
    auto *engine = reinterpret_cast<plug::BeatEngine *>(handle);
    if (engine == nullptr) {
        throwJava(env, "java/lang/IllegalArgumentException", "Invalid handle");
        return nullptr;
    }
    try {
        const plug::BeatGridResult r = engine->finish();
        std::vector<double> out;
        out.reserve(kHeader + r.candidates.size() * 2 + r.beatsMs.size());
        out.push_back(r.hasRhythm ? 1.0 : 0.0);
        out.push_back(r.hasLoudness ? 1.0 : 0.0);
        out.push_back(r.bpm);
        out.push_back(r.tempoConfidence);
        out.push_back(r.downbeatPhase);
        out.push_back(r.downbeatConfidence);
        out.push_back(r.firstBeatMs);
        out.push_back(r.firstDownbeatMs);
        out.push_back(r.lufs);
        out.push_back(r.durationMs);
        out.push_back(r.introEndMs);
        out.push_back(r.outroStartMs);
        out.push_back(r.phraseBeats);
        out.push_back(r.gridResidualMs);
        out.push_back(static_cast<double>(r.candidates.size()));
        out.push_back(static_cast<double>(r.beatsMs.size()));
        for (const plug::TempoCandidate &c : r.candidates) {
            out.push_back(c.bpm);
            out.push_back(c.strength);
        }
        out.insert(out.end(), r.beatsMs.begin(), r.beatsMs.end());
        jdoubleArray array = env->NewDoubleArray(static_cast<jsize>(out.size()));
        if (array == nullptr) return nullptr;
        env->SetDoubleArrayRegion(array, 0, static_cast<jsize>(out.size()), out.data());
        return array;
    } catch (const std::bad_alloc &) {
        throwJava(env, "java/lang/OutOfMemoryError", "BeatEngine finish failed");
    } catch (const std::exception &e) {
        throwJava(env, "java/lang/IllegalStateException", e.what());
    }
    return nullptr;
}

JNIEXPORT void JNICALL
Java_com_siw_plug_logic_utils_beatgrid_BeatGridNative_nativeDestroy(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<plug::BeatEngine *>(handle);
}

}  // extern "C"
