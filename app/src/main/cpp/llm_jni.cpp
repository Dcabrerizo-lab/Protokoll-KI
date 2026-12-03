// Schlanke JNI-Brücke zu llama.cpp: Modell laden, Chat-Prompt formatieren,
// Antwort erzeugen (optional mit Grammatik, z. B. für JSON). Alles lokal.

#include <android/log.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <cstring>
#include <cstdio>
#include <cstdlib>
#include <cmath>
#include <atomic>
#include <string>
#include <vector>

#include "ggml-backend.h"
#include "llama.h"

#define TAG "ProtokollKI-LLM"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr int BATCH_SIZE = 512;
std::string tune(const char *key);
bool g_gpu = false;   // Grafikchip-Backend geladen und mit Gerät
// Höchstens so viele Entwurfs-Tokens je Durchgang (Prompt Lookup); 0 schaltet es ab.
// PK_LOOKUP="max:mindest-n-gramm" überschreibt es für Messläufe auf dem Host (z. B. "0" oder "4:3").
int LOOKUP_MAX = 0;   // Messung 26.11.: auf CPUs kein Gewinn (Durchgang mit 5 Tokens kostet fast doppelt), daher aus
int LOOKUP_MIN_NG = 2;
void lookup_from_env() {
    static bool done = false;
    if (done) return;
    done = true;
    const std::string t = tune("lookup");
    if (const char *v = !t.empty() ? t.c_str() : getenv("PK_LOOKUP")) {
        int a = 0, b = 2;
        const int n = sscanf(v, "%d:%d", &a, &b);
        if (n >= 1) LOOKUP_MAX = a;
        if (n >= 2) LOOKUP_MIN_NG = b;
    }
}

// Messläufe auf dem Host: PK_TUNE="kv=f16,ub=256,b=512,tg=4,tb=4,fa=1,clr=0" überschreibt Einstellungen
// (kv: q8 | f16 | k8v16). Ohne Variable gelten die Werte der App.
std::string tune(const char *key) {
    const char *v = getenv("PK_TUNE");
    if (!v) return {};
    const std::string all = std::string(",") + v + ",";
    const std::string k = std::string(",") + key + "=";
    const size_t at = all.find(k);
    if (at == std::string::npos) return {};
    const size_t from = at + k.size();
    return all.substr(from, all.find(',', from) - from);
}
int tune_int(const char *key, int def) {
    const std::string v = tune(key);
    return v.empty() ? def : atoi(v.c_str());
}

struct Engine {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_batch_ext *batch = nullptr;
    std::string chat_template;
    std::string model_path;
    std::string cache_dir;   // vorberechnete Anweisungsteile (leer = aus)
    int kv_type = 0;         // KV-Typen (K*100+V): gespeicherte Zustände passen nur zum selben Typ
    std::atomic<bool> cancel{false};
};

// Schlüssel für einen vorberechneten Prompt-Anfang: Modell, KV-Typ und die Tokens selbst
uint64_t prefix_key(const Engine &e, const llama_token *t, int n) {
    uint64_t h = 1469598103934665603ULL;
    auto mix = [&](const void *p, size_t len) {
        const auto *b = static_cast<const uint8_t *>(p);
        for (size_t i = 0; i < len; ++i) { h ^= b[i]; h *= 1099511628211ULL; }
    };
    mix(e.model_path.data(), e.model_path.size());
    const uint64_t sz = llama_model_size(e.model);
    mix(&sz, sizeof(sz));
    mix(&e.kv_type, sizeof(e.kv_type));
    mix(t, sizeof(llama_token) * n);
    return h;
}

void log_callback(ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN) {
        __android_log_print(ANDROID_LOG_WARN, TAG, "%s", text);
    }
}

bool abort_cb(void *data) {
    return static_cast<Engine *>(data)->cancel.load();
}

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// Java erwartet "modified UTF-8"; über ein byte[] umgehen wir Probleme mit Emojis usw.
jstring to_jstring(JNIEnv *env, const std::string &s) {
    jbyteArray bytes = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) s.size(), (const jbyte *) s.data());
    jclass str_cls = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(str_cls, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    auto result = (jstring) env->NewObject(str_cls, ctor, bytes, charset);
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(str_cls);
    return result;
}

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool special) {
    int n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, true, special);
    std::vector<llama_token> tokens(std::max(n, 0));
    if (n > 0) {
        llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), tokens.data(),
                       (int32_t) tokens.size(), true, special);
    }
    return tokens;
}

