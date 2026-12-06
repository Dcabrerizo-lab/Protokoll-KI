// Akustische Nachprüfung von Fachbegriffen auf dem iPhone: gleiche Rechnung wie app/src/main/cpp/ort_whisper.cpp,
// aber mit C-Schnittstelle statt JNI; ONNX Runtime ist statisch gelinkt (kommt mit sherpa-onnx).
#include "pk_whisper.h"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "ort/onnxruntime_c_api.h"

namespace {

const OrtApi *g_ort = nullptr;
OrtEnv *g_env = nullptr;
std::mutex g_init;
thread_local std::string g_error;

bool fail(const std::string &msg) { g_error = msg; return false; }

bool check(OrtStatus *st, const char *what) {
    if (!st) return true;
    std::string msg = std::string(what) + ": " + g_ort->GetErrorMessage(st);
    g_ort->ReleaseStatus(st);
    return fail(msg);
}

void ignore(OrtStatus *st) { if (st) g_ort->ReleaseStatus(st); }

bool init() {
    std::lock_guard<std::mutex> lock(g_init);
    if (g_ort && g_env) return true;
    const OrtApi *api = OrtGetApiBase()->GetApi(ORT_API_VERSION);
    if (!api) return fail("ONNX Runtime zu alt");
    OrtEnv *e = nullptr;
    OrtStatus *st = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "pkfach", &e);
    if (st) { std::string m = api->GetErrorMessage(st); api->ReleaseStatus(st); return fail(m); }
    g_ort = api;
    g_env = e;
    return true;
}

struct Session {
    OrtSession *session = nullptr;
    OrtMemoryInfo *mem = nullptr;
    int64_t layers = 0, ctx = 0, width = 0;
    std::vector<float> zeros;
};

struct Kv {
    std::vector<float> k, v;
    int64_t layers = 0, frames = 0, width = 0;
};

bool copyOutput(OrtValue *val, std::vector<float> &dst, std::vector<int64_t> &shape) {
    OrtTensorTypeAndShapeInfo *info = nullptr;
    if (!check(g_ort->GetTensorTypeAndShape(val, &info), "Ausgabeform")) return false;
    size_t dims = 0;
    ignore(g_ort->GetDimensionsCount(info, &dims));
    shape.assign(dims, 0);
    ignore(g_ort->GetDimensions(info, shape.data(), dims));
    size_t count = 0;
    ignore(g_ort->GetTensorShapeElementCount(info, &count));
    g_ort->ReleaseTensorTypeAndShapeInfo(info);
    float *data = nullptr;
    if (!check(g_ort->GetTensorMutableData(val, reinterpret_cast<void **>(&data)), "Ausgabedaten")) return false;
    dst.assign(data, data + count);
    return true;
}

}  // namespace

extern "C" {

const char *pk_whisper_error(void) { return g_error.empty() ? nullptr : g_error.c_str(); }

int64_t pk_whisper_open(const char *path, int32_t threads) {
    g_error.clear();
    if (!init()) return 0;
    OrtSessionOptions *so = nullptr;
    if (!check(g_ort->CreateSessionOptions(&so), "Optionen")) return 0;
    ignore(g_ort->SetIntraOpNumThreads(so, std::max(1, (int) threads)));
    ignore(g_ort->SetInterOpNumThreads(so, 1));
    ignore(g_ort->SetSessionGraphOptimizationLevel(so, ORT_ENABLE_ALL));
    ignore(g_ort->DisableCpuMemArena(so));
    auto *s = new Session();
    OrtStatus *st = g_ort->CreateSession(g_env, path, so, &s->session);
    g_ort->ReleaseSessionOptions(so);
    if (!check(st, "Modell laden")) { delete s; return 0; }
    if (!check(g_ort->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &s->mem), "Speicherinfo")) {
        g_ort->ReleaseSession(s->session); delete s; return 0;
    }
    size_t inputs = 0;
    ignore(g_ort->SessionGetInputCount(s->session, &inputs));
    if (inputs >= 6) {
        OrtTypeInfo *ti = nullptr;
        if (!check(g_ort->SessionGetInputTypeInfo(s->session, 1, &ti), "Eingangsform")) {
            g_ort->ReleaseMemoryInfo(s->mem); g_ort->ReleaseSession(s->session); delete s; return 0;
        }
        const OrtTensorTypeAndShapeInfo *tsi = nullptr;
        ignore(g_ort->CastTypeInfoToTensorInfo(ti, &tsi));
        int64_t d[4] = {0, 0, 0, 0};
        size_t n = 0;
        ignore(g_ort->GetDimensionsCount(tsi, &n));
        if (n == 4) ignore(g_ort->GetDimensions(tsi, d, 4));
        s->layers = d[0]; s->ctx = d[2]; s->width = d[3];
        g_ort->ReleaseTypeInfo(ti);
    }
    return reinterpret_cast<int64_t>(s);
}

void pk_whisper_close(int64_t h) {
    auto *s = reinterpret_cast<Session *>(h);
    if (!s) return;
    if (s->session) g_ort->ReleaseSession(s->session);
    if (s->mem) g_ort->ReleaseMemoryInfo(s->mem);
    delete s;
}

