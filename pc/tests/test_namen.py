"""Einheitliche Namen (namen.py) und Sprecher zusammenlegen (sprecher.py): Gleichheit mit der App
(namen_paritaet.json, pc/tools/make_namen_golden.py) und Verhalten."""
import json
import sys
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pc"))
sys.path.insert(0, str(ROOT / "pc" / "tools"))

from pkpc import namen as N, sprecher as S  # noqa: E402
from pkpc.model import Summary, TaskItem, Topic  # noqa: E402

GOLDEN = json.loads((ROOT / "app/src/test/resources/namen_paritaet.json").read_text("utf-8"))


def test_golden_aktuell():
    import make_namen_golden
    assert make_namen_golden.golden() == json.loads(json.dumps(make_namen_golden.golden())) == GOLDEN


def test_vereinheitlichen_ohne_liste():
    texts = ["Frau Haller hat Fieber.", "Frau Haller trinkt wenig.", "Wir sprechen Frau Maller morgen."]
    out, mp = N.unify(texts)
    assert mp == {"Maller": "Haller"}
    assert out[2] == "Wir sprechen Frau Haller morgen."


def test_zwei_personen_bleiben_getrennt():
    # verschiedene Anrede und gleich häufige Schreibweisen: nichts zusammenlegen
    assert N.canon_map(["Herr Meier kommt.", "Frau Mayer geht.", "Herr Meier bleibt."]) == {}
    assert N.canon_map(["Herr Kunze sagt ja.", "Herr Kunz sagt nein."]) == {}


def test_verbreitete_schreibweise_nicht_ueberstimmt():
    # Meier ist selbst ein verbreiteter Nachname: die Mehrheit für Meyer entscheidet nicht
    assert N.canon_map(["Frau Meyer kommt.", "Frau Meyer bleibt.", "Frau Meyer geht.", "Frau Meier ruft an."]) == {}
    assert N.canon_map(["Frau Schmidt kommt.", "Frau Schmidt bleibt.", "Frau Schmitt ruft."]) == {}
    # bekannte Namen (Teilnehmerliste, gelernt) entscheiden doch
    assert N.canon_map(["Frau Meyer kommt.", "Frau Meier ruft an."], ["Meier"]) == {"Meyer": "Meier"}
    # knappe Mehrheit (3:2) reicht nicht, deutliche (2:1) schon
    assert N.canon_map(["Frau Hallerr a.", "Frau Haller b.", "Frau Haller c.", "Frau Hallerr d.", "Frau Haller e."]) == {}
    assert N.canon_map(["Frau Hallerr a.", "Frau Haller b.", "Frau Haller c."]) == {"Hallerr": "Haller"}


def test_gelernter_name_gleich_klingend():
    assert N.canon_map(["Frau Schmitt kommt."], ["Schmidt"]) == {"Schmitt": "Schmidt"}
    assert N.canon_map(["Frau Schmit kommt."], ["Schmidt", "Schmitt"]) == {}    # zwei Möglichkeiten: nichts


def test_protokoll_namen_korrigiert_und_erfundene_offen():
    summ = Summary(overview="Frau Maller wird mobilisiert.", topics=[Topic("Frau Maller", ["Herr Krauss prüft."])])
    tasks = [TaskItem("Matratze bestellen", "Frau Maller"), TaskItem("Anrufen", "Frau Zimmermann"),
             TaskItem("Plan", "Person 2"), TaskItem("Bericht", "Hausarzt")]
    texts = ["Frau Haller liegt in Zimmer 12. Herr Kraus, bitte prüfen."]
    s2, t2, sens, n = N.fix_protocol(summ, tasks, texts, [], ["Person 1", "Person 2"], ["Frau Maller"])
    assert s2.overview == "Frau Haller wird mobilisiert."
    assert s2.topics[0].title == "Frau Haller" and s2.topics[0].points == ["Herr Kraus prüft."]
    assert [t.owner for t in t2] == ["Frau Haller", "offen", "Person 2", "Hausarzt"]
    assert sens == ["Frau Haller"] and n >= 4


def test_hall_schaetzung_trennt_trocken_und_hallig():
    rng = np.random.default_rng(1)
    sr = 16000
    sig = np.zeros(sr * 12, dtype=np.float32)
    for k in range(24):                       # Silben mit Pausen
        a = k * sr // 2
        sig[a:a + sr // 5] = rng.standard_normal(sr // 5) * 0.3
    t = np.arange(int(0.9 * sr)) / sr
    ir = rng.standard_normal(len(t)) * 10 ** (-3 * t / 0.9)
    ir[0] = 1.0
    n = len(sig) + len(ir)
    wet = np.fft.irfft(np.fft.rfft(sig, n) * np.fft.rfft(ir / np.sqrt(np.sum(ir ** 2)), n), n)[: len(sig)]
    wet = wet.astype(np.float32)
    noise = rng.standard_normal(len(sig)).astype(np.float32) * 1e-4
    rt_dry, _ = S.hall(sig + noise)
    rt_wet, k = S.hall(wet + noise)
    assert rt_dry < 0.4 < 0.6 < rt_wet
    assert S.strength(rt_wet, k) > 0.4


def test_zusammenlegen_nie_unter_vorgabe_und_ohne_fehler_bei_fehlenden_vektoren():
    turns = [(0.0, 5.0, 0), (5.0, 10.0, 1), (10.0, 10.5, 2)]
    out, mp = S.consolidate(turns, lambda a, b: None, 1.0)
    assert out == turns and mp == {}
    v = [1.0, 0.0, 0.0]
    out, mp = S.consolidate(turns, lambda a, b: v, 1.0, min_speakers=2)
    assert len({k for *_, k in out}) == 2
