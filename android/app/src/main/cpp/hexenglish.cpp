#include <jni.h>
#ifndef NDEBUG
#include <android/log.h>
#endif

#include <algorithm>
#include <atomic>
#include <chrono>
#include <new>
#include <string>
#include <vector>

#include "transcribe.h"

// Shared CPU runtime for Parakeet and Cohere. SpeechModel owns one verified session at a time.

// The dictation the person discarded (✕, or Home's Cancel), by MicCapture's job number, as in hexspeech.cpp.
// transcribe.cpp asks before each stretch of speech it decodes, so a discarded dictation ends there.
static std::atomic<jlong> abandoned{0};
// Why the last load failed (transcribe_status), so the app can tell running out of memory from an unusable file.
static std::atomic<int> failure{TRANSCRIBE_OK};

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_Parakeet_load(JNIEnv *env, jobject, jstring file, jint threads) {
    try {
        // Nothing transcribe.cpp logs reaches logcat: some of it names words it heard.
        static const bool quiet = [] { transcribe_log_set([](transcribe_log_level, const char *, void *) {}, nullptr); return true; }();
        (void) quiet;
        const char *path = env->GetStringUTFChars(file, nullptr);
        if (!path) { failure.store(TRANSCRIBE_ERR_OOM); return 0; }
        transcribe_model_load_params load;
        transcribe_model_load_params_init(&load);
        load.backend = TRANSCRIBE_BACKEND_CPU;
        transcribe_session_params options;
        transcribe_session_params_init(&options);
        options.n_threads = std::clamp<int>(threads, 1, 4);
        transcribe_session *session = nullptr;
        transcribe_status status = TRANSCRIBE_ERR_OOM;
        try {
            status = transcribe_open(path, &load, &options, &session);
        } catch (const std::bad_alloc &) {
            env->ReleaseStringUTFChars(file, path);
            failure.store(TRANSCRIBE_ERR_OOM);
            return 0;
        } catch (...) {
            env->ReleaseStringUTFChars(file, path);
            failure.store(-1);
            return 0;
        }
        env->ReleaseStringUTFChars(file, path);
        failure.store(status);
        return status == TRANSCRIBE_OK ? reinterpret_cast<jlong>(session) : 0;
    } catch (const std::bad_alloc &) {
        failure.store(TRANSCRIBE_ERR_OOM);
        return 0;
    } catch (...) {
        failure.store(-1);
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ly_anoma_hex_speech_Parakeet_outOfMemory(JNIEnv *, jobject) { return failure.load() == TRANSCRIBE_ERR_OOM; }

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_Parakeet_free(JNIEnv *, jobject, jlong handle) {
    try { transcribe_close(reinterpret_cast<transcribe_session *>(handle)); } catch (...) {}
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_Parakeet_abort(JNIEnv *, jobject, jlong job) { abandoned.store(job); }

extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_Parakeet_decode(JNIEnv *env, jobject, jlong handle, jshortArray samples, jint count,
                                          jobjectArray vocabulary, jlong job, jobjectArray languages) {
    try {
    auto session = reinterpret_cast<transcribe_session *>(handle);
    if (!session || !samples || count < 1 || count > env->GetArrayLength(samples)) return nullptr;
    std::vector<float> pcm(count);
    jshort page[2048];
    for (int i = 0; i < count; i += 2048) {
        const int n = std::min(2048, count - i);
        env->GetShortArrayRegion(samples, i, n, page);
        if (env->ExceptionCheck()) return nullptr;
        for (int j = 0; j < n; ++j) pcm[i + j] = page[j] / 32768.0f;
    }
    // Silence and steady broadband hiss can otherwise produce invented words. Compare 40 ms
    // block energies only for sustained high zero-crossing noise, never gate a short word on level.
    if (languages) {
        double low = 1e30, high = 0;
        int crossings = 0;
        for (int i = 0; i + 640 <= count; i += 640) {
            double energy = 0;
            for (int j = i; j < i + 640; ++j) {
                energy += pcm[j] * pcm[j];
                if (j && (pcm[j] < 0) != (pcm[j - 1] < 0)) ++crossings;
            }
            low = std::min(low, energy);
            high = std::max(high, energy);
        }
        if (high == 0 || (count >= 6400 && crossings > count / 3 && high < 1.6 * low))
            return env->NewByteArray(0);
    }
    // Custom vocabulary: transcribe.cpp rescores Parakeet's reading of these terms, in priority order.
    std::vector<std::string> terms;
    const jsize n = vocabulary ? env->GetArrayLength(vocabulary) : 0;
    for (jsize i = 0; i < n; ++i) {
        auto term = static_cast<jstring>(env->GetObjectArrayElement(vocabulary, i));
        if (!term) continue;
        const char *chars = env->GetStringUTFChars(term, nullptr);
        if (chars) { terms.emplace_back(chars); env->ReleaseStringUTFChars(term, chars); }
        env->DeleteLocalRef(term);
        if (env->ExceptionCheck()) return nullptr;
    }
    std::vector<const char *> words;
    for (const auto &term : terms) words.push_back(term.c_str());
    transcribe_run_params params;
    transcribe_run_params_init(&params);
    params.vocabulary = words.empty() ? nullptr : words.data();
    params.n_vocabulary = static_cast<int32_t>(words.size());
    std::vector<std::string> codes;
    std::vector<const char *> allowed;
    if (languages) {
        const int size = env->GetArrayLength(languages);
        if (size < 1 || size > 14) return nullptr;
        for (int i = 0; i < size; ++i) {
            auto code = static_cast<jstring>(env->GetObjectArrayElement(languages, i));
            if (!code) return nullptr;
            const char *chars = env->GetStringUTFChars(code, nullptr);
            if (!chars) return nullptr;
            codes.emplace_back(chars);
            env->ReleaseStringUTFChars(code, chars);
            env->DeleteLocalRef(code);
        }
        for (const auto &code : codes) allowed.push_back(code.c_str());
        params.transcript_style = TRANSCRIBE_TRANSCRIPT_STYLE_VERBATIM;
        if (size == 1) params.language = allowed.front();
        else {
            params.allowed_languages = allowed.data();
            params.n_allowed_languages = size;
        }
    } else {
        params.timestamps = TRANSCRIBE_TIMESTAMPS_WORD; // Parakeet's SentenceEnds
    }
    struct AbortGuard {
        transcribe_session *s;
        ~AbortGuard() { transcribe_set_abort_callback(s, nullptr, nullptr); }
    } clear_abort{session};
    transcribe_set_abort_callback(session, [](void *mine) { return abandoned.load() == *static_cast<const jlong *>(mine); }, &job);
#ifndef NDEBUG
    const auto started = std::chrono::steady_clock::now();
#endif
    auto status = transcribe_run(session, pcm.data(), count, &params);
    if (languages && status == TRANSCRIBE_OK && abandoned.load() != job) {
        // Some voiced clips decode to only a word boundary and EOS. Shift the encoder frames
        // with 125 ms of silence on either side once, keeping the language and the same session.
        const char *first = transcribe_full_text(session);
        if (!first || std::string(first).find_first_not_of(" \t\r\n") == std::string::npos) {
            pcm.insert(pcm.begin(), 2000, 0.0f);
            pcm.resize(pcm.size() + 2000, 0.0f);
            status = transcribe_run(session, pcm.data(), static_cast<int>(pcm.size()), &params);
        }
    }
#ifndef NDEBUG
    // As hexspeech.cpp's line: the engine and outcome only, never audio or words.
    const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - started).count();
    __android_log_print(ANDROID_LOG_DEBUG, "HexSpeech", "transcribe %s in %lld ms, %d samples, %d terms",
                        status == TRANSCRIBE_OK ? "complete" : status == TRANSCRIBE_ERR_ABORTED ? "abandoned" : "failed",
                        static_cast<long long>(ms), count, static_cast<int>(words.size()));
#endif
    if (status != TRANSCRIBE_OK || abandoned.load() == job) return nullptr;
    const char *text = transcribe_full_text(session);
    if (!text) return nullptr;
    // The text on the first line, then one "start\tend\tword" line (milliseconds) per word.
    std::string bytes(text);
    for (char &ch : bytes) if (ch == '\n') ch = ' ';
    if (languages) {
        const char *code = allowed.size() == 1 ? allowed.front() : transcribe_detected_language(session);
        if (!code || std::find(codes.begin(), codes.end(), code) == codes.end()) return nullptr;
        bytes = std::string(code) + '\n' + bytes;
    }
    const int n_words = languages ? 0 : transcribe_n_words(session);
    for (int i = 0; i < n_words; ++i) {
        transcribe_word word;
        transcribe_word_init(&word);
        if (transcribe_get_word(session, i, &word) != TRANSCRIBE_OK || !word.text) continue;
        bytes += '\n' + std::to_string(word.t0_ms) + '\t' + std::to_string(word.t1_ms) + '\t' + word.text;
    }
    // JNI's modified UTF-8 is not standard UTF-8 (notably for supplementary code points).
    auto result = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(bytes.size()), reinterpret_cast<const jbyte *>(bytes.data()));
    return result;
    } catch (...) {
        return nullptr;
    }
}
