#include <jni.h>
#include <string>
#include <vector>
#include <android/log.h>
#include "llama.h"
#include "ggml-backend.h"

#define TAG "LlamaJNI"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

struct Engine {
    llama_model *model = nullptr;
    int threads = 4;
    // 번역 작업 공간(KV 캐시·계산 버퍼)을 매번 새로 만들지 않고 재사용
    llama_context *ctx = nullptr;
    uint32_t ctxSize = 0;
    // 작업 공간(KV)에 이미 들어 있는 토큰들: 다음 문장과 앞부분(번역 지시문)이 같으면 그만큼 다시 계산하지 않음
    std::vector<llama_token> cached;
};

static const uint32_t REUSE_CTX = 1024;   // 자막 번역은 보통 수백 토큰이면 충분

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_llm_LlamaLib_load(JNIEnv *env, jobject, jstring path, jint threads, jstring libDir, jboolean lowMemory) {
    static bool inited = false;
    if (!inited) {
        // 앱의 네이티브 라이브러리 폴더에서 이 기기에 가장 빠른 CPU 백엔드를 골라 로드
        const char *dir = env->GetStringUTFChars(libDir, nullptr);
        ggml_backend_load_all_from_path(dir);
        env->ReleaseStringUTFChars(libDir, dir);
        llama_backend_init();
        inited = true;
    }
    const char *p = env->GetStringUTFChars(path, nullptr);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    if (lowMemory) {
        // 메모리가 작은 기기(8GB 등): 가중치를 RAM에 복사·재배열하지 않고 파일에서 바로 읽음
        // (속도는 조금 느리지만 시스템이 앱을 강제 종료하지 않음)
        mp.load_mode = LLAMA_LOAD_MODE_MMAP;
        mp.use_extra_bufts = false;
    }
    llama_model *model = llama_model_load_from_file(p, mp);
    env->ReleaseStringUTFChars(path, p);
    if (!model) { LOGE("모델 로드 실패"); return 0; }
    auto *e = new Engine();
    e->model = model;
    e->threads = threads;
    return reinterpret_cast<jlong>(e);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_llm_LlamaLib_free(JNIEnv *, jobject, jlong ptr) {
    auto *e = reinterpret_cast<Engine *>(ptr);
    if (!e) return;
    if (e->ctx) llama_free(e->ctx);
    llama_model_free(e->model);
    delete e;
}

// 사용자 메시지(UTF-8) → 모델 내장 채팅 템플릿 적용 → 생성 결과(UTF-8). 그리디 디코딩
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_example_llm_LlamaLib_generate(JNIEnv *env, jobject, jlong ptr, jbyteArray msgBytes, jint maxTokens, jobject listener) {
    jmethodID onBytes = nullptr;
    if (listener) onBytes = env->GetMethodID(env->GetObjectClass(listener), "onBytes", "([B)V");
    auto *e = reinterpret_cast<Engine *>(ptr);
    std::string out;
    jsize mlen = env->GetArrayLength(msgBytes);
    std::string msg(mlen, '\0');
    env->GetByteArrayRegion(msgBytes, 0, mlen, reinterpret_cast<jbyte *>(&msg[0]));

    // 모델에 들어 있는 채팅 템플릿으로 감싸기 (Hy-MT는 시스템 프롬프트 없이 user 메시지 하나)
    std::string prompt = msg;
    const char *tmpl = llama_model_chat_template(e->model, nullptr);
    if (tmpl) {
        llama_chat_message chat[1] = {{"user", msg.c_str()}};
        std::vector<char> buf(msg.size() * 2 + 512);
        int32_t n = llama_chat_apply_template(tmpl, chat, 1, true, buf.data(), (int32_t) buf.size());
        if (n > (int32_t) buf.size()) {
            buf.resize(n);
            n = llama_chat_apply_template(tmpl, chat, 1, true, buf.data(), (int32_t) buf.size());
        }
        if (n > 0) prompt.assign(buf.data(), n);
        else LOGE("채팅 템플릿 적용 실패 — 원문 프롬프트 사용");
    }

    const llama_vocab *vocab = llama_model_get_vocab(e->model);
    int n = -llama_tokenize(vocab, prompt.c_str(), (int) prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> tokens(n);
    llama_tokenize(vocab, prompt.c_str(), (int) prompt.size(), tokens.data(), n, true, true);

    uint32_t need = (uint32_t) (n + maxTokens + 16);
    llama_context *ctx = nullptr;
    bool temp = false;
    if (need <= REUSE_CTX && n <= 512) {
        if (!e->ctx) {
            llama_context_params cp = llama_context_default_params();
            cp.n_ctx = REUSE_CTX;
            cp.n_batch = 512;
            cp.n_ubatch = 512;
            cp.n_threads = e->threads;
            cp.n_threads_batch = e->threads;
            e->ctx = llama_init_from_model(e->model, cp);
            e->ctxSize = REUSE_CTX;
        }
        ctx = e->ctx;
    } else {
        // 아주 긴 입력만 임시 작업 공간 사용
        llama_context_params cp = llama_context_default_params();
        cp.n_ctx = need;
        cp.n_batch = (uint32_t) (n > 512 ? n : 512);
        cp.n_ubatch = cp.n_batch;
        cp.n_threads = e->threads;
        cp.n_threads_batch = e->threads;
        ctx = llama_init_from_model(e->model, cp);
        temp = true;
    }
    if (!ctx) { LOGE("컨텍스트 생성 실패"); return env->NewByteArray(0); }

    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    // 앞부분 재사용: 이전 입력과 같은 앞부분까지는 남기고 나머지만 지움 (최소 1토큰은 새로 계산해야 다음 글자를 고를 수 있음)
    size_t keep = 0;
    std::vector<llama_token> *cached = temp ? nullptr : &e->cached;
    if (cached) {
        llama_memory_t mem = llama_get_memory(ctx);
        while (keep < cached->size() && keep + 1 < tokens.size() && (*cached)[keep] == tokens[keep]) keep++;
        if (!llama_memory_seq_rm(mem, 0, (llama_pos) keep, -1)) { llama_memory_clear(mem, true); keep = 0; }
        cached->resize(keep);
    }
    llama_batch batch = llama_batch_get_one(tokens.data() + keep, (int32_t) (tokens.size() - keep));
    llama_token tok;
    for (int i = 0; i < maxTokens; i++) {
        if (llama_decode(ctx, batch) != 0) {
            LOGE("decode 실패");
            if (cached) { llama_memory_clear(llama_get_memory(ctx), true); cached->clear(); }
            break;
        }
        if (cached) cached->insert(cached->end(), batch.token, batch.token + batch.n_tokens);
        tok = llama_sampler_sample(smpl, ctx, -1);
        if (llama_vocab_is_eog(vocab, tok)) break;
        char piece[256];
        int m = llama_token_to_piece(vocab, tok, piece, sizeof(piece), 0, false);
        if (m > 0) out.append(piece, m);
        // 자막은 한 줄: 내용이 나온 뒤 줄바꿈이 오면 종료
        size_t nl = out.find('\n');
        if (nl != std::string::npos && out.find_first_not_of(" \n") < nl) { out.resize(nl); break; }
        // 만들어지는 대로 화면에 보내기 (스트리밍 표시)
        if (onBytes && m > 0) {
            jbyteArray part = env->NewByteArray((jsize) out.size());
            env->SetByteArrayRegion(part, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
            env->CallVoidMethod(listener, onBytes, part);
            env->DeleteLocalRef(part);
        }
        batch = llama_batch_get_one(&tok, 1);
    }
    llama_sampler_free(smpl);
    if (temp) llama_free(ctx);

    jbyteArray result = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(result, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return result;
}
