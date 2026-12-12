"""Sprechererkennung und Transkription mit sherpa-onnx (Port von engine/Transcriber.kt)."""
from __future__ import annotations

import re
from dataclasses import dataclass, replace
from typing import Callable

import numpy as np

from . import audio, catalog
from .model import Segment

RATE = 16000


def _threads() -> int:
    from . import hardware
    return hardware.asr_threads(hardware.info())


@dataclass
class Turn:
    start: float
    end: float
    speaker: int


def diarize(samples: np.ndarray, num_speakers: int, on_progress: Callable[[float], bool]) -> list[Turn]:
    import sherpa_onnx as so

    cfg = so.OfflineSpeakerDiarizationConfig(
        segmentation=so.OfflineSpeakerSegmentationModelConfig(
            pyannote=so.OfflineSpeakerSegmentationPyannoteModelConfig(
                model=str(catalog.path(catalog.SEGMENTATION)),
                window_shift_ratio=catalog.SEGMENTATION_SHIFT),
            num_threads=_threads(),
        ),
        embedding=so.SpeakerEmbeddingExtractorConfig(
            model=str(catalog.path(catalog.EMBEDDING)), num_threads=_threads()),
        clustering=so.FastClusteringConfig(num_clusters=num_speakers if num_speakers > 0 else -1,
                                           threshold=catalog.CLUSTER_THRESHOLD),
        min_duration_on=0.3,
        min_duration_off=0.5,
    )
    if not cfg.validate():
        raise RuntimeError("Modelle für die Sprechererkennung fehlen oder sind beschädigt.")
    sd = so.OfflineSpeakerDiarization(cfg)

    def cb(done: int, total: int) -> int:
        return 0 if on_progress(done / total if total else 0.0) else 1

    result = sd.process(audio.normalize(samples), callback=cb).sort_by_start_time()
    return [Turn(r.start, r.end, r.speaker) for r in result]


def consolidate(samples: np.ndarray, chunks: list[Turn], min_speakers: int = 0) -> tuple[list[Turn], dict]:
    """Nach planChunks: Nachhall schätzen und Sprecher mit nahen Stimm-Mittelwerten oder Kleinstsprecher
    zusammenlegen (sprecher.py, wie Transcriber.consolidate in der App). Rückgabe (Abschnitte, Bericht);
    bei einem Fehler bleiben die Abschnitte, wie sie sind."""
    from . import sprecher
    if len({c.speaker for c in chunks}) < 2:
        return chunks, {}
    rt, flanks = sprecher.hall(samples)
    h = sprecher.strength(rt, flanks)
    info = {"nachhall": round(rt, 2), "hall": round(h, 2), "vorher": len({c.speaker for c in chunks})}
    try:
        import sherpa_onnx as so
        ext = so.SpeakerEmbeddingExtractor(so.SpeakerEmbeddingExtractorConfig(
            model=str(catalog.path(catalog.EMBEDDING)), num_threads=_threads()))
        x = audio.normalize(samples)

        def embed(a: float, b: float):
            ia, ib = max(0, int(a * RATE)), min(len(x), int(b * RATE))
            if ib - ia < RATE:
                return None
            st = ext.create_stream()
            st.accept_waveform(RATE, x[ia:ib])
            st.input_finished()
            return list(ext.compute(st)) if ext.is_ready(st) else None

        out, mapping = sprecher.consolidate([(c.start, c.end, c.speaker) for c in chunks], embed, h, min_speakers)
    except Exception as e:  # noqa: BLE001  ohne Zusammenlegen weitermachen (wie die App)
        import logging
        logging.getLogger(__name__).warning("Sprecher zusammenlegen übersprungen: %s", e)
        return chunks, info
    info["nachher"] = len({k for _, _, k in out})
    return [Turn(s, e, k) for s, e, k in out], info


def plan_chunks(turns: list[Turn], samples: np.ndarray) -> list[Turn]:
    total = len(samples) / RATE
    if not turns:
        return _split_long(Turn(0.0, total, 0), samples)
    merged: list[Turn] = []
    for raw in turns:
        last = merged[-1] if merged else None
        t = replace(raw, start=last.end) if last and raw.start < last.end and raw.speaker != last.speaker else raw
        if t.end - t.start <= 0:
            continue
        if last and last.speaker == t.speaker and t.start - last.end < 1.0:
            merged[-1] = replace(last, end=max(last.end, t.end))
        elif last and t.end <= last.end:
            continue
        else:
            merged.append(t)
    cleaned: list[Turn] = []
    for t in merged:
        if t.end - t.start < 0.6 and cleaned:
            cleaned[-1] = replace(cleaned[-1], end=max(cleaned[-1].end, t.end))
        else:
            cleaned.append(t)
    remap: dict[int, int] = {}
    out = []
    for t in cleaned:
        sid = remap.setdefault(t.speaker, len(remap))
        out += _split_long(replace(t, speaker=sid), samples)
    return out


