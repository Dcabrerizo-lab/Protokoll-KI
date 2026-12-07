"""Zweiter Fachbegriff-Durchgang (nur PC): Kandidaten, Schwelle, Auswahlregel, VAD und Ablauf mit
gemocktem Whisper. Der echte Durchgang läuft in test_fach_echt.py (CI, mit Modell)."""
import numpy as np
import pytest

from pkpc import branchen, catalog
from pkpc import fach_zweitdurchgang as fz
from pkpc import vocabulary as v
from pkpc.model import Segment
from pkpc.transcribe import Word

SOZIAL = branchen.terms("SOZIAL", list(branchen.UNTERBEREICHE))
RECHT = branchen.terms("RECHT", list(branchen.UNTERBEREICHE))


# ------------------------------------------------------------------ Kandidaten und Schwelle

def test_prompt_aus_kandidaten_des_parakeet_satzes():
    p = fz.prompt("Die Schulbegleitung wird über die Eingliederungs hilfe beantragt.", SOZIAL)
    terms = p.rstrip(".").split(", ")
    assert p.endswith(".") and 3 <= len(terms) <= fz.PROMPT_TOP
    assert "Schulbegleitung" in terms[:3] and "Eingliederungshilfe" in terms[:3]
    assert len(p) <= fz.PROMPT_ZEICHEN + 1
    assert fz.prompt("", SOZIAL) == ""


def test_kandidaten_finden_verhoertes_und_richtiges():
    c = dict((t, s) for t, s, _ in fz.kandidaten("Die Hilfe Plan Konferenz ist morgen.", SOZIAL, top=12))
    assert c["Hilfeplankonferenz"] >= 0.9
    c = dict((t, s) for t, s, _ in fz.kandidaten("Er bekommt Pflegegrad drei.", SOZIAL))
    assert c["Pflegegrad"] == pytest.approx(1.0)


def test_offene_stellen_nur_ueber_schwelle_und_nicht_schon_richtig():
    # Begriff steht genau so da: keine offene Stelle für ihn
    assert all(t != "Pflegegrad" for t, _, _ in fz.offene_stellen("Er bekommt jetzt Pflegegrad drei.", SOZIAL))
    assert fz.offene_stellen("Wir treffen uns morgen um zehn Uhr im Büro.", SOZIAL) == []
    assert fz.offene_stellen("", SOZIAL) == [] and fz.offene_stellen("Hilfeplan Konferenz", []) == []
    # Fallberatung ähnelt Pflegeberatung (0,83): offen bei 0,72, nicht bei strengerer Schwelle
    text = "Die Fallberatung ist am Freitag."
    open72 = fz.offene_stellen(text, SOZIAL)
    assert open72 and all(s >= fz.SCHWELLE for _, s, _ in open72)
    assert fz.offene_stellen(text, SOZIAL, schwelle=0.9) == []
    assert fz.SCHWELLE == 0.72


def test_gefunden_wie_messung():
    assert fz.gefunden("Besondere Wohnform", "in der besonderen Wohnform leben")
    assert not fz.gefunden("Besondere Wohnform", "in der besonderen Wohnformen")
    assert fz.gefunden("Hilfeplangespräch", "das hilfeplangespräch")     # Großschreibung am Anfang egal
    assert not fz.gefunden("Hilfeplan", "Hilfeplankonferenz")
    assert fz.treffer("Jobcenter und Pflegegrad", SOZIAL) == 2


# ------------------------------------------------------------------ Auswahlregel

def test_whisper_gewinnt_nur_mit_mehr_exakten_begriffen():
    p = "Der Antrag beim Job Zentrum läuft."
    w = "Der Antrag beim Jobcenter läuft."
    assert fz.waehle(p, w, SOZIAL) == (w, True)
    assert fz.waehle(w, p, SOZIAL) == (w, False)              # weniger Begriffe: Parakeet bleibt
    assert fz.waehle(p, "Der Antrag beim Job Center läuft.", SOZIAL) == (p, False)   # gleich viele
    assert fz.waehle(p, "", SOZIAL) == (p, False)


