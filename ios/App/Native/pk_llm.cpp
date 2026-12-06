// C-Brücke zu llama.cpp für die iPhone-App. Übernommen aus app/src/main/cpp/llm_jni.cpp (gleiche Sampler,
// Grammatik-Prüfung, Vorspulen erzwungener Zeichen und vorberechnete Anweisungsteile), nur ohne JNI.

#include "pk_llm.h"

#include <os/log.h>
#include <sys/sysctl.h>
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

#include <llama/ggml-backend.h>
#include <llama/llama.h>

static os_log_t pk_log() {
    static os_log_t l = os_log_create("de.protokollki", "llm");
    return l;
}
#define LOGI(...) do { char _b[512]; snprintf(_b, sizeof(_b), __VA_ARGS__); os_log_info(pk_log(), "%{public}s", _b); } while (0)
#define LOGE(...) do { char _b[512]; snprintf(_b, sizeof(_b), __VA_ARGS__); os_log_error(pk_log(), "%{public}s", _b); } while (0)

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
        os_log_error(pk_log(), "%{public}s", text);
    }
}

bool abort_cb(void *data) {
    return static_cast<Engine *>(data)->cancel.load();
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
    int perf = 0;
    size_t len = sizeof(perf);
    if (sysctlbyname("hw.perflevel0.logicalcpu", &perf, &len, nullptr, 0) == 0 && perf >= 2) return perf;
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

}  // namespace

struct pk_llm : Engine {};

extern "C" {

void pk_llm_init(void) {
    llama_log_set(log_callback, nullptr);
    llama_backend_init();
    LOGI("PKREPORT cpu=%s", llama_print_system_info());
}

pk_llm *pk_llm_load(const char *cpath, int32_t n_ctx, int32_t n_threads, int32_t gpu_layers) {
    auto *e = new pk_llm();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = gpu_layers;
    const std::string path = cpath ? cpath : "";
    e->model = llama_model_load_from_file(path.c_str(), mp);
    e->model_path = path;
    if (!e->model) {
        LOGE("Modell konnte nicht geladen werden: %s", path.c_str());
        delete e;
        return nullptr;
    }
    llama_context_params cp = llama_context_default_params();
    const int trained = llama_model_n_ctx_train(e->model);
    cp.n_ctx = (uint32_t) std::min<int>(n_ctx, trained > 0 ? trained : n_ctx);
    cp.n_batch = BATCH_SIZE;
    cp.n_ubatch = BATCH_SIZE;
    const int cores = (int) sysconf(_SC_NPROCESSORS_ONLN);
    const int fast_n = std::min(8, fast_cores(cores));
    const int threads = n_threads > 0 ? n_threads : std::max(2, std::min(4, fast_n));
    cp.n_threads = threads;
    cp.n_threads_batch = n_threads > 0 ? n_threads : std::max(2, fast_n);
    cp.no_perf = true;
    // KV-Cache in 8 Bit (halbiert den größten RAM-Posten nach den Gewichten); sonst Rückfall auf 16 Bit
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    cp.type_k = GGML_TYPE_Q8_0;
    cp.type_v = GGML_TYPE_Q8_0;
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
        return nullptr;
    }
    e->kv_type = cp.type_k == GGML_TYPE_Q8_0 && cp.type_v == GGML_TYPE_Q8_0 ? 1 : (int) cp.type_k * 100 + (int) cp.type_v;
    llama_set_abort_callback(e->ctx, abort_cb, static_cast<Engine *>(e));
    e->batch = llama_batch_ext_init(e->ctx);
    const char *tmpl = llama_model_chat_template(e->model, nullptr);
    if (tmpl) e->chat_template = tmpl;
    LOGI("Modell geladen, n_ctx=%u, Threads=%d", llama_n_ctx(e->ctx), threads);
    return e;
}

int32_t pk_llm_context_size(pk_llm *e) { return e ? (int32_t) llama_n_ctx(e->ctx) : 0; }

int32_t pk_llm_count_tokens(pk_llm *e, const char *text) {
    if (!e || !text) return 0;
    return (int32_t) tokenize(llama_model_get_vocab(e->model), text, false).size();
}

void pk_llm_set_cache_dir(pk_llm *e, const char *dir) {
    if (e) e->cache_dir = dir ? dir : "";
}

void pk_llm_cancel(pk_llm *e) {
    if (e) e->cancel.store(true);
}

static char *dup_out(const std::string &s) {
    char *p = (char *) malloc(s.size() + 1);
    memcpy(p, s.data(), s.size());
    p[s.size()] = 0;
    return p;
}

