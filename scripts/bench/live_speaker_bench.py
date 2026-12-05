#!/usr/bin/env python3
"""Live-Sprecher (Sprecherzuordnung schon während der Aufnahme) gegen Wahrheit und Endergebnis.

Bildet die App nach (engine/LiveSpeakers.kt, LiveTranscriber):
  * Live-Fenster 15–25 s wie TokenAlign.windows (Wörter aus der Parakeet-Erkennung, --asr-cache)
  * je Fenster Sätze (Satzzeichen oder Pause > 0,5 s), je Satz ab 1 s ein Stimm-Vektor mit dem
    Stimmprofil-Modell (wespeaker resnet34), Zuordnung online: Stimmprofile als feste Sprecher,
    sonst laufende Sprecher („Person N“), sonst neuer Sprecher; ähnliche Sprecher werden zusammengelegt.
  * kurze Sätze erben den Sprecher des Nachbarsatzes.

Endergebnis wie die Verarbeitung nach „Fertig“ (Transcriber.kt): Diarisierung (pyannote + CAM++ 0,6, Versatz 0,2),
planChunks, Wortzuordnung, Nachclustering auf Satzebene (Zusammenlegen ab 0,55), Stimmprofile je Sprecher
(VoiceMath.assign: 0,62, Abstand 0,05, bis 30 s aus den längsten Beiträgen).

Stimmprofile: je Stimme aus einem ANDEREN Szenario eingelernt (20 s der sauberen Basisaufnahme, wie
„Stimme einlernen“). Stimmen ohne zweites Szenario (abgeleitete Stress-Stimmen, Glados) bleiben unbekannt.

Kennzahlen (Anteil der Sprechzeit = Summe der Wortdauern):
  wahr      Live-Name stimmt mit dem echten Sprecher (Profilsprecher: Name; unbekannte: beste 1:1-Zuordnung
            der Live-Sprecher „Person N“ zu echten Sprechern)
  =Ende     Live-Anzeige gleich der Anzeige nach „Fertig“ (Name bzw. „Person N“ wörtlich)
  =Ende*    wie =Ende, aber „Person N“ nach bester 1:1-Zuordnung (Nummern dürfen abweichen)
  Ende wahr dasselbe wie „wahr“ für das Endergebnis (Obergrenze zum Vergleich)

Messung 03.12. (18 Szenarien: 9 normale, 9 Stress; nach Dauer gewichtet; normal / Stress in Klammern):
  ohne Stimmprofile  Live richtig 94,4 % (96,9 / 91,1), Endergebnis 97,3 % (99,3 / 94,8);
                     Live = Ende wörtlich 87,1 % (93,7 / 78,4), nach Zuordnung 94,0 % (96,4 / 91,0)
  mit Stimmprofilen  Live = Ende wörtlich 84,6 % (88,2 / 79,8), nach Zuordnung 89,3 % (90,9 / 87,1);
                     Name richtig Live 67,8 % (81,1 / 50,6), Endergebnis 64,4 % (77,3 / 47,6); falscher Name live 2,3 %
  Ziel ≥ 95 % (mit Stimmprofilen) nicht erreicht → in der App nur „experimentell“, standardmäßig aus.
  Abweichungen vor allem: Endergebnis erkennt Profile bei Lärm/Hall/leiser Aufnahme nicht (Live teils schon),
  Durcheinanderreden, kurze Sprecher (< 5 s). Verworfen: Satz-Vektoren mit dem Stimmprofil-Modell (ohne Profile
  nur 48–69 %, auch mit Mittelwert-Verschiebung 73 %), Profil schon je Satz (mit Profilen 74 %).
  Rechenzeit (Host, 1 Kern): Satz-Vektoren 0,013 CPU-s je Audiosekunde, Parakeet 0,155 (2 Kerne: 0,234).

Aufruf: python3 live_speaker_bench.py --models <dir> --asr-cache asr.json <Szenario-Ordner>...
  <models>/emb/wespeaker_en_voxceleb_resnet34_LM.onnx, <models>/emb/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx,
  <models>/sherpa-onnx-pyannote-segmentation-3-0/model.onnx (wie asr_diar_bench.py)
"""
import argparse
import glob
import json
import os
import sys
import time