char *pk_whisper_meta(int64_t h, const char *key) {
    auto *s = reinterpret_cast<Session *>(h);
    OrtModelMetadata *md = nullptr;
    if (!check(g_ort->SessionGetModelMetadata(s->session, &md), "Metadaten")) return nullptr;
    OrtAllocator *alloc = nullptr;
    ignore(g_ort->GetAllocatorWithDefaultOptions(&alloc));
    char *val = nullptr;
    OrtStatus *st = g_ort->ModelMetadataLookupCustomMetadataMap(md, alloc, key, &val);
    char *out = nullptr;
    if (!st && val) { out = strdup(val); alloc->Free(alloc, val); }
    if (st) g_ort->ReleaseStatus(st);
    g_ort->ReleaseModelMetadata(md);
    return out;
}

int64_t pk_whisper_encode(int64_t h, const float *melIn, int32_t nMels, int32_t frames) {
    g_error.clear();
    auto *s = reinterpret_cast<Session *>(h);
    std::vector<float> mel(melIn, melIn + (size_t) nMels * frames);
    int64_t shape[3] = {1, nMels, frames};
    OrtValue *in = nullptr;
    if (!check(g_ort->CreateTensorWithDataAsOrtValue(s->mem, mel.data(), mel.size() * sizeof(float), shape, 3,
                                                     ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in), "Mel")) return 0;
    const char *inNames[] = {"mel"};
    const char *outNames[] = {"n_layer_cross_k", "n_layer_cross_v"};
    OrtValue *out[2] = {nullptr, nullptr};
    OrtStatus *st = g_ort->Run(s->session, nullptr, inNames, &in, 1, outNames, 2, out);
    g_ort->ReleaseValue(in);
    if (!check(st, "Encoder")) return 0;
    auto *kv = new Kv();
    std::vector<int64_t> ks, vs;
    bool ok = copyOutput(out[0], kv->k, ks) && copyOutput(out[1], kv->v, vs);
    g_ort->ReleaseValue(out[0]);
    g_ort->ReleaseValue(out[1]);
    if (!ok || ks.size() != 4) { delete kv; if (ok) fail("Encoder-Ausgabe unerwartet"); return 0; }
    kv->layers = ks[0]; kv->frames = ks[2]; kv->width = ks[3];
    return reinterpret_cast<int64_t>(kv);
}

void pk_whisper_free_kv(int64_t h) { delete reinterpret_cast<Kv *>(h); }

int32_t pk_whisper_score(int64_t h, int64_t hkv, const int32_t *tok, int32_t batch, int32_t len,
                         const int32_t *lens, int32_t from, double *result) {
    g_error.clear();
    auto *s = reinterpret_cast<Session *>(h);
    auto *kv = reinterpret_cast<Kv *>(hkv);
    if (s->layers <= 0 || kv->layers != s->layers || kv->width != s->width) return fail("Decoder passt nicht zum Encoder");
    if (len >= s->ctx) return fail("Text zu lang");
    std::vector<int64_t> tok64(tok, tok + (size_t) batch * len);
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
        ckp = ck.data(); cvp = cv.data();
    }
    const size_t cacheCount = static_cast<size_t>(s->layers) * batch * s->ctx * s->width;
    if (s->zeros.size() < cacheCount) s->zeros.assign(cacheCount, 0.0f);
    int64_t offset = 0;
    int64_t tokShape[2] = {batch, len};
    int64_t cacheShape[4] = {s->layers, batch, s->ctx, s->width};
    int64_t crossShape[4] = {kv->layers, batch, kv->frames, kv->width};
    int64_t offShape[1] = {1};
    OrtValue *in[6] = {nullptr, nullptr, nullptr, nullptr, nullptr, nullptr};
    auto mk = [&](void *data, size_t bytes, const int64_t *shape, size_t dims, ONNXTensorElementDataType t, OrtValue **v) {
        return check(g_ort->CreateTensorWithDataAsOrtValue(s->mem, data, bytes, shape, dims, t, v), "Eingabe");
    };
    bool ok = mk(tok64.data(), tok64.size() * sizeof(int64_t), tokShape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &in[0])
              && mk(s->zeros.data(), cacheCount * sizeof(float), cacheShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[1])
              && mk(s->zeros.data(), cacheCount * sizeof(float), cacheShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[2])
              && mk(ckp, block * kv->layers * batch * sizeof(float), crossShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[3])
              && mk(cvp, block * kv->layers * batch * sizeof(float), crossShape, 4, ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in[4])
              && mk(&offset, sizeof(int64_t), offShape, 1, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &in[5]);
    int32_t done = 0;
    if (ok) {
        const char *inNames[] = {"tokens", "in_n_layer_self_k_cache", "in_n_layer_self_v_cache",
                                 "n_layer_cross_k", "n_layer_cross_v", "offset"};
        const char *outNames[] = {"logits"};
        OrtValue *out = nullptr;
        if (check(g_ort->Run(s->session, nullptr, inNames, in, 6, outNames, 1, &out), "Decoder")) {
            OrtTensorTypeAndShapeInfo *info = nullptr;
            ignore(g_ort->GetTensorTypeAndShape(out, &info));
            int64_t d[3] = {0, 0, 0};
            ignore(g_ort->GetDimensions(info, d, 3));
            g_ort->ReleaseTensorTypeAndShapeInfo(info);
            float *lg = nullptr;
            ignore(g_ort->GetTensorMutableData(out, reinterpret_cast<void **>(&lg)));
            const int64_t vocab = d[2];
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
                result[b] = sum;
            }
            g_ort->ReleaseValue(out);
            done = 1;
        }
    }
    for (auto *v : in) if (v) g_ort->ReleaseValue(v);
    return done;
}

}  // extern "C"
