// Akustische Nachprüfung von Fachbegriffen: Whisper-Encoder und -Decoder (sherpa-onnx-Export, int8)
// direkt über die C-Schnittstelle von ONNX Runtime. Die Laufzeit selbst bringt sherpa-onnx mit
// (libonnxruntime.so); sie wird hier nur zur Laufzeit gesucht (dlopen/dlsym), nicht gelinkt. So liegt
// genau EINE libonnxruntime.so im APK, und die Versionsbindung der Symbole (VERS_x.y.z) spielt keine
// Rolle. Die C-Schnittstelle ist abwärtskompatibel: GetApi(20) liefert auch bei neueren Laufzeiten
// dieselbe Funktionstabelle.
//
// Ablauf (Kotlin: OrtWhisper.kt): Log-Mel (Kotlin) → encode() → score() je Satzvariante per Teacher
// Forcing: Summe der Log-Wahrscheinlichkeiten der Text-Tokens. Läuft auch auf dem Host (Messung gegen
// die Python-Referenz), dann mit dem Pfad zur libonnxruntime.so der Python-Laufzeit.

#include <jni.h>
#include <dlfcn.h>

#include <algorithm>
#include <cmath>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "ort/onnxruntime_c_api.h"

namespace {

const OrtApi *g_ort = nullptr;
// Einstieg der geladenen Laufzeit (für die Version; RTLD_DEFAULT findet sie auf Android nicht)
const OrtApiBase *g_base = nullptr;
OrtEnv *g_env = nullptr;
std::mutex g_init;

void throwJava(JNIEnv *env, const std::string &msg) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, msg.c_str());
}

// true, wenn ok; sonst Java-Ausnahme gesetzt
bool check(JNIEnv *env, OrtStatus *st, const char *what) {
    if (!st) return true;
    std::string msg = std::string(what) + ": " + g_ort->GetErrorMessage(st);
    g_ort->ReleaseStatus(st);
    throwJava(env, msg);
    return false;
}

struct Session {
    OrtSession *session = nullptr;
    OrtMemoryInfo *mem = nullptr;
    // Decoder: Form der Selbst-Aufmerksamkeits-Caches [Schichten, n, Kontext, Breite]
    int64_t layers = 0, ctx = 0, width = 0;
    std::vector<float> zeros;   // wiederverwendete Null-Caches
};

struct Kv {
    std::vector<float> k, v;
    int64_t layers = 0, frames = 0, width = 0;   // Form [Schichten, 1, frames, Breite]
};

// Rückgabe einer unkritischen Einstellung: Fehler nur freigeben
void ignore(OrtStatus *st) {
    if (st) g_ort->ReleaseStatus(st);
}

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

bool copyOutput(JNIEnv *env, OrtValue *val, std::vector<float> &dst, std::vector<int64_t> &shape) {
    OrtTensorTypeAndShapeInfo *info = nullptr;
    if (!check(env, g_ort->GetTensorTypeAndShape(val, &info), "Ausgabeform")) return false;
    size_t dims = 0;
    ignore(g_ort->GetDimensionsCount(info, &dims));
    shape.assign(dims, 0);
    ignore(g_ort->GetDimensions(info, shape.data(), dims));
    size_t count = 0;
    ignore(g_ort->GetTensorShapeElementCount(info, &count));
    g_ort->ReleaseTensorTypeAndShapeInfo(info);
    float *data = nullptr;
    if (!check(env, g_ort->GetTensorMutableData(val, reinterpret_cast<void **>(&data)), "Ausgabedaten")) return false;
    dst.assign(data, data + count);
    return true;
}

}  // namespace

extern "C" {

// Laufzeit suchen. libPath leer: die von sherpa-onnx geladene libonnxruntime.so. Rückgabe: null oder Fehlertext.
JNIEXPORT jstring JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeInit(JNIEnv *env, jobject, jstring libPath) {
    std::lock_guard<std::mutex> lock(g_init);
    if (g_ort && g_env) return nullptr;
    std::string path = jstr(env, libPath);
    void *h = dlopen(path.empty() ? "libonnxruntime.so" : path.c_str(), RTLD_NOW | RTLD_GLOBAL);
    if (!h) {
        const char *e = dlerror();
        return env->NewStringUTF((std::string("ONNX Runtime nicht gefunden: ") + (e ? e : "?")).c_str());
    }
    using GetApiBase = const OrtApiBase *(*)();
    auto base = reinterpret_cast<GetApiBase>(dlsym(h, "OrtGetApiBase"));
    if (!base) return env->NewStringUTF("OrtGetApiBase fehlt");
    const OrtApi *api = base()->GetApi(ORT_API_VERSION);
    if (!api) return env->NewStringUTF("ONNX Runtime zu alt");
    OrtEnv *e = nullptr;
    OrtStatus *st = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "pkfach", &e);
    if (st) {
        std::string msg = api->GetErrorMessage(st);
        api->ReleaseStatus(st);
        return env->NewStringUTF(msg.c_str());
    }
    g_ort = api;
    g_base = base();
    g_env = e;
    return nullptr;
}