import numpy as np
import sherpa_onnx
import soundfile as sf
from scipy.optimize import linear_sum_assignment

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import asr_diar_bench as b  # noqa: E402

SR = 16000
VOICE = "emb/wespeaker_en_voxceleb_resnet34_LM.onnx"
DIAR = "emb/3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"

# ------------------------------------------------------------------ Parameter wie LiveSpeakers.kt
P = dict(
    min_emb=1.0,        # Satz kürzer: kein Stimm-Vektor, erbt den Nachbarn
    assign=0.40,        # Mindestähnlichkeit zu einem laufenden Sprecher
    merge=0.60,         # Sprecher zusammenlegen ab dieser Ähnlichkeit der Mittelwerte
    hybrid=1.0,         # 1 (App): Profile je Sprecher über dessen Audio (Stimmprofil-Modell, Regel wie nach „Fertig“)
    name_min=3.0,       # … ab so viel Sprechzeit (s)
    name_grow=1.5,      # … neu prüfen, wenn die Sprechzeit um diesen Faktor gewachsen ist
    name_thr=0.62,      # VoiceMath.THRESHOLD
    name_margin=0.05,   # VoiceMath.MARGIN
    # Versuche (hybrid=0): Profil schon je Satz, Satz-Vektoren mit dem Stimmprofil-Modell (--sent-emb)
    profile=0.45,       # Mindestähnlichkeit zu einem Stimmprofil (Satz)
    margin=0.05,        # Abstand Profil zu zweitbestem Profil
    prof_merge=0.55,    # laufender Sprecher wird Profil, wenn sein Mittelwert so ähnlich ist (ab 4 s)
    prof_weight=8.0,    # Gewicht des Profils im Mittelwert (Sekunden)
    center=0.0,         # 1: Vektoren um den Mittelwert aller bisherigen Sätze der Aufnahme verschieben
    center_min=6.0,     # … erst ab so vielen Sätzen
    center_prof=1.0,    # Profile ebenfalls verschieben
)


def unit(v):
    v = np.asarray(v, dtype=np.float64)
    return v / max(1e-9, np.linalg.norm(v))


class Embedder:
    def __init__(self, path, threads=2):
        self.ext = sherpa_onnx.SpeakerEmbeddingExtractor(
            sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=path, num_threads=threads))
        self.seconds = 0.0
        self.audio = 0.0

    def __call__(self, x):
        t0 = time.perf_counter()
        st = self.ext.create_stream()
        st.accept_waveform(SR, x)
        st.input_finished()
        v = np.array(self.ext.compute(st))
        self.seconds += time.perf_counter() - t0
        self.audio += len(x) / SR
        return v


def sentences(words):
    """Wie LiveSpeakers.sentences: Satzzeichen am Wortende oder Pause > 0,5 s."""
    out, cur = [], []
    for i, (w, s, e) in enumerate(words):
        if cur and s - words[cur[-1]][2] > 0.5:
            out.append(cur)
            cur = []
        cur.append(i)
        if w[-1:] in ".?!":
            out.append(cur)
            cur = []
    if cur:
        out.append(cur)
    return out


