// JNI bridge between Kotlin (app.locus.engine.LlamaNative) and llama.cpp.
// All calls for one session must come from one thread; Kotlin guarantees this with a single-thread dispatcher.
#include <jni.h>
#include <android/log.h>
#include <dirent.h>
#include <dlfcn.h>
#include <atomic>
#include <cstring>
#include <string>
#include <vector>
#include <sstream>

#include "llama.h"
#include "ggml-backend.h"

#define TAG "LocusNative"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

struct Session {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_batch_ext *batch = nullptr;
    std::vector<llama_token> cached;  // tokens currently in the KV/recurrent memory, in order
    std::atomic<bool> abort{false};
    int n_batch = 512;
};

std::string g_cpu_variant;
bool g_gpu_loaded = false;

void log_cb(ggml_log_level level, const char *text, void *) {
    // Debug output is thousands of lines per load (graph dumps); drop it and its continuation lines.
    static ggml_log_level last = GGML_LOG_LEVEL_INFO;
    if (level == GGML_LOG_LEVEL_CONT) level = last; else last = level;
    if (level == GGML_LOG_LEVEL_DEBUG) return;
    int prio = level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : level == GGML_LOG_LEVEL_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_DEBUG;
    __android_log_write(prio, "llama", text);
}

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string r(c);
    env->ReleaseStringUTFChars(s, c);
    return r;
}

// Same selection rule as ggml's internal ggml_backend_load_best(): highest ggml_backend_score() wins, 0 = unsupported.
std::string best_cpu_variant(const std::string &dir) {
    std::string best;
    int best_score = 0;
    DIR *d = opendir(dir.c_str());
    if (!d) return best;
    while (dirent *e = readdir(d)) {
        std::string name = e->d_name;
        if (name.rfind("libggml-cpu", 0) != 0 || name.size() < 3 || name.substr(name.size() - 3) != ".so") continue;
        std::string path = dir + "/" + name;
        void *h = dlopen(path.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!h) { LOGW("cannot dlopen %s: %s", name.c_str(), dlerror()); continue; }
        auto score_fn = (int (*)()) dlsym(h, "ggml_backend_score");
        int s = score_fn ? score_fn() : 1;
        LOGI("cpu variant %s score %d", name.c_str(), s);
        if (s > best_score) { best_score = s; best = path; }
        dlclose(h);
    }
    closedir(d);
    return best;
}

bool abort_cb(void *data) { return static_cast<Session *>(data)->abort.load(); }

// Returns false if the batch rejected a token (full or invalid); callers must not treat those tokens as cached.
bool batch_fill(llama_batch_ext *b, const llama_token *toks, int n, llama_pos pos0, bool logits_last) {
    llama_batch_ext_clear(b);
    for (int i = 0; i < n; ++i) {
        int idx = llama_batch_ext_add_token(b, 0, toks[i]);
        if (idx < 0) return false;
        llama_pos pos = pos0 + i;
        llama_batch_ext_set_pos(b, idx, &pos);
    }
    if (logits_last && n > 0) llama_batch_ext_set_output_logits(b, n - 1, true);
    return true;
}

// Token -> UTF-8 bytes; grows the buffer for long pieces instead of dropping them.
std::string piece_of(const llama_vocab *vocab, llama_token t) {
    char buf[256];
    int n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, true);
    if (n >= 0) return std::string(buf, n);
    std::string big(-n, '\0');
    n = llama_token_to_piece(vocab, t, &big[0], (int32_t) big.size(), 0, true);
    return n >= 0 ? big.substr(0, n) : std::string();
}

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool add_special) {
    int n = -llama_tokenize(vocab, text.data(), (int32_t) text.size(), nullptr, 0, add_special, true);
    std::vector<llama_token> out(n > 0 ? n : 0);
    if (n > 0) {
        int r = llama_tokenize(vocab, text.data(), (int32_t) text.size(), out.data(), n, add_special, true);
        out.resize(r > 0 ? r : 0);
    }
    return out;
}

