// Schlanke C-Schnittstelle zu llama.cpp für die iPhone-App (gleiches Verfahren wie app/src/main/cpp/llm_jni.cpp):
// Modell laden, Chat-Prompt formatieren, Antwort erzeugen (optional mit Grammatik), alles auf dem Gerät.
#ifndef PK_LLM_H
#define PK_LLM_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct pk_llm pk_llm;

/// Fortschritt: phase 0 = Prompt lesen, 1 = Antwort schreiben; Rückgabe 0 = abbrechen
typedef int32_t (*pk_llm_progress)(int32_t phase, int32_t done, int32_t total, void *user);

void pk_llm_init(void);
/// gpu_layers: 999 = alles auf dem Grafikchip (Metal), 0 = nur CPU
pk_llm *pk_llm_load(const char *path, int32_t n_ctx, int32_t n_threads, int32_t gpu_layers);
int32_t pk_llm_context_size(pk_llm *e);
int32_t pk_llm_count_tokens(pk_llm *e, const char *text);
void pk_llm_set_cache_dir(pk_llm *e, const char *dir);
void pk_llm_cancel(pk_llm *e);
/// Antwort (mit free() freigeben) oder NULL bei Abbruch; "\x01PROMPT_TOO_LONG" / "\x01DECODE_FAILED" bei Fehlern.
/// grammar darf NULL oder leer sein; prefixes: gleichbleibende Anweisungsteile (durch \x1f getrennt) oder NULL.
char *pk_llm_complete(pk_llm *e, const char *system, const char *user, int32_t max_tokens, float temperature,
                      const char *grammar, const char *prefixes, pk_llm_progress progress, void *user_data);
void pk_llm_free(pk_llm *e);

#ifdef __cplusplus
}
#endif

#endif
