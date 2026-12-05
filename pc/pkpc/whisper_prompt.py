"""Whisper (sherpa-onnx-Export, int8) mit Kontext-Prompt, direkt über onnxruntime.

sherpa-onnx selbst kann Whisper keinen Prompt mitgeben; für den zweiten Fachbegriff-Durchgang
(fach_zweitdurchgang.py) braucht es genau das: „<|startofprev|> Kandidaten <|sot|> de transcribe
notimestamps“. Hier deshalb eine eigene, kleine Greedy-Dekodierschleife auf denselben ONNX-Dateien,
die das Modellpaket aus catalog.whisper_files("turbo") liefert. Merkmale (Log-Mel) und Tokenizer
(Byte-BPE aus tokens.txt) sind in numpy/Python nachgebaut, damit keine weiteren Pakete nötig sind.
"""
from __future__ import annotations

import base64
import re
import zlib
from pathlib import Path

import numpy as np

RATE = 16000
N_FFT = 400
HOP = 160
CHUNK = 30 * RATE          # Whisper sieht immer 30 s (Rest mit Stille aufgefüllt)
# Rückfall bei unsicherem Ergebnis (Schwellen wie faster-whisper, weniger Ziehungen)
TEMPERATUREN = (0.0, 0.2, 0.4, 0.6, 0.8, 1.0)
BEST_OF = 2
LOGPROB_MIN = -1.0
KOMPRESSION_MAX = 2.4

# Vorzerlegung wie bei Whisper/GPT-2 (\p{L} ≈ [^\W\d_], \p{N} ≈ \d)
_PRE = re.compile(r"'s|'t|'re|'ve|'m|'ll|'d| ?[^\W\d_]+| ?\d+| ?[^\s\w]+|\s+(?!\S)|\s+")


def mel_filters(n_mels: int, sr: int = RATE, n_fft: int = N_FFT) -> np.ndarray:
    """Mel-Filterbank (Slaney, wie librosa/Whisper)."""
    fftfreqs = np.fft.rfftfreq(n=n_fft, d=1.0 / sr)
    mels = np.linspace(0.0, 45.245640471924965, n_mels + 2)
    f_sp = 200.0 / 3
    freqs = f_sp * mels
    min_log_hz, min_log_mel, logstep = 1000.0, 1000.0 / f_sp, np.log(6.4) / 27.0
    log_t = mels >= min_log_mel
    freqs[log_t] = min_log_hz * np.exp(logstep * (mels[log_t] - min_log_mel))
    fdiff = np.diff(freqs)
    ramps = freqs.reshape(-1, 1) - fftfreqs.reshape(1, -1)
    lower = -ramps[:-2] / fdiff[:-1, None]
    upper = ramps[2:] / fdiff[1:, None]
    w = np.maximum(0.0, np.minimum(lower, upper))
    w *= (2.0 / (freqs[2:n_mels + 2] - freqs[:n_mels]))[:, None]
    return w.astype(np.float32)