def _split_long(t: Turn, samples: np.ndarray) -> list[Turn]:
    out, start = [], t.start
    while t.end - start > 28.0:
        cut = _quietest(samples, start + 18.0, start + 26.0)
        out.append(Turn(start, cut, t.speaker))
        start = cut
    out.append(Turn(start, t.end, t.speaker))
    return out


def _quietest(samples: np.ndarray, a: float, b: float) -> float:
    win = RATE // 10
    best, best_e = b, float("inf")
    pos, end = int(a * RATE), min(int(b * RATE), len(samples) - win)
    while pos < end:
        e = float(np.dot(samples[pos:pos + win], samples[pos:pos + win]))
        if e < best_e:
            best_e, best = e, (pos + win / 2) / RATE
        pos += win // 2
    return best


class Recognizer:
    def __init__(self, whisper_prefix: str, language: str = "de"):
        import sherpa_onnx as so

        p = whisper_prefix
        self.rec = so.OfflineRecognizer.from_whisper(
            encoder=str(catalog.path(f"{p}-encoder.int8.onnx")),
            decoder=str(catalog.path(f"{p}-decoder.int8.onnx")),
            tokens=str(catalog.path(f"{p}-tokens.txt")),
            language=language, task="transcribe", num_threads=_threads(), tail_paddings=1000,
        )

    def text(self, samples: np.ndarray) -> str:
        s = self.rec.create_stream()
        # Standard 6 Token je Sekunde: arabischer und kyrillischer Text bräche mitten im Satz ab
        if hasattr(s, "set_option"):
            s.set_option("max_tokens_per_second", "20")
        s.accept_waveform(RATE, samples)
        self.rec.decode_stream(s)
        return s.result.text


def speech_pieces(turns: list[tuple[float, float]], max_sec: float = 30.0) -> list[tuple[float, float]]:
    """Sprecherabschnitte von vorn, bis zusammen [max_sec] Sekunden erreicht sind (wie LanguageId.speechPieces)."""
    out, left = [], max_sec
    for a, b in sorted(turns):
        if left <= 0:
            break
        n = max(0.0, b - a)
        if n < 0.3:
            continue
        take = min(n, left)
        out.append((a, a + take))
        left -= take
    return out


class LanguageId:
    """Spracherkennung des Sprachpakets für mehrere Prüfstellen (ein geladenes Modell)."""

    def __init__(self, whisper_prefix: str = "turbo"):
        import sherpa_onnx as so
        cfg = so.SpokenLanguageIdentificationConfig(
            whisper=so.SpokenLanguageIdentificationWhisperConfig(
                encoder=str(catalog.path(f"{whisper_prefix}-encoder.int8.onnx")),
                decoder=str(catalog.path(f"{whisper_prefix}-decoder.int8.onnx"))),
            num_threads=_threads())
        self.lid = so.SpokenLanguageIdentification(cfg)

    def identify(self, samples: np.ndarray, gain: float, pieces: list[tuple[float, float]]) -> str | None:
        """Sprache der aneinandergehängten Ausschnitte (Sekunden, zusammen höchstens 30 s); None unter 1 s."""
        parts = [samples[int(a * RATE):int(b * RATE)] for a, b in pieces]
        x = np.concatenate(parts)[: 30 * RATE] if parts else samples[:0]
        if len(x) < RATE:
            return None
        st = self.lid.create_stream()
        st.accept_waveform(RATE, (x * gain).astype(np.float32))
        return (self.lid.compute(st) or "").strip().lower() or None


def identify_language(samples: np.ndarray, chunks: list[Turn], whisper_prefix: str = "turbo") -> str | None:
    """Gesprochene Sprache (Sprachcode) an bis zu 30 s Sprache; None, wenn nichts zu hören ist oder die Erkennung
    scheitert."""
    try:
        return LanguageId(whisper_prefix).identify(samples, audio.gain(samples),
                                                   speech_pieces([(c.start, c.end) for c in chunks]))
    except Exception as e:      # Spracherkennung ist nur ein Hilfsschritt
        import logging
        logging.getLogger("pkpc").warning("Spracherkennung übersprungen: %s", e)
        return None


# Sprachwechsel (wie LanguageMix.kt): Sprache je Sprecher, bei Sprechern mit zwei Sprachen je Abschnitt
MIX_MIN_CHUNK_SEC = 2.0
MIX_SECOND_SAMPLE_SEC = 60.0