std::string format_chat(const Engine &e, const std::string &system, const std::string &user) {
    llama_chat_message msgs[2] = {{"system", system.c_str()}, {"user", user.c_str()}};
    const char *tmpl = e.chat_template.empty() ? nullptr : e.chat_template.c_str();
    std::vector<char> buf(2 * (system.size() + user.size()) + 1024);
    int n = llama_chat_apply_template(tmpl, msgs, 2, true, buf.data(), (int32_t) buf.size());
    if (n > (int) buf.size()) {
        buf.resize(n + 1);
        n = llama_chat_apply_template(tmpl, msgs, 2, true, buf.data(), (int32_t) buf.size());
    }
    if (n < 0) {
        // Unbekannte Vorlage: einfaches Fallback-Format
        return system + "\n\n" + user + "\n\nAntwort:\n";
    }
    return std::string(buf.data(), n);
}

int decode(Engine &e, const llama_token *tokens, int n, llama_pos pos0, bool logits_last) {
    llama_batch_ext_clear(e.batch);
    for (int i = 0; i < n; ++i) {
        const int32_t idx = llama_batch_ext_add_token(e.batch, 0, tokens[i]);
        const llama_pos pos = pos0 + i;
        llama_batch_ext_set_pos(e.batch, idx, &pos);
    }
    if (logits_last) llama_batch_ext_set_output_logits(e.batch, n - 1, true);
    return llama_process(e.ctx, LLAMA_PROCESS_TYPE_DECODE, e.batch);
}

// Wie decode, aber Logits für jede Position (zum Prüfen vorgeschlagener Tokens)
int decode_all(Engine &e, const llama_token *tokens, int n, llama_pos pos0) {
    llama_batch_ext_clear(e.batch);
    for (int i = 0; i < n; ++i) {
        const int32_t idx = llama_batch_ext_add_token(e.batch, 0, tokens[i]);
        const llama_pos pos = pos0 + i;
        llama_batch_ext_set_pos(e.batch, idx, &pos);
        llama_batch_ext_set_output_logits(e.batch, idx, true);
    }
    return llama_process(e.ctx, LLAMA_PROCESS_TYPE_DECODE, e.batch);
}

// Vorschlag aus dem bisherigen Text: Protokolle übernehmen viele Wortfolgen (Namen, Begriffe, Sätze)
// wörtlich aus dem Transkript. Steht die letzte 3er-Folge schon einmal im Text, werden die Tokens,
// die dort folgten, als Entwurf vorgeschlagen und in einem Durchgang geprüft („Prompt Lookup“).
std::vector<llama_token> lookup_draft(const std::vector<llama_token> &hist, int max_draft) {
    std::vector<llama_token> d;
    const int n = (int) hist.size();
    for (int ng = std::max(3, LOOKUP_MIN_NG); ng >= LOOKUP_MIN_NG && d.empty(); --ng) {
        if (n <= ng) continue;
        for (int i = n - ng - 1; i >= 0; --i) {
            bool same = true;
            for (int k = 0; k < ng; ++k) if (hist[i + k] != hist[n - ng + k]) { same = false; break; }
            if (!same) continue;
            for (int k = i + ng; k < n - ng && (int) d.size() < max_draft; ++k) d.push_back(hist[k]);
            break;
        }
    }
    return d;
}

