// Schlanke JNI-Brücke zu llama.cpp: Modell laden, Chat-Prompt formatieren,
// Antwort erzeugen (optional mit Grammatik, z. B. für JSON). Alles lokal.

#include <android/log.h>
#include <jni.h>
#include <unistd.h>
#include <utime.h>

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
bool g_gpu = false;   // Grafikchip-Backend geladen und mit Gerät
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
    std::vector<llama_token> ascii_tok;   // Tokens der einzelnen ASCII-Zeichen (für forced_text)
    std::vector<char> ascii_chr;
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

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool special,
                                  bool add_special = true) {
    int n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, add_special, special);
    std::vector<llama_token> tokens(std::max(n, 0));
    if (n > 0) {
        llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), tokens.data(),
                       (int32_t) tokens.size(), add_special, special);
    }
    return tokens;
}

std::string piece(const llama_vocab *vocab, llama_token t) {
    char buf[256];
    const int n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
    return n > 0 ? std::string(buf, n) : std::string();
}

// Text, den die Grammatik ab hier zwingend vorschreibt: Zeichen für Zeichen prüfen, ob genau ein
// (ASCII-)Zeichen erlaubt ist. end = danach ist nur noch das Ende der Antwort erlaubt.
std::string forced_text(Engine &e, llama_sampler *gram, bool &end) {
    const llama_vocab *vocab = llama_model_get_vocab(e.model);
    if (e.ascii_tok.empty()) {
        for (int c = 9; c < 127; ++c) {
            if (c < 32 && c != '\t' && c != '\n') continue;
            const std::vector<llama_token> t = tokenize(vocab, std::string(1, (char) c), false, false);
            if (t.size() == 1) { e.ascii_tok.push_back(t[0]); e.ascii_chr.push_back((char) c); }
        }
    }
    end = false;
    std::string f;
    llama_sampler *probe = llama_sampler_clone(gram);
    std::vector<llama_token_data> cand(e.ascii_tok.size() + 1);
    const llama_token eog = llama_vocab_eos(vocab);
    while (f.size() < 64) {
        for (size_t i = 0; i < e.ascii_tok.size(); ++i) cand[i] = {e.ascii_tok[i], 0.0f, 0.0f};
        cand.back() = {eog, 0.0f, 0.0f};
        llama_token_data_array arr = {cand.data(), cand.size(), -1, false};
        llama_sampler_apply(probe, &arr);
        int ok = 0, idx = -1;
        for (size_t i = 0; i < arr.size; ++i) {
            if (arr.data[i].logit != -INFINITY) { ++ok; idx = (int) i; }
        }
        if (ok != 1) break;
        if (idx == (int) e.ascii_tok.size()) { end = true; break; }
        f += e.ascii_chr[idx];
        llama_sampler_accept(probe, e.ascii_tok[idx]);
    }
    llama_sampler_free(probe);
    return f;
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

// Stufen des vorberechneten Prompt-Anfangs: Anzahl Tokens und Datei. prefixes = Texte, durch \x1f getrennt.
struct PrefixLevel {
    int n;
    std::string file;
};

std::vector<PrefixLevel> prefix_levels(const Engine &e, const std::string &prompt,
                                       const std::vector<llama_token> &tokens, const std::string &prefixes) {
    std::vector<PrefixLevel> out;
    if (e.cache_dir.empty()) return out;
    const llama_vocab *vocab = llama_model_get_vocab(e.model);
    const int n_prompt = (int) tokens.size();
    size_t from = 0;
    while (from <= prefixes.size()) {
        size_t to = prefixes.find('\x1f', from);
        if (to == std::string::npos) to = prefixes.size();
        const std::string cp = prefixes.substr(from, to - from);
        from = to + 1;
        const size_t at = prompt.find(cp);
        if (cp.size() < 200 || at == std::string::npos) continue;
        const std::vector<llama_token> pt = tokenize(vocab, prompt.substr(0, at + cp.size()), true);
        int m = 0;
        while (m < (int) pt.size() && m < n_prompt && pt[m] == tokens[m]) ++m;
        // Das letzte Token kann an der Grenze mit dem Folgetext verschmelzen: nie mitzählen
        const int n = std::min({m, (int) pt.size() - 1, n_prompt - 1});
        if (n < 64 || (!out.empty() && n <= out.back().n)) continue;
        char name[64];
        snprintf(name, sizeof(name), "/pk-%016llx.kv", (unsigned long long) prefix_key(e, tokens.data(), n));
        out.push_back({n, e.cache_dir + name});
    }
    return out;
}

// Vorlauf (Prompt schon während der Aufnahme eingelesen): Zustand in <datei>, dazu <datei>.tok mit
// Kennung (Modell, KV-Typ) und den Tokens. Nur der Anfang, der mit dem jetzigen Prompt übereinstimmt, wird
// übernommen; der Rest des gespeicherten Zustands wird verworfen.
/** Zwischenstand der Antwort an die App alle so viele Tokens (Anzeige während des Schreibens). */
constexpr int TEXT_EVERY = 12;

constexpr uint32_t DRAFT_MAGIC = 0x31564b50;   // "PKV1"

bool read_draft_tokens(const Engine &e, const std::string &file, std::vector<llama_token> &out) {
    FILE *f = fopen((file + ".tok").c_str(), "rb");
    if (!f) return false;
    uint32_t magic = 0;
    uint64_t key = 0;
    int32_t n = 0;
    bool ok = fread(&magic, sizeof(magic), 1, f) == 1 && magic == DRAFT_MAGIC &&
              fread(&key, sizeof(key), 1, f) == 1 && key == prefix_key(e, nullptr, 0) &&
              fread(&n, sizeof(n), 1, f) == 1 && n > 0 && n <= (int32_t) llama_n_ctx(e.ctx);
    if (ok) {
        out.resize(n);
        ok = fread(out.data(), sizeof(llama_token), n, f) == (size_t) n;
    }
    fclose(f);
    return ok;
}

bool write_draft(const Engine &e, const std::string &file, const std::vector<llama_token> &tokens, int n) {
    const std::string tmp = file + ".tmp";
    if (llama_state_seq_save_file(e.ctx, tmp.c_str(), 0, tokens.data(), n) == 0) {
        unlink(tmp.c_str());
        return false;
    }
    const std::string tok = file + ".tok", tok_tmp = tok + ".tmp";
    FILE *f = fopen(tok_tmp.c_str(), "wb");
    if (!f) { unlink(tmp.c_str()); return false; }
    const uint64_t key = prefix_key(e, nullptr, 0);
    const int32_t cnt = n;
    bool ok = fwrite(&DRAFT_MAGIC, sizeof(DRAFT_MAGIC), 1, f) == 1 && fwrite(&key, sizeof(key), 1, f) == 1 &&
              fwrite(&cnt, sizeof(cnt), 1, f) == 1 && fwrite(tokens.data(), sizeof(llama_token), n, f) == (size_t) n;
    ok = fclose(f) == 0 && ok;
    // Erst die Tokenliste entfernen, dann den Zustand ersetzen: nie passt eine Liste zu einem fremden Zustand
    unlink(tok.c_str());
    ok = ok && rename(tmp.c_str(), file.c_str()) == 0 && rename(tok_tmp.c_str(), tok.c_str()) == 0;
    if (!ok) { unlink(tmp.c_str()); unlink(tok_tmp.c_str()); }
    return ok;
}

// Lädt den Vorlauf, wenn er mehr als [better_than] Tokens des Prompts abdeckt. Ergebnis: übernommene Tokens
// (0 = nicht genutzt, Speicher dann leer). Das letzte Prompt-Token bleibt immer zu rechnen (für die Logits).
int load_draft(Engine &e, const std::string &file, const std::vector<llama_token> &tokens, int better_than) {
    if (file.empty()) return 0;
    std::vector<llama_token> saved;
    if (!read_draft_tokens(e, file, saved)) return 0;
    const int n_prompt = (int) tokens.size();
    int m = 0;
    while (m < (int) saved.size() && m < n_prompt - 1 && saved[m] == tokens[m]) ++m;
    if (m <= better_than) return 0;
    std::vector<llama_token> got(saved.size());
    size_t cnt = 0;
    llama_memory_t mem = llama_get_memory(e.ctx);
    const size_t r = llama_state_seq_load_file(e.ctx, file.c_str(), 0, got.data(), got.size(), &cnt);
    if (r == 0 || cnt != saved.size() || !std::equal(got.begin(), got.begin() + m, tokens.begin()) ||
        !llama_memory_seq_rm(mem, 0, m, -1)) {
        llama_memory_clear(mem, true);
        return 0;
    }
    return m;
}

// Ausgangsstand für einen Prompt: gleichbleibender Anweisungsteil am Anfang (einmal berechnet, als Datei
// abgelegt und bei den nächsten Protokollen nur noch geladen, spart je Protokoll mehrere hundert Tokens;
// mehrere Stufen: gemeinsamer Anfang aller Varianten, dann die volle Variante) oder, wenn er weiter reicht,
// der Vorlauf [draft]. Ergebnis: bereits berechnete Tokens; [next] = erste Stufe, die beim Einlesen
// gespeichert wird, [from_draft] = aus dem Vorlauf übernommen.
int load_start(Engine &e, const std::vector<llama_token> &tokens, const std::vector<PrefixLevel> &levels,
               const std::string &draft, size_t &next, int &from_draft) {
    llama_memory_clear(llama_get_memory(e.ctx), tune_int("clr", 1) != 0);
    next = 0;
    from_draft = 0;
    int best = 0;   // längste vorhandene Stufe
    for (const PrefixLevel &lv : levels) if (access(lv.file.c_str(), R_OK) == 0) best = std::max(best, lv.n);
    const int d = load_draft(e, draft, tokens, best);
    if (d > 0) {
        from_draft = d;
        while (next < levels.size() && levels[next].n <= d) ++next;
        return d;
    }
    for (int l = (int) levels.size() - 1; l >= 0; --l) {
        const PrefixLevel &lv = levels[l];
        if (access(lv.file.c_str(), R_OK) != 0) continue;
        std::vector<llama_token> got(lv.n);
        size_t cnt = 0;
        const size_t r = llama_state_seq_load_file(e.ctx, lv.file.c_str(), 0, got.data(), got.size(), &cnt);
        if (r > 0 && (int) cnt == lv.n && std::equal(got.begin(), got.end(), tokens.begin())) {
            next = l + 1;
            utime(lv.file.c_str(), nullptr);   // zuletzt benutzt: beim Aufräumen behalten
            return lv.n;
        }
        llama_memory_clear(llama_get_memory(e.ctx), true);
        unlink(lv.file.c_str());
    }
    return 0;
}

// Ein Block des Prompts ab [i] (höchstens [chunk] Tokens, Grenze am Ende jeder Stufe, damit sie danach
// gespeichert werden kann). Rückgabe wie llama_process; [i] rückt bei Erfolg vor.
int feed(Engine &e, const std::vector<llama_token> &tokens, int &i, const std::vector<PrefixLevel> &levels,
         size_t &next, int chunk) {
    const int n_prompt = (int) tokens.size();
    const int limit = next < levels.size() ? levels[next].n : n_prompt;
    const int n = std::min(chunk, limit - i);
    const int rc = decode(e, tokens.data() + i, n, i, i + n == n_prompt);
    if (rc != 0) return rc;
    i += n;
    while (next < levels.size() && i == levels[next].n) {
        const std::string tmp = levels[next].file + ".tmp";
        if (llama_state_seq_save_file(e.ctx, tmp.c_str(), 0, tokens.data(), levels[next].n) > 0)
            rename(tmp.c_str(), levels[next].file.c_str());
        else unlink(tmp.c_str());
        ++next;
    }
    return 0;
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
                                                jobject callback, jstring jprefix, jstring jdraft) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return nullptr;
    e->cancel.store(false);

    jmethodID on_progress = nullptr;
    jmethodID on_text = nullptr;   // optional: Zwischenstand der Antwort (Anzeige während des Schreibens)
    if (callback) {
        jclass cls = env->GetObjectClass(callback);
        on_progress = env->GetMethodID(cls, "onProgress", "(III)Z");
        on_text = env->GetMethodID(cls, "onText", "(Ljava/lang/String;)V");
        if (env->ExceptionCheck()) { env->ExceptionClear(); on_text = nullptr; }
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

    const int n_prompt = (int) tokens.size();
    const std::vector<PrefixLevel> levels = jprefix ? prefix_levels(*e, prompt, tokens, jstr(env, jprefix))
                                                    : std::vector<PrefixLevel>();
    size_t next = 0;   // erste Stufe, die beim Einlesen gespeichert wird
    int from_draft = 0;
    const int start = load_start(*e, tokens, levels, jstr(env, jdraft), next, from_draft);

    // Prompt in Blöcken verarbeiten
    const int64_t t0 = ggml_time_us();
    for (int i = start; i < n_prompt;) {
        if (feed(*e, tokens, i, levels, next, (int) llama_n_batch(e->ctx)) != 0 || e->cancel) {
            return e->cancel ? nullptr : to_jstring(env, "\001DECODE_FAILED");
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
    // Vorspulen: Was die Grammatik an dieser Stelle zwingend vorschreibt (Schlüssel, Einrückung, Klammern;
    // etwa 30 % der Antwort), muss das Modell nicht Token für Token wählen. Diese Tokens werden zusammen mit
    // dem zuletzt gewählten in EINEM Durchgang berechnet. Der Text ist derselbe, nur mit weniger Durchgängen.
    const bool ff = gram && tune_int("ff", 1) != 0;
    int steps = 0, forced = 0;
    auto emit = [&](llama_token t) -> bool {   // false = Ende (EOG)
        if (llama_vocab_is_eog(vocab, t)) return false;
        out += piece(vocab, t);
        return true;
    };
    llama_token tok = sample();
    int produced = 0;
    bool done = !emit(tok);
    if (!done) ++produced;
    std::vector<llama_token> batch;
    while (!done && produced < max_tokens && pos + 1 < n_ctx && !e->cancel) {
        batch.assign(1, tok);
        if (ff) {
            bool end = false;
            const std::string F = forced_text(*e, gram, end);
            if (end) {   // danach nur noch das Ende erlaubt: fertig, ohne weiteren Durchgang
                out += F;
                produced += (int) tokenize(vocab, F, false, false).size();
                break;
            }
            if (!F.empty()) {
                // Gemeinsam neu zerlegt (z. B. '"' + ',\n' -> '",\n'), wie das Modell es selbst schreiben würde.
                // Folgt eine freie Wahl der Form (',' / ']' / '[]'), wählt das Modell das LETZTE Token selbst: es
                // verschmilzt oft mit dem, was danach kommt (' }' gegen ' },'). Vorgegeben wirkte ' }' wie „Liste
                // zu Ende“ – erste Messung 03.12.: oft nur noch ein Thema statt mehrerer. Endet der Lauf mit dem
                // öffnenden Anführungszeichen eines Werts, bleibt es dabei (' "' steht auch sonst allein).
                std::vector<llama_token> joint = tokenize(vocab, piece(vocab, tok) + F, false, false);
                const bool keep_last = F.back() == '"';
                if (joint.size() >= (keep_last ? 2u : 3u)) {
                    const std::string last = keep_last ? std::string() : piece(vocab, joint.back());
                    const std::string head = last.size() < F.size() && F.compare(F.size() - last.size(), last.size(), last) == 0
                                             ? F.substr(0, F.size() - last.size()) : std::string();
                    if (!keep_last) joint.pop_back();
                    std::string text;
                    for (llama_token t : joint) text += piece(vocab, t);
                    const int room = std::min(max_tokens - produced, n_ctx - pos - 2);
                    if (!head.empty() && text == piece(vocab, tok) + head && (int) joint.size() <= room + 1) {
                        for (llama_token t : tokenize(vocab, head, false, false)) {
                            llama_sampler_accept(gram, t);
                            llama_sampler_accept(smpl, t);
                        }
                        out += head;
                        produced += (int) joint.size() - 1;
                        forced += (int) joint.size() - 1;
                        batch = joint;
                    }
                }
            }
        }
        if (decode(*e, batch.data(), (int) batch.size(), pos, true) != 0 || e->cancel) break;
        ++steps;
        pos += (int) batch.size();
        const int before = produced;
        tok = sample();
        if (!emit(tok)) done = true; else ++produced;
        // Zwischenstand für Gerätetests (zeigt, ob das Schreiben stockt, z. B. bei Speichermangel)
        if (produced / 256 != (before - (int) batch.size() + 1) / 256)
            LOGI("PKREPORT llmzwischen=%d Tok nach %.0f s", produced, (ggml_time_us() - t1) / 1e6);
        if (!report(1, produced, max_tokens)) break;
        // Zwischenstand höchstens alle TEXT_EVERY Tokens (ändert nichts am Ergebnis, nur die Anzeige)
        if (on_text && produced / TEXT_EVERY != (before - (int) batch.size() + 1) / TEXT_EVERY) {
            jstring js = to_jstring(env, out);
            if (js) {
                env->CallVoidMethod(callback, on_text, js);
                if (env->ExceptionCheck()) env->ExceptionClear();
                env->DeleteLocalRef(js);
            }
        }
    }
    llama_sampler_free(smpl);
    if (gram) llama_sampler_free(gram);
    {
        // Zeitmessung für Gerätetests (PKREPORT-Zeilen werden aus dem Systemprotokoll gelesen)
        static std::atomic<int> calls{0};
        const double tp = (t1 - t0) / 1e6, tg = (ggml_time_us() - t1) / 1e6;
        LOGI("PKREPORT llm.%d=Prompt %d Tok in %.1f s (%.0f T/s), Antwort %d Tok in %.1f s (%.1f T/s), max %d, "
             "Durchgänge %d, vorgespult %d, vorberechnet %d, davon Vorlauf %d (eingelesen %.0f T/s)",
             ++calls, n_prompt, tp, tp > 0 ? n_prompt / tp : 0.0, produced, tg, tg > 0 ? produced / tg : 0.0,
             (int) max_tokens, steps, forced, start, from_draft, tp > 0 ? (n_prompt - start) / tp : 0.0);
    }
    if (e->cancel) return nullptr;
    return to_jstring(env, out);
}

// Vorlauf: Prompt nur einlesen (keine Antwort) und den Zustand in [jdraft] ablegen. Ein vorhandener Vorlauf
// derselben Datei wird fortgesetzt (nur der Teil ab der ersten Abweichung wird neu gerechnet). Gerechnet
// wird in kleinen Blöcken; callback.onProgress(0, fertig, gesamt) == false beendet nach dem laufenden Block,
// das bis dahin Eingelesene bleibt gespeichert. Ergebnis: gespeicherte Tokens (-1 = Fehler).
JNIEXPORT jint JNICALL
Java_de_protokollki_engine_LlamaNative_prefill(JNIEnv *env, jobject, jlong handle, jstring jsystem, jstring juser,
                                               jstring jprefix, jstring jdraft, jint chunk, jobject callback) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e || !jdraft) return -1;
    e->cancel.store(false);
    jmethodID on_progress = nullptr;
    if (callback) {
        jclass cls = env->GetObjectClass(callback);
        on_progress = env->GetMethodID(cls, "onProgress", "(III)Z");
        env->DeleteLocalRef(cls);
    }
    const std::string draft = jstr(env, jdraft);
    const llama_vocab *vocab = llama_model_get_vocab(e->model);
    const std::string prompt = format_chat(*e, jstr(env, jsystem), jstr(env, juser));
    const std::vector<llama_token> tokens = tokenize(vocab, prompt, true);
    const int n_prompt = (int) tokens.size();
    if (n_prompt < 2 || n_prompt > (int) llama_n_ctx(e->ctx)) return -1;
    const std::vector<PrefixLevel> levels = jprefix ? prefix_levels(*e, prompt, tokens, jstr(env, jprefix))
                                                    : std::vector<PrefixLevel>();
    size_t next = 0;
    int from_draft = 0;
    const int start = load_start(*e, tokens, levels, draft, next, from_draft);
    const int64_t t0 = ggml_time_us();
    int i = start;
    bool failed = false;
    while (i < n_prompt) {
        if (feed(*e, tokens, i, levels, next, std::max(16, (int) chunk)) != 0 || e->cancel) { failed = true; break; }
        if (on_progress) {
            const bool keep = env->CallBooleanMethod(callback, on_progress, 0, i, n_prompt);
            if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
            if (!keep) break;
        }
    }
    // Nur speichern, wenn mehr berechnet ist, als der Vorlauf schon enthielt
    const bool saved = i > from_draft && write_draft(*e, draft, tokens, i);
    LOGI("PKREPORT vorlauf=Prompt %d Tok, übernommen %d (Vorlauf %d), neu %d in %.1f s%s%s", n_prompt, start,
         from_draft, i - start, (ggml_time_us() - t0) / 1e6, failed ? ", abgebrochen" : "",
         saved ? "" : ", nicht gespeichert");
    return saved ? i : (from_draft > 0 ? from_draft : (failed ? -1 : 0));
}

// Dateien der vorberechneten Stufen für diesen Prompt (eine je Zeile; leer = keine). Für die Vorberechnung.
JNIEXPORT jstring JNICALL
Java_de_protokollki_engine_LlamaNative_prefixFiles(JNIEnv *env, jobject, jlong handle, jstring jsystem,
                                                   jstring juser, jstring jprefix) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e || !jprefix) return to_jstring(env, "");
    const std::string prompt = format_chat(*e, jstr(env, jsystem), jstr(env, juser));
    const std::vector<llama_token> tokens = tokenize(llama_model_get_vocab(e->model), prompt, true);
    std::string out;
    for (const PrefixLevel &lv : prefix_levels(*e, prompt, tokens, jstr(env, jprefix))) out += lv.file + "\n";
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