char *pk_llm_complete(pk_llm *e, const char *jsystem, const char *juser, int32_t max_tokens, float temperature,
                      const char *jgrammar, const char *jprefix, pk_llm_progress progress, void *user_data) {
    if (!e) return nullptr;
    e->cancel.store(false);
    auto report = [&](int phase, int done, int total) -> bool {
        if (!progress) return true;
        const bool keep = progress(phase, done, total, user_data) != 0;
        if (!keep) e->cancel.store(true);
        return keep;
    };
    const llama_vocab *vocab = llama_model_get_vocab(e->model);
    const std::string prompt = format_chat(*e, jsystem ? jsystem : "", juser ? juser : "");
    std::vector<llama_token> tokens = tokenize(vocab, prompt, true);

    const int n_ctx = (int) llama_n_ctx(e->ctx);
    const int budget = n_ctx - std::max(64, (int) max_tokens) - 8;
    if ((int) tokens.size() > budget) {
        LOGE("Prompt zu lang (%zu Tokens, erlaubt %d)", tokens.size(), budget);
        return dup_out("\001PROMPT_TOO_LONG");
    }

    llama_memory_clear(llama_get_memory(e->ctx), true);

    // Gleichbleibender Anweisungsteil am Anfang des Prompts: einmal berechnen, als Datei ablegen und bei
    // den nächsten Protokollen nur noch laden (spart je Protokoll das Einlesen mehrerer hundert Tokens).
    // Mehrere Stufen (gemeinsamer Anfang aller Varianten, dann die volle Variante): die längste
    // vorhandene wird geladen, die übrigen beim Einlesen gespeichert.
    const int n_prompt = (int) tokens.size();
    const std::vector<PrefixLevel> levels = jprefix ? prefix_levels(*e, prompt, tokens, std::string(jprefix))
                                                    : std::vector<PrefixLevel>();
    int start = 0;
    size_t next = 0;   // erste Stufe, die beim Einlesen gespeichert wird
    for (int l = (int) levels.size() - 1; l >= 0; --l) {
        const PrefixLevel &lv = levels[l];
        if (access(lv.file.c_str(), R_OK) != 0) continue;
        std::vector<llama_token> got(lv.n);
        size_t cnt = 0;
        const size_t r = llama_state_seq_load_file(e->ctx, lv.file.c_str(), 0, got.data(), got.size(), &cnt);
        if (r > 0 && (int) cnt == lv.n && std::equal(got.begin(), got.end(), tokens.begin())) {
            start = lv.n;
            next = l + 1;
            utime(lv.file.c_str(), nullptr);   // zuletzt benutzt: beim Aufräumen behalten
            break;
        }
        llama_memory_clear(llama_get_memory(e->ctx), true);
        unlink(lv.file.c_str());
    }

    // Prompt in Blöcken verarbeiten
    const int64_t t0 = ggml_time_us();
    for (int i = start; i < n_prompt;) {
        // Blockgrenze am Ende jeder Stufe, damit sie danach gespeichert werden kann
        const int limit = next < levels.size() ? levels[next].n : n_prompt;
        const int n = std::min((int) llama_n_batch(e->ctx), limit - i);
        if (decode(*e, tokens.data() + i, n, i, i + n == n_prompt) != 0 || e->cancel) {
            return e->cancel ? nullptr : dup_out("\001DECODE_FAILED");
        }
        i += n;
        while (next < levels.size() && i == levels[next].n) {
            const std::string tmp = levels[next].file + ".tmp";
            if (llama_state_seq_save_file(e->ctx, tmp.c_str(), 0, tokens.data(), levels[next].n) > 0)
                rename(tmp.c_str(), levels[next].file.c_str());
            else unlink(tmp.c_str());
            ++next;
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
    const std::string grammar = jgrammar ? jgrammar : "";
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
    const bool ff = gram && true;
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
            if (false) LOGI("PKREPORT llmzwischen=%d Tok nach %.0f s", produced, (ggml_time_us() - t1) / 1e6);
        if (!report(1, produced, max_tokens)) break;
    }
    llama_sampler_free(smpl);
    if (gram) llama_sampler_free(gram);
    {
        // Zeitmessung für Gerätetests (PKREPORT-Zeilen werden aus dem Systemprotokoll gelesen)
        static std::atomic<int> calls{0};
        const double tp = (t1 - t0) / 1e6, tg = (ggml_time_us() - t1) / 1e6;
        LOGI("PKREPORT llm.%d=Prompt %d Tok in %.1f s (%.0f T/s), Antwort %d Tok in %.1f s (%.1f T/s), max %d, "
             "Durchgänge %d, vorgespult %d, vorberechnet %d",
             ++calls, n_prompt, tp, tp > 0 ? n_prompt / tp : 0.0, produced, tg, tg > 0 ? produced / tg : 0.0,
             (int) max_tokens, steps, forced, start);
    }
    if (e->cancel) return nullptr;
    return dup_out(out);
}

void pk_llm_free(pk_llm *e) {
    if (!e) return;
    if (e->batch) llama_batch_ext_free(e->batch);
    if (e->ctx) llama_free(e->ctx);
    if (e->model) llama_model_free(e->model);
    delete e;
}

}  // extern "C"
