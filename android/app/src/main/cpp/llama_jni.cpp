// bgeaRgaAndroid · llama.cpp JNI 封装
//
// 只暴露 App 需要的最小接口：加载 GGUF 模型、按 Qwen ChatML 提示词生成、取消、释放。
// 生成走 llama.cpp 的 CPU 后端，n_gpu_layers=0，上下文由 Kotlin 侧传入。

#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    std::atomic<bool> cancel{false};
    std::mutex mu;
};

std::once_flag g_backend_once;

std::string to_std(JNIEnv * env, jstring value) {
    if (value == nullptr) return {};
    const char * chars = env->GetStringUTFChars(value, nullptr);
    std::string out(chars == nullptr ? "" : chars);
    if (chars != nullptr) env->ReleaseStringUTFChars(value, chars);
    return out;
}

// 用 new String(byte[], "UTF-8") 构造，避免 NewStringUTF 对 4 字节 UTF-8 的限制。
jstring bytes_to_jstring(JNIEnv * env, const std::string & bytes) {
    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr) return nullptr;
    jmethodID ctor = env->GetMethodID(string_class, "<init>", "([BLjava/lang/String;)V");
    if (ctor == nullptr) {
        env->DeleteLocalRef(string_class);
        return nullptr;
    }
    jbyteArray array = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (array != nullptr && !bytes.empty()) {
        env->SetByteArrayRegion(array, 0, static_cast<jsize>(bytes.size()),
                                reinterpret_cast<const jbyte *>(bytes.data()));
    }
    jstring charset = env->NewStringUTF("UTF-8");
    jobject result = env->NewObject(string_class, ctor, array, charset);
    if (array != nullptr) env->DeleteLocalRef(array);
    if (charset != nullptr) env->DeleteLocalRef(charset);
    env->DeleteLocalRef(string_class);
    return static_cast<jstring>(result);
}

struct Callback {
    JNIEnv * env = nullptr;
    jobject object = nullptr;
    jmethodID method = nullptr;
};