JNIEXPORT jstring JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeVersion(JNIEnv *env, jobject) {
    if (!g_ort) return nullptr;
    return env->NewStringUTF(g_base ? g_base->GetVersionString() : "?");
}

JNIEXPORT jlong JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeOpen(JNIEnv *env, jobject, jstring jpath, jint threads) {
    if (!g_ort) { throwJava(env, "ONNX Runtime nicht initialisiert"); return 0; }
    std::string path = jstr(env, jpath);
    OrtSessionOptions *so = nullptr;
    if (!check(env, g_ort->CreateSessionOptions(&so), "Optionen")) return 0;
    ignore(g_ort->SetIntraOpNumThreads(so, std::max(1, (int) threads)));
    ignore(g_ort->SetInterOpNumThreads(so, 1));
    ignore(g_ort->SetSessionGraphOptimizationLevel(so, ORT_ENABLE_ALL));
    // Keine Speicher-Arena: große, kurzlebige Puffer (Caches, Logits) gehen nach jedem Lauf zurück
    ignore(g_ort->DisableCpuMemArena(so));
    auto *s = new Session();
    OrtStatus *st = g_ort->CreateSession(g_env, path.c_str(), so, &s->session);
    g_ort->ReleaseSessionOptions(so);
    if (!check(env, st, "Modell laden")) { delete s; return 0; }
    if (!check(env, g_ort->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &s->mem), "Speicherinfo")) {
        g_ort->ReleaseSession(s->session);
        delete s;
        return 0;
    }
    // Decoder erkennen: Eingang 1 = in_n_layer_self_k_cache [Schichten, n, Kontext, Breite]
    size_t inputs = 0;
    ignore(g_ort->SessionGetInputCount(s->session, &inputs));
    if (inputs >= 6) {
        OrtTypeInfo *ti = nullptr;
        if (check(env, g_ort->SessionGetInputTypeInfo(s->session, 1, &ti), "Eingangsform")) {
            const OrtTensorTypeAndShapeInfo *tsi = nullptr;
            ignore(g_ort->CastTypeInfoToTensorInfo(ti, &tsi));
            int64_t d[4] = {0, 0, 0, 0};
            size_t n = 0;
            ignore(g_ort->GetDimensionsCount(tsi, &n));
            if (n == 4) ignore(g_ort->GetDimensions(tsi, d, 4));
            s->layers = d[0]; s->ctx = d[2]; s->width = d[3];
            g_ort->ReleaseTypeInfo(ti);
        } else {
            return 0;
        }
    }
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeClose(JNIEnv *, jobject, jlong h) {
    auto *s = reinterpret_cast<Session *>(h);
    if (!s) return;
    if (s->session) g_ort->ReleaseSession(s->session);
    if (s->mem) g_ort->ReleaseMemoryInfo(s->mem);
    delete s;
}

JNIEXPORT jstring JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeMeta(JNIEnv *env, jobject, jlong h, jstring jkey) {
    auto *s = reinterpret_cast<Session *>(h);
    OrtModelMetadata *md = nullptr;
    if (!check(env, g_ort->SessionGetModelMetadata(s->session, &md), "Metadaten")) return nullptr;
    OrtAllocator *alloc = nullptr;
    ignore(g_ort->GetAllocatorWithDefaultOptions(&alloc));
    std::string key = jstr(env, jkey);
    char *val = nullptr;
    OrtStatus *st = g_ort->ModelMetadataLookupCustomMetadataMap(md, alloc, key.c_str(), &val);
    jstring out = nullptr;
    if (!st && val) {
        out = env->NewStringUTF(val);
        alloc->Free(alloc, val);
    }
    if (st) g_ort->ReleaseStatus(st);
    g_ort->ReleaseModelMetadata(md);
    return out;
}