def mix_samples(chunks: list[Turn], max_sec: float = 30.0) -> dict[int, list[list[tuple[float, float]]]]:
    """Prüfstellen je Sprecher: Anfang seiner Beiträge, bei viel Redezeit auch das Ende."""
    out: dict[int, list[list[tuple[float, float]]]] = {}
    for spk in sorted({c.speaker for c in chunks}):
        own = sorted((c.start, c.end) for c in chunks if c.speaker == spk)
        first = speech_pieces(own, max_sec)
        groups = [first]
        if sum(b - a for a, b in own) >= MIX_SECOND_SAMPLE_SEC:
            last = speech_pieces([(-b, -a) for a, b in own], max_sec)
            groups.append(sorted((-b, -a) for a, b in last))
        if any(groups):
            out[spk] = groups
    return out


def mix_plan(chunks: list[Turn], found: dict[int, list[str | None]], known: set[str]):
    """(Sprache je Sprecher, Sprecher mit zwei Sprachen, Sprachen nach Redezeit absteigend)."""
    by: dict[int, str] = {}
    two: set[int] = set()
    for spk, codes in found.items():
        k = [c for c in codes if c in known]
        if k:
            by[spk] = k[0]
            if len(set(k)) > 1:
                two.add(spk)
    secs: dict[str, float] = {}
    for c in chunks:
        if c.speaker in by:
            secs[by[c.speaker]] = secs.get(by[c.speaker], 0.0) + (c.end - c.start)
    for spk in two:
        for code in found[spk]:
            if code in known:
                secs.setdefault(code, 0.0)
    return by, two, [k for k, _ in sorted(secs.items(), key=lambda kv: -kv[1])]


def mix_chunk_languages(chunks: list[Turn], by: dict[int, str], two: set[int], langs: list[str],
                        per_chunk: dict[int, str | None]) -> list[str]:
    fallback = langs[0] if langs else "de"
    prev: dict[int, str] = {}
    out = []
    for i, c in enumerate(chunks):
        own = by.get(c.speaker, fallback)
        lang = (per_chunk.get(i) or prev.get(c.speaker) or own) if c.speaker in two else own
        prev[c.speaker] = lang
        out.append(lang)
    return out


def language_plan(samples: np.ndarray, chunks: list[Turn], known: set[str], whisper_prefix: str = "turbo"):
    """Sprachen der Besprechung: (Sprachen nach Redezeit, Sprache je Abschnitt) oder None, wenn die Erkennung
    scheitert."""
    try:
        lid = LanguageId(whisper_prefix)
        g = audio.gain(samples)
        found = {spk: [lid.identify(samples, g, grp) for grp in groups] for spk, groups in mix_samples(chunks).items()}
        by, two, langs = mix_plan(chunks, found, known)
        per = {i: lid.identify(samples, g, [(c.start, c.end)]) for i, c in enumerate(chunks)
               if c.speaker in two and c.end - c.start >= MIX_MIN_CHUNK_SEC}
        return langs, mix_chunk_languages(chunks, by, two, langs, {i: v for i, v in per.items() if v in known})
    except Exception as e:      # Spracherkennung ist nur ein Hilfsschritt
        import logging
        logging.getLogger("pkpc").warning("Spracherkennung übersprungen: %s", e)
        return None


# ------------------------------------------------------------------ Parakeet (Port von TokenAlign.kt)

@dataclass
class Word:
    text: str
    start: float
    end: float


def tokens_to_words(tokens, timestamps, durations, offset: float) -> list[Word]:
    """Teilwörter zu Wörtern; führendes Leerzeichen (oder „▁“) beginnt ein neues Wort."""
    out: list[Word] = []
    text, start, end = "", 0.0, 0.0

    def flush():
        t = text.strip()
        if t:
            out.append(Word(t, start, end))

    pending_space = False  # Parakeet: eigenes Leerzeichen-Token vor Ziffern („am“, „ “, „1“, „8“)
    for i, tok in enumerate(tokens):
        raw = tok.replace("▁", " ")
        if not raw:
            continue
        if not raw.strip():
            pending_space = True
            continue
        if i >= len(timestamps):
            continue
        ts = offset + float(timestamps[i])
        dur = float(durations[i]) if durations is not None and i < len(durations) and durations[i] > 0 else 0.08
        new_word = raw.startswith(" ") or pending_space or not text
        pending_space = False
        if new_word:
            flush()
            text, start = "", ts
        text += raw.lstrip() if new_word else raw
        end = ts + dur
    flush()
    return out


GAP_MIN, GAP_SPEECH, GAP_PAD = 1.0, 0.5, 0.3   # wie TokenAlign in der App
_SPEECH_RMS = 0.0079                           # -42 dBFS, wie AudioLevel.speechSeconds
_FRAME = 400


