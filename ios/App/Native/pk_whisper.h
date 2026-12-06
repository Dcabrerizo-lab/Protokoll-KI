// Whisper-Encoder/-Decoder über ONNX Runtime für die akustische Fachbegriff-Nachprüfung (wie Android: ort_whisper.cpp).
#ifndef PK_WHISPER_H
#define PK_WHISPER_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/// Fehlertext des letzten fehlgeschlagenen Aufrufs dieses Threads (oder NULL)
const char *pk_whisper_error(void);
/// Modell öffnen (Encoder oder Decoder); 0 bei Fehler
int64_t pk_whisper_open(const char *path, int32_t threads);
void pk_whisper_close(int64_t h);
/// Metadaten des Modells (mit free() freigeben) oder NULL
char *pk_whisper_meta(int64_t h, const char *key);
/// Encoder: mel [nMels × frames] → Handle der Kreuz-Aufmerksamkeit; 0 bei Fehler
int64_t pk_whisper_encode(int64_t h, const float *mel, int32_t n_mels, int32_t frames);
void pk_whisper_free_kv(int64_t kv);
/// Teacher Forcing: tokens [batch × len], lengths je Zeile; Summe der Log-Wahrscheinlichkeiten ab `from` nach out[batch].
/// Rückgabe 1 = ok, 0 = Fehler
int32_t pk_whisper_score(int64_t h, int64_t kv, const int32_t *tokens, int32_t batch, int32_t len,
                         const int32_t *lengths, int32_t from, double *out);

#ifdef __cplusplus
}
#endif
#endif