jstring utf(JNIEnv *env, const std::string &s) {
    // Return via byte[] -> String(UTF-8) to avoid JNI modified-UTF-8 problems with emoji.
    jbyteArray arr = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    jclass strCls = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(strCls, "<init>", "([BLjava/lang/String;)V");
    jstring enc = env->NewStringUTF("UTF-8");
    auto out = (jstring) env->NewObject(strCls, ctor, arr, enc);
    env->DeleteLocalRef(arr); env->DeleteLocalRef(enc); env->DeleteLocalRef(strCls);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_app_locus_engine_LlamaNative_init(JNIEnv *env, jclass, jstring jdir) {
    llama_log_set(log_cb, nullptr);
    std::string dir = jstr(env, jdir);
    if (g_cpu_variant.empty()) {
        g_cpu_variant = best_cpu_variant(dir);
        if (g_cpu_variant.empty() || !ggml_backend_load(g_cpu_variant.c_str())) {
            LOGE("no usable CPU backend in %s", dir.c_str());
            return utf(env, "error: no usable CPU backend");
        }
        llama_backend_init();
    }
    return utf(env, g_cpu_variant.substr(g_cpu_variant.find_last_of('/') + 1));
}

// Loads the OpenCL backend. Only called after an out-of-process probe proved the driver works on this device.
JNIEXPORT jboolean JNICALL
Java_app_locus_engine_LlamaNative_loadGpuBackend(JNIEnv *env, jclass, jstring jpath) {
    if (g_gpu_loaded) return JNI_TRUE;
    std::string path = jstr(env, jpath);
    g_gpu_loaded = ggml_backend_load(path.c_str()) != nullptr;
    return g_gpu_loaded ? JNI_TRUE : JNI_FALSE;
}

// One line per device: type \t name \t description \t free_bytes \t total_bytes
JNIEXPORT jstring JNICALL
Java_app_locus_engine_LlamaNative_devices(JNIEnv *env, jclass) {
    std::ostringstream o;
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        size_t fr = 0, tot = 0;
        ggml_backend_dev_memory(d, &fr, &tot);
        auto t = ggml_backend_dev_type(d);
        o << (t == GGML_BACKEND_DEVICE_TYPE_CPU ? "CPU" : t == GGML_BACKEND_DEVICE_TYPE_GPU ? "GPU" : t == GGML_BACKEND_DEVICE_TYPE_IGPU ? "IGPU" : "ACCEL")
          << '\t' << ggml_backend_dev_name(d) << '\t' << ggml_backend_dev_description(d) << '\t' << fr << '\t' << tot << '\n';
    }
    return utf(env, o.str());
}