# ------------------------------------------------------------------ Online-Zuordnung (Spiegel von LiveSpeakers.kt)
class Live:
    def __init__(self, profiles, p):
        self.p = p
        self.profiles = profiles            # [(name, unit-vec)]
        self.cl = []                        # dict(sum, dur, profile, alias)
        self.sent = []                      # (word indices, cluster)
        self.msum = None                    # Summe der Satzvektoren (Dauer-gewichtet) für den Mittelwert
        self.mdur = 0.0
        self.n = 0
        self.voice_of = None                # Stimmprofil-Vektor aus Abschnitten [(von, bis)] (hybrid)

    def proj(self, v):
        """Vergleichsraum: Einheitsvektor, mit center um den Mittelwert der Aufnahme verschoben."""
        if self.p["center"] and self.n >= self.p["center_min"]:
            return unit(np.asarray(v) - self.msum / self.mdur)
        return unit(v)

    def pv(self, i):
        v = self.profiles[i][1]
        return self.proj(v) if self.p["center_prof"] else unit(v)

    def find(self, c):
        while self.cl[c]["alias"] is not None:
            c = self.cl[c]["alias"]
        return c

    def cent(self, c):
        k = self.cl[c]
        v = k["sum"].copy()
        d = k["dur"]
        if k["profile"] is not None and not self.p["hybrid"]:
            v = v + unit(self.profiles[k["profile"]][1]) * self.p["prof_weight"]
            d += self.p["prof_weight"]
        return self.proj(v / d)

    def live(self):
        return [i for i, k in enumerate(self.cl) if k["alias"] is None]

    def new(self, e, d, prof=None, span=None):
        self.cl.append(dict(sum=e * d, dur=d, profile=prof, alias=None, first=len(self.cl),
                            spans=[span] if span else [], vdur=0.0, vemb=None))
        return len(self.cl) - 1

    def assign(self, raw, d, span=None):
        p = self.p
        e = self.proj(raw)
        # Stimmprofil: sicher erkannt (Schwelle + Abstand zum zweitbesten)
        if self.profiles and not p["hybrid"]:
            sc = sorted(((float(self.pv(i) @ e), i) for i in range(len(self.profiles))), reverse=True)
            best, bi = sc[0]
            second = sc[1][0] if len(sc) > 1 else -1
            if best >= p["profile"] and best - second >= p["margin"]:
                for c in self.live():
                    if self.cl[c]["profile"] == bi:
                        self.add(c, raw, d)
                        return c
                return self.new(raw, d, bi)
        cs = self.live()
        if cs:
            sims = [(float(self.cent(c) @ e), c) for c in cs]
            s, c = max(sims)
            if s >= p["assign"]:
                self.add(c, raw, d, span)
                return c
        return self.new(raw, d, None, span)

    def add(self, c, e, d, span=None):
        self.cl[c]["sum"] = self.cl[c]["sum"] + e * d
        self.cl[c]["dur"] += d
        if span:
            self.cl[c]["spans"].append(span)

    def name_clusters(self):
        """hybrid: je Sprecher ab name_min s ein Stimmprofil-Vektor aus bis zu 20 s seiner längsten Sätze,
        Zuordnung wie VoiceMath.assign (Schwelle, Abstand, jedes Profil höchstens einmal)."""
        p = self.p
        embs = {}
        for c in self.live():
            k = self.cl[c]
            if k["dur"] < p["name_min"]:
                continue
            if k["vemb"] is None or k["dur"] >= k["vdur"] * p["name_grow"]:
                spans = sorted(k["spans"], key=lambda q: q[0] - q[1])
                take, tot = [], 0.0
                for a, e in spans:
                    if tot >= 20:
                        break
                    take.append((a, min(e, a + 20 - tot)))
                    tot += take[-1][1] - a
                v = self.voice_of(take)
                k["vemb"] = unit(v) if v is not None else None
                k["vdur"] = k["dur"]
            if k["vemb"] is not None:
                embs[c] = k["vemb"]
        cands = []
        for c, v in embs.items():
            sc = sorted(((float(v @ unit(pv)), i) for i, (_, pv) in enumerate(self.profiles)), reverse=True)
            best, bi = sc[0]
            second = sc[1][0] if len(sc) > 1 else -1
            if best >= p["name_thr"] and best - second >= p["name_margin"]:
                cands.append((best, c, bi))
        res, used = {}, set()
        for _, c, bi in sorted(cands, reverse=True):
            if c in res or bi in used:
                continue
            res[c] = bi
            used.add(bi)
        for c in self.live():
            self.cl[c]["profile"] = res.get(c)

    def tidy(self):
        p = self.p
        # laufender Sprecher ohne Profil, der einem Profil gleicht: wird dieses Profil
        if self.profiles and not p["hybrid"]:
            for c in self.live():
                k = self.cl[c]
                if k["alias"] is not None or k["profile"] is not None or k["dur"] < 4.0:
                    continue
                v = self.proj(k["sum"] / k["dur"])
                sc = sorted(((float(self.pv(i) @ v), i) for i in range(len(self.profiles))), reverse=True)
                best, bi = sc[0]
                second = sc[1][0] if len(sc) > 1 else -1
                if best >= p["prof_merge"] and best - second >= p["margin"]:
                    owner = [o for o in self.live() if self.cl[o]["profile"] == bi]
                    if owner:
                        self.merge(owner[0], c)
                    else:
                        k["profile"] = bi
        while True:
            cs = self.live()
            best, pair = -2, None
            for i in range(len(cs)):
                for j in range(i + 1, len(cs)):
                    a, bb = self.cl[cs[i]], self.cl[cs[j]]
                    if a["profile"] is not None and bb["profile"] is not None:
                        continue
                    s = float(self.cent(cs[i]) @ self.cent(cs[j]))
                    if s > best:
                        best, pair = s, (cs[i], cs[j])
            if pair is None or best < p["merge"]:
                break
            a, bb = pair
            keep, gone = (a, bb)
            if self.cl[bb]["profile"] is not None or (self.cl[a]["profile"] is None and self.cl[bb]["dur"] > self.cl[a]["dur"]):
                keep, gone = bb, a
            self.merge(keep, gone)
        if self.profiles and p["hybrid"]:
            self.name_clusters()

    def merge(self, keep, gone):
        self.cl[keep]["sum"] = self.cl[keep]["sum"] + self.cl[gone]["sum"]
        self.cl[keep]["dur"] += self.cl[gone]["dur"]
        self.cl[keep]["spans"] += self.cl[gone]["spans"]
        self.cl[keep]["vemb"] = None
        self.cl[gone]["alias"] = keep

    def window(self, words, idx, emb_of):
        """Ein Live-Fenster: Wortindizes [idx] der Aufnahme."""
        ws = [words[i] for i in idx]
        sents = sentences(ws)
        labels = [None] * len(sents)
        vecs = {}
        for j, s in enumerate(sents):
            a, e = ws[s[0]][1], ws[s[-1]][2]
            if e - a < self.p["min_emb"]:
                continue
            v = emb_of(a, e)
            if v is not None:
                vecs[j] = (unit(v), e - a)
        # Mittelwert der Aufnahme nachführen (vor der Zuordnung, mit den Sätzen dieses Fensters)
        for v, d in vecs.values():
            self.msum = v * d if self.msum is None else self.msum + v * d
            self.mdur += d
            self.n += 1
        for j, (v, d) in vecs.items():
            labels[j] = self.assign(v, d, (ws[sents[j][0]][1], ws[sents[j][-1]][2]))
        # kurze Sätze: vorigen Satz erben, sonst nächsten, sonst letzten Sprecher
        prev = self.sent[-1][1] if self.sent else None
        for j in range(len(sents)):
            if labels[j] is None:
                nxt = next((labels[k] for k in range(j + 1, len(sents)) if labels[k] is not None), None)
                labels[j] = prev if prev is not None else nxt
            prev = labels[j] if labels[j] is not None else prev
        for j, s in enumerate(sents):
            self.sent.append(([idx[k] for k in s], labels[j]))
        self.tidy()

    def names(self, n_words):
        """Anzeige je Wort wie die App: Profilname oder „Person N“ (N nach erstem Auftreten)."""
        order = {}
        out = [None] * n_words
        for idx, c in self.sent:
            if c is None:
                continue
            c = self.find(c)
            if c not in order:
                order[c] = len(order)
            k = self.cl[c]
            lab = self.profiles[k["profile"]][0] if k["profile"] is not None else f"Person {order[c] + 1}"
            for i in idx:
                out[i] = lab
        return out