// Anzahl der schnellen Kerne (große und mittlere). Handys haben 2–4 Sparkerne; landet auch nur ein
// Rechen-Thread darauf, warten alle anderen bei jedem Schritt auf ihn. Erkennung über cpu_capacity
// (Kernel-Angabe der Rechenleistung), sonst über die Höchstfrequenz. Kerne ab halber Spitzenleistung zählen.
int fast_cores(int cores) {
    auto read_num = [](const char *fmt, int cpu) -> long {
        char path[128];
        snprintf(path, sizeof(path), fmt, cpu);
        FILE *f = fopen(path, "r");
        if (!f) return -1;
        long v = -1;
        if (fscanf(f, "%ld", &v) != 1) v = -1;
        fclose(f);
        return v;
    };
    for (const char *fmt : {"/sys/devices/system/cpu/cpu%d/cpu_capacity",
                            "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq"}) {
        std::vector<long> v;
        for (int c = 0; c < cores; ++c) v.push_back(read_num(fmt, c));
        const long top = *std::max_element(v.begin(), v.end());
        if (top <= 0 || std::any_of(v.begin(), v.end(), [](long x) { return x <= 0; })) continue;
        const bool capacity = fmt[strlen(fmt) - 1] == 'y';
        // Frequenzen liegen enger beieinander als Rechenleistung (A55 2,0 GHz neben A78 2,4 GHz)
        const double share = capacity ? 0.5 : 0.85;
        const int n = (int) std::count_if(v.begin(), v.end(), [&](long x) { return x >= share * top; });
        if (n >= 2) return n;
    }
    return std::max(2, cores / 2);
}

}  // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_de_protokollki_engine_LlamaNative_init(JNIEnv *env, jobject, jstring native_lib_dir, jboolean gpu) {
    llama_log_set(log_callback, nullptr);
    const std::string dir = jstr(env, native_lib_dir);
    // Grafikchip (OpenCL, Adreno) nur auf Wunsch laden: eigener Dateiname, damit er nicht automatisch mitkommt
    if (gpu == JNI_TRUE && !dir.empty()) {
        const std::string lib = dir + "/libpkgpu-opencl.so";
        ggml_backend_reg_t reg = access(lib.c_str(), R_OK) == 0 ? ggml_backend_load(lib.c_str()) : nullptr;
        std::string devs;
        if (reg) for (size_t i = 0; i < ggml_backend_reg_dev_count(reg); ++i) {
            ggml_backend_dev_t d = ggml_backend_reg_dev_get(reg, i);
            devs += std::string(i ? ", " : "") + ggml_backend_dev_name(d) + " (" + ggml_backend_dev_description(d) + ")";
        }
        g_gpu = reg != nullptr && ggml_backend_reg_dev_count(reg) > 0;
        LOGI("PKREPORT gpu=%s%s", g_gpu ? "ja: " : "nein", g_gpu ? devs.c_str() : (reg ? " (kein Gerät)" : " (Bibliothek nicht ladbar)"));
    }
    ggml_backend_load_all_from_path(dir.c_str());
    llama_backend_init();
    // Welche CPU-Variante (NEON, DOTPROD, I8MM, SVE …) geladen wurde: wichtig für die Geschwindigkeit
    LOGI("PKREPORT cpu=%s", llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_de_protokollki_engine_LlamaNative_load(JNIEnv *env, jobject, jstring jpath, jint n_ctx,
                                            jint n_threads, jboolean fast) {
    auto *e = new Engine();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = g_gpu ? 999 : 0;
    // Umgepackte Gewichte: schneller, aber eine zweite Kopie im RAM. Nur wenn genug frei ist.
    mp.use_extra_bufts = fast == JNI_TRUE;
    const std::string path = jstr(env, jpath);
    e->model = llama_model_load_from_file(path.c_str(), mp);
    e->model_path = path;
    if (!e->model) {
        LOGE("Modell konnte nicht geladen werden: %s", path.c_str());
        delete e;
        return 0;
    }
    llama_context_params cp = llama_context_default_params();
    const int trained = llama_model_n_ctx_train(e->model);
    cp.n_ctx = (uint32_t) std::min<int>(n_ctx, trained > 0 ? trained : n_ctx);
    cp.n_batch = tune_int("b", BATCH_SIZE);
    cp.n_ubatch = tune_int("ub", BATCH_SIZE);
    // Erzeugen (Token für Token) ist speichergebunden: 4 Threads auf den großen Kernen sind am
    // schnellsten, mehr Threads landen auf den Sparkernen und bremsen. Einlesen profitiert von mehr.
    const int cores = (int) sysconf(_SC_NPROCESSORS_ONLN);
    const int fast_n = std::min(8, fast_cores(cores));
    int threads = n_threads > 0 ? n_threads : std::max(2, std::min(4, fast_n));
    threads = tune_int("tg", threads);
    cp.n_threads = threads;
    cp.n_threads_batch = tune_int("tb", n_threads > 0 ? n_threads : std::max(2, fast_n));
    LOGI("PKREPORT kerne=%d von %d schnell, Threads Schreiben %d, Einlesen %d", fast_n, cores, threads,
         (int) cp.n_threads_batch);
    cp.no_perf = true;
    // Speicher sparen: KV-Cache in 8 Bit (halbiert den größten RAM-Posten nach den Gewichten).
    // Quantisierter V-Cache braucht Flash Attention; klappt das nicht, Rückfall auf 16 Bit.
    cp.flash_attn_type = tune_int("fa", 1) ? LLAMA_FLASH_ATTN_TYPE_ENABLED : LLAMA_FLASH_ATTN_TYPE_DISABLED;
    const std::string kv = tune("kv");
    cp.type_k = kv == "f16" ? GGML_TYPE_F16 : GGML_TYPE_Q8_0;
    cp.type_v = kv == "f16" || kv == "k8v16" ? GGML_TYPE_F16 : GGML_TYPE_Q8_0;
    e->ctx = llama_init_from_model(e->model, cp);

    if (!e->ctx) {
        LOGE("Kontext mit 8-Bit-KV nicht möglich, versuche 16 Bit");
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        cp.type_k = GGML_TYPE_F16;
        cp.type_v = GGML_TYPE_F16;
        e->ctx = llama_init_from_model(e->model, cp);
    }
    if (!e->ctx) {
        LOGE("Kontext konnte nicht erzeugt werden");
        llama_model_free(e->model);
        delete e;
        return 0;
    }
    // Altbestand: 8 Bit hieß früher 1 (Schlüssel vorhandener Dateien bleibt gleich)
    e->kv_type = cp.type_k == GGML_TYPE_Q8_0 && cp.type_v == GGML_TYPE_Q8_0 ? 1 : (int) cp.type_k * 100 + (int) cp.type_v;
    llama_set_abort_callback(e->ctx, abort_cb, e);
    e->batch = llama_batch_ext_init(e->ctx);
    const char *tmpl = llama_model_chat_template(e->model, nullptr);
    if (tmpl) e->chat_template = tmpl;
    LOGI("Modell geladen, n_ctx=%u, Threads=%d, schnell=%d", llama_n_ctx(e->ctx), threads, (int) fast);
    LOGI("PKREPORT kv=%s/%s fa=%d batch=%u/%u", ggml_type_name(cp.type_k), ggml_type_name(cp.type_v),
         (int) cp.flash_attn_type, cp.n_batch, cp.n_ubatch);
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT jint JNICALL
Java_de_protokollki_engine_LlamaNative_contextSize(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    return e ? (jint) llama_n_ctx(e->ctx) : 0;
}

JNIEXPORT jint JNICALL
Java_de_protokollki_engine_LlamaNative_countTokens(JNIEnv *env, jobject, jlong handle, jstring text) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return 0;
    return (jint) tokenize(llama_model_get_vocab(e->model), jstr(env, text), false).size();
}

JNIEXPORT void JNICALL
Java_de_protokollki_engine_LlamaNative_setCacheDir(JNIEnv *env, jobject, jlong handle, jstring dir) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e) e->cache_dir = dir ? jstr(env, dir) : std::string();
}