def test_gleichstand_nur_bei_erweitertem_begriff():
    pflege = branchen.terms("PFLEGE", list(branchen.UNTERBEREICHE))
    p = "Im Lagerungsplan steht wegen Dekubitus Risiko alles."
    w = "Im Lagerungsplan steht wegen Dekubitusrisiko alles."
    assert fz.treffer(p, pflege) == fz.treffer(w, pflege)
    assert fz.waehle(p, w, pflege) == (w, True)              # Dekubitus → Dekubitusrisiko
    # Gleichstand mit verlorenem Begriff: Parakeet bleibt
    p2 = "Im Lagerungsplan steht wegen Dekubitus alles."
    w2 = "Im Lagerplan steht wegen Dekubitusrisiko alles."
    assert fz.waehle(p2, w2, pflege) == (p2, False)


def test_zuschneiden_entfernt_mitgehoertes_vom_nachbarsatz():
    vor, nach = "Das ist gut.", "Wir achten auf die Hygiene."
    assert fz.zuschneiden("ist gut. Herr Engel hat einen Dauerkatheter, wir achten", vor, nach) == \
        "Herr Engel hat einen Dauerkatheter."
    # falsch erkannter Begriff am Satzende bleibt (kein Wort des Nachbarsatzes)
    assert fz.zuschneiden("Herr Engel hat einen Dauerkatheter.", vor, nach) == "Herr Engel hat einen Dauerkatheter."
    assert fz.zuschneiden("Wir achten", "", nach) == "Wir achten"          # nie alles wegschneiden


def test_aufteilen_ordnet_whisper_den_saetzen_zu():
    saetze = ["Der Kreatinien ist erhöht.", "Wir kontrollieren das Blutbit in zwei Wochen."]
    w = "Ihr Kreatinin ist erhöht, wir kontrollieren das Blutbild in zwei Wochen."
    assert fz.aufteilen(w, saetze) == ["Ihr Kreatinin ist erhöht", "wir kontrollieren das Blutbild in zwei Wochen."]
    assert fz.aufteilen("Nur ein Satz.", ["Ein Satz."]) == ["Nur ein Satz."]
    assert fz.aufteilen("", saetze) == ["", ""]


def test_abschnitte_fassen_saetze_ohne_pause_zusammen():
    S = fz.Satz
    sl = [S(0, 0.0, 3.0, "a."), S(0, 3.2, 6.0, "b."), S(1, 6.3, 9.0, "c."), S(1, 12.0, 14.0, "d."),
          S(1, 14.1, 30.0, "e.")]
    assert fz.abschnitte(sl, [False, True, False, False, False]) == [[0, 1, 2]]
    assert fz.abschnitte(sl, [False, False, False, True, True]) == [[3], [4]]   # Pause bzw. zu lang
    assert fz.abschnitte(sl, [False] * 5) == []


def test_whisper_text_verwirft_halluzinationen_und_falsche_laengen():
    p = "Der Antrag beim Jobzentrum läuft noch."
    assert fz._whisper_text("Untertitel im Auftrag des ZDF", 16000 * 3, p) == ""
    assert fz._whisper_text("Kostens, " * 30, 16000 * 3, p) == ""
    assert fz._whisper_text("Jobcenter", 16000 * 3, "Der Antrag beim Jobzentrum läuft noch, sagt sie heute.") == ""
    assert fz._whisper_text(" Der Antrag beim Jobcenter läuft noch.", 16000 * 3, p) == "Der Antrag beim Jobcenter läuft noch."


# ------------------------------------------------------------------ Energie und VAD

def _speech_like(sec=2.0, amp=0.1):
    t = np.arange(int(sec * 16000)) / 16000
    return (amp * np.sin(2 * np.pi * 220 * t) * (0.6 + 0.4 * np.sin(2 * np.pi * 3 * t))).astype(np.float32)


def test_stille_und_leises_rauschen_gehen_nicht_an_whisper():
    assert not fz.ist_sprache(np.zeros(16000 * 3, np.float32), None)
    rng = np.random.default_rng(1)
    assert not fz.ist_sprache((rng.standard_normal(16000 * 3) * 1e-4).astype(np.float32), None)
    assert not fz.ist_sprache(_speech_like(0.1), None)                # zu kurz
    assert fz.ist_sprache(_speech_like(), None)                       # laut genug, ohne VAD
    assert not fz.ist_sprache(_speech_like(), lambda x: 0.05)         # VAD: kaum Sprache
    assert fz.ist_sprache(_speech_like(), lambda x: 0.8)

    def kaputt(x):
        raise RuntimeError("VAD defekt")
    assert fz.ist_sprache(_speech_like(), kaputt)                     # dann nur Energieprüfung


