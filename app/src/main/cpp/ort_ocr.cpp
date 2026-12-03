// Texterkennung auf Fotos (Tafel, Flipchart, Dokument): führt ein ONNX-Modell mit genau einem Float-Eingang
// und einem Float-Ausgang aus (PaddleOCR-Erkennung und -Zeilenlesen). Wie ort_whisper.cpp wird die
// libonnxruntime.so von sherpa-onnx zur Laufzeit gesucht (dlopen), nicht gelinkt: keine zweite Laufzeit im APK.
// Vor- und Nachverarbeitung (Bild skalieren, Boxen, CTC) laufen in Kotlin (OcrPipeline.kt).

#include <jni.h>
#include <dlfcn.h>

#include <algorithm>
#include <mutex>
#include <string>
#include <vector>

#include "ort/onnxruntime_c_api.h"

namespace {

const OrtApi *g_api = nullptr;
OrtEnv *g_ocr_env = nullptr;
std::mutex g_ocr_init;

void raise(JNIEnv *env, const std::string &msg) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, msg.c_str());
}

bool ok(JNIEnv *env, OrtStatus *st, const char *what) {
    if (!st) return true;
    std::string msg = std::string(what) + ": " + g_api->GetErrorMessage(st);
    g_api->ReleaseStatus(st);
    raise(env, msg);
    return false;
}

void drop(OrtStatus *st) {
    if (st) g_api->ReleaseStatus(st);
}

struct OcrSession {
    OrtSession *session = nullptr;
    OrtMemoryInfo *mem = nullptr;
    std::string in, out;
};

std::string str(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string r(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return r;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_de_protokollki_engine_ocr_OcrNative_nativeInit(JNIEnv *env, jobject, jstring libPath) {
    std::lock_guard<std::mutex> lock(g_ocr_init);
    if (g_api && g_ocr_env) return nullptr;
    std::string path = str(env, libPath);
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
    OrtStatus *st = api->CreateEnv(ORT_LOGGING_LEVEL_ERROR, "pkocr", &e);
    if (st) {
        std::string msg = api->GetErrorMessage(st);
        api->ReleaseStatus(st);
        return env->NewStringUTF(msg.c_str());
    }
    g_api = api;
    g_ocr_env = e;
    return nullptr;
}

JNIEXPORT jlong JNICALL
Java_de_protokollki_engine_ocr_OcrNative_nativeOpen(JNIEnv *env, jobject, jstring jpath, jint threads) {
    if (!g_api) { raise(env, "ONNX Runtime nicht initialisiert"); return 0; }
    std::string path = str(env, jpath);
    OrtSessionOptions *so = nullptr;
    if (!ok(env, g_api->CreateSessionOptions(&so), "Optionen")) return 0;
    drop(g_api->SetIntraOpNumThreads(so, std::max(1, (int) threads)));
    drop(g_api->SetInterOpNumThreads(so, 1));
    drop(g_api->SetSessionGraphOptimizationLevel(so, ORT_ENABLE_ALL));
    drop(g_api->DisableCpuMemArena(so));
    auto *s = new OcrSession();
    OrtStatus *st = g_api->CreateSession(g_ocr_env, path.c_str(), so, &s->session);
    g_api->ReleaseSessionOptions(so);
    if (!ok(env, st, "Modell laden")) { delete s; return 0; }
    if (!ok(env, g_api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &s->mem), "Speicherinfo")) {
        g_api->ReleaseSession(s->session);
        delete s;
        return 0;
    }
    OrtAllocator *alloc = nullptr;
    drop(g_api->GetAllocatorWithDefaultOptions(&alloc));
    char *name = nullptr;
    if (ok(env, g_api->SessionGetInputName(s->session, 0, alloc, &name), "Eingangsname")) {
        s->in = name;
        alloc->Free(alloc, name);
    }
    name = nullptr;
    if (ok(env, g_api->SessionGetOutputName(s->session, 0, alloc, &name), "Ausgangsname")) {
        s->out = name;
        alloc->Free(alloc, name);
    }
    if (s->in.empty() || s->out.empty()) {
        g_api->ReleaseMemoryInfo(s->mem);
        g_api->ReleaseSession(s->session);
        delete s;
        return 0;
    }
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_de_protokollki_engine_ocr_OcrNative_nativeClose(JNIEnv *, jobject, jlong h) {
    auto *s = reinterpret_cast<OcrSession *>(h);
    if (!s) return;
    if (s->session) g_api->ReleaseSession(s->session);
    if (s->mem) g_api->ReleaseMemoryInfo(s->mem);
    delete s;
}

// Ein Lauf: Eingang [shape] (Float). Rückgabe: [Anzahl Dimensionen, Dimensionen …, Daten …] als Float.
JNIEXPORT jfloatArray JNICALL
Java_de_protokollki_engine_ocr_OcrNative_nativeRun(JNIEnv *env, jobject, jlong h, jfloatArray jin, jlongArray jshape) {
    auto *s = reinterpret_cast<OcrSession *>(h);
    if (!s) { raise(env, "Modell nicht geöffnet"); return nullptr; }
    const jsize dims = env->GetArrayLength(jshape);
    std::vector<int64_t> shape(dims);
    env->GetLongArrayRegion(jshape, 0, dims, reinterpret_cast<jlong *>(shape.data()));
    int64_t count = 1;
    for (auto d : shape) count *= d;
    const jsize n = env->GetArrayLength(jin);
    if (count != n) { raise(env, "Eingangsgröße passt nicht"); return nullptr; }
    std::vector<float> data(n);
    env->GetFloatArrayRegion(jin, 0, n, data.data());
    OrtValue *in = nullptr;
    if (!ok(env, g_api->CreateTensorWithDataAsOrtValue(s->mem, data.data(), data.size() * sizeof(float), shape.data(),
                                                        shape.size(), ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT, &in), "Eingang"))
        return nullptr;
    const char *inNames[] = {s->in.c_str()};
    const char *outNames[] = {s->out.c_str()};
    OrtValue *out = nullptr;
    OrtStatus *st = g_api->Run(s->session, nullptr, inNames, &in, 1, outNames, 1, &out);
    g_api->ReleaseValue(in);
    if (!ok(env, st, "Lauf")) return nullptr;
    OrtTensorTypeAndShapeInfo *info = nullptr;
    if (!ok(env, g_api->GetTensorTypeAndShape(out, &info), "Ausgabeform")) { g_api->ReleaseValue(out); return nullptr; }
    size_t odims = 0;
    drop(g_api->GetDimensionsCount(info, &odims));
    std::vector<int64_t> oshape(odims, 0);
    drop(g_api->GetDimensions(info, oshape.data(), odims));
    size_t ocount = 0;
    drop(g_api->GetTensorShapeElementCount(info, &ocount));
    g_api->ReleaseTensorTypeAndShapeInfo(info);
    float *odata = nullptr;
    if (!ok(env, g_api->GetTensorMutableData(out, reinterpret_cast<void **>(&odata)), "Ausgabedaten")) {
        g_api->ReleaseValue(out);
        return nullptr;
    }
    const jsize total = (jsize) (1 + odims + ocount);
    jfloatArray res = env->NewFloatArray(total);
    if (res) {
        std::vector<float> head(1 + odims);
        head[0] = (float) odims;
        for (size_t i = 0; i < odims; i++) head[1 + i] = (float) oshape[i];
        env->SetFloatArrayRegion(res, 0, (jsize) head.size(), head.data());
        env->SetFloatArrayRegion(res, (jsize) head.size(), (jsize) ocount, odata);
    }
    g_api->ReleaseValue(out);
    return res;
}

}  // extern "C"