def speech_seconds(samples: np.ndarray, a: int, b: int) -> float:
    """Sekunden mit Sprache (25-ms-Rahmen über -42 dBFS) zwischen Index a und b."""
    seg = samples[max(0, a):min(b, len(samples))]
    n = len(seg) // _FRAME
    if n == 0:
        return 0.0
    rms = np.sqrt((seg[:n * _FRAME].astype(np.float64).reshape(n, _FRAME) ** 2).mean(axis=1))
    return float((rms > _SPEECH_RMS).sum()) * _FRAME / RATE


def silent_gaps(words: list[Word], start: float, end: float, min_gap: float = GAP_MIN) -> list[tuple[float, float]]:
    """Lücken ohne Wort ab min_gap s (auch am Anfang und Ende)."""
    out, prev = [], start
    for w in words:
        if w.start - prev >= min_gap:
            out.append((prev, w.start))
        prev = max(prev, w.end)
    if end - prev >= min_gap:
        out.append((prev, end))
    return out


def fill_gap(words: list[Word], gap: tuple[float, float], heard: list[Word]) -> list[Word]:
    """Nachträglich erkannte Wörter einer Lücke einfügen, am Rand doppelte weglassen (wie TokenAlign.fillGap)."""
    add = [w for w in heard if gap[0] <= (w.start + w.end) / 2 <= gap[1]]
    if not add:
        return words

    def key(w: Word) -> str:
        return "".join(c for c in w.text.lower() if c.isalnum())
    before = [key(w) for w in words if w.end <= gap[0] + 1e-3][-4:]
    after = [key(w) for w in words if w.start >= gap[1] - 1e-3][:4]
    for k in range(min(4, len(add), len(after)), 0, -1):
        if [key(w) for w in add[-k:]] == after[:k]:
            add = add[:-k]
            break
    for k in range(min(4, len(add), len(before)), 0, -1):
        if [key(w) for w in add[:k]] == before[-k:]:
            add = add[k:]
            break
    return sorted(words + add, key=lambda w: w.start)


def recognize_window(rec, piece: np.ndarray, offset: float) -> list[Word]:
    """Ein Fenster erkennen (schon verstärkt); wortlose Lücken mit Sprache einzeln nachprüfen, weil das Modell
    in langen Fenstern gelegentlich einen ganzen Satz auslässt (wie Transcriber.recognizeWindow)."""
    def decode(x: np.ndarray, off: float) -> list[Word]:
        st = rec.create_stream()
        st.accept_waveform(RATE, x)
        rec.decode_stream(st)
        r = st.result
        return tokens_to_words(list(r.tokens), list(r.timestamps), list(getattr(r, "durations", []) or []) or None, off)

    words = decode(piece, offset)
    for g0, g1 in silent_gaps(words, offset, offset + len(piece) / RATE):
        a, b = int((g0 - offset) * RATE), int((g1 - offset) * RATE)
        if speech_seconds(piece, a, b) < GAP_SPEECH:
            continue
        pa, pb = max(0, a - int(GAP_PAD * RATE)), min(len(piece), b + int(GAP_PAD * RATE))
        if pb - pa < RATE // 4:
            continue
        words = fill_gap(words, (g0, g1), decode(piece[pa:pb], offset + pa / RATE))
    return words


_ADDRESS = {"herr", "herrn", "frau"}


def _bare(t: str) -> str:
    return t.strip("".join(c for c in set(t) if not (c.isalnum() or c == "-")))


def unknown_addressed(words: list[Word], known: Callable[[str], bool]) -> list[int]:
    """Indizes der großgeschriebenen Wörter direkt nach „Herr“/„Frau“, die known nicht kennt (wie TokenAlign)."""
    out = []
    for i in range(len(words) - 1):
        b = _bare(words[i + 1].text)
        if (_bare(words[i].text).lower() in _ADDRESS and words[i].text[-1:].isalpha()
                and len(b) >= 2 and b[0].isupper() and not known(b)):
            out.append(i + 1)
    return out


def context_pieces(words: list[Word], idx: int, max_len: float = 12.0) -> list[tuple[float, float]]:
    """Ausschnitte zum Nachhören des Worts idx (wie TokenAlign.contextPieces)."""
    def ends(k: int) -> bool:
        return words[k].text[-1:] in ".?!"

    def s_start(k: int) -> int:
        while k > 0 and not ends(k - 1):
            k -= 1
        return k

    def s_end(k: int) -> int:
        while k < len(words) - 1 and not ends(k):
            k += 1
        return k
    s = s_start(max(0, idx - 1))
    e = s_end(idx)
    before = s_start(s - 1) if s > 0 else s
    after = s_end(e + 1) if e < len(words) - 1 else e
    t = words[idx]

    def piece(a: int, b: int) -> tuple[float, float]:
        return (max(0.0, words[a].start - GAP_PAD, t.start - max_len / 2), min(words[b].end + GAP_PAD, t.end + max_len / 2))
    out: list[tuple[float, float]] = []
    for p in (piece(s, after), piece(before, after), piece(before, e)):
        if p not in out:
            out.append(p)
    return out