// Encoder: mel [1, nMels, frames] → Handle auf Kreuz-Aufmerksamkeit (k, v)
JNIEXPORT jlong JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeEncode(JNIEnv *env, jobject, jlong h, jfloatArray jmel,
                                                         jint nMels, jint frames) {
    auto *s = reinterpret_cast<Session *>(h);
    const jsize n = env->GetArrayLength(jmel);
    if (n != nMels * frames) { throwJava(env, "Mel-Größe passt nicht"); return 0; }
    std::vector<float> mel(n);
    env->GetFloatArrayRegion(jmel, 0, n, mel.data());
    int64_t shape[3] = {1, nMels, frames};
    OrtValue *in = nullptr;
    if (!check(env, g_ort->CreateTensorWithDataAsOrtValue(s->mem, mel.data(), mel.size() * sizeof(float), shape, 3,
                                                          ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in), "Mel")) return 0;
    const char *inNames[] = {"mel"};
    const char *outNames[] = {"n_layer_cross_k", "n_layer_cross_v"};
    OrtValue *out[2] = {nullptr, nullptr};
    OrtStatus *st = g_ort->Run(s->session, nullptr, inNames, &in, 1, outNames, 2, out);
    g_ort->ReleaseValue(in);
    if (!check(env, st, "Encoder")) return 0;
    auto *kv = new Kv();
    std::vector<int64_t> ks, vs;
    bool ok = copyOutput(env, out[0], kv->k, ks) && copyOutput(env, out[1], kv->v, vs);
    g_ort->ReleaseValue(out[0]);
    g_ort->ReleaseValue(out[1]);
    if (!ok || ks.size() != 4) { delete kv; if (ok) throwJava(env, "Encoder-Ausgabe unerwartet"); return 0; }
    kv->layers = ks[0]; kv->frames = ks[2]; kv->width = ks[3];
    return reinterpret_cast<jlong>(kv);
}

JNIEXPORT void JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeFreeKv(JNIEnv *, jobject, jlong h) {
    delete reinterpret_cast<Kv *>(h);
}

// Teacher Forcing: tokens [batch, len] (aufgefüllt), lengths je Zeile. Ergebnis je Zeile: Summe von
// log p(tokens[j] | tokens[<j], Audio) für j = from … lengths-1.
JNIEXPORT jdoubleArray JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeScore(JNIEnv *env, jobject, jlong h, jlong hkv, jintArray jtokens,
                                                        jint batch, jint len, jintArray jlengths, jint from) {
    auto *s = reinterpret_cast<Session *>(h);
    auto *kv = reinterpret_cast<Kv *>(hkv);
    if (s->layers <= 0 || kv->layers != s->layers || kv->width != s->width) {
        throwJava(env, "Decoder passt nicht zum Encoder");
        return nullptr;
    }
    if (len >= s->ctx) { throwJava(env, "Text zu lang"); return nullptr; }
    std::vector<jint> tok(static_cast<size_t>(batch) * len), lens(batch);
    env->GetIntArrayRegion(jtokens, 0, batch * len, tok.data());
    env->GetIntArrayRegion(jlengths, 0, batch, lens.data());
    std::vector<int64_t> tok64(tok.begin(), tok.end());

    // Kreuz-Aufmerksamkeit für jede Zeile wiederholen: [L, 1, T, W] → [L, B, T, W]
    const size_t block = static_cast<size_t>(kv->frames) * kv->width;
    std::vector<float> ck, cv;
    float *ckp = kv->k.data(), *cvp = kv->v.data();
    if (batch > 1) {
        ck.resize(block * kv->layers * batch);
        cv.resize(block * kv->layers * batch);
        for (int64_t l = 0; l < kv->layers; ++l)
            for (int b = 0; b < batch; ++b) {
                std::memcpy(&ck[(l * batch + b) * block], &kv->k[l * block], block * sizeof(float));
                std::memcpy(&cv[(l * batch + b) * block], &kv->v[l * block], block * sizeof(float));
            }
        ckp = ck.data();
        cvp = cv.data();
    }
    const size_t cacheCount = static_cast<size_t>(s->layers) * batch * s->ctx * s->width;
    if (s->zeros.size() < cacheCount) s->zeros.assign(cacheCount, 0.0f);
    int64_t offset = 0;

    int64_t tokShape[2] = {batch, len};
    int64_t cacheShape[4] = {s->layers, batch, s->ctx, s->width};
    int64_t crossShape[4] = {kv->layers, batch, kv->frames, kv->width};
    int64_t offShape[1] = {1};
    OrtValue *in[6] = {nullptr, nullptr, nullptr, nullptr, nullptr, nullptr};
    auto mk = [&](void *data, size_t bytes, const int64_t *shape, size_t dims, ONNXTensorElementDataType t,
                  OrtValue **v) {
        return check(env, g_ort->CreateTensorWithDataAsOrtValue(s->mem, data, bytes, shape, dims, t, v), "Eingabe");
    };
    bool ok = mk(tok64.data(), tok64.size() * sizeof(int64_t), tokShape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &in[0])
              && mk(s->zeros.data(), cacheCount * sizeof(float), cacheShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[1])
              && mk(s->zeros.data(), cacheCount * sizeof(float), cacheShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[2])
              && mk(ckp, block * kv->layers * batch * sizeof(float), crossShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[3])
              && mk(cvp, block * kv->layers * batch * sizeof(float), crossShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[4])
              && mk(&offset, sizeof(int64_t), offShape, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &in[5]);
    jdoubleArray result = nullptr;
    if (ok) {
        const char *inNames[] = {"tokens", "in_n_layer_self_k_cache", "in_n_layer_self_v_cache",
                                 "n_layer_cross_k", "n_layer_cross_v", "offset"};
        const char *outNames[] = {"logits"};
        OrtValue *out = nullptr;
        if (check(env, g_ort->Run(s->session, nullptr, inNames, in, 6, outNames, 1, &out), "Decoder")) {
            OrtTensorTypeAndShapeInfo *info = nullptr;
            ignore(g_ort->GetTensorTypeAndShape(out, &info));
            int64_t d[3] = {0, 0, 0};
            ignore(g_ort->GetDimensions(info, d, 3));
            g_ort->ReleaseTensorTypeAndShapeInfo(info);
            float *lg = nullptr;
            ignore(g_ort->GetTensorMutableData(out, reinterpret_cast<void **>(&lg)));
            const int64_t vocab = d[2];
            std::vector<double> scores(batch, 0.0);
            for (int b = 0; b < batch; ++b) {
                double sum = 0.0;
                for (int j = std::max(1, (int) from); j < lens[b] && j < len; ++j) {
                    const float *row = lg + (static_cast<int64_t>(b) * d[1] + (j - 1)) * vocab;
                    float mx = row[0];
                    for (int64_t t = 1; t < vocab; ++t) mx = std::max(mx, row[t]);
                    double se = 0.0;
                    for (int64_t t = 0; t < vocab; ++t) se += std::exp(static_cast<double>(row[t] - mx));
                    const int target = tok[static_cast<size_t>(b) * len + j];
                    if (target >= 0 && target < vocab) sum += static_cast<double>(row[target] - mx) - std::log(se);
                }
                scores[b] = sum;
            }
            g_ort->ReleaseValue(out);
            result = env->NewDoubleArray(batch);
            env->SetDoubleArrayRegion(result, 0, batch, scores.data());
        }
    }
    for (auto *v : in) if (v) g_ort->ReleaseValue(v);
    return result;
}

