// Minimal JNI bridge over the llama.cpp C API.
// Design for big models on small RAM:
//  - weights are memory-mapped (use_mmap), so the OS pages them in from storage on demand
//  - for huge files: no weight repacking (it would copy the whole model into RAM), no whole-file
//    prefetch, and a governor that drops mapped pages again when the process grows too big
//  - no warm-up pass, so a mixture-of-experts model only touches the experts it routes to
//  - the KV cache is reused between turns when the new prompt starts with the old one
#include <jni.h>
#include <android/log.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define TAG "LocalMindLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

struct Handle {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    const llama_vocab* vocab = nullptr;
    std::vector<llama_token> cache;  // tokens whose KV is currently in the context
    std::atomic<bool> stop{false};
    int nCtx = 0;
    int nBatch = 256;
    bool big = false;           // model file is much bigger than RAM
    std::string baseName;       // file name, used to find the mapping in /proc/self/maps
    size_t rssLimit = 0;        // trim mapped model pages above this resident size
};

// True when the model file is much bigger than RAM. Then we must not ask the kernel to prefetch
// the whole file (llama.cpp does that by default); pages are read only when they are touched.
std::atomic<bool> g_randomAccess{false};

std::mutex g_logMutex;
std::string g_lastError;
bool g_backendReady = false;

void log_cb(ggml_log_level level, const char* text, void*) {
    if (level == GGML_LOG_LEVEL_ERROR) {
        LOGE("%s", text);
        std::lock_guard<std::mutex> lk(g_logMutex);
        g_lastError += text;
        if (g_lastError.size() > 500) g_lastError.erase(0, g_lastError.size() - 500);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        LOGI("%s", text);
    }
}

// Length of the longest prefix of s that does not end in the middle of a UTF-8 character.
size_t complete_utf8_len(const std::string& s) {
    const size_t n = s.size();
    for (size_t back = 1; back <= 3 && back <= n; back++) {
        const unsigned char c = static_cast<unsigned char>(s[n - back]);
        if ((c & 0xC0) == 0x80) continue;  // continuation byte, keep looking for the lead byte
        const size_t need = (c >= 0xF0) ? 4 : (c >= 0xE0) ? 3 : (c >= 0xC0) ? 2 : 1;
        return (need > back) ? n - back : n;
    }
    return n;
}

size_t rss_bytes() {
    FILE* f = fopen("/proc/self/statm", "r");
    if (!f) return 0;
    long size = 0, resident = 0;
    if (fscanf(f, "%ld %ld", &size, &resident) != 2) resident = 0;
    fclose(f);
    return static_cast<size_t>(resident) * static_cast<size_t>(sysconf(_SC_PAGE_SIZE));
}

// Drops the mapped model pages from this process. They are read again from storage (or the page
// cache) when needed, so only the parts in use stay in RAM. Safe because the mapping is read-only.
void trim_model_pages(const std::string& baseName) {
    FILE* f = fopen("/proc/self/maps", "r");
    if (!f) return;
    char line[1024];
    while (fgets(line, sizeof(line), f)) {
        if (!strstr(line, baseName.c_str())) continue;
        unsigned long start = 0, end = 0;
        if (sscanf(line, "%lx-%lx", &start, &end) == 2 && end > start) {
            madvise(reinterpret_cast<void*>(start), static_cast<size_t>(end - start), MADV_DONTNEED);
        }
    }
    fclose(f);
}

void maybe_trim(Handle* h) {
    if (h->big && rss_bytes() > h->rssLimit) trim_model_pages(h->baseName);
}

}  // namespace