def name_from_second_hearing(words: list[Word], idx: int, heard: list[Word],
                             resolve: Callable[[str], str | None]) -> list[Word] | None:
    """Hört der Ausschnitt an der Stelle idx „Herr/Frau <Name>“, ersetzt der Name das Wort (wie TokenAlign)."""
    t = words[idx]
    mid = (t.start + t.end) / 2
    for m in range(len(heard) - 1):
        if _bare(heard[m].text).lower() not in _ADDRESS:
            continue
        n = heard[m + 1]
        if abs((n.start + n.end) / 2 - mid) > 0.7:
            continue
        b = _bare(n.text)
        name = resolve(b)
        if not name:
            continue
        last = idx
        while last + 1 < len(words) and words[last + 1].start < n.end - 0.05:
            last += 1
        return words[:idx] + [Word(n.text.replace(b, name), t.start, max(words[last].end, n.end))] + words[last + 1:]
    return None


def hear_names_again(found: list[Word], names: list[str], recognize: Callable[[float, float], list[Word]],
                     tries: dict[str, int]) -> list[Word]:
    """Unbekannte Namen nach „Herr/Frau“ mit anderem Ausschnitt nachhören (wie Transcriber.hearNamesAgain)."""
    from .vocabulary import name_for
    if not names:
        return found
    out = found
    for idx in reversed(unknown_addressed(found, lambda w: name_for(w, names) is not None)):
        key = out[idx].text.lower()
        if tries.get(key, 0) >= 2:
            continue
        fixed = None
        for a, b in context_pieces(out, idx):
            fixed = name_from_second_hearing(out, idx, recognize(a, b), lambda w: name_for(w, names))
            if fixed is not None:
                break
        if fixed is not None:
            out = fixed
        else:
            tries[key] = tries.get(key, 0) + 1
    return out


def speaker_at(t: float, turns: list[Turn]) -> int:
    if not turns:
        return 0
    for x in turns:
        if x.start <= t <= x.end:
            return x.speaker
    return min(turns, key=lambda x: min(abs(t - x.start), abs(t - x.end))).speaker


def _join(ws: list[Word]) -> str:
    return re.sub(r" ([.,!?;:])", r"\1", " ".join(w.text for w in ws)).strip()


def words_to_segments(words: list[Word], turns: list[Turn], max_gap: float = 2.0,
                      renumber: bool = True, speakers: list[int] | None = None) -> list[Segment]:
    remap: dict[int, int] = {}
    out: list[Segment] = []
    cur: list[Word] = []
    cur_spk = -1

    def flush():
        if cur:
            sid = remap.setdefault(cur_spk, len(remap)) if renumber else cur_spk
            out.append(Segment(sid, cur[0].start, cur[-1].end, _join(cur)))

    for i, w in enumerate(words):
        spk = speakers[i] if speakers is not None else speaker_at((w.start + w.end) / 2, turns)
        last = cur[-1] if cur else None
        sentence_end = last is not None and last.text[-1] in ".?!"
        if last is not None and (spk != cur_spk or (w.start - last.end > max_gap and sentence_end)):
            # „Herr“/„Frau“ beendet keinen Beitrag: mit dem Namen in den nächsten (wie TokenAlign.segments)
            carry = cur.pop() if spk != cur_spk and len(cur) > 1 and last.text in ("Herr", "Herrn", "Frau") else None
            flush()
            cur = []
            if carry is not None:
                cur = [carry]
                cur_spk = spk
        if not cur:
            cur_spk = spk
        cur.append(w)
    flush()
    return _merge_tiny(out)


def _merge_tiny(segs: list[Segment]) -> list[Segment]:
    """Einzelne Wörter, die die Sprechererkennung einem anderen Sprecher zuschlägt, dem Umfeld zuordnen."""
    if len(segs) < 3:
        return segs
    out: list[Segment] = []
    i = 0
    while i < len(segs):
        s, prev = segs[i], (out[-1] if out else None)
        nxt = segs[i + 1] if i + 1 < len(segs) else None
        if (prev and nxt and len(s.text.split(" ")) <= 1 and prev.speaker_id == nxt.speaker_id
                and s.end - s.start < 1.0):
            out[-1] = Segment(prev.speaker_id, prev.start, nxt.end, prev.text + " " + s.text + " " + nxt.text)
            i += 2
            continue
        out.append(s)
        i += 1
    return out


def windows(total: float, quietest: Callable[[float, float], float], min_len: float = 15.0,
            max_len: float = 25.0) -> list[tuple[float, float]]:
    out, start = [], 0.0
    while total - start > max_len:
        cut = min(max(quietest(start + min_len, start + max_len), start + min_len), start + max_len)
        out.append((start, cut))
        start = cut
    if total - start > 0.05:
        out.append((start, total))
    return out