JNIEXPORT jstring JNICALL
Java_app_locus_engine_LlamaNative_systemInfo(JNIEnv *env, jclass) {
    return utf(env, llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_app_locus_engine_LlamaNative_loadModel(JNIEnv *env, jclass, jstring jpath, jint n_gpu_layers, jboolean use_mmap) {
    std::string path = jstr(env, jpath);
    llama_model_params p = llama_model_default_params();
    p.n_gpu_layers = n_gpu_layers;   // default is "all"; CPU mode must pass 0 explicitly
    // mmap keeps weights in the page cache (reclaimable by Android) instead of anonymous memory; never mlock.
    p.load_mode = use_mmap ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE;
    llama_model *m = llama_model_load_from_file(path.c_str(), p);
    if (!m) LOGE("failed to load model %s", path.c_str());
    return reinterpret_cast<jlong>(m);
}

JNIEXPORT void JNICALL
Java_app_locus_engine_LlamaNative_freeModel(JNIEnv *, jclass, jlong h) {
    if (h) llama_model_free(reinterpret_cast<llama_model *>(h));
}

// key \t value lines
JNIEXPORT jstring JNICALL
Java_app_locus_engine_LlamaNative_modelInfo(JNIEnv *env, jclass, jlong h) {
    auto *m = reinterpret_cast<llama_model *>(h);
    char buf[512];
    std::ostringstream o;
    llama_model_desc(m, buf, sizeof(buf));
    o << "desc\t" << buf << '\n';
    o << "size\t" << llama_model_size(m) << '\n';
    o << "params\t" << llama_model_n_params(m) << '\n';
    o << "ctx_train\t" << llama_model_n_ctx_train(m) << '\n';
    if (llama_model_meta_val_str(m, "general.architecture", buf, sizeof(buf)) >= 0) o << "arch\t" << buf << '\n';
    if (llama_model_meta_val_str(m, "general.name", buf, sizeof(buf)) >= 0) o << "name\t" << buf << '\n';
    const char *tmpl = llama_model_chat_template(m, nullptr);
    std::string t = tmpl ? tmpl : "";
    for (auto &c : t) if (c == '\n' || c == '\t') c = ' ';
    o << "template\t" << t << '\n';
    return utf(env, o.str());
}

JNIEXPORT jlong JNICALL
Java_app_locus_engine_LlamaNative_newSession(JNIEnv *, jclass, jlong hm, jint n_ctx, jint n_threads, jint n_batch, jboolean flash_attn) {
    auto *m = reinterpret_cast<llama_model *>(hm);
    auto *s = new Session();
    s->model = m;
    s->n_batch = n_batch;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = n_ctx;
    cp.n_batch = n_batch;
    cp.n_ubatch = n_batch;
    cp.n_seq_max = 1;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.flash_attn_type = flash_attn ? LLAMA_FLASH_ATTN_TYPE_AUTO : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    cp.no_perf = false;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = s;
    s->ctx = llama_init_from_model(m, cp);
    if (!s->ctx) { delete s; return 0; }
    s->batch = llama_batch_ext_init(s->ctx);
    s->n_batch = (int) llama_n_batch(s->ctx);  // the context may clamp the requested batch size
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_app_locus_engine_LlamaNative_freeSession(JNIEnv *, jclass, jlong h) {
    auto *s = reinterpret_cast<Session *>(h);
    if (!s) return;
    if (s->batch) llama_batch_ext_free(s->batch);
    if (s->ctx) llama_free(s->ctx);
    delete s;
}

// Clears the abort flag. Called before a cancellation handler is registered, so an early cancel is never lost.
JNIEXPORT void JNICALL
Java_app_locus_engine_LlamaNative_resetAbort(JNIEnv *, jclass, jlong h) {
    if (h) reinterpret_cast<Session *>(h)->abort.store(false);
}

JNIEXPORT void JNICALL
Java_app_locus_engine_LlamaNative_cancel(JNIEnv *, jclass, jlong h) {
    if (h) reinterpret_cast<Session *>(h)->abort.store(true);
}

JNIEXPORT jint JNICALL
Java_app_locus_engine_LlamaNative_tokenCount(JNIEnv *env, jclass, jlong hm, jstring jtext) {
    auto *m = reinterpret_cast<llama_model *>(hm);
    return (jint) tokenize(llama_model_get_vocab(m), jstr(env, jtext), false).size();
}

/**
 * Generates a completion for `prompt`, streaming raw UTF-8 bytes to sink.onBytes(byte[]) -> boolean (false = stop).
 * Reuses the longest cached prefix. Returns "prompt_tokens reused gen_tokens prompt_ms gen_ms stop_reason".
 */
JNIEXPORT jstring JNICALL
Java_app_locus_engine_LlamaNative_generate(JNIEnv *env, jclass, jlong h, jbyteArray jprompt, jint max_tokens,
                                           jfloat temp, jint top_k, jfloat top_p, jfloat min_p, jfloat repeat_penalty,
                                           jint seed, jobject sink) {
    auto *s = reinterpret_cast<Session *>(h);
    const llama_vocab *vocab = llama_model_get_vocab(s->model);

    jsize plen = env->GetArrayLength(jprompt);
    std::string prompt(plen, '\0');
    env->GetByteArrayRegion(jprompt, 0, plen, reinterpret_cast<jbyte *>(&prompt[0]));
    std::vector<llama_token> toks = tokenize(vocab, prompt, false);

    const int n_ctx = (int) llama_n_ctx(s->ctx);
    if ((int) toks.size() + 8 >= n_ctx) return utf(env, "error context_overflow " + std::to_string(toks.size()) + " " + std::to_string(n_ctx));

    jclass sinkCls = env->GetObjectClass(sink);
    jmethodID onBytes = env->GetMethodID(sinkCls, "onBytes", "([B)Z");

    // Prefix reuse. Hybrid/recurrent models (e.g. Qwen3.5) cannot always drop a partial suffix; then start over.
    llama_memory_t mem = llama_get_memory(s->ctx);
    size_t common = 0;
    while (common < s->cached.size() && common < toks.size() && s->cached[common] == toks[common]) common++;
    if (common == toks.size() && common > 0) common--;  // must evaluate at least one token to get logits
    if (common < s->cached.size()) {
        if (!llama_memory_seq_rm(mem, 0, (llama_pos) common, -1)) {
            llama_memory_clear(mem, true);
            common = 0;
        }
        s->cached.resize(common);
    }
    const int reused = (int) common;

    llama_perf_context_reset(s->ctx);
    const int64_t t0 = ggml_time_us();
    for (size_t i = common; i < toks.size(); i += s->n_batch) {
        int n = (int) std::min<size_t>(s->n_batch, toks.size() - i);
        int rc = batch_fill(s->batch, toks.data() + i, n, (llama_pos) i, i + n == toks.size())
                 ? llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch) : -100;
        if (rc != 0) {
            llama_memory_clear(mem, true);
            s->cached.clear();
            return utf(env, rc == 2 ? "error cancelled" : "error decode_failed " + std::to_string(rc));
        }
        s->cached.insert(s->cached.end(), toks.begin() + i, toks.begin() + i + n);
    }
    const int64_t t1 = ggml_time_us();

    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sp);
    if (repeat_penalty > 1.0f) llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, repeat_penalty, 0.0f, 0.0f));
    if (temp <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        if (top_k > 0) llama_sampler_chain_add(smpl, llama_sampler_init_top_k(top_k));
        if (top_p < 1.0f) llama_sampler_chain_add(smpl, llama_sampler_init_top_p(top_p, 1));
        if (min_p > 0.0f) llama_sampler_chain_add(smpl, llama_sampler_init_min_p(min_p, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(seed < 0 ? LLAMA_DEFAULT_SEED : (uint32_t) seed));
    }

    std::string stop = "length";
    int generated = 0;
    while (generated < max_tokens) {
        if (s->abort.load()) { stop = "cancelled"; break; }
        if ((int) s->cached.size() >= n_ctx - 1) { stop = "context_full"; break; }
        llama_token t = llama_sampler_sample(smpl, s->ctx, -1);
        if (llama_vocab_is_eog(vocab, t)) { stop = "eog"; break; }
        std::string piece = piece_of(vocab, t);
        if (!piece.empty()) {
            jsize n = (jsize) piece.size();
            jbyteArray arr = env->NewByteArray(n);
            env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte *>(piece.data()));
            jboolean cont = env->CallBooleanMethod(sink, onBytes, arr);
            env->DeleteLocalRef(arr);
            if (env->ExceptionCheck()) { env->ExceptionClear(); stop = "cancelled"; break; }
            if (!cont) { stop = "stopped"; break; }
        }
        generated++;
        int rc = batch_fill(s->batch, &t, 1, (llama_pos) s->cached.size(), true)
                 ? llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch) : -100;
        if (rc != 0) {
            llama_memory_clear(mem, true);
            s->cached.clear();
            stop = rc == 2 ? "cancelled" : "decode_failed";
            break;
        }
        s->cached.push_back(t);
    }
    llama_sampler_free(smpl);
    const int64_t t2 = ggml_time_us();
    std::ostringstream o;
    o << toks.size() << ' ' << reused << ' ' << generated << ' ' << (t1 - t0) / 1000 << ' ' << (t2 - t1) / 1000 << ' ' << stop;
    return utf(env, o.str());
}

