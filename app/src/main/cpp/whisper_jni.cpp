// JNI bridge between Kotlin and whisper.cpp.
// Transcribes 16 kHz mono float PCM held in a direct ByteBuffer and returns
// word-level results as UTF-8 bytes: one "t0_ms\tt1_ms\ttext\n" line per word.

#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>
#include "whisper.h"

#define LOG_TAG "AIClipperWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

static std::atomic<bool> g_abort(false);

struct ProgressData {
    JNIEnv *env;
    jobject listener;
    jmethodID method;
};

static void on_progress(struct whisper_context *, struct whisper_state *, int progress, void *user) {
    auto *d = static_cast<ProgressData *>(user);
    if (d != nullptr && d->listener != nullptr && d->method != nullptr) {
        d->env->CallVoidMethod(d->listener, d->method, (jint) progress);
        if (d->env->ExceptionCheck()) d->env->ExceptionClear();
    }
}

static bool on_abort(void *) { return g_abort.load(); }

static std::string clean(const char *text) {
    std::string s = text ? text : "";
    for (char &c : s) {
        if (c == '\t' || c == '\n' || c == '\r') c = ' ';
    }
    return s;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_shashankapps_aiclipper_WhisperBridge_nativeInit(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    LOGI("init ctx=%p", ctx);
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_shashankapps_aiclipper_WhisperBridge_nativeFree(JNIEnv *, jobject, jlong ctx) {
    if (ctx != 0) whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

extern "C" JNIEXPORT void JNICALL
Java_com_shashankapps_aiclipper_WhisperBridge_nativeAbort(JNIEnv *, jobject, jboolean abort) {
    g_abort.store(abort == JNI_TRUE);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_shashankapps_aiclipper_WhisperBridge_nativeTranscribe(
        JNIEnv *env, jobject, jlong ctxPtr, jobject audio, jint nSamples,
        jstring lang, jint threads, jobject listener) {
    auto *ctx = reinterpret_cast<whisper_context *>(ctxPtr);
    if (ctx == nullptr) return nullptr;

    auto *samples = static_cast<float *>(env->GetDirectBufferAddress(audio));
    if (samples == nullptr) return nullptr;

    const char *langC = env->GetStringUTFChars(lang, nullptr);
    std::string language = langC;
    env->ReleaseStringUTFChars(lang, langC);

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = threads;
    params.language = language.c_str();
    params.detect_language = false;
    params.translate = false;
    params.no_context = true;          // avoids repetition loops on long recordings
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;
    params.print_timestamps = false;
    params.token_timestamps = true;    // word-level timing
    params.max_len = 1;
    params.split_on_word = true;
    params.suppress_blank = true;

    ProgressData pd{env, listener, nullptr};
    if (listener != nullptr) {
        jclass cls = env->GetObjectClass(listener);
        pd.method = env->GetMethodID(cls, "onProgress", "(I)V");
        if (env->ExceptionCheck()) { env->ExceptionClear(); pd.method = nullptr; }
    }
    params.progress_callback = on_progress;
    params.progress_callback_user_data = &pd;
    params.abort_callback = on_abort;
    params.abort_callback_user_data = nullptr;

    g_abort.store(false);
    int rc = whisper_full(ctx, params, samples, nSamples);
    if (rc != 0) {
        LOGI("whisper_full failed rc=%d", rc);
        return nullptr;
    }

    std::string out;
    const int n = whisper_full_n_segments(ctx);
    out.reserve(n * 24);
    for (int i = 0; i < n; i++) {
        const int64_t t0 = whisper_full_get_segment_t0(ctx, i) * 10;  // centiseconds -> ms
        const int64_t t1 = whisper_full_get_segment_t1(ctx, i) * 10;
        out += std::to_string(t0);
        out += '\t';
        out += std::to_string(t1);
        out += '\t';
        out += clean(whisper_full_get_segment_text(ctx, i));
        out += '\n';
    }

    jbyteArray arr = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(arr, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return arr;
}