# ------------------------------------------------------------------ Endergebnis wie nach „Fertig“
def final_labels(x, words, models, profiles, threads):
    turns, _ = b.diarize(models, f"{models}/{DIAR}", 0.6, x, threads, seg="model.onnx@0.2")
    chunks = b.plan_chunks(turns)
    remap = {}
    chunks = [(s, e, remap.setdefault(k, len(remap))) for s, e, k in chunks]
    spk = b.assign_words(words, chunks)
    if len(set(spk)) >= 2:
        os.environ["PK_MERGE"] = "0.55"
        spk = b.refine_sentences(x, words, spk, f"{models}/{DIAR}", threads)
    names = {}
    if profiles and chunks:
        emb = Embedder(f"{models}/{VOICE}", threads)
        per = {}
        for s, e, k in chunks:
            per.setdefault(k, []).append((s, e))
        sp = {}
        for k, spans in per.items():
            spans = sorted(spans, key=lambda q: q[0] - q[1])
            clip, tot = [], 0
            for s, e in spans:
                a, z = int(s * SR), int(e * SR)
                take = min(z - a, 30 * SR - tot)
                if take <= 0:
                    break
                clip.append(x[a:a + take])
                tot += take
            if tot >= 2 * SR:
                sp[k] = unit(emb(np.concatenate(clip)))
        cands = []
        for k, v in sp.items():
            sc = sorted(((float(v @ pv), n) for n, pv in profiles), reverse=True)
            if sc[0][0] >= 0.62 and sc[0][0] - (sc[1][0] if len(sc) > 1 else -1) >= 0.05:
                cands.append((sc[0][0], k, sc[0][1]))
        used = set()
        for s, k, n in sorted(cands, reverse=True):
            if k in names or n in used:
                continue
            names[k] = n
            used.add(n)
    return [names.get(k, f"Person {k + 1}") for k in spk]