# ------------------------------------------------------------------ Ablauf mit gemocktem Whisper

class FakeWhisper:
    def __init__(self, answers):
        self.answers = answers
        self.calls = []

    def transcribe(self, x, prompt=""):
        self.calls.append((len(x) / 16000, prompt))
        return self.answers.pop(0) if self.answers else ""


def _words(text, start, step=0.4):
    out = []
    for i, w in enumerate(text.split()):
        out.append(Word(w, start + i * step, start + i * step + 0.3))
    return out


def _setup():
    s1 = "Der Antrag beim Job Zentrum läuft noch."          # offene Stelle (Jobcenter)
    s2 = "Wir treffen uns morgen um zehn Uhr im Büro."       # keine
    s3 = "Das klären wir später."
    w1, w2 = _words(s1, 1.0), _words(s2, 5.0)
    w3 = _words(s3, 12.0)
    words = w1 + w2 + w3
    segs = [Segment(0, w1[0].start, w2[-1].end, v.correct(s1 + " " + s2, [], SOZIAL)),
            Segment(1, w3[0].start, w3[-1].end, s3)]
    samples = _speech_like(16.0)
    return words, segs, samples, (s1, s2, s3)


def test_saetze_aus_woertern_und_beitraegen():
    words, segs, _, (s1, s2, s3) = _setup()
    sl = fz.saetze(words, segs)
    assert [(x.seg, x.text) for x in sl] == [(0, s1), (0, s2), (1, s3)]
    assert sl[0].start == pytest.approx(1.0) and sl[1].start == pytest.approx(5.0)


def test_nur_saetze_mit_offenen_kandidaten_gehen_an_whisper():
    words, segs, samples, (s1, s2, s3) = _setup()
    fake = FakeWhisper(["Der Antrag beim Jobcenter läuft noch."])
    res = fz.pruefe(samples, words, segs, SOZIAL, [], fake, vad=lambda x: 0.9)
    assert len(fake.calls) == 1
    dur, prompt = fake.calls[0]
    assert "Jobcenter" in prompt
    sent = words[6].end - words[0].start
    assert dur == pytest.approx(sent + fz.RAND_VOR + fz.RAND_NACH, abs=0.01)   # Satz mit Rand
    assert res.segments[0].text == "Der Antrag beim Jobcenter läuft noch. " + v.correct(s2, [], SOZIAL)
    assert res.segments[1] is segs[1]                                  # unberührter Beitrag bleibt gleich
    assert (res.saetze, res.geprueft, res.verbessert, res.uebersprungen) == (3, 1, 1, 0)
    assert res.info()["verbessert"] == 1 and res.sekunden >= 0


def test_whisper_ohne_mehr_begriffe_aendert_nichts():
    words, segs, samples, _ = _setup()
    fake = FakeWhisper(["Der Antrag beim Job-Zentrum läuft noch."])
    res = fz.pruefe(samples, words, segs, SOZIAL, [], fake, vad=lambda x: 0.9)
    assert len(fake.calls) == 1 and res.verbessert == 0
    assert [g.text for g in res.segments] == [g.text for g in segs]


def test_stille_ausschnitt_wird_uebersprungen():
    words, segs, _, _ = _setup()
    fake = FakeWhisper(["Der Antrag beim Jobcenter läuft noch."])
    res = fz.pruefe(np.zeros(16000 * 16, np.float32), words, segs, SOZIAL, [], fake, vad=None)
    assert fake.calls == [] and res.uebersprungen == 1 and res.segments == segs


def test_ohne_arbeitsfeld_oder_ohne_woerter_nichts_zu_tun():
    words, segs, samples, _ = _setup()
    fake = FakeWhisper([])
    assert fz.pruefe(samples, words, segs, [], [], fake).segments == segs
    assert fz.pruefe(samples, [], segs, SOZIAL, [], fake).segments == segs
    assert fake.calls == []


