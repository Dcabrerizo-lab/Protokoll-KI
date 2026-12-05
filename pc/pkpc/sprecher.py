"""Zu viele Sprecher in halligen Räumen: Nachhall schätzen und Sprecher gezielt zusammenlegen
(wie engine/SpeakerMerge.kt in der App; Prüfung über app/src/test/resources/namen_paritaet.json).

Hall verschmiert die Stimme; die Sprechererkennung teilt dann eine Person auf zwei oder mehr Sprecher auf
(Testbesprechung „Leitungsrunde“ mit Raumhall: 7–10 statt 5 Sprecher, Fernmikrofon+Hall+Lärm: 7 statt 3).
Globale Clusterschwellen (0,7/0,8) brachten früher keinen gleichbleibenden Gewinn, darum gezielt:

1. Nachhall ([hall]): Abklingflanken nach Sprachende im 10-ms-Energieverlauf. Die steilsten Flanken
   (5-%-Quantil der Steigung über 100 ms) begrenzt der Raum: Nachhallzeit ≈ 60 dB / Steigung. Trockene
   Aufnahmen ergeben 0,25–0,4 s, Hall 0,5–1,0 s (geschätzt gegen synthetische Räume mit RT60 0,5–1,3 s).
   Daraus die Hallstärke h = 0 (bis 0,45 s) … 1 (ab 0,8 s); unter 200 Flanken gilt h = 0.
2. Zusammenlegen ([consolidate]) nach der Sprechererkennung: Sprecher, deren Stimm-Mittelwerte sich ähnlicher
   sind als 0,80 − 0,25·h (Kosinus, Stimm-Vektoren der Sprechererkennung), werden eins – trocken also nur fast
   gleiche Stimmen, mit viel Hall auch entferntere. Dazu Kleinstsprecher (weniger als 3 % der Redezeit und
   höchstens 15 s) zum ähnlichsten Sprecher, wenn die Ähnlichkeit mindestens 0,45 ist.
Messung (scripts/bench/asr_diar_bench.py --consolidate, 33 Szenarien inkl. Hall-Varianten und Vergleichstest):
Abweichung der Sprecherzahl 0,33 → 0,12, exakt 26 → 29 von 33, DER 6,7 → 5,6 %, kein Szenario schlechter.
"""
from __future__ import annotations

import math
from typing import Callable, Sequence

RATE = 16000
FRAME = 320           # 20 ms
HOP = 160             # 10 ms
WIN = 10              # 100 ms Steigungsfenster
QUANTIL = 0.05
MIN_FLANKEN = 200
HALL_AB = 0.45        # Nachhallschätzung (s), ab der die Schwelle sinkt
HALL_BREITE = 0.35    # … bis h = 1 bei 0,8 s
SCHWELLE = 0.80       # Kosinus-Schwelle trocken
SCHWELLE_HALL = 0.25  # Absenkung bei h = 1
KLEIN_ANTEIL = 0.03
KLEIN_MAX = 15.0
KLEIN_AEHNLICH = 0.45
MIN_EMB_SEC = 1.0     # kürzere Abschnitte ergeben keinen verlässlichen Stimm-Vektor
MAX_EMB_SEC = 20.0    # je Sprecher höchstens so viel Audio (die längsten Abschnitte) für den Mittelwert


def percentile(sorted_vals: Sequence[float], q: float) -> float:
    """Quantil wie numpy (linear zwischen den Nachbarn) auf einer sortierten Liste."""
    n = len(sorted_vals)
    if n == 0:
        return 0.0
    pos = (n - 1) * q
    lo = int(math.floor(pos))
    hi = min(lo + 1, n - 1)
    return sorted_vals[lo] + (sorted_vals[hi] - sorted_vals[lo]) * (pos - lo)


def frame_energies(samples) -> list[float]:
    """Energie (dB) je 20-ms-Rahmen im 10-ms-Raster nach einfachem Hochpass (Differenz benachbarter Werte)."""
    n = (len(samples) - FRAME) // HOP
    out: list[float] = []
    if n <= 0:
        return out
    try:
        import numpy as np
        x = np.asarray(samples, dtype=np.float64)
        d = np.diff(x, prepend=0.0)
        sq = d * d
        c = np.concatenate([[0.0], np.cumsum(sq)])
        starts = np.arange(n) * HOP
        e = (c[starts + FRAME] - c[starts]) / FRAME
        return [10.0 * math.log10(v + 1e-10) for v in e.tolist()]
    except ImportError:  # pragma: no cover  (nur ohne numpy)
        prev = 0.0
        d = []
        for v in samples:
            d.append(float(v) - prev)
            prev = float(v)
        for i in range(n):
            s = sum(v * v for v in d[i * HOP:i * HOP + FRAME])
            out.append(10.0 * math.log10(s / FRAME + 1e-10))
        return out