// Loads a GGUF LoRA adapter for this model. Returns 0 if the file is not an adapter or does not match the model
// (llama.cpp checks general.type, the architecture and every tensor shape). Freed with the model if not freed earlier.
JNIEXPORT jlong JNICALL
Java_app_locus_engine_LlamaNative_loadLora(JNIEnv *env, jclass, jlong hm, jstring jpath) {
    std::string path = jstr(env, jpath);
    return reinterpret_cast<jlong>(llama_adapter_lora_init(reinterpret_cast<llama_model *>(hm), path.c_str()));
}

JNIEXPORT void JNICALL
Java_app_locus_engine_LlamaNative_freeLora(JNIEnv *, jclass, jlong h) {
    if (h) llama_adapter_lora_free(reinterpret_cast<llama_adapter_lora *>(h));
}

// Sets the active adapters (empty arrays = none). The KV cache was computed with the old weights, so it is dropped.
JNIEXPORT void JNICALL
Java_app_locus_engine_LlamaNative_applyLoras(JNIEnv *env, jclass, jlong h, jlongArray jhandles, jfloatArray jscales) {
    auto *s = reinterpret_cast<Session *>(h);
    jsize n = env->GetArrayLength(jhandles);
    std::vector<jlong> hs(n);
    std::vector<float> scales(n);
    std::vector<llama_adapter_lora *> ads(n);
    if (n > 0) {
        env->GetLongArrayRegion(jhandles, 0, n, hs.data());
        env->GetFloatArrayRegion(jscales, 0, n, scales.data());
    }
    for (jsize i = 0; i < n; ++i) ads[i] = reinterpret_cast<llama_adapter_lora *>(hs[i]);
    llama_set_adapters_lora(s->ctx, n > 0 ? ads.data() : nullptr, (size_t) n, n > 0 ? scales.data() : nullptr);
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached.clear();
}