def test_abbruch_ueber_fortschritt():
    words, segs, samples, _ = _setup()
    seen = []
    fake = FakeWhisper(["Der Antrag beim Jobcenter läuft noch."])
    fz.pruefe(samples, words, segs, SOZIAL, [], fake, vad=lambda x: 0.9,
              on_progress=lambda d, t: (seen.append((d, t)), False)[1])
    assert seen == [(0, 1)] and fake.calls == []


def test_fehler_im_whisper_behaelt_parakeet():
    words, segs, samples, _ = _setup()

    class Boom:
        def transcribe(self, x, prompt=""):
            raise RuntimeError("kaputt")
    res = fz.pruefe(samples, words, segs, SOZIAL, [], Boom(), vad=lambda x: 0.9)
    assert res.segments == segs and res.geprueft == 1 and res.verbessert == 0


def test_whisper_darf_keinen_parakeet_begriff_verlieren():
    pflege = branchen.terms("PFLEGE", list(branchen.UNTERBEREICHE))
    p = "Die Wurm-Bereichleitung bespricht die Kontrakturenprophylaxe und die Thromboseprophylaxe."
    # Whisper schreibt die Prompt-Liste ab: mehr Begriffe, aber zwei richtige verloren
    w = "Die Wohnbereichsleitung, Sturzprophylaxe, Dekubitusprophylaxe."
    assert fz.treffer(w, pflege) > fz.treffer(p, pflege)
    assert fz.waehle(p, w, pflege) == (p, False)
    w2 = "Die Wohnbereichsleitung bespricht die Kontrakturenprophylaxe und die Thromboseprophylaxe."
    assert fz.waehle(p, w2, pflege) == (w2, True)


# ------------------------------------------------------------------ Akustische Nachprüfung

def test_stellen_varianten_und_entscheidung_wie_die_app():
    text = "Der Antrag beim Job Zentrum läuft noch."
    st = fz.stellen(text, SOZIAL)
    assert any(t == "Jobcenter" for g in st for t, _ in g.vorschlaege)
    assert all(len(g.vorschlaege) <= 3 for g in st)
    vs = fz.varianten(text, st)
    assert vs and all(st[gi].vorschlaege[ci][1] >= fz.NACH_SCHWELLE for gi, ci, _ in vs)
    i = next(k for k, (gi, ci, _) in enumerate(vs) if st[gi].vorschlaege[ci][0] == "Jobcenter")
    assert vs[i][2] == "Der Antrag beim Jobcenter läuft noch."
    scores = [-5.0] * len(vs)
    assert fz.entscheide(-3.0, vs, scores) == {}                       # Original wahrscheinlicher
    scores[i] = -2.0
    assert fz.entscheide(-3.0, vs, scores) == {vs[i][0]: vs[i][1]}
    assert fz.einsetzen(text, st, fz.entscheide(-3.0, vs, scores)) == vs[i][2]
    assert fz.stellen("Er bekommt jetzt Pflegegrad drei.", SOZIAL) == [] or all(
        t != "Pflegegrad" for g in fz.stellen("Er bekommt jetzt Pflegegrad drei.", SOZIAL) for t, _ in g.vorschlaege)
    assert fz.stellen("", SOZIAL) == [] and fz.stellen(text, []) == []


def test_stellen_gleich_der_app_golden():
    """Gleiche Golden-Datei wie FachStellenTest.kt (app/src/test/resources/fach_handy/stellen.json)."""
    import json
    from pathlib import Path
    f = Path(__file__).resolve().parents[2] / "app/src/test/resources/fach_handy/stellen.json"
    cases = json.loads(f.read_text("utf-8"))
    assert len(cases) >= 250
    for c in cases:
        dom = branchen.terms(c["branche"], list(branchen.UNTERBEREICHE))
        got = [(g.start, g.end, g.window, [[t, s] for t, s in g.vorschlaege]) for g in fz.stellen(c["text"], dom)]
        exp = [(g["start"], g["end"], g["win"], g["cands"]) for g in c["groups"]]
        assert got == exp, c["text"]