# ------------------------------------------------------------------ Kennzahlen
def truth(words, ref):
    return [b.ref_speakers_at((s + e) / 2, ref)[0] for _, s, e in words]


def mapped_share(labels, target, dur, fixed):
    """Anteil Sprechzeit mit label == target; Labels in [fixed] zählen wörtlich, übrige („Person N“) werden 1:1
    bestmöglich auf die übrigen Zielwerte abgebildet."""
    free_l = sorted({l for l in labels if l is not None and l not in fixed})
    free_t = sorted({t for t in target if t not in fixed})
    mapping = {}
    if free_l and free_t:
        m = np.zeros((len(free_l), len(free_t)))
        for l, t, d in zip(labels, target, dur):
            if l in free_l and t in free_t:
                m[free_l.index(l), free_t.index(t)] += d
        ri, ci = linear_sum_assignment(-m)
        mapping = {free_l[i]: free_t[j] for i, j in zip(ri, ci)}
    ok = sum(d for l, t, d in zip(labels, target, dur) if (l in fixed and l == t) or mapping.get(l) == t)
    return ok / max(1e-9, sum(dur))


FAMILY = {"drei_personen_laerm": "drei_personen", "drei_personen_leise": "drei_personen",
          "stress_hall": "drei_personen", "stress_fern_hall_laerm": "drei_personen",
          "stress_fernmikrofon": "vereinssitzung", "stress_cafe": "fallbesprechung", "stress_strasse": "uebergabe"}