def hall_from_energies(e: list[float]) -> tuple[float, int]:
    """(Nachhallschätzung in s, Zahl der Flanken) aus dem Energieverlauf; (0, k) bei zu wenig Daten."""
    n = len(e)
    if n < 100:
        return 0.0, 0
    s = sorted(e)
    top = percentile(s, 0.95)
    floor = percentile(s, 0.05)
    t = [(i - (WIN - 1) / 2.0) * HOP / RATE for i in range(WIN)]
    tt = sum(v * v for v in t)
    slopes: list[float] = []
    for i in range(n - WIN):
        if e[i] < top - 20 or e[i + WIN - 1] < floor + 6:
            continue
        mean = sum(e[i:i + WIN]) / WIN
        sl = sum(t[k] * (e[i + k] - mean) for k in range(WIN)) / tt
        if sl < 0:
            slopes.append(sl)
    if len(slopes) < 20:
        return 0.0, len(slopes)
    slopes.sort()
    q = percentile(slopes, QUANTIL)
    return (-60.0 / q if q < 0 else 0.0), len(slopes)


def hall(samples) -> tuple[float, int]:
    return hall_from_energies(frame_energies(samples))


def strength(rt: float, flanks: int) -> float:
    """Hallstärke 0 … 1 aus der Nachhallschätzung."""
    if flanks < MIN_FLANKEN:
        return 0.0
    return min(1.0, max(0.0, (rt - HALL_AB) / HALL_BREITE))


def _norm(v: Sequence[float]) -> list[float]:
    n = math.sqrt(sum(float(x) * float(x) for x in v))
    return [float(x) / n for x in v] if n > 1e-9 else [0.0 for _ in v]


def _dot(a: Sequence[float], b: Sequence[float]) -> float:
    return sum(x * y for x, y in zip(a, b))


def pick(turns: Sequence[tuple[float, float, int]]) -> list[int]:
    """Indizes der Abschnitte, deren Stimm-Vektor gebraucht wird: je Sprecher die längsten ab 1 s, zusammen
    höchstens MAX_EMB_SEC (begrenzt die Rechenzeit bei langen Aufnahmen)."""
    by: dict[int, list[int]] = {}
    for i, (s, e, k) in enumerate(turns):
        if e - s >= MIN_EMB_SEC:
            by.setdefault(k, []).append(i)
    out: list[int] = []
    for k, idx in by.items():
        idx.sort(key=lambda i: (-(turns[i][1] - turns[i][0]), i))
        tot = 0.0
        for i in idx:
            if tot >= MAX_EMB_SEC:
                break
            out.append(i)
            tot += turns[i][1] - turns[i][0]
    return sorted(out)


def merge_plan(turns: Sequence[tuple[float, float, int]], embs: dict[int, Sequence[float]], h: float,
               min_speakers: int = 0) -> dict[int, int]:
    """Sprecher → Ziel-Sprecher. [embs]: Stimm-Vektor je Abschnittsindex (aus [pick])."""
    lab = [k for _, _, k in turns]
    talk_all: dict[int, float] = {}
    for s, e, k in turns:
        talk_all[k] = talk_all.get(k, 0.0) + (e - s)
    total = sum(talk_all.values())
    unit = {i: _norm(v) for i, v in embs.items()}
    mapping: dict[int, int] = {}

    def target(k: int) -> int:
        while k in mapping:
            k = mapping[k]
        return k

    while True:
        cent: dict[int, list[float]] = {}
        talk: dict[int, float] = {}
        for i, (s, e, k0) in enumerate(turns):
            k = target(k0)
            talk[k] = talk.get(k, 0.0) + (e - s)
            if i in unit:
                w = e - s
                c = cent.setdefault(k, [0.0] * len(unit[i]))
                for j, x in enumerate(unit[i]):
                    c[j] += x * w
        keys = [k for k in sorted(talk) if k in cent]
        if len(keys) < 2 or len(talk) <= max(1, min_speakers):
            break
        unitc = {k: _norm(cent[k]) for k in keys}
        best, pair = -2.0, None
        for a in range(len(keys)):
            for b in range(a + 1, len(keys)):
                sim = _dot(unitc[keys[a]], unitc[keys[b]])
                if sim > best + 1e-12:
                    best, pair = sim, (keys[a], keys[b])
        if best >= SCHWELLE - SCHWELLE_HALL * h:
            a, b = pair
            keep, gone = (a, b) if talk[a] >= talk[b] else (b, a)
        else:
            limit = min(KLEIN_MAX, KLEIN_ANTEIL * total)
            small = [k for k in keys if talk[k] < limit]
            if not small:
                break
            gone = min(small, key=lambda k: (talk[k], k))
            others = [k for k in keys if k != gone]
            keep = max(others, key=lambda k: (_dot(unitc[k], unitc[gone]), -k))
            if _dot(unitc[keep], unitc[gone]) < KLEIN_AEHNLICH:
                break
        mapping[gone] = keep
    del lab
    return {k: target(k) for k in talk_all if target(k) != k}