JNIEXPORT void JNICALL
Java_de_protokollki_engine_LlamaNative_cancel(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e) e->cancel.store(true);
}

// callback: Objekt mit Methode "boolean onProgress(int phase, int done, int total)".
// phase 0 = Prompt lesen, 1 = Antwort schreiben. Rückgabe false = abbrechen.
JNIEXPORT jstring JNICALL
Java_de_protokollki_engine_LlamaNative_complete(JNIEnv *env, jobject, jlong handle,
                                                jstring jsystem, jstring juser, jint max_tokens,
                                                jfloat temperature, jstring jgrammar,
                                                jobject callback, jstring jprefix) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return nullptr;
    e->cancel.store(false);

    jmethodID on_progress = nullptr;
    if (callback) {
        jclass cls = env->GetObjectClass(callback);
        on_progress = env->GetMethodID(cls, "onProgress", "(III)Z");
        env->DeleteLocalRef(cls);
    }
    auto report = [&](int phase, int done, int total) -> bool {
        if (!on_progress) return true;
        bool keep = env->CallBooleanMethod(callback, on_progress, phase, done, total);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        if (!keep) e->cancel.store(true);
        return keep;
    };

    const llama_vocab *vocab = llama_model_get_vocab(e->model);
    const std::string prompt = format_chat(*e, jstr(env, jsystem), jstr(env, juser));
    std::vector<llama_token> tokens = tokenize(vocab, prompt, true);

    const int n_ctx = (int) llama_n_ctx(e->ctx);
    const int budget = n_ctx - std::max(64, (int) max_tokens) - 8;
    if ((int) tokens.size() > budget) {
        LOGE("Prompt zu lang (%zu Tokens, erlaubt %d)", tokens.size(), budget);
        return to_jstring(env, "\001PROMPT_TOO_LONG");
    }

    llama_memory_clear(llama_get_memory(e->ctx), tune_int("clr", 1) != 0);

    // Gleichbleibender Anweisungsteil am Anfang des Prompts: einmal berechnen, als Datei ablegen und bei
    // den nächsten Protokollen nur noch laden (spart je Protokoll das Einlesen mehrerer hundert Tokens).
    const int n_prompt = (int) tokens.size();
    int n_prefix = 0;
    std::string cache_file;
    if (!e->cache_dir.empty() && jprefix) {
        const std::string cp = jstr(env, jprefix);
        const size_t at = prompt.find(cp);
        if (cp.size() >= 200 && at != std::string::npos) {
            const std::vector<llama_token> pt = tokenize(vocab, prompt.substr(0, at + cp.size()), true);
            int m = 0;
            while (m < (int) pt.size() && m < n_prompt && pt[m] == tokens[m]) ++m;
            n_prefix = std::max(0, std::min(m - 1, n_prompt - 1));   // letztes Token kann an der Grenze abweichen
        }
        if (n_prefix >= 64) {
            char name[64];
            snprintf(name, sizeof(name), "/pk-%016llx.kv",
                     (unsigned long long) prefix_key(*e, tokens.data(), n_prefix));
            cache_file = e->cache_dir + name;
        } else n_prefix = 0;
    }
    int start = 0;
    bool loaded_prefix = false;
    if (n_prefix > 0 && access(cache_file.c_str(), R_OK) == 0) {
        std::vector<llama_token> got(n_prefix);
        size_t cnt = 0;
        const size_t r = llama_state_seq_load_file(e->ctx, cache_file.c_str(), 0, got.data(), got.size(), &cnt);
        if (r > 0 && (int) cnt == n_prefix && std::equal(got.begin(), got.end(), tokens.begin())) {
            start = n_prefix;
            loaded_prefix = true;
        } else {
            llama_memory_clear(llama_get_memory(e->ctx), true);
            unlink(cache_file.c_str());
        }
    }

    // Prompt in Blöcken verarbeiten
    const int64_t t0 = ggml_time_us();
    for (int i = start; i < n_prompt;) {
        // Blockgrenze am Ende des Anweisungsteils, damit er danach gespeichert werden kann
        const int limit = (!loaded_prefix && n_prefix > 0 && i < n_prefix) ? n_prefix : n_prompt;
        const int n = std::min((int) llama_n_batch(e->ctx), limit - i);
        if (decode(*e, tokens.data() + i, n, i, i + n == n_prompt) != 0 || e->cancel) {
            return e->cancel ? nullptr : to_jstring(env, "\001DECODE_FAILED");
        }
        i += n;
        if (!loaded_prefix && n_prefix > 0 && i == n_prefix) {
            const std::string tmp = cache_file + ".tmp";
            if (llama_state_seq_save_file(e->ctx, tmp.c_str(), 0, tokens.data(), n_prefix) > 0)
                rename(tmp.c_str(), cache_file.c_str());
            else unlink(tmp.c_str());
        }
        if (!report(0, i, n_prompt)) return nullptr;
    }

    // Sampler: niedrige Temperatur für sachliche Protokolle
    auto sp = llama_sampler_chain_default_params();
    sp.no_perf = true;
    llama_sampler *smpl = llama_sampler_chain_init(sp);
    // Grammatik (JSON-Form) separat: sie über alle ~150.000 Tokens zu prüfen kostet je Wort viel Zeit.
    // Erst normal wählen und nur dieses eine Token prüfen; passt es nicht, mit Grammatik neu wählen
    // (Verfahren wie in llama.cpp „common_sampler“, Ergebnis gleich, aber deutlich schneller).
    const std::string grammar = jstr(env, jgrammar);
    llama_sampler *gram = grammar.empty() ? nullptr
                                          : llama_sampler_init_grammar(vocab, grammar.c_str(), "root");
    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 256, 1.1f, 0.0f, 0.0f));
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    const int64_t t1 = ggml_time_us();
    std::string out;
    int n_gen = 0;
    llama_pos pos = n_prompt;
    const int n_vocab = llama_vocab_n_tokens(vocab);
    std::vector<llama_token_data> cur(n_vocab);
    int logit_idx = -1;   // Position im letzten Durchgang, deren Logits gelten
    auto fill = [&]() -> llama_token_data_array {
        const float *logits = llama_get_logits_ith(e->ctx, logit_idx);
        for (int t = 0; t < n_vocab; ++t) cur[t] = {t, logits[t], 0.0f};
        return {cur.data(), cur.size(), -1, false};
    };
    auto sample = [&]() -> llama_token {
        llama_token_data_array arr = fill();
        llama_sampler_apply(smpl, &arr);
        llama_token tok = arr.data[arr.selected].id;
        if (gram) {
            llama_token_data one = {tok, 1.0f, 0.0f};
            llama_token_data_array single = {&one, 1, -1, false};
            llama_sampler_apply(gram, &single);
            if (single.data[0].logit == -INFINITY) {
                arr = fill();
                llama_sampler_apply(gram, &arr);
                llama_sampler_apply(smpl, &arr);
                tok = arr.data[arr.selected].id;
            }
            llama_sampler_accept(gram, tok);
        }
        llama_sampler_accept(smpl, tok);
        return tok;
    };
    // Entwürfe prüfen: jedes Token wird genau so gewählt wie ohne Entwurf (gleicher Sampler, gleiche
    // Grammatik); stimmt es mit dem Entwurf überein, ist das nächste schon berechnet. Ergebnis identisch,
    // nur weniger Durchgänge.
    lookup_from_env();
    std::vector<llama_token> hist(tokens.begin(), tokens.end());
    int drafted = 0, accepted = 0, steps = 0;
    auto emit = [&](llama_token t) -> bool {   // false = Ende (EOG)
        if (llama_vocab_is_eog(vocab, t)) return false;
        char buf[256];
        int n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
        if (n > 0) out.append(buf, n);
        hist.push_back(t);
        return true;
    };
    llama_token tok = sample();
    int produced = 0;
    bool done = !emit(tok);
    if (!done) ++produced;
    while (!done && produced < max_tokens && pos + 1 < n_ctx && !e->cancel) {
        const int room = std::min({LOOKUP_MAX, max_tokens - produced, n_ctx - pos - 2});
        std::vector<llama_token> batch{tok};
        if (room > 0) {
            std::vector<llama_token> d = lookup_draft(hist, room);
            batch.insert(batch.end(), d.begin(), d.end());
        }
        const int nd = (int) batch.size() - 1;
        const int rc = nd > 0 ? decode_all(*e, batch.data(), (int) batch.size(), pos)
                              : decode(*e, batch.data(), 1, pos, true);
        if (rc != 0 || e->cancel) break;
        ++steps;
        drafted += nd;
        int ok = 0;
        for (int j = 0; j <= nd; ++j) {
            logit_idx = nd > 0 ? j : -1;
            llama_token t = sample();
            if (j < nd && t == batch[j + 1]) {
                ++ok;
                if (!emit(t)) { done = true; break; }
                if (++produced >= max_tokens) { done = true; break; }
                continue;
            }
            tok = t;
            if (!emit(t)) done = true; else ++produced;
            break;
        }
        accepted += ok;
        pos += 1 + ok;
        n_gen = pos - n_prompt;
        // Verworfene Entwurfs-Positionen aus dem Cache entfernen
        if (ok < nd) llama_memory_seq_rm(llama_get_memory(e->ctx), 0, pos, -1);
        logit_idx = -1;
        // Zwischenstand für Gerätetests (zeigt, ob das Schreiben stockt, z. B. bei Speichermangel)
        if (produced / 256 != (produced - 1 - ok) / 256)
            LOGI("PKREPORT llmzwischen=%d Tok nach %.0f s", produced, (ggml_time_us() - t1) / 1e6);
        if (!report(1, produced, max_tokens)) break;
    }
    llama_sampler_free(smpl);
    if (gram) llama_sampler_free(gram);
    {
        // Zeitmessung für Gerätetests (PKREPORT-Zeilen werden aus dem Systemprotokoll gelesen)
        static std::atomic<int> calls{0};
        const double tp = (t1 - t0) / 1e6, tg = (ggml_time_us() - t1) / 1e6;
        LOGI("PKREPORT llm.%d=Prompt %d Tok in %.1f s (%.0f T/s), Antwort %d Tok in %.1f s (%.1f T/s), max %d, "
             "Durchgänge %d, Entwurf %d/%d übernommen, vorberechnet %d",
             ++calls, n_prompt, tp, tp > 0 ? n_prompt / tp : 0.0, produced, tg, tg > 0 ? produced / tg : 0.0,
             (int) max_tokens, steps, accepted, drafted, start);
    }
    if (e->cancel) return nullptr;
    return to_jstring(env, out);
}

JNIEXPORT void JNICALL
Java_de_protokollki_engine_LlamaNative_free(JNIEnv *, jobject, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return;
    if (e->batch) llama_batch_ext_free(e->batch);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

}  // extern "C"