// llama.cpp's mmap code is compiled with posix_madvise renamed to this function (see CMakeLists.txt).
extern "C" int localmind_madvise(void* addr, size_t len, int advice) {
    if (g_randomAccess.load() && advice == POSIX_MADV_WILLNEED) advice = POSIX_MADV_RANDOM;
    return posix_madvise(addr, len, advice);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_localmind_core_NativeLlama_nativeLoad(JNIEnv* env, jobject, jstring jpath, jint nCtx,
                                               jint nThreads, jint nBatch, jboolean big) {
    {
        std::lock_guard<std::mutex> lk(g_logMutex);
        g_lastError.clear();
    }
    if (!g_backendReady) {
        llama_log_set(log_cb, nullptr);
        llama_backend_init();
        g_backendReady = true;
    }

    const char* cpath = env->GetStringUTFChars(jpath, nullptr);
    std::string path(cpath);
    env->ReleaseStringUTFChars(jpath, cpath);

    const double ram = static_cast<double>(sysconf(_SC_PHYS_PAGES)) * static_cast<double>(sysconf(_SC_PAGE_SIZE));
    g_randomAccess = (big == JNI_TRUE);
    LOGI("loading %s, big-model mode: %s", path.c_str(), big ? "yes" : "no");

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.use_mmap = true;
    mp.use_mlock = false;
    // Weight repacking copies the model into RAM; skip it for models that do not fit.
    mp.use_extra_bufts = (big != JNI_TRUE);
    llama_model* model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) return 0;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(nCtx);
    cp.n_batch = static_cast<uint32_t>(nBatch);
    cp.n_ubatch = static_cast<uint32_t>(nBatch);
    cp.n_threads = nThreads;
    cp.n_threads_batch = nThreads;
    llama_context* ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        llama_model_free(model);
        return 0;
    }

    Handle* h = new Handle();
    h->model = model;
    h->ctx = ctx;
    h->vocab = llama_model_get_vocab(model);
    h->nCtx = static_cast<int>(llama_n_ctx(ctx));
    h->nBatch = nBatch;
    h->big = (big == JNI_TRUE);
    const size_t slash = path.find_last_of('/');
    h->baseName = (slash == std::string::npos) ? path : path.substr(slash + 1);
    h->rssLimit = static_cast<size_t>(ram * 0.45);
    return static_cast<jlong>(reinterpret_cast<intptr_t>(h));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_localmind_core_NativeLlama_nativeGenerate(JNIEnv* env, jobject, jlong handle,
                                                   jbyteArray jprompt, jint maxNew, jfloat temp,
                                                   jint topK, jfloat topP, jobject sink) {
    Handle* h = reinterpret_cast<Handle*>(static_cast<intptr_t>(handle));
    if (!h) return -1;
    h->stop = false;

    const jsize plen = env->GetArrayLength(jprompt);
    std::string prompt(static_cast<size_t>(plen), '\0');
    env->GetByteArrayRegion(jprompt, 0, plen, reinterpret_cast<jbyte*>(&prompt[0]));

    jclass cls = env->GetObjectClass(sink);
    jmethodID onBytes = env->GetMethodID(cls, "onBytes", "([B)V");
    if (!onBytes) return -1;

    // --- tokenize ---
    const int needed = -llama_tokenize(h->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                                       nullptr, 0, true, true);
    if (needed <= 0) return -1;
    std::vector<llama_token> toks(static_cast<size_t>(needed));
    if (llama_tokenize(h->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), toks.data(),
                       static_cast<int32_t>(toks.size()), true, true) < 0) {
        return -1;
    }
    if (static_cast<int>(toks.size()) + 64 >= h->nCtx) return -3;  // prompt too long

    // --- reuse the KV cache for the shared prefix ---
    llama_memory_t mem = llama_get_memory(h->ctx);
    size_t common = 0;
    const size_t limit = std::min(h->cache.size(), toks.size() - 1);  // always decode >= 1 token
    while (common < limit && h->cache[common] == toks[common]) common++;
    if (common < h->cache.size()) {
        if (common == 0 || !llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common), -1)) {
            llama_memory_clear(mem, true);  // e.g. recurrent layers cannot be rewound
            common = 0;
        }
    }
    h->cache.resize(common);

    // --- evaluate the new part of the prompt ---
    for (size_t i = common; i < toks.size(); i += static_cast<size_t>(h->nBatch)) {
        if (h->stop) return 0;
        const int cnt = static_cast<int>(std::min(static_cast<size_t>(h->nBatch), toks.size() - i));
        llama_batch b = llama_batch_get_one(toks.data() + i, cnt);
        if (llama_decode(h->ctx, b) != 0) {
            h->cache.clear();
            llama_memory_clear(mem, true);
            return -2;
        }
        h->cache.insert(h->cache.end(), toks.begin() + static_cast<long>(i),
                        toks.begin() + static_cast<long>(i) + cnt);
        maybe_trim(h);
    }

    // --- sampler ---
    llama_sampler* smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(topK));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    auto emit = [&](const std::string& s) {
        if (s.empty()) return;
        jbyteArray arr = env->NewByteArray(static_cast<jsize>(s.size()));
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(s.size()),
                                reinterpret_cast<const jbyte*>(s.data()));
        env->CallVoidMethod(sink, onBytes, arr);
        env->DeleteLocalRef(arr);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            h->stop = true;
        }
    };

    const int budget = std::min<int>(maxNew, h->nCtx - static_cast<int>(toks.size()) - 4);
    std::string pending;
    int generated = 0;
    int rc = 0;

    while (generated < budget && !h->stop) {
        llama_token tok = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(h->vocab, tok)) break;

        char buf[256];
        int n = llama_token_to_piece(h->vocab, tok, buf, sizeof(buf), 0, true);
        if (n > 0) {
            pending.append(buf, static_cast<size_t>(n));
        } else if (n < 0) {
            std::vector<char> big(static_cast<size_t>(-n));
            n = llama_token_to_piece(h->vocab, tok, big.data(), static_cast<int32_t>(big.size()), 0, true);
            if (n > 0) pending.append(big.data(), static_cast<size_t>(n));
        }
        const size_t k = complete_utf8_len(pending);
        if (k > 0) {
            emit(pending.substr(0, k));
            pending.erase(0, k);
        }
        generated++;

        llama_batch b = llama_batch_get_one(&tok, 1);
        if (llama_decode(h->ctx, b) != 0) {
            // Text was already delivered; keep it rather than failing the whole reply.
            break;
        }
        h->cache.push_back(tok);
        if ((generated & 3) == 0) maybe_trim(h);
    }

    llama_sampler_free(smpl);
    return rc < 0 ? rc : generated;
}

extern "C" JNIEXPORT void JNICALL
Java_com_localmind_core_NativeLlama_nativeStop(JNIEnv*, jobject, jlong handle) {
    Handle* h = reinterpret_cast<Handle*>(static_cast<intptr_t>(handle));
    if (h) h->stop = true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_localmind_core_NativeLlama_nativeTrim(JNIEnv*, jobject, jlong handle) {
    Handle* h = reinterpret_cast<Handle*>(static_cast<intptr_t>(handle));
    if (h && h->big) trim_model_pages(h->baseName);
}

extern "C" JNIEXPORT void JNICALL
Java_com_localmind_core_NativeLlama_nativeFree(JNIEnv*, jobject, jlong handle) {
    Handle* h = reinterpret_cast<Handle*>(static_cast<intptr_t>(handle));
    if (!h) return;
    if (h->ctx) llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_localmind_core_NativeLlama_nativeLastError(JNIEnv* env, jobject) {
    std::string s;
    {
        std::lock_guard<std::mutex> lk(g_logMutex);
        s = g_lastError;
    }
    for (char& c : s) {
        if (static_cast<unsigned char>(c) > 126 || c == '\n') c = ' ';
    }
    return env->NewStringUTF(s.c_str());
}
