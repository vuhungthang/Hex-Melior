#include <jni.h>
#ifndef NDEBUG
#include <android/log.h>
#endif

#include <atomic>
#include <cstdio>
#include <string>
#include <vector>

#include "tinyasr.h"
#include "tinylid.h"

// Telegram TinyASR (dkaraush/tinyasr, Apache-2.0) behind the same SpeechModel session rule as
// Parakeet/Cohere: SpeechModel owns one loaded pack at a time. Nothing here logs dictated text,
// model paths or language guesses: a failure is a 0/null the caller falls back from, as it does
// for the other engines. The library's own thread pools stay off: rustc's std names its threads
// through prctl, which check-imports.cmake rightly forbids in a shipped library here, so every
// call runs on SpeechModel's transcription thread (the [threads] arguments are accepted for
// symmetry with the other engines and ignored).

// The dictation the person discarded, by MicCapture's job number, as in hexenglish.cpp. The C
// API has no cancel call, so the decode checks between one-second chunks and stops there.
static std::atomic<jlong> abandoned{0};

// rustc's std names spawned threads through prctl(PR_SET_NAME), and tinyasr's thread pool code
// references it even though this library never starts that pool (see the header note above).
// check-imports.cmake forbids a prctl import here, rightly: prctl is also how a process makes
// itself traced or dumpable. The link wraps prctl to this shim instead: thread naming reports
// success and names nothing, every other option is refused. No code in this library ever
// reaches a real prctl, and the shim itself stays hidden, not a JNI export.
extern "C" __attribute__((visibility("hidden"))) int __wrap_prctl(int option, ...) {
    return option == 15 /* PR_SET_NAME */ ? 0 : -1;
}

static std::vector<float> toFloat(JNIEnv *env, jshortArray pcm, jint count) {
    std::vector<jshort> shorts(static_cast<size_t>(count));
    if (count > 0) env->GetShortArrayRegion(pcm, 0, count, shorts.data());
    std::vector<float> floats(shorts.size());
    for (size_t i = 0; i < shorts.size(); i++) floats[i] = shorts[i] / 32768.0f;
    return floats;
}

static std::vector<uint8_t> readFile(const char *path) {
    FILE *f = std::fopen(path, "rb");
    if (!f) return {};
    std::fseek(f, 0, SEEK_END);
    long size = std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    std::vector<uint8_t> bytes(size > 0 ? static_cast<size_t>(size) : 0);
    if (!bytes.empty() && std::fread(bytes.data(), 1, bytes.size(), f) != bytes.size()) bytes.clear();
    std::fclose(f);
    return bytes;
}

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_TinyAsr_load(JNIEnv *env, jobject, jstring asrPath, jstring vadPath, jint threads) {
    const char *asr = env->GetStringUTFChars(asrPath, nullptr);
    const char *vad = env->GetStringUTFChars(vadPath, nullptr);
    if (!asr || !vad) {
        if (asr) env->ReleaseStringUTFChars(asrPath, asr);
        if (vad) env->ReleaseStringUTFChars(vadPath, vad);
        return 0;
    }
    char err[256] = {0};
    tinyasr_models *models = tinyasr_load_file(asr, vad, err, sizeof err);
    env->ReleaseStringUTFChars(asrPath, asr);
    env->ReleaseStringUTFChars(vadPath, vad);
    if (!models) return 0;
    (void) threads;
    return reinterpret_cast<jlong>(models);
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_TinyAsr_free(JNIEnv *env, jobject, jlong handle) {
    (void) env;
    if (handle) tinyasr_free(reinterpret_cast<tinyasr_models *>(handle));
}

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_TinyAsr_loadLid(JNIEnv *env, jobject, jstring lidPath, jstring vadPath, jint threads) {
    const char *lid = env->GetStringUTFChars(lidPath, nullptr);
    const char *vad = env->GetStringUTFChars(vadPath, nullptr);
    if (!lid || !vad) {
        if (lid) env->ReleaseStringUTFChars(lidPath, lid);
        if (vad) env->ReleaseStringUTFChars(vadPath, vad);
        return 0;
    }
    std::vector<uint8_t> lidBytes = readFile(lid);
    std::vector<uint8_t> vadBytes = readFile(vad);
    env->ReleaseStringUTFChars(lidPath, lid);
    env->ReleaseStringUTFChars(vadPath, vad);
    TinylidModel *model = lidBytes.empty() ? nullptr : tinylid_load(lidBytes.data(), lidBytes.size());
    if (!model) return 0;
    if (vadBytes.empty() || tinylid_set_vad(model, vadBytes.data(), vadBytes.size()) != 0) {
        tinylid_free(model);
        return 0;
    }
    (void) threads;
    return reinterpret_cast<jlong>(model);
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_TinyAsr_freeLid(JNIEnv *env, jobject, jlong handle) {
    (void) env;
    if (handle) tinylid_free(reinterpret_cast<TinylidModel *>(handle));
}

extern "C" JNIEXPORT jstring JNICALL
Java_ly_anoma_hex_speech_TinyAsr_detect(JNIEnv *env, jobject, jlong handle, jshortArray pcm, jint count, jstring candidates) {
    if (!handle || count <= 0) return nullptr;
    const char *codes = env->GetStringUTFChars(candidates, nullptr);
    if (!codes) return nullptr;
    std::vector<float> floats = toFloat(env, pcm, count);
    char lang[32] = {0};
    int32_t result = tinylid_detect(reinterpret_cast<TinylidModel *>(handle), floats.data(), floats.size(),
                                    codes, lang, sizeof lang, nullptr);
    env->ReleaseStringUTFChars(candidates, codes);
    if (result != 1 || lang[0] == '\0') return nullptr;
    return env->NewStringUTF(lang);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_TinyAsr_decode(JNIEnv *env, jobject, jlong handle, jshortArray pcm, jint count, jstring lang, jlong job) {
    if (!handle || count <= 0) return nullptr;
    const char *language = env->GetStringUTFChars(lang, nullptr);
    if (!language) return nullptr;
    char err[256] = {0};
    tinyasr_file *file = tinyasr_file_new(reinterpret_cast<tinyasr_models *>(handle), language, 4, err, sizeof err);
    env->ReleaseStringUTFChars(lang, language);
    if (!file) return nullptr;
    std::vector<float> floats = toFloat(env, pcm, count);
    std::string pieces;
    const size_t chunk = 16000;
    for (size_t pos = 0; pos < floats.size(); pos += chunk) {
        if (abandoned.load() == job) {
            tinyasr_file_free(file);
            return nullptr;
        }
        size_t n = floats.size() - pos < chunk ? floats.size() - pos : chunk;
        tinyasr_file_push(file, floats.data() + pos, n);
        while (const char *piece = tinyasr_file_next(file)) {
            pieces += piece;
            pieces += '\n';
        }
    }
    tinyasr_file_finish(file);
    while (const char *piece = tinyasr_file_next(file)) {
        pieces += piece;
        pieces += '\n';
    }
    tinyasr_file_free(file);
    if (abandoned.load() == job) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(pieces.size()));
    if (out && !pieces.empty())
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(pieces.size()),
                                reinterpret_cast<const jbyte *>(pieces.data()));
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_TinyAsr_abort(JNIEnv *env, jobject, jlong job) {
    (void) env;
    abandoned.store(job);
}