// Saves the KV/recurrent state of the cached tokens to [path]. The token list is stored with it, so a later load
// is only reused where the new prompt matches those tokens exactly (the normal prefix check in generate).
JNIEXPORT jboolean JNICALL
Java_app_locus_engine_LlamaNative_saveState(JNIEnv *env, jclass, jlong h, jstring jpath) {
    auto *s = reinterpret_cast<Session *>(h);
    if (s->cached.empty()) return JNI_FALSE;
    std::string path = jstr(env, jpath);
    return llama_state_seq_save_file(s->ctx, path.c_str(), 0, s->cached.data(), s->cached.size()) > 0 ? JNI_TRUE : JNI_FALSE;
}

// Replaces the current state with the one in [path]. Returns the number of restored tokens, 0 on failure (state cleared).
JNIEXPORT jint JNICALL
Java_app_locus_engine_LlamaNative_loadState(JNIEnv *env, jclass, jlong h, jstring jpath) {
    auto *s = reinterpret_cast<Session *>(h);
    std::string path = jstr(env, jpath);
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached.clear();
    std::vector<llama_token> toks(llama_n_ctx(s->ctx));
    size_t n = 0;
    if (llama_state_seq_load_file(s->ctx, path.c_str(), 0, toks.data(), toks.size(), &n) == 0 || n == 0) {
        llama_memory_clear(llama_get_memory(s->ctx), true);
        return 0;
    }
    toks.resize(n);
    s->cached = std::move(toks);
    return (jint) n;
}

/** Synthetic benchmark: prompt processing of pp tokens and generation of tg tokens. Returns "pp_tok_s tg_tok_s". */
JNIEXPORT jstring JNICALL
Java_app_locus_engine_LlamaNative_bench(JNIEnv *env, jclass, jlong h, jint pp, jint tg) {
    auto *s = reinterpret_cast<Session *>(h);
    s->abort.store(false);
    const llama_vocab *vocab = llama_model_get_vocab(s->model);
    llama_memory_t mem = llama_get_memory(s->ctx);
    llama_memory_clear(mem, true);
    s->cached.clear();
    const int n_vocab = llama_vocab_n_tokens(vocab);
    std::vector<llama_token> toks(pp);
    for (int i = 0; i < pp; ++i) toks[i] = (llama_token) ((i * 7919 + 13) % n_vocab);

    int64_t t0 = ggml_time_us();
    for (int i = 0; i < pp; i += s->n_batch) {
        int n = std::min(s->n_batch, pp - i);
        batch_fill(s->batch, toks.data() + i, n, i, i + n == pp);
        if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch) != 0) { llama_memory_clear(mem, true); return utf(env, "error"); }
    }
    int64_t t1 = ggml_time_us();
    llama_token t = toks.back();
    for (int i = 0; i < tg; ++i) {
        if (s->abort.load()) break;
        batch_fill(s->batch, &t, 1, pp + i, true);
        if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch) != 0) break;
        t = (llama_token) ((t * 31 + 7) % n_vocab);
    }
    int64_t t2 = ggml_time_us();
    llama_memory_clear(mem, true);
    std::ostringstream o;
    o << (pp * 1e6 / std::max<int64_t>(1, t1 - t0)) << ' ' << (tg * 1e6 / std::max<int64_t>(1, t2 - t1));
    return utf(env, o.str());
}

}  // extern "C"
