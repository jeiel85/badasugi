// whisper.cpp 를 Kotlin(engine/WhisperNative.kt)에 잇는 얇은 다리.
// 모델 열기 · 닫기 · 받아 적기(진행 알림 · 중단) 만 한다. 오디오 준비와 이어 붙이기는 Kotlin 쪽 몫이다.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <cstring>
#include <string>
#include <thread>
#include <algorithm>

#include "whisper.h"

#define TAG "badasugi-whisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {

struct Handle {
    whisper_context *ctx = nullptr;
    std::atomic<bool> abort{false};
};

struct ProgressBridge {
    JNIEnv *env;
    jobject listener;
    jmethodID onProgress;
};

void on_progress(whisper_context *, whisper_state *, int progress, void *user) {
    auto *b = static_cast<ProgressBridge *>(user);
    if (b == nullptr || b->listener == nullptr) return;
    b->env->CallVoidMethod(b->listener, b->onProgress, (jint) progress);
    if (b->env->ExceptionCheck()) b->env->ExceptionClear();
}

bool should_abort(void *user) {
    return static_cast<Handle *>(user)->abort.load();
}

std::string to_std(JNIEnv *env, jstring s) {
    if (s == nullptr) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// whisper 가 낸 바이트를 Java 문자열로 — 잘린 UTF-8(토큰 경계)이 있어도 죽지 않도록 byte[] 로 넘겨 Kotlin 이 디코드한다
jbyteArray to_bytes(JNIEnv *env, const char *s) {
    const jsize n = s ? (jsize) strlen(s) : 0;
    jbyteArray arr = env->NewByteArray(n);
    if (n > 0) env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte *>(s));
    return arr;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_jeiel85_badasugi_engine_WhisperNative_nativeOpen(JNIEnv *env, jobject, jstring modelPath) {
    const std::string path = to_std(env, modelPath);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(path.c_str(), cp);
    if (ctx == nullptr) {
        LOGW("모델을 열지 못함: %s", path.c_str());
        return 0;
    }
    auto *h = new Handle();
    h->ctx = ctx;
    return reinterpret_cast<jlong>(h);
}

extern "C" JNIEXPORT void JNICALL
Java_com_jeiel85_badasugi_engine_WhisperNative_nativeClose(JNIEnv *, jobject, jlong handle) {
    auto *h = reinterpret_cast<Handle *>(handle);
    if (h == nullptr) return;
    whisper_free(h->ctx);
    delete h;
}

extern "C" JNIEXPORT void JNICALL
Java_com_jeiel85_badasugi_engine_WhisperNative_nativeAbort(JNIEnv *, jobject, jlong handle) {
    auto *h = reinterpret_cast<Handle *>(handle);
    if (h != nullptr) h->abort.store(true);
}

/**
 * 16 kHz mono float PCM 을 받아 적는다.
 * 돌려주는 값: 구간 수 n 이면 길이 n 배열 — 각 원소는 Object[]{ Long t0Ms, Long t1Ms, byte[] utf8 }.
 * 실패하면 null (중단이면 빈 배열이 아니라 null 이고, Kotlin 이 abort 여부로 구분한다).
 */
extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_jeiel85_badasugi_engine_WhisperNative_nativeTranscribe(
        JNIEnv *env, jobject, jlong handle, jfloatArray pcm, jstring language, jint threads, jobject listener) {
    auto *h = reinterpret_cast<Handle *>(handle);
    if (h == nullptr || h->ctx == nullptr) return nullptr;

    const std::string lang = to_std(env, language);
    const jsize n = env->GetArrayLength(pcm);
    jfloat *samples = env->GetFloatArrayElements(pcm, nullptr);
    if (samples == nullptr) return nullptr;

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.translate = false;
    p.no_context = true;
    p.single_segment = false;
    p.n_threads = std::max(1, (int) threads);
    p.language = lang.empty() ? "auto" : lang.c_str();
    p.detect_language = false;
    p.suppress_blank = true;

    ProgressBridge bridge{env, listener, nullptr};
    if (listener != nullptr) {
        jclass cls = env->GetObjectClass(listener);
        bridge.onProgress = env->GetMethodID(cls, "onProgress", "(I)V");
        env->DeleteLocalRef(cls);
        if (bridge.onProgress != nullptr) {
            p.progress_callback = on_progress;
            p.progress_callback_user_data = &bridge;
        } else {
            env->ExceptionClear();
        }
    }
    p.abort_callback = should_abort;
    p.abort_callback_user_data = h;

    const int rc = whisper_full(h->ctx, p, samples, n);
    env->ReleaseFloatArrayElements(pcm, samples, JNI_ABORT);
    if (rc != 0 || h->abort.load()) {
        LOGI("whisper_full 끝남 rc=%d abort=%d", rc, (int) h->abort.load());
        return nullptr;
    }

    const int segs = whisper_full_n_segments(h->ctx);
    jclass objCls = env->FindClass("java/lang/Object");
    jclass longCls = env->FindClass("java/lang/Long");
    jmethodID longOf = env->GetStaticMethodID(longCls, "valueOf", "(J)Ljava/lang/Long;");
    jobjectArray out = env->NewObjectArray(segs, objCls, nullptr);
    for (int i = 0; i < segs; ++i) {
        // whisper 시각 단위는 10 ms
        const jlong t0 = (jlong) whisper_full_get_segment_t0(h->ctx, i) * 10;
        const jlong t1 = (jlong) whisper_full_get_segment_t1(h->ctx, i) * 10;
        jobjectArray row = env->NewObjectArray(3, objCls, nullptr);
        jobject a = env->CallStaticObjectMethod(longCls, longOf, t0);
        jobject b = env->CallStaticObjectMethod(longCls, longOf, t1);
        jbyteArray text = to_bytes(env, whisper_full_get_segment_text(h->ctx, i));
        env->SetObjectArrayElement(row, 0, a);
        env->SetObjectArrayElement(row, 1, b);
        env->SetObjectArrayElement(row, 2, text);
        env->SetObjectArrayElement(out, i, row);
        env->DeleteLocalRef(a);
        env->DeleteLocalRef(b);
        env->DeleteLocalRef(text);
        env->DeleteLocalRef(row);
    }
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_jeiel85_badasugi_engine_WhisperNative_nativeSystemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(whisper_print_system_info());
}