class ScoringWhisper(FakeWhisper):
    """Whisper-Attrappe mit Bewertung: Texte mit dem Begriff „gut“ sind wahrscheinlicher."""

    def __init__(self, answers, gut):
        super().__init__(answers)
        self.gut = gut
        self.scored = []

    def score(self, x, texts, prompt=""):
        self.scored.append(texts)
        self.prompts = getattr(self, "prompts", []) + [prompt]
        return [-1.0 if self.gut in t else -4.0 for t in texts]


def test_nachpruefung_nach_whisper_ohne_gewinn():
    words, segs, samples, (s1, s2, s3) = _setup()
    fake = ScoringWhisper(["Der Antrag beim Job-Zentrum läuft noch."], gut="Jobcenter")
    res = fz.pruefe(samples, words, segs, SOZIAL, [], fake, vad=lambda x: 0.9)
    assert res.verbessert == 0 and res.nachgeprueft == 1 and res.nach_geaendert == 1
    assert res.segments[0].text.startswith("Der Antrag beim Jobcenter läuft noch.")
    assert res.ohne_nachpruefung.startswith("Der Antrag beim Job Zentrum")
    assert fake.scored and fake.scored[0][0].startswith("Der Antrag beim Job Zentrum")
    # erst mit den Vorschlägen als Prompt, dann Gegenprobe ohne Prompt (wie die App)
    assert len(fake.scored) == 2 and "Jobcenter" in fake.prompts[0] and fake.prompts[1] == ""


def test_abgeschriebene_prompt_liste_wird_verworfen():
    terms = ["Delegiertenversammlung", "Landessportbund", "Mitgliederversammlung", "Satzungszweck", "Satzung",
             "Terminservicestelle", "Akutsprechstunde"]
    p = "Die Delegiertenversammlung des Landessportboden ist im November."
    assert fz.prompt_kopie("Die Delegiertenversammlung, Landessportbund, Mitgliederversammlung", p, terms)
    p2 = "Wir planen eine hybride Mitgliederversammlung. Die Satzung muss das erlauben."
    assert fz.prompt_kopie("Wir planen eine hybride Mitgliederversammlung. die Satzungszweck", p2, terms)
    # richtige Fassung, die auf einen Begriff endet und zerlegte Wörter zusammenzieht: bleibt
    p3 = "Die Thermen sehr wickestelle schickt uns viele Patienten in die Akut Sprekstunde."
    assert not fz.prompt_kopie("Die Terminservicestelle schickt uns viele Patienten in die Akutsprechstunde.", p3, terms)
    assert not fz.prompt_kopie("Wir planen eine hybride Mitgliederversammlung. Die Satzung muss das erlauben.", p2, terms)


def test_varianten_wie_die_app_zulaessig():
    assert fz.zulaessig("Beratungen", "Beratungsschein", "an diesen Beratungsschein teilzunehmen", [])
    assert fz.zulaessig("Job Zentrum", "Jobcenter", "beim Jobcenter", [])
    assert fz.zulaessig("Fallberatung", "Pflegeberatung", "die Pflegeberatung", [])
    assert not fz.zulaessig("Haushaltssperre", "Haushaltsstelle", "Wegen der Haushaltsstelle", ["Haushaltssperre"])
    assert fz.nach_prompt([fz.Stelle(0, 3, "x", [("A", 0.8), ("B", 0.7)]), fz.Stelle(5, 6, "y", [("A", 0.9)])]) == "A, B."
    assert fz.nach_prompt([]) == ""
    vs = [(0, 0, "a"), (1, 0, "b")]
    assert fz.anwaerter(-20.0, [-18.0, -21.0]) == [0]
    assert fz.entscheide(-20.0, vs, [-18.0, -19.5], {0: -5.0, 1: -6.0}) == {0: 0}
    assert fz.entscheide(-20.0, vs, [-18.0, -19.5], {}) == {}


def test_gleiche_schreibung_gewinnt_ohne_akustik():
    st = [fz.Stelle(4, 30, "schwer behinderten Menschen",
                    [("Schwerbehindertenvertretung", 0.8), ("schwerbehinderten Menschen", 1.0)])]
    vs = [(0, 0, "a"), (0, 1, "b")]
    assert not fz.gleiche_schreibung(st, 0, 0) and fz.gleiche_schreibung(st, 0, 1)
    assert fz.entscheide(-20.0, vs, [-18.0, -25.0], {}, st) == {0: 1}