def family(n):
    """Szenarien mit demselben Dialog (akustische Varianten) – Stimmprofile nie aus derselben Familie."""
    return FAMILY.get(n, n)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("dirs", nargs="+")
    ap.add_argument("--models", required=True)
    ap.add_argument("--asr-cache", required=True)
    ap.add_argument("--cache", default="", help="Zwischenspeicher für Stimm-Vektoren und Endergebnis (npz/json)")
    ap.add_argument("--threads", type=int, default=2)
    ap.add_argument("--set", action="append", default=[], help="Parameter überschreiben: name=wert")
    ap.add_argument("--json", default="")
    ap.add_argument("--sent-emb", default=DIAR, help="Modell für die Satz-Vektoren (App: CAM++; Versuch: " + VOICE + ")")
    ap.add_argument("--grid", default="", help="Raster: name=w1,w2;name2=… (nur Zusammenfassung je Kombination)")
    a = ap.parse_args()
    p = dict(P)
    for kv in a.set:
        k, v = kv.split("=")
        p[k] = float(v)
    asr = json.load(open(a.asr_cache))
    files = {}
    for d in a.dirs:
        for f in sorted(glob.glob(f"{d}/*.json")):
            n = os.path.basename(f)[:-5]
            if n in asr and os.path.exists(f[:-5] + ".wav"):
                files.setdefault(n, f[:-5])
    metas = {n: json.load(open(f + ".json")) for n, f in files.items()}
    cache = {}
    if a.cache and os.path.exists(a.cache):
        cache = json.load(open(a.cache))
    emb = Embedder(f"{a.models}/{VOICE}", a.threads)
    semb = emb if a.sent_emb == VOICE else Embedder(f"{a.models}/{a.sent_emb}", a.threads)

    # Stimmprofile: je Stimme aus einem anderen, sauberen Szenario
    base = [n for n in files if not n.startswith("stress_") and not n.endswith(("_laerm", "_leise"))]
    def enroll(voice, fam):
        key = f"enroll:{voice}:{fam}"
        if key in cache:
            return np.array(cache[key]) if cache[key] else None
        for n in sorted(base, key=lambda q: -sum(r["end"] - r["start"] for r in metas[q]["ref"] if r["spk"] == voice)):
            if family(n) == fam:
                continue
            turns = [r for r in metas[n]["ref"] if r["spk"] == voice]
            if sum(r["end"] - r["start"] for r in turns) < 12:
                continue
            x, _ = sf.read(files[n] + ".wav", dtype="float32")
            clip = np.concatenate([x[int(r["start"] * SR):int(r["end"] * SR)] for r in turns])[:20 * SR]
            v = unit(emb(clip))
            cache[key] = v.tolist()
            return v
        cache[key] = None
        return None

    # Vorbereiten: Wörter, Wahrheit, Profile, Fenster, Endergebnis (zwischengespeichert)
    scen = []
    for n, f in files.items():
        meta = metas[n]
        ref = meta["ref"]
        words = [tuple(w) for w in asr[n]["words"]]
        if not ref or not words:
            continue
        x, _ = sf.read(f + ".wav", dtype="float32")
        xn = b.normalize(x)
        tr = truth(words, ref)
        voices = sorted(set(tr))
        prof_all = [(v, enroll(v, family(n))) for v in voices]
        prof_all = [(v, e) for v, e in prof_all if e is not None]
        ecache = cache.setdefault(f"emb:{n}" if a.sent_emb == VOICE else f"emb:{a.sent_emb}:{n}", {})

        def emb_of(s, e, ecache=ecache, xn=xn):
            k = f"{s:.3f}-{e:.3f}"
            if k not in ecache:
                ecache[k] = semb(xn[int(s * SR):int(e * SR)]).tolist()
            return np.array(ecache[k])

        vcache = cache.setdefault(f"voice:{n}", {})

        def voice_of(spans, vcache=vcache, x=x):
            k = ";".join(f"{a_:.3f}-{e_:.3f}" for a_, e_ in spans)
            if k not in vcache:
                clip = np.concatenate([x[int(a_ * SR):int(e_ * SR)] for a_, e_ in spans]) if spans else np.zeros(0)
                vcache[k] = emb(clip).tolist() if len(clip) >= 2 * SR else None
            return None if vcache[k] is None else np.array(vcache[k])

        wins = [[i for i, (_, s, e) in enumerate(words) if wa <= (s + e) / 2 < wb] for wa, wb in b.windows(x)]
        fins = {}
        for mode, profs in (("ohne", []), ("mit", prof_all)):
            fk = f"final:{n}:{mode}"
            if fk not in cache:
                cache[fk] = final_labels(x, words, a.models, profs, a.threads)
            fins[mode] = cache[fk]
        scen.append(dict(name=n, dur=len(x) / SR, words=words, tr=tr, voices=voices, profs=prof_all,
                         wins=[w for w in wins if w], emb_of=emb_of, voice_of=voice_of, fin=fins))
        if a.cache:
            json.dump(cache, open(a.cache, "w"))

    def evaluate(p, verbose):
        rows = []
        for sc in scen:
            words, tr = sc["words"], sc["tr"]
            dur = [e - s for _, s, e in words]
            res = {"name": sc["name"], "dur": sc["dur"], "speakers": len(sc["voices"]), "enrolled": len(sc["profs"])}
            for mode, profs in (("ohne", []), ("mit", sc["profs"] if a.sent_emb == VOICE or p["hybrid"] else [])):
                fin = sc["fin"][mode]
                lv = Live(profs, p)
                lv.voice_of = sc["voice_of"]
                now = [None] * len(words)      # was direkt nach dem jeweiligen Fenster angezeigt wurde
                for idx in sc["wins"]:
                    lv.window(words, idx, sc["emb_of"])
                    cur = lv.names(len(words))
                    for i in idx:
                        now[i] = cur[i]
                live = lv.names(len(words))
                names = {v for v, _ in profs}
                res[f"{mode}_wahr"] = mapped_share(live, tr, dur, names)
                res[f"{mode}_ende_wahr"] = mapped_share(fin, tr, dur, names)
                res[f"{mode}_gleich"] = sum(d for l, q, d in zip(live, fin, dur) if l == q) / sum(dur)
                res[f"{mode}_gleich_map"] = mapped_share(live, fin, dur, names)
                res[f"{mode}_falsch"] = sum(d for l, t, d in zip(live, tr, dur) if l in names and l != t) / sum(dur)
                res[f"{mode}_sofort_gleich"] = sum(d for l, q, d in zip(now, fin, dur) if l == q) / sum(dur)
                res[f"{mode}_sofort_wahr"] = mapped_share(now, tr, dur, names)
                res[f"{mode}_n_live"] = len({l for l in live if l})
                res[f"{mode}_n_ende"] = len(set(fin))
            rows.append(res)
            if verbose:
                print(f"{sc['name']:24s} {res['speakers']}/{res['enrolled']}  ohne: wahr {100*res['ohne_wahr']:5.1f}"
                      f" =Ende* {100*res['ohne_gleich_map']:5.1f} (Ende wahr {100*res['ohne_ende_wahr']:5.1f},"
                      f" Spk {res['ohne_n_live']}/{res['ohne_n_ende']})  mit: wahr {100*res['mit_wahr']:5.1f}"
                      f" falsch {100*res['mit_falsch']:4.1f} =Ende {100*res['mit_gleich']:5.1f}"
                      f" =Ende* {100*res['mit_gleich_map']:5.1f} (Ende wahr {100*res['mit_ende_wahr']:5.1f})", flush=True)
        return rows

    def wavg(rows, key, sel=lambda r: True):
        rs = [r for r in rows if sel(r)]
        return 100 * sum(r[key] * r["dur"] for r in rs) / max(1e-9, sum(r["dur"] for r in rs))

    groups = [("alle", lambda r: True), ("normal", lambda r: not r["name"].startswith("stress_")),
              ("Stress", lambda r: r["name"].startswith("stress_"))]
    cols = ["ohne_wahr", "ohne_gleich", "ohne_gleich_map", "ohne_sofort_gleich", "ohne_ende_wahr",
            "mit_wahr", "mit_falsch", "mit_gleich", "mit_gleich_map", "mit_sofort_gleich", "mit_sofort_wahr", "mit_ende_wahr"]
    head = ("ohne: wahr =Ende =Ende* sofort=Ende Ende-wahr | mit: wahr falsch =Ende =Ende* sofort=Ende sofort-wahr"
            " Ende-wahr")

    if a.grid:
        axes = []
        for part in a.grid.split(";"):
            k, vs = part.split("=")
            axes.append([(k.strip(), float(v)) for v in vs.split(",")])
        import itertools
        out = []
        for combo in itertools.product(*axes):
            q = dict(p)
            q.update(dict(combo))
            rows = evaluate(q, False)
            m = {g: [wavg(rows, c, sel) for c in cols] for g, sel in groups}
            out.append((combo, m))
            print(" ".join(f"{k}={v}" for k, v in combo), "|", " ".join(f"{v:5.1f}" for v in m["alle"]),
                  "| normal", " ".join(f"{v:5.1f}" for v in m["normal"]), flush=True)
        print("Spalten:", head)
        return

    t0 = time.perf_counter()
    rows = evaluate(p, True)
    t_live = time.perf_counter() - t0
    print(f"\nParameter: {p}")
    print(f"Gruppe   | {head}")
    for g, sel in groups:
        print(f"{g:8s} | " + "  ".join(f"{wavg(rows, c, sel):5.1f}" for c in cols))
    print(f"Stimm-Vektoren: {emb.audio:.0f} s Audio in {emb.seconds:.1f} s ({a.threads} Threads), Zuordnung {t_live:.1f} s")
    if a.json:
        json.dump({"params": p, "rows": rows}, open(a.json, "w"), indent=1)

if __name__ == "__main__":
    main()
