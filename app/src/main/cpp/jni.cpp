#include <jni.h>
#include <string>
#include <android/log.h>
#include "whisper.h"

#define TAG "WhisperJNI"

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_myapplication_WhisperLib_initContext(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    if (!ctx) __android_log_print(ANDROID_LOG_ERROR, TAG, "모델 로드 실패");
    return reinterpret_cast<jlong>(ctx);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_myapplication_WhisperLib_freeContext(JNIEnv *, jobject, jlong ctx) {
    if (ctx) whisper_free(reinterpret_cast<whisper_context *>(ctx));
}

// 16kHz 모노 float 오디오 → 인식 결과(UTF-8 바이트). 깨진 UTF-8로 인한 JNI 오류를 피하려고 바이트로 반환
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_example_myapplication_WhisperLib_transcribe(JNIEnv *env, jobject, jlong ctxPtr,
                                                     jfloatArray samples, jint threads, jstring lang,
                                                     jstring initialPrompt) {
    auto *ctx = reinterpret_cast<whisper_context *>(ctxPtr);
    const char *language = env->GetStringUTFChars(lang, nullptr);
    const char *iprompt = env->GetStringUTFChars(initialPrompt, nullptr);
    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);

    whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.print_realtime   = false;
    wp.print_progress   = false;
    wp.print_timestamps = false;
    wp.print_special    = false;
    wp.translate        = false;
    wp.language         = language;
    wp.n_threads        = threads;
    wp.no_context       = true;   // 앞 문장 영향으로 같은 말이 반복되는 현상 방지
    wp.no_timestamps    = false;  // 문장(구간)별 시작·끝 시간을 받아 자막을 제 시간에 나눠 띄움
    wp.suppress_blank   = true;
    wp.temperature_inc  = 0.0f;   // 재시도 없음 → 속도 우선
    if (iprompt[0] != '\0') wp.initial_prompt = iprompt;  // 고유명사 힌트
    // 길게 이어지는 말도 잘게(약 20글자) 나눠 각 조각의 시간을 받음 → 앱에서 문장/4초 단위로 다시 묶음
    wp.token_timestamps = true;
    wp.max_len          = 60;     // 바이트 기준 (일본어 약 20글자, 영어 약 60글자)
    wp.split_on_word    = true;
    // 기본은 항상 30초 분량(1500)을 계산 → 실제 길이(초당 50) + 여유분만 계산해서 몇 배 빠르게
    int actx = (int) (n / 16000.0f * 50.0f) + 64;
    wp.audio_ctx = actx < 1500 ? actx : 1500;
    // 반복 루프 방지: 소리 길이에 비례한 최대 토큰 수 (일본어 말은 초당 약 8토큰 이하)
    wp.max_tokens = (int) (n / 16000.0f * 10.0f) + 8;

    // 결과: 구간마다 "시작ms\t끝ms\t문장\n"
    std::string out;
    if (whisper_full(ctx, wp, data, n) == 0) {
        int segs = whisper_full_n_segments(ctx);
        for (int i = 0; i < segs; i++) {
            if (whisper_full_get_segment_no_speech_prob(ctx, i) > 0.6f) continue; // 말소리 아님
            long t0 = (long) whisper_full_get_segment_t0(ctx, i) * 10;   // 10ms 단위 → ms
            long t1 = (long) whisper_full_get_segment_t1(ctx, i) * 10;
            std::string text = whisper_full_get_segment_text(ctx, i);
            for (char &ch : text) if (ch == '\n' || ch == '\t') ch = ' ';
            out += std::to_string(t0) + "\t" + std::to_string(t1) + "\t" + text + "\n";
        }
    }
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    env->ReleaseStringUTFChars(lang, language);
    env->ReleaseStringUTFChars(initialPrompt, iprompt);

    jbyteArray result = env->NewByteArray(static_cast<jsize>(out.size()));
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(out.size()),
                            reinterpret_cast<const jbyte *>(out.data()));
    return result;
}

// ── 말소리 감지(Silero VAD): 소리 크기 대신 "사람 목소리인지"로 문장 경계를 판단 ──
extern "C" JNIEXPORT jlong JNICALL
Java_com_example_myapplication_WhisperLib_vadInit(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_vad_context_params vp = whisper_vad_default_context_params();
    vp.n_threads = 1;
    vp.use_gpu = false;
    whisper_vad_context *v = whisper_vad_init_from_file_with_params(p, vp);
    env->ReleaseStringUTFChars(path, p);
    if (!v) __android_log_print(ANDROID_LOG_ERROR, TAG, "VAD 모델 로드 실패");
    return reinterpret_cast<jlong>(v);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_myapplication_WhisperLib_vadFree(JNIEnv *, jobject, jlong v) {
    if (v) whisper_vad_free(reinterpret_cast<whisper_vad_context *>(v));
}

// 16kHz 소리 → 512샘플(32ms)마다 말소리 확률
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_myapplication_WhisperLib_vadProbs(JNIEnv *env, jobject, jlong vptr, jfloatArray samples) {
    auto *v = reinterpret_cast<whisper_vad_context *>(vptr);
    jsize n = env->GetArrayLength(samples);
    jfloat *data = env->GetFloatArrayElements(samples, nullptr);
    bool ok = whisper_vad_detect_speech(v, data, n);
    env->ReleaseFloatArrayElements(samples, data, JNI_ABORT);
    if (!ok) return env->NewFloatArray(0);
    int np = whisper_vad_n_probs(v);
    jfloatArray r = env->NewFloatArray(np);
    env->SetFloatArrayRegion(r, 0, np, whisper_vad_probs(v));
    return r;
}