def apply(turns: Sequence[tuple[float, float, int]], mapping: dict[int, int]) -> list[tuple[float, float, int]]:
    """Sprecher umbenennen und nach erstem Auftreten neu nummerieren (0, 1, 2 …)."""
    remap: dict[int, int] = {}
    out = []
    for s, e, k in turns:
        k2 = mapping.get(k, k)
        out.append((s, e, remap.setdefault(k2, len(remap))))
    return out


def consolidate(turns: Sequence[tuple[float, float, int]], embed: Callable[[float, float], Sequence[float] | None],
                h: float, min_speakers: int = 0) -> tuple[list[tuple[float, float, int]], dict[int, int]]:
    """Abschnitte (Start, Ende, Sprecher) mit zusammengelegten Sprechern und die Zuordnung."""
    if len({k for _, _, k in turns}) < 2:
        return list(turns), {}
    embs: dict[int, Sequence[float]] = {}
    for i in pick(turns):
        v = embed(turns[i][0], turns[i][1])
        if v is not None and len(v):
            embs[i] = v
    mapping = merge_plan(turns, embs, h, min_speakers)
    return (apply(turns, mapping) if mapping else list(turns)), mapping


def golden_cases() -> dict:
    """Fälle für die Paritätsprüfung mit der App (pc/tools/make_namen_golden.py)."""
    import random
    rnd = random.Random(7)

    def vec(base: list[float], noise: float) -> list[float]:
        return [round(b + rnd.uniform(-noise, noise), 4) for b in base]

    dims = 8
    voices = [[round(rnd.uniform(-1, 1), 4) for _ in range(dims)] for _ in range(4)]
    cases = []
    # A: Sprecher 0 aufgeteilt in 0 und 2 (ähnliche Vektoren), 1 eigenständig, 3 Kleinstsprecher nahe 1
    turnsA = [(0.0, 6.0, 0), (6.5, 12.0, 1), (12.5, 20.0, 2), (20.5, 21.3, 3), (21.5, 30.0, 0), (30.5, 40.0, 1),
              (40.2, 41.5, 3), (42.0, 50.0, 2)]
    embA = {0: vec(voices[0], 0.25), 1: vec(voices[1], 0.1), 2: vec(voices[0], 0.35), 4: vec(voices[0], 0.2),
            5: vec(voices[1], 0.1), 6: vec(voices[1], 0.5), 7: vec(voices[0], 0.3)}
    turnsB = [(0.0, 10.0, 0), (10.0, 20.0, 1), (20.0, 30.0, 2), (30.0, 40.0, 3)]
    embB = {i: vec(voices[i], 0.05) for i in range(4)}
    # C: zwei Hälften derselben Stimme, mäßig ähnlich – nur mit Hall zusammengelegt
    turnsC = [(0.0, 10.0, 0), (10.5, 20.0, 1), (20.5, 30.0, 0), (30.5, 40.0, 1)]
    embC = {0: vec(voices[2], 0.05), 1: [round(a + b, 4) for a, b in zip(vec(voices[2], 0.05), [1.6, -1.5, 1.5, -1.4, 1.5, -1.6, 1.4, -1.5])],
            2: vec(voices[2], 0.05), 3: [round(a + b, 4) for a, b in zip(vec(voices[2], 0.05), [1.6, -1.5, 1.5, -1.4, 1.5, -1.6, 1.4, -1.5])]}
    for name, turns, embs in (("A", turnsA, embA), ("B", turnsB, embB), ("C", turnsC, embC)):
        for h in (0.0, 0.5, 1.0):
            for mn in (0, 3):
                plan = merge_plan(turns, embs, h, mn)
                cases.append({"name": name, "turns": [list(t) for t in turns],
                              "embs": {str(k): v for k, v in embs.items()}, "h": h, "minSpeakers": mn,
                              "plan": {str(k): v for k, v in sorted(plan.items())},
                              "out": [list(t) for t in apply(turns, plan)]})
    # Nachhall: künstlicher Energieverlauf (Silben mit steilen bzw. flachen Flanken)
    energy = []
    for rt in (0.3, 0.9):
        e = []
        for syl in range(60):
            e += [-80.0] * 5 + [-20.0 + (syl % 3)] * 8
            slope = -60.0 / rt * HOP / RATE
            v = -20.0
            while v > -78.0:
                v += slope
                e.append(round(v, 3))
        rt_est, k = hall_from_energies(e)
        energy.append({"energies": e, "rt": rt_est, "flanks": k, "h": strength(rt_est, k)})
    pick_turns = [(0.0, 0.5, 0), (1.0, 40.0, 0), (41.0, 70.0, 0), (71.0, 75.0, 0), (76.0, 78.0, 1)]
    return {"merge": cases, "hall": energy, "pick": {"turns": [list(t) for t in pick_turns], "out": pick(pick_turns)}}