WINDOW_MAX = 25.0


def turn_windows(turns: list[tuple[float, float]], total: float, pad: float = 0.2, max_len: float = WINDOW_MAX,
                 quietest: Callable[[float, float], float] | None = None) -> list[tuple[float, float]]:
    """Fenster je Sprecherabschnitt wie TokenAlign.turnWindows (nicht deutsche Besprechungen): Rand [pad] s in die
    Pausen ohne Überlappung, Monologe in Stücke bis [max_len], mit [quietest] an der leisesten Stelle der letzten 10 s."""
    ts = sorted([t for t in turns if t[1] > t[0]], key=lambda t: t[0])
    out: list[tuple[float, float]] = []
    for i, (s0, e0) in enumerate(ts):
        prev_end = max(out[-1][1] if out else 0.0, ts[i - 1][1]) if i > 0 else 0.0
        nxt = ts[i + 1][0] if i + 1 < len(ts) else total
        s = max(s0 - pad, prev_end, 0.0)
        e = min(e0 + pad, max(e0, (e0 + nxt) / 2), total)
        if e - s <= 0.05:
            continue
        while e - s > max_len:
            cut = min(max(quietest(s + max_len - 10, s + max_len), s + max_len - 10), s + max_len) \
                if quietest else s + max_len
            out.append((s, cut))
            s = cut
        out.append((s, e))
    return out


def join_overlapping(turns: list[Turn], min_gap: float = 0.1) -> list[tuple[float, float]]:
    """Wie TokenAlign.joinOverlapping: Abschnitte ohne Pause dazwischen (Durcheinanderreden) in einem Fenster."""
    out: list[tuple[float, float]] = []
    for t in sorted(turns, key=lambda t: t.start):
        if out and t.start - out[-1][1] < min_gap:
            out[-1] = (out[-1][0], max(out[-1][1], t.end))
        else:
            out.append((t.start, t.end))
    return out


def parakeet_windows(samples: np.ndarray, chunks: list[Turn], language: str) -> list[tuple[float, float]]:
    """Erkennungsfenster wie Transcriber.transcribeParakeet: Deutsch feste Fenster 15–25 s, andere Sprachen
    (auch „automatisch“) je Sprecherabschnitt; nur Fenster mit Sprache."""
    total = len(samples) / RATE
    q = lambda a, b: _quietest(samples, a, b)  # noqa: E731
    if language != "de" and chunks:
        wins = turn_windows(join_overlapping(chunks), total, quietest=q)
    else:
        wins = windows(total, q)
    return [w for w in wins if not chunks or any(c.end > w[0] and c.start < w[1] for c in chunks)]


MERGE_ABOVE = 0.55   # wie TokenAlign.MERGE_ABOVE in der App


def refine_speakers(words: list[Word], turns: list[Turn], embed: Callable[[float, float], np.ndarray | None],
                    iters: int = 3, merge_above: float = MERGE_ABOVE, min_speakers: int = 0) -> list[int]:
    """Nachclustering wie in der App (TokenAlign.refineSpeakers): je Satz ein Stimm-Vektor, jeden Satz dem
    ähnlichsten Sprecher zuordnen, sehr ähnliche Stimmen zusammenlegen, dann erneut zuordnen."""
    spk = [speaker_at((w.start + w.end) / 2, turns) for w in words]
    sents: list[range] = []
    start = 0
    for i, w in enumerate(words):
        if i > start and (spk[i] != spk[i - 1] or w.start - words[i - 1].end > 0.5):
            sents.append(range(start, i))
            start = i
        if w.text[-1:] in ".?!":
            sents.append(range(start, i + 1))
            start = i + 1
    if start < len(words):
        sents.append(range(start, len(words)))
    sents = [r for r in sents if len(r)]
    lab = [spk[r[0]] for r in sents]
    if len(set(lab)) < 2:
        return spk
    embs: dict[int, tuple[np.ndarray, float]] = {}
    for j, r in enumerate(sents):
        a, b = words[r[0]].start, words[r[-1]].end
        if b - a < 1.0:
            continue
        v = embed(a, b)
        if v is None:
            continue
        v = np.asarray(v, dtype=np.float64)
        embs[j] = (v / max(1e-9, float(np.linalg.norm(v))), b - a)

    def centroids():
        cent: dict[int, np.ndarray] = {}
        dur: dict[int, float] = {}
        for j, (v, d) in embs.items():
            cent[lab[j]] = cent.get(lab[j], 0) + v * d
            dur[lab[j]] = dur.get(lab[j], 0.0) + d
        return {k: c / max(1e-9, float(np.linalg.norm(c))) for k, c in cent.items()}, dur

    def reassign():
        for _ in range(iters):
            cent, _ = centroids()
            if len(cent) < 2:
                break
            changed = False
            for j, (v, _) in embs.items():
                k = max(cent, key=lambda c: float(cent[c] @ v))
                if k != lab[j]:
                    lab[j] = k
                    changed = True
            if not changed:
                break

    # Erst zuordnen: Grenzfehler der Sprechererkennung verfälschen sonst die Mittelwerte kurzer Stimmen
    if merge_above > 0:
        reassign()
    while merge_above > 0:
        cent, dur = centroids()
        if len(cent) < 2 or len(cent) <= min_speakers:
            break
        keys = list(cent)
        best, pair = -2.0, None
        for i in range(len(keys)):
            for k in range(i + 1, len(keys)):
                d = float(cent[keys[i]] @ cent[keys[k]])
                if d > best:
                    best, pair = d, (keys[i], keys[k])
        if best < merge_above:
            break
        keep, gone = pair if dur[pair[0]] >= dur[pair[1]] else (pair[1], pair[0])
        lab[:] = [keep if x == gone else x for x in lab]
    reassign()
    out = list(spk)
    for j, r in enumerate(sents):
        for i in r:
            out[i] = lab[j]
    return out