def log_mel(x: np.ndarray, filters: np.ndarray) -> np.ndarray:
    """Log-Mel-Spektrogramm über 30 s: [n_mels, 3000]."""
    x = np.asarray(x, dtype=np.float32)[:CHUNK]
    x = np.pad(x, (0, CHUNK - len(x)))
    x = np.pad(x, (N_FFT // 2, N_FFT // 2), mode="reflect")
    n = 1 + (len(x) - N_FFT) // HOP
    frames = np.lib.stride_tricks.as_strided(x, (n, N_FFT), (HOP * x.strides[0], x.strides[0]))
    win = np.hanning(N_FFT + 1)[:-1].astype(np.float32)
    spec = np.abs(np.fft.rfft(frames * win, axis=-1)).astype(np.float32) ** 2
    m = filters @ spec[:-1].T
    lg = np.log10(np.clip(m, 1e-10, None))
    lg = np.maximum(lg, lg.max() - 8.0)
    return ((lg + 4.0) / 4.0).astype(np.float32)


class Tokenizer:
    """Byte-BPE von Whisper aus <prefix>-tokens.txt (Zeilen „base64 rang“)."""

    def __init__(self, tokens_file: str | Path):
        self.ranks: dict[bytes, int] = {}
        for ln in Path(tokens_file).read_text("utf-8").splitlines():
            p = ln.split()
            if len(p) == 2:
                self.ranks[base64.b64decode(p[0])] = int(p[1])
        self.by_id = {v: k for k, v in self.ranks.items()}

    def _bpe(self, piece: bytes) -> list[int]:
        if piece in self.ranks:
            return [self.ranks[piece]]
        parts = [bytes([b]) for b in piece]
        while len(parts) > 1:
            best, idx = None, -1
            for i in range(len(parts) - 1):
                r = self.ranks.get(parts[i] + parts[i + 1])
                if r is not None and (best is None or r < best):
                    best, idx = r, i
            if idx < 0:
                break
            parts[idx:idx + 2] = [parts[idx] + parts[idx + 1]]
        return [self.ranks[p] for p in parts]

    def encode(self, text: str) -> list[int]:
        out: list[int] = []
        for m in _PRE.finditer(text):
            out += self._bpe(m.group(0).encode("utf-8"))
        return out

    def decode(self, ids: list[int]) -> str:
        return b"".join(self.by_id.get(i, b"") for i in ids).decode("utf-8", errors="replace")


class WhisperPrompt:
    """Whisper-Encoder/-Decoder (sherpa-onnx-Export) mit Prompt. Ein Objekt je Verarbeitung (lädt ~1 GB)."""

    def __init__(self, encoder: str | Path, decoder: str | Path, tokens: str | Path, threads: int = 4,
                 language: str = "de"):
        import onnxruntime as ort
        so = ort.SessionOptions()
        so.intra_op_num_threads = max(1, threads)
        so.log_severity_level = 3
        prov = ["CPUExecutionProvider"]
        self.enc = ort.InferenceSession(str(encoder), so, providers=prov)
        self.dec = ort.InferenceSession(str(decoder), so, providers=prov)
        meta = self.enc.get_modelmeta().custom_metadata_map
        shp = self.dec.get_inputs()[1].shape        # [Schichten, n_audio, 448, Breite]
        self.layers, self.ctx, self.width = int(shp[0]), int(shp[2]), int(shp[3])
        self.tok = Tokenizer(tokens)
        codes = meta["all_language_codes"].split(",")
        lang_tokens = [int(x) for x in meta["all_language_tokens"].split(",")]
        lang = lang_tokens[codes.index(language if language in codes else "de")]
        self.eot = int(meta["eot"])
        self.sot_prev = int(meta["sot_prev"])
        self.prefix = [int(meta["sot"]), lang, int(meta["transcribe"]), int(meta["no_timestamps"])]
        self.blank = int(meta.get("blank_id", 220))
        self.suppress = np.array([int(x) for x in meta.get("non_speech_tokens", "").split(",") if x.strip()],
                                 dtype=np.int64)
        self.filters = mel_filters(int(meta.get("n_mels", 128)))

    def encode(self, x: np.ndarray):
        mel = log_mel(x, self.filters)[None]
        return self.enc.run(None, {"mel": mel})

    def score(self, x: np.ndarray, texts: list[str], prompt: str = "") -> list[float]:
        """Akustische Bewertung (Teacher Forcing): je Text die Summe der Log-Wahrscheinlichkeiten seiner Tokens
        und des Ende-Tokens auf demselben Ausschnitt. Der Encoder läuft nur einmal je Ausschnitt (der letzte
        wird gemerkt, transcribe() desselben Ausschnitts davor spart ihn hier)."""
        k, v = self._encoded(x)
        pre: list[int] = []
        if prompt.strip():
            pre = [self.sot_prev] + self.tok.encode(" " + prompt.strip())[-(self.ctx // 2 - 1):]
        pre = pre + self.prefix
        zeros = np.zeros((self.layers, 1, self.ctx, self.width), dtype=np.float32)
        out = []
        for t in texts:
            s = pre + self.tok.encode(" " + t.strip()) + [self.eot]
            if len(s) >= self.ctx:
                out.append(float("-inf"))
                continue
            lg = self.dec.run(["logits"], {
                "tokens": np.array([s], dtype=np.int64), "in_n_layer_self_k_cache": zeros,
                "in_n_layer_self_v_cache": zeros, "n_layer_cross_k": k, "n_layer_cross_v": v,
                "offset": np.zeros(1, dtype=np.int64)})[0][0, len(pre) - 1:len(s) - 1].astype(np.float64)
            m = lg.max(axis=-1, keepdims=True)
            lp = lg - m - np.log(np.exp(lg - m).sum(axis=-1, keepdims=True))
            out.append(float(lp[np.arange(len(lp)), s[len(pre):]].sum()))
        return out

    def _encoded(self, x: np.ndarray):
        key = (len(x), float(np.asarray(x[: 4000], dtype=np.float64).sum()), float(np.abs(x).sum()))
        if getattr(self, "_last", None) is None or self._last[0] != key:
            self._last = (key, self.encode(x))
        return self._last[1]

    def transcribe(self, x: np.ndarray, prompt: str = "", max_tokens: int | None = None) -> str:
        """Greedy-Dekodierung mit Kontext-Prompt, ohne Zeitmarken. Wirkt das Ergebnis unsicher (mittlere
        Log-Wahrscheinlichkeit < -1 oder stark wiederholend), wird wie bei faster-whisper mit steigender
        Temperatur neu gezogen (fester Zufallsstartwert, also reproduzierbar)."""
        k, v = self._encoded(x)
        pre: list[int] = []
        if prompt.strip():
            pre = [self.sot_prev] + self.tok.encode(" " + prompt.strip())[-(self.ctx // 2 - 1):]
        toks = pre + self.prefix
        if max_tokens is None:
            max_tokens = int(len(x) / RATE * 6) + 8
        max_tokens = max(1, min(max_tokens, self.ctx - len(toks) - 1))
        rng = np.random.default_rng(0)
        best: tuple[float, str] | None = None
        for temp in TEMPERATUREN:
            for _ in range(1 if temp == 0 else BEST_OF):
                ids, lp = self._decode(k, v, toks, max_tokens, temp, rng)
                text = self.tok.decode(ids).strip()
                avg = lp / (len(ids) + 1)
                if best is None or avg > best[0]:
                    best = (avg, text)
            if best[0] >= LOGPROB_MIN and _compression(best[1]) <= KOMPRESSION_MAX:
                break
        return best[1] if best else ""

    def _decode(self, k, v, toks: list[int], max_tokens: int, temp: float, rng) -> tuple[list[int], float]:
        zeros = np.zeros((self.layers, 1, self.ctx, self.width), dtype=np.float32)
        feed = {"tokens": np.array([toks], dtype=np.int64), "in_n_layer_self_k_cache": zeros,
                "in_n_layer_self_v_cache": zeros, "n_layer_cross_k": k, "n_layer_cross_v": v,
                "offset": np.zeros(1, dtype=np.int64)}
        out: list[int] = []
        offset, total = 0, 0.0
        for step in range(max_tokens):
            lo, ck, cv = self.dec.run(None, feed)
            offset += feed["tokens"].shape[1]
            lg = lo[0, -1].astype(np.float64)
            lg[self.eot + 1:] = -np.inf          # keine Sonder- und Zeitmarken
            if len(self.suppress):
                lg[self.suppress] = -np.inf      # Musik-/Klammerzeichen (wie suppress_tokens=-1)
            if step == 0:
                lg[[self.blank, self.eot]] = -np.inf
            m = lg.max()
            logp = lg - m - np.log(np.exp(lg - m).sum())
            if temp > 0:
                p = np.exp((lg - m) / temp)
                p /= p.sum()
                t = int(rng.choice(len(p), p=p))
            else:
                t = int(lg.argmax())
            total += float(logp[t])
            if t == self.eot or offset >= self.ctx - 1:
                break
            out.append(t)
            if _cut_loop(out):
                break
            feed = {"tokens": np.array([[t]], dtype=np.int64), "in_n_layer_self_k_cache": ck,
                    "in_n_layer_self_v_cache": cv, "n_layer_cross_k": k, "n_layer_cross_v": v,
                    "offset": np.array([offset], dtype=np.int64)}
        return out, total


def _compression(text: str) -> float:
    b = text.encode("utf-8")
    return len(b) / max(1, len(zlib.compress(b))) if b else 0.0


def _cut_loop(out: list[int]) -> bool:
    """Wiederholungsschleife: die letzten 6 Tokens gab es schon → ab Beginn der Wiederholung abschneiden."""
    n = len(out)
    if n < 12:
        return False
    j = next((j for j in range(n - 6) if out[j:j + 6] == out[n - 6:]), None)
    if j is None:
        return False
    per, r = n - 6 - j, n - 6
    while r - 1 - per >= 0 and out[r - 1] == out[r - 1 - per]:
        r -= 1
    del out[r:]
    return True