void notify(const Callback & callback, const std::string & text) {
    if (callback.object == nullptr || callback.method == nullptr || callback.env == nullptr) return;
    jstring value = bytes_to_jstring(callback.env, text);
    if (value == nullptr) return;
    callback.env->CallVoidMethod(callback.object, callback.method, value);
    callback.env->DeleteLocalRef(value);
    if (callback.env->ExceptionCheck()) {
        callback.env->ExceptionClear();
    }
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_csharphuang2024_bgeargaandroid_llm_LlamaBridge_nativeVersion(JNIEnv * env, jobject) {
    return env->NewStringUTF(llama_version());
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_csharphuang2024_bgeargaandroid_llm_LlamaBridge_nativeLoad(
        JNIEnv * env, jobject, jstring path, jint n_ctx, jint n_threads) {
    std::call_once(g_backend_once, []() { llama_backend_init(); });

    std::string model_path = to_std(env, path);
    auto * session = new Session();

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    session->model = llama_model_load_from_file(model_path.c_str(), model_params);
    if (session->model == nullptr) {
        LOGE("load model failed: %s", model_path.c_str());
        delete session;
        return 0;
    }
    session->vocab = llama_model_get_vocab(session->model);

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(n_ctx);
    ctx_params.n_batch = 512;
    ctx_params.n_threads = n_threads;
    ctx_params.n_threads_batch = n_threads;
    session->ctx = llama_init_from_model(session->model, ctx_params);
    if (session->ctx == nullptr) {
        LOGE("create context failed");
        llama_model_free(session->model);
        delete session;
        return 0;
    }
    LOGI("model=%s params=%llu ctx=%u threads=%d", model_path.c_str(),
         static_cast<unsigned long long>(llama_model_n_params(session->model)),
         llama_n_ctx(session->ctx), n_threads);
    return reinterpret_cast<jlong>(session);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_csharphuang2024_bgeargaandroid_llm_LlamaBridge_nativeGenerate(
        JNIEnv * env, jobject, jlong handle, jstring prompt, jint max_tokens,
        jfloat temperature, jfloat top_p, jint top_k, jint seed, jobject listener) {
    auto * session = reinterpret_cast<Session *>(handle);
    if (session == nullptr || session->ctx == nullptr) {
        return env->NewStringUTF("");
    }

    std::lock_guard<std::mutex> guard(session->mu);
    session->cancel = false;

    Callback callback;
    if (listener != nullptr) {
        callback.env = env;
        callback.object = listener;
        jclass cls = env->GetObjectClass(listener);
        callback.method = env->GetMethodID(cls, "onText", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
        if (callback.method == nullptr || env->ExceptionCheck()) {
            env->ExceptionClear();
            callback.object = nullptr;
        }
    }

    const std::string prompt_text = to_std(env, prompt);
    std::vector<llama_token> tokens(prompt_text.size() + 32);
    int32_t count = llama_tokenize(session->vocab, prompt_text.c_str(),
                                   static_cast<int32_t>(prompt_text.size()),
                                   tokens.data(), static_cast<int32_t>(tokens.size()),
                                   false, true);
    if (count < 0) {
        tokens.resize(static_cast<size_t>(-count));
        count = llama_tokenize(session->vocab, prompt_text.c_str(),
                               static_cast<int32_t>(prompt_text.size()),
                               tokens.data(), static_cast<int32_t>(tokens.size()),
                               false, true);
    }
    if (count <= 0) {
        LOGE("tokenize failed: %d", count);
        return bytes_to_jstring(env, "");
    }
    tokens.resize(static_cast<size_t>(count));

    const int n_ctx = static_cast<int>(llama_n_ctx(session->ctx));
    int room = n_ctx - static_cast<int>(max_tokens) - 8;
    if (room < 64) room = 64;
    if (static_cast<int>(tokens.size()) > room) {
        // 保留尾部（问题与 assistant 标记），丢弃最早的历史 token
        tokens.erase(tokens.begin(), tokens.end() - room);
        LOGI("prompt truncated to %d tokens", room);
    }

    llama_memory_clear(llama_get_memory(session->ctx), true);

    const int n_batch = 512;
    for (int offset = 0; offset < static_cast<int>(tokens.size()); offset += n_batch) {
        const int batch_count = std::min(n_batch, static_cast<int>(tokens.size()) - offset);
        llama_batch batch = llama_batch_get_one(tokens.data() + offset, batch_count);
        const int32_t rc = llama_decode(session->ctx, batch);
        if (rc != 0) {
            LOGE("prompt decode failed: %d", rc);
            return bytes_to_jstring(env, "");
        }
        if (session->cancel.load()) return bytes_to_jstring(env, "");
    }

    llama_sampler_chain_params sampler_params = llama_sampler_chain_default_params();
    llama_sampler * sampler = llama_sampler_chain_init(sampler_params);
    if (temperature > 0.01f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(top_k));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(top_p, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(static_cast<uint32_t>(seed)));
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    }

    std::string output;
    std::string last_notified;
    int generated = 0;
    for (int i = 0; i < static_cast<int>(max_tokens); ++i) {
        if (session->cancel.load()) break;
        const llama_token token = llama_sampler_sample(sampler, session->ctx, -1);
        if (llama_vocab_is_eog(session->vocab, token)) break;

        char piece[256];
        const int32_t piece_len = llama_token_to_piece(session->vocab, token, piece,
                                                       static_cast<int32_t>(sizeof(piece)), 0, false);
        if (piece_len > 0) {
            output.append(piece, piece_len);
        }

        llama_batch batch = llama_batch_get_one(const_cast<llama_token *>(&token), 1);
        const int32_t rc = llama_decode(session->ctx, batch);
        if (rc != 0) {
            LOGE("decode failed: %d", rc);
            break;
        }
        generated++;
        // 每 2 个 token 或遇到句读时推送一次完整文本，够流式又不至于太碎
        bool flush = (generated % 2 == 0);
        if (!output.empty()) {
            const char last = output.back();
            if (last == '\n' || (last & 0x80) == 0) flush = true;
        }
        if (flush && output != last_notified) {
            notify(callback, output);
            last_notified = output;
        }
    }
    llama_sampler_free(sampler);
    if (output != last_notified) notify(callback, output);
    LOGI("generated %d tokens, %zu bytes", generated, output.size());
    return bytes_to_jstring(env, output);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_csharphuang2024_bgeargaandroid_llm_LlamaBridge_nativeCancel(
        JNIEnv *, jobject, jlong handle) {
    auto * session = reinterpret_cast<Session *>(handle);
    if (session != nullptr) session->cancel.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_csharphuang2024_bgeargaandroid_llm_LlamaBridge_nativeFree(
        JNIEnv *, jobject, jlong handle) {
    auto * session = reinterpret_cast<Session *>(handle);
    if (session == nullptr) return;
    {
        std::lock_guard<std::mutex> guard(session->mu);
        if (session->ctx != nullptr) llama_free(session->ctx);
        if (session->model != nullptr) llama_model_free(session->model);
        session->ctx = nullptr;
        session->model = nullptr;
    }
    delete session;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_csharphuang2024_bgeargaandroid_llm_LlamaBridge_nativeDescribe(
        JNIEnv * env, jobject, jlong handle) {
    auto * session = reinterpret_cast<Session *>(handle);
    if (session == nullptr || session->model == nullptr) return env->NewStringUTF("");
    char buffer[256];
    std::snprintf(buffer, sizeof(buffer), "params=%llu, size=%.1f MB",
                  static_cast<unsigned long long>(llama_model_n_params(session->model)),
                  static_cast<double>(llama_model_size(session->model)) / (1024.0 * 1024.0));
    return env->NewStringUTF(buffer);
}