def transcribe_parakeet(samples: np.ndarray, chunks: list[Turn],
                        on_progress: Callable[[int, int, list[Segment]], bool],
                        expected_speakers: int = 0, names: list[str] | None = None,
                        words_out: list[Word] | None = None, gain: float | None = None,
                        language: str = "de") -> list[Segment]:
    """Fenster bis 25 s am Stück erkennen, jedes Wort über seinen Zeitstempel dem Sprecher zuordnen.
    [words_out] erhält die Wörter mit Zeitstempeln (für den zweiten Fachbegriff-Durchgang).
    [gain]: feste Verstärkung statt Pegelangleich über die ganze Aufnahme (Spur mit langen stummen Stellen)."""
    import sherpa_onnx as so
    rec = so.OfflineRecognizer.from_transducer(
        encoder=str(catalog.path("parakeet-encoder.int8.onnx")),
        decoder=str(catalog.path("parakeet-decoder.int8.onnx")),
        joiner=str(catalog.path("parakeet-joiner.int8.onnx")),
        tokens=str(catalog.path("parakeet-tokens.txt")),
        num_threads=_threads(), decoding_method="greedy_search", model_type="nemo_transducer",
    )
    wins = parakeet_windows(samples, chunks, language)
    g = audio.gain(samples) if gain is None else gain  # Pegelangleich wie in der App (leise Aufnahmen)
    g = 1.0 if 0.9 <= g <= 1.1 else g
    words: list[Word] = words_out if words_out is not None else []
    segments: list[Segment] = []
    tries: dict[str, int] = {}

    def again(fa: float, fb: float) -> list[Word]:
        a = min(max(int(fa * RATE), 0), len(samples))
        b = min(max(int(fb * RATE), a), len(samples))
        piece = samples[a:b] if g == 1.0 else np.clip(samples[a:b] * g, -1, 1).astype(np.float32)
        return recognize_window(rec, piece, a / RATE) if b - a >= RATE // 4 else []

    for i, (wa, wb) in enumerate(wins):
        a = min(max(int(wa * RATE), 0), len(samples))
        b = min(max(int(wb * RATE), a), len(samples))
        if b - a >= RATE // 4:
            piece = samples[a:b] if g == 1.0 else np.clip(samples[a:b] * g, -1, 1).astype(np.float32)
            words += hear_names_again(recognize_window(rec, piece, wa), names or [], again, tries)
        segments = [Segment(x.speaker_id, x.start, x.end, clean(x.text))
                    for x in words_to_segments(words, chunks, renumber=False)]
        segments = [x for x in segments if x.text]
        if not on_progress(i + 1, len(wins), segments):
            return segments
    # Nachclustering wie in der App: jeder Satz zum ähnlichsten Sprecher, gleiche Stimmen zusammen
    if words and len({c.speaker for c in chunks}) >= 2:
        try:
            ext = so.SpeakerEmbeddingExtractor(so.SpeakerEmbeddingExtractorConfig(
                model=str(catalog.path(catalog.EMBEDDING)), num_threads=_threads()))

            def embed(fa: float, fb: float):
                a = min(max(int(fa * RATE), 0), len(samples))
                b = min(max(int(fb * RATE), a), len(samples))
                if b - a < RATE:
                    return None
                piece = samples[a:b] if g == 1.0 else np.clip(samples[a:b] * g, -1, 1).astype(np.float32)
                st = ext.create_stream()
                st.accept_waveform(RATE, piece)
                st.input_finished()
                return np.array(ext.compute(st)) if ext.is_ready(st) else None

            spk = refine_speakers(words, chunks, embed, min_speakers=expected_speakers)
            segments = [Segment(x.speaker_id, x.start, x.end, clean(x.text))
                        for x in words_to_segments(words, chunks, renumber=False, speakers=spk)]
            segments = [x for x in segments if x.text]
        except Exception as e:  # wie die App: ohne Nachclustering weitermachen
            import logging
            logging.getLogger(__name__).warning("Nachclustering übersprungen: %s", e)
    return segments