def test_sehr_aehnlicher_vorschlag_mit_spielraum():
    st = [fz.Stelle(0, 5, "Haubehandlung", [("Hauptverhandlung", 0.9)]), fz.Stelle(10, 15, "Plann", [("Hilfeplan", 0.8)])]
    vs = [(0, 0, "a"), (1, 0, "b")]
    assert fz.anwaerter(-20.0, [-21.5, -21.5], vs, st) == [0]
    assert fz.entscheide(-20.0, vs, [-21.5, -21.5], {0: -1.0}, st) == {0: 0}
    assert fz.entscheide(-20.0, vs, [-22.5, -21.5], {0: 0.0}, st) == {}


def test_weitere_kandidaten_wie_die_app():
    def beste(text, b):
        return [(g.window, g.vorschlaege[0][0]) for g in fz.stellen(text, branchen.terms(b, list(branchen.UNTERBEREICHE)))]
    assert fz.abkuerzung("SAPV") and fz.abkuerzung("beA") and not fz.abkuerzung("Satzung")
    assert fz.buchstabiert("SAPV") == "esapefau" and fz.buchstabiert("A P V Team") == "apefauteam"
    assert ("A P V", "SAPV") in beste("Für Herrn Vogel ist das A P V Team eingebunden.", "PFLEGE")
    assert ("APV", "SAPV") in beste("Für Herrn Vogel ist das APV-Team eingebunden.", "PFLEGE")
    assert ("V.O.B", "VOB") in beste("Der Zuschlag geht an den günstigsten Bieter nach V.O.B.", "VERWALTUNG")
    assert ("noch frisst", "Notfrist") in beste("Bitte prüfen, die noch frisst endet am Donnerstag.", "RECHT")
    t = "Vertrauensperson der schwerbehinderten Menschen"
    assert ("Vertrauensperson der schwer behinderten Menschen", t) in beste(
        "Die Vertrauensperson der schwer behinderten Menschen wird gehört.", "MITBESTIMMUNG")


def test_nachpruefung_aendert_nichts_wenn_original_wahrscheinlicher():
    words, segs, samples, _ = _setup()
    fake = ScoringWhisper([""], gut="Zentrum")
    res = fz.pruefe(samples, words, segs, SOZIAL, [], fake, vad=lambda x: 0.9)
    assert res.nachgeprueft == 1 and res.nach_geaendert == 0 and res.segments == segs


def test_nachpruefung_aus(monkeypatch):
    words, segs, samples, _ = _setup()
    monkeypatch.setattr(fz, "NACHPRUEFUNG", False)
    fake = ScoringWhisper([""], gut="Jobcenter")
    res = fz.pruefe(samples, words, segs, SOZIAL, [], fake, vad=lambda x: 0.9)
    assert fake.scored == [] and res.segments == segs


# ------------------------------------------------------------------ Paket und Einbindung

def test_zusatzpaket_aus_oeffentlichen_quellen():
    f = catalog.FACH
    names = [x.name for x in f.all_files()]
    assert names == ["turbo-encoder.int8.onnx", "turbo-decoder.int8.onnx", "turbo-tokens.txt", "silero_vad.onnx"]
    assert 0.9e9 < f.download_bytes < 1.2e9
    for x in f.all_files():
        assert x.urls and all(u.startswith(("https://github.com/k2-fsa/", "https://github.com/Dcabrerizo-lab/"))
                              for u in x.urls)
    assert catalog.extra_by_id("fach") is f and catalog.extra_by_id("x") is None


def test_ohne_paket_kein_zweiter_durchgang(tmp_path, monkeypatch):
    from pkpc import core
    monkeypatch.setenv("PK_MODELS_DIR", str(tmp_path / "models"))
    st = core.SettingsStore(tmp_path)
    st.update(branche="SOZIAL")
    proc = core.Processor.__new__(core.Processor)
    proc.settings = st
    s = catalog.by_id("premium")
    assert not catalog.is_installed(catalog.FACH)
    assert not proc.fach_aktiv(s)
    (tmp_path / "models").mkdir(exist_ok=True)
    for x in catalog.FACH.all_files():
        (tmp_path / "models" / x.name).write_bytes(b"x")
    assert proc.fach_aktiv(s)
    st.update(fach_genauer=False)
    assert not proc.fach_aktiv(s)
    st.update(fach_genauer=True, branche="ALLGEMEIN")
    assert not proc.fach_aktiv(s)                      # ohne Arbeitsfeld kein Fachwortschatz