// Freie Greedy-Dekodierung mit Selbst-Aufmerksamkeits-Cache: prefix (z. B. „<|startofprev|> Prompt <|sot|> de
// transcribe notimestamps“) einmal, danach Token für Token; die Cache-Ausgaben eines Laufs gehen ohne Kopie
// als Eingaben in den nächsten. Sonder- und Zeitmarken (Token > eot) sind gesperrt. Stopp bei eot, maxTokens,
// vollem Kontext oder einer Wiederholungsschleife (die letzten 6 Tokens gab es schon; Kotlin schneidet ab).
JNIEXPORT jintArray JNICALL
Java_de_protokollki_engine_OrtWhisperNative_nativeDecode(JNIEnv *env, jobject, jlong h, jlong hkv, jintArray jprefix,
                                                         jint maxTokens, jint eot) {
    auto *s = reinterpret_cast<Session *>(h);
    auto *kv = reinterpret_cast<Kv *>(hkv);
    if (s->layers <= 0 || kv->layers != s->layers || kv->width != s->width) {
        throwJava(env, "Decoder passt nicht zum Encoder");
        return nullptr;
    }
    const jsize np = env->GetArrayLength(jprefix);
    if (np <= 0 || np >= s->ctx - 1) { throwJava(env, "Präfix zu lang"); return nullptr; }
    std::vector<jint> pre(np);
    env->GetIntArrayRegion(jprefix, 0, np, pre.data());
    std::vector<int64_t> tok(pre.begin(), pre.end());

    const size_t cacheCount = static_cast<size_t>(s->layers) * s->ctx * s->width;
    if (s->zeros.size() < cacheCount) s->zeros.assign(cacheCount, 0.0f);
    int64_t cacheShape[4] = {s->layers, 1, s->ctx, s->width};
    int64_t crossShape[4] = {kv->layers, 1, kv->frames, kv->width};
    int64_t offShape[1] = {1};
    const size_t block = static_cast<size_t>(kv->layers) * kv->frames * kv->width;
    const char *inNames[] = {"tokens", "in_n_layer_self_k_cache", "in_n_layer_self_v_cache",
                             "n_layer_cross_k", "n_layer_cross_v", "offset"};
    const char *outNames[] = {"logits", "out_n_layer_self_k_cache", "out_n_layer_self_v_cache"};
    auto mk = [&](void *data, size_t bytes, const int64_t *shape, size_t dims, ONNXTensorElementDataType t,
                  OrtValue **v) {
        return check(env, g_ort->CreateTensorWithDataAsOrtValue(s->mem, data, bytes, shape, dims, t, v), "Eingabe");
    };
    OrtValue *ck = nullptr, *cv = nullptr, *crossK = nullptr, *crossV = nullptr;
    OrtValue *selfK = nullptr, *selfV = nullptr;   // Cache-Eingaben (anfangs Nullen, dann Ausgaben des letzten Laufs)
    bool ok = mk(kv->k.data(), block * sizeof(float), crossShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &crossK)
              && mk(kv->v.data(), block * sizeof(float), crossShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &crossV)
              && mk(s->zeros.data(), cacheCount * sizeof(float), cacheShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &selfK)
              && mk(s->zeros.data(), cacheCount * sizeof(float), cacheShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &selfV);
    std::vector<jint> out;
    int64_t offset = 0;
    while (ok) {
        int64_t tokShape[2] = {1, static_cast<int64_t>(tok.size())};
        OrtValue *tv = nullptr, *ov = nullptr;
        int64_t off = offset;
        if (!mk(tok.data(), tok.size() * sizeof(int64_t), tokShape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &tv)
            || !mk(&off, sizeof(int64_t), offShape, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &ov)) {
            if (tv) g_ort->ReleaseValue(tv);
            ok = false;
            break;
        }
        OrtValue *in[6] = {tv, selfK, selfV, crossK, crossV, ov};
        OrtValue *res[3] = {nullptr, nullptr, nullptr};
        OrtStatus *st = g_ort->Run(s->session, nullptr, inNames, in, 6, outNames, 3, res);
        g_ort->ReleaseValue(tv);
        g_ort->ReleaseValue(ov);
        if (!check(env, st, "Decoder")) { ok = false; break; }
        // Caches des letzten Laufs freigeben (die ersten zeigen auf die Nullen), neue übernehmen
        if (ck) g_ort->ReleaseValue(ck);
        if (cv) g_ort->ReleaseValue(cv);
        if (selfK != ck) g_ort->ReleaseValue(selfK);
        if (selfV != cv) g_ort->ReleaseValue(selfV);
        ck = selfK = res[1];
        cv = selfV = res[2];
        offset += static_cast<int64_t>(tok.size());
        OrtTensorTypeAndShapeInfo *info = nullptr;
        ignore(g_ort->GetTensorTypeAndShape(res[0], &info));
        int64_t d[3] = {0, 0, 0};
        ignore(g_ort->GetDimensions(info, d, 3));
        g_ort->ReleaseTensorTypeAndShapeInfo(info);
        float *lg = nullptr;
        ignore(g_ort->GetTensorMutableData(res[0], reinterpret_cast<void **>(&lg)));
        const float *row = lg + (d[1] - 1) * d[2];
        const int64_t lim = std::min<int64_t>(d[2], static_cast<int64_t>(eot) + 1);
        int64_t best = 0;
        for (int64_t t = 1; t < lim; ++t) if (row[t] > row[best]) best = t;
        g_ort->ReleaseValue(res[0]);
        if (best == eot || offset >= s->ctx - 1 || static_cast<jint>(out.size()) >= maxTokens) break;
        out.push_back(static_cast<jint>(best));
        // Wiederholungsschleife: die letzten 6 Tokens kamen schon einmal vor
        const size_t n = out.size();
        if (n >= 12) {
            bool loop = false;
            for (size_t j = 0; j + 6 < n && !loop; ++j)
                loop = std::equal(out.begin() + j, out.begin() + j + 6, out.end() - 6);
            if (loop) break;
        }
        tok.assign(1, best);
    }
    if (ck) g_ort->ReleaseValue(ck);
    if (cv) g_ort->ReleaseValue(cv);
    if (selfK && selfK != ck) g_ort->ReleaseValue(selfK);
    if (selfV && selfV != cv) g_ort->ReleaseValue(selfV);
    if (crossK) g_ort->ReleaseValue(crossK);
    if (crossV) g_ort->ReleaseValue(crossV);
    if (!ok) return nullptr;
    jintArray result = env->NewIntArray(static_cast<jsize>(out.size()));
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(out.size()), out.data());
    return result;
}

}  // extern "C"