def transcribe(samples: np.ndarray, chunks: list[Turn], whisper_prefix: str, language: str,
               on_progress: Callable[[int, int, list[Segment]], bool],
               expected_speakers: int = 0, names: list[str] | None = None,
               words_out: list[Word] | None = None, gain: float | None = None) -> list[Segment]:
    if whisper_prefix == "parakeet":
        return transcribe_parakeet(samples, chunks, on_progress, expected_speakers, names, words_out,
                                   gain=gain, language=language)
    rec = Recognizer(whisper_prefix, language)
    segments: list[Segment] = []
    for i, c in enumerate(chunks):
        a = min(max(int(c.start * RATE), 0), len(samples))
        b = min(max(int(c.end * RATE), a), len(samples))
        if b - a >= RATE // 4:
            text = clean(rec.text(samples[a:b]))
            if text and not is_hallucination(text, b - a):
                last = segments[-1] if segments else None
                if last and last.speaker_id == c.speaker and c.start - last.end < 0.3:
                    last.end, last.text = c.end, last.text + " " + text
                else:
                    segments.append(Segment(c.speaker, c.start, c.end, text))
        if not on_progress(i + 1, len(chunks), segments):
            break
    return segments


# Whisper-Halluzinationen bei Stille/Rauschen (P2026-12-32). Zwei Arten:
# - eindeutige Floskeln (als Teilstück, nur bei kurzem Abschnitt): kommen in echten Besprechungen nicht vor
# - einzelne Wörter (Sendernamen, „Musik“, „Copyright“) nur als GANZES Wort und nur, wenn der Abschnitt sonst
#   (fast) nichts enthält. Vorher flogen „Herr Gerhard ist krank.“ (ard), „Musiktherapie“ oder
#   „Das Copyright der Fotos …“ ganz aus dem Transkript. Gleiche Regel in TextCleanup (Kotlin) und Align (Swift).
_HALLUCINATIONS = ["vielen dank fürs zuschauen", "vielen dank für's zuschauen", "danke fürs zuschauen",
                   "amara.org", "untertitel im auftrag", "untertitel der amara",
                   "untertitelung im auftrag", "abonniert den kanal", "kanal abonnieren",
                   "♪",
                   # Untertitel-Floskeln anderer Sprachen (wie TextCleanup in der App)
                   "altyazı", "abone ol", "субтитры", "продолжение следует", "дякую за перегляд",
                   "napisy stworzone", "napisy wykonane", "اشتركوا في القناة", "ترجمة نانسي"]
_HALLU_WORDS = {"untertitel", "untertitelung", "musik", "copyright", "ard", "zdf", "wdr", "swr", "ndr", "mdr", "rbb"}
# Nur am Anfang eines kurzen Abschnitts (≤ 6 Wörter): „Untertitel von Stephanie Geiges“ ja, „Die Untertitelung des
# Videos übernimmt Frau Kern.“ nein (P2026-12-54)
_HALLU_START = ("untertitel von ", "untertitelung des ", "untertitelung von ")
_HALLU_FILL = _HALLU_WORDS | {"bis", "zum", "nächsten", "mal", "im", "auftrag", "des", "der", "und", "von",
                              "vielen", "dank", "danke"}


def _words(t: str) -> list[str]:
    return "".join(c if c.isalnum() else " " for c in t).split()


def clean(raw: str) -> str:
    t = re.sub(r"\s+", " ", raw)
    t = re.sub(r"\[.*?]|\(.*?(Musik|Applaus|Lachen).*?\)", "", t, flags=re.IGNORECASE)
    return t.strip()


def is_hallucination(text: str, n_samples: int) -> bool:
    t = text.lower()
    seconds = n_samples / RATE
    if any(h in t for h in _HALLUCINATIONS) and (len(t) < 80 or seconds < 4):
        return True
    words = [w for w in t.split(" ") if w.strip()]
    if t.strip().startswith(_HALLU_START) and len(words) <= 6:
        return True
    toks = _words(t)
    # nur wenn sonst nichts im Abschnitt steht: „Musik machen.“ oder „Copyright klären.“ bleiben (P2026-12-54)
    if any(w in _HALLU_WORDS for w in toks) or "bis zum nächsten mal" in t:
        rest = [w for w in toks if w not in _HALLU_FILL and not w.isdigit()]
        if not rest:
            return True
    return len(words) >= 8 and len(set(words)) <= 2