def test_vad_hoert_angeglichene_fassung():
    """Leise Aufnahme: Pegel zählt roh, die VAD bekommt die angeglichene Fassung (wie Whisper)."""
    leise = (_speech_like() * 0.05).astype(np.float32)
    gesehen = []
    vad = lambda x: (gesehen.append(float(np.abs(x).max())), 0.9 if np.abs(x).max() > 0.1 else 0.0)[1]  # noqa: E731
    assert not fz.ist_sprache(leise, vad)
    assert fz.ist_sprache(leise, vad, gain=40.0)
    assert gesehen[1] > gesehen[0] * 5


def test_englische_ausrutscher_gehen_an_whisper():
    assert fz.englisch("I got for Dienst to Wohnbereich.") == 4
    assert fz.englisch("Das Team nutzt die Software im Meeting, okay? Was hat er gesagt, so in etwa.") == 0
    assert fz.englisch("Am Do. treffen wir uns.") == 0
    # weniger Englisch und kein Begriff verloren: Whisper gewinnt
    assert fz.waehle_drift("How 1000 Euro finde ich zu.", "1000 Euro finde ich zu hoch.", ["Probezeit"]) == \
        ("1000 Euro finde ich zu hoch.", True)
    # Begriff ginge verloren: Parakeet bleibt
    assert fz.waehle_drift("How the Probezeit.", "Wie die Zeit.", ["Probezeit"])[1] is False


def test_whisper_macht_aus_namen_keinen_fachbegriff():
    d = branchen.terms("MITBESTIMMUNG", [])
    p = "Zustimmung zur Einstellung von Frau Graf als Pflegefachkraft."
    assert fz.waehle(p, "Zustimmung zur Einstellung von Frau GMAV als Pflegefachkraft.", d) == (p, False)
    assert fz.waehle_drift(p, "Zustimmung zur Einstellung von Frau GMAV als Pflegefachkraft.", d) == (p, False)
    assert fz.waehle("Die Freistellung der G-Maf.", "Die Freistellung der GMAV.", d) == ("Die Freistellung der GMAV.", True)


def test_englisch_ausrutscher_ohne_erfundene_abkuerzung():
    from pkpc import branchen, fach_zweitdurchgang as fz
    d = branchen.terms("SOZIAL", ["JUGENDHILFE"])
    p = "Die nächste Them Sitzung ist am vierzehnten Dezember."
    assert fz.waehle_drift(p, "Die nächste TM-Sitzung ist am 14. Dezember.", d) == (p, False)
    assert fz.waehle_drift(p, "Die nächste Teamsitzung ist am 14. Dezember.", d)[1]


def test_whisper_darf_keine_anrede_verlieren():
    from pkpc import fach_zweitdurchgang as fz
    d = ["Wechseldruckmatratze", "Hydrokolloidverband"]
    p = "schlagen sie vor, Frau Lorenz. Wir sollten auf eine Wechselmatratze umstellen."
    assert fz.waehle(p, "Wir sollten auf eine Wechseldruckmatratze umstellen.", d) == (p, False)
    assert fz.waehle(p, "Schlagen Sie vor, Frau Lorenz. Wir sollten auf eine Wechseldruckmatratze umstellen.", d)[1]


def test_satz_woerter_ohne_wortzeiten():
    from pkpc import fach_zweitdurchgang as fz
    from pkpc.model import Segment
    segs = [Segment(0, 0.0, 10.0, "Erster Satz hier. Zweiter Satz"), Segment(1, 10.0, 12.0, "Ja.")]
    w = fz.satz_woerter(segs)
    assert [x.text for x in w] == ["Erster Satz hier.", "Zweiter Satz.", "Ja."]
    assert w[0].start == 0.0 and abs(w[1].end - 10.0) < 1e-9 and w[0].end < w[1].start + 1e-9
    assert [s.text for s in fz.saetze(w, segs)] == ["Erster Satz hier.", "Zweiter Satz.", "Ja."]
