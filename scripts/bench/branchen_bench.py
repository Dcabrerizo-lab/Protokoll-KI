#!/usr/bin/env python3
"""Messung Branchen-Wortschatz: Wie viele Fachbegriffe schreibt die Spracherkennung richtig – ohne und mit
Branchen-Wortschatz – und wie oft ändert die Korrektur fälschlich richtige Wörter?

Ablauf je Branche: Sätze mit Fachbegriffen ([[…]] markiert) werden mit Piper-Stimmen gesprochen (TTS wie in
scripts/e2e/scenarios/make_audio.py), mit Parakeet erkannt (wie die App) und dann
  ohne:  Rohtranskript (heutiges Verhalten ohne eigene Begriffe),
  mit:   Vocabulary-Korrektur mit dem Branchen-Wortschatz (pc/pkpc/vocabulary.py = Port von Vocabulary.kt)
geprüft: Ein Fachbegriff zählt als richtig, wenn er genau so (Groß-/Kleinschreibung, Bindestriche) im Text steht.

Fehlkorrekturen werden dreifach gesucht:
  1. Änderungen in den erkannten Sätzen außerhalb der markierten Fachbegriffe,
  2. Korrektur der fehlerfreien Referenztexte (alle Szenarien, Goldstandard, Sätze dieser Datei) mit dem
     Wortschatz ALLER Branchen – jede Änderung ist eine Fehlkorrektur,
  3. optional (--szenarien): Parakeet-Transkripte der Szenario-Aufnahmen (scripts/e2e/scenarios/out/*.wav)
     mit dem Wortschatz aller Branchen – jede Änderung wird zur Durchsicht ausgegeben.

Aufruf (TTS braucht sherpa-onnx 1.12.x wie in e2e.yml):
  pip install sherpa-onnx==1.12.40 soundfile scipy numpy
  python3 branchen_bench.py --voices <dir mit vits-piper-de_DE-*> --parakeet <dir> [--szenarien] [--json out.json]
      [--cache asr.json]
Ohne --voices/--parakeet läuft nur Prüfung 2 (ohne Audio).
"""
import argparse
import difflib
import glob
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "pc"))
sys.path.insert(0, os.path.join(ROOT, "scripts", "e2e", "scenarios"))
sys.path.insert(0, os.path.join(ROOT, "scripts", "quality"))
from pkpc import branchen, vocabulary as v  # noqa: E402

# Je Branche Sätze, wie sie in Besprechungen fallen. [[…]] = Fachbegriff, der genau so im Text stehen soll.
SAETZE = {
    "MEDIZIN": [
        "Die [[eAU]] wird jetzt direkt über den [[TI-Konnektor]] verschickt, das [[E-Rezept]] auch.",
        "Bei Herrn Krause ist der [[HbA1c]] gestiegen, wir besprechen die [[Insulintherapie]] und den [[Medikationsplan]].",
        "Die [[Kassenärztliche Vereinigung]] hat die [[Quartalsabrechnung]] zurückgeschickt, es geht um eine [[Gebührenordnungsposition]].",
        "Frau Yilmaz hat [[Vorhofflimmern]], sie bekommt [[Apixaban]] statt [[Marcumar]].",
        "Für die [[Praxisbegehung]] muss der [[Hygieneplan]] und das [[QM-Handbuch]] aktualisiert werden.",
        "Wir brauchen einen [[Arztbrief]] mit dem [[Langzeit-EKG]] und der [[Echokardiografie]].",
        "Die [[Wirtschaftlichkeitsprüfung]] droht mit einem [[Regress]] bei der [[Heilmittelverordnung]].",
        "Herr Becker hat eine [[Niereninsuffizienz]], deshalb wird [[Metformin]] abgesetzt und [[Torasemid]] neu angesetzt.",
        "Im [[Disease-Management-Programm]] fehlen noch die Bögen für [[Asthma bronchiale]] und [[COPD]].",
        "Die [[Medizinische Fachangestellte]] macht die [[Blutentnahme]] und das [[Differenzialblutbild]].",
    ],
    "PFLEGE": [
        "Frau Hoffmann hat [[Pflegegrad]] drei, der [[Medizinische Dienst]] kommt zur [[Begutachtung]].",
        "Wir beantragen [[Verhinderungspflege]] und den [[Entlastungsbetrag]] bei der [[Pflegekasse]].",
        "Am Steiß ist ein [[Dekubitus]], laut [[Braden-Skala]] hohes Risiko, wir bestellen eine [[Wechseldruckmatratze]].",
        "Die [[Strukturierte Informationssammlung]] und der [[Maßnahmenplan]] müssen bis Freitag fertig sein.",
        "Bitte das [[Trinkprotokoll]] und die [[Flüssigkeitsbilanz]] täglich im [[Pflegebericht]] dokumentieren.",
        "Die [[Pflegedienstleitung]] plant die [[Pflegevisite]] und prüft den [[Expertenstandard]] zur [[Sturzprophylaxe]].",
        "Herr Wagner bekommt eine [[PEG-Sonde]], die [[Sondenkost]] liefert das [[Sanitätshaus]].",
        "Für die [[Behandlungspflege]] brauchen wir eine [[Folgeverordnung]] vom Hausarzt.",
        "Beim [[Verbandswechsel]] wird der [[Hydrokolloidverband]] alle drei Tage erneuert.",
        "Die [[Praxisanleiterin]] erstellt den [[Einarbeitungsplan]] für die neue [[Pflegefachfrau]].",
    ],
    "SOZIAL": [
        "Die Leistung nach [[SGB XI]] wurde bewilligt, der [[Hilfeplan]] liegt beim [[Kostenträger]].",
        "Die [[Fachleistungsstunde]] wird nach [[SGB VIII]] abgerechnet, das [[Hilfeplangespräch]] ist am Montag.",
        "Der [[Leistungsberechtigte]] hat [[Widerspruchsfrist]] bis Ende des Monats, der [[Bewilligungsbescheid]] ist da.",
        "Wir verhandeln mit dem [[Kostenträger]] die [[Leistungsvereinbarung]] und die [[Vergütungsvereinbarung]].",
        "Die [[Kollegiale Beratung]] ersetzt diesen Monat die [[Supervision]], Thema ist das [[Schutzkonzept]].",
        "Für die [[Kostenübernahme]] nach [[SGB XII]] fehlt noch die [[Schweigepflichtentbindung]].",
        "Der [[Verwendungsnachweis]] und der [[Sachbericht]] für den [[Zuwendungsbescheid]] sind bis Juni fällig.",
        "Das Jobcenter zahlt [[Bürgergeld]], zusätzlich beantragen wir [[Bildung und Teilhabe]].",
        "Die [[Sozialraumorientierung]] ist Teil unserer [[Qualitätsentwicklung]] beim [[Paritätischer Wohlfahrtsverband]].",
        "Für Ehrenamtliche brauchen wir ein [[Erweitertes Führungszeugnis]] nach dem [[Schutzkonzept]].",
        # Unterbereiche
        "Die [[Inobhutnahme]] wegen [[Kindeswohlgefährdung]] wurde vom [[ASD]] veranlasst, die [[insoweit erfahrene Fachkraft]] ist informiert.",
        "Die [[Sozialpädagogische Familienhilfe]] läuft weiter, der [[Verfahrensbeistand]] war beim [[Familiengericht]].",
        "Das [[Gesamtplanverfahren]] nach dem [[BTHG]] läuft, die [[WfbM]] hat zugesagt.",
        "In der [[Besondere Wohnform]] wird die [[Qualifizierte Assistenz]] über das [[Persönliches Budget]] finanziert.",
        "Das [[Demenzcafé]] und die [[Angehörigenarbeit]] werden aus dem [[Entlastungsbetrag]] bezahlt.",
        "In der [[Schuldnerberatung]] richten wir ein [[Pfändungsschutzkonto]] ein und prüfen die [[Restschuldbefreiung]].",
        "Die [[Fiktionsbescheinigung]] von der [[Ausländerbehörde]] liegt vor, der [[Integrationskurs]] beginnt im März.",
        "Der Antrag auf [[Ausbildungsduldung]] wurde gestellt, das [[BAMF]] hat die Anhörung verschoben.",
    ],
    "RECHT": [
        "Die [[Klageerwiderung]] muss bis Freitag raus, bitte im [[Fristenkalender]] eine [[Wiedervorlage]] eintragen.",
        "Der [[Streitwert]] liegt bei zehntausend Euro, abgerechnet wird nach [[RVG]].",
        "Die [[Rechtsschutzversicherung]] hat die [[Deckungszusage]] für die [[Kündigungsschutzklage]] erteilt.",
        "Im [[Gütetermin]] beim [[Arbeitsgericht]] schlagen wir einen [[Widerrufsvergleich]] vor.",
        "Gegen das [[Versäumnisurteil]] legen wir Einspruch ein und beantragen [[Prozesskostenhilfe]].",
        "Der [[Mahnbescheid]] ist zugestellt, danach kommt der [[Vollstreckungsbescheid]] und der [[Gerichtsvollzieher]].",
        "Beim [[Zugewinnausgleich]] und dem [[Versorgungsausgleich]] rechnen wir nach der [[Düsseldorfer Tabelle]].",
        "Die [[Berufungsfrist]] beim [[Oberlandesgericht]] läuft am Monatsende ab.",
        "Wir beantragen [[Akteneinsicht]] im [[Ermittlungsverfahren]] bei der [[Staatsanwaltschaft]].",
        "Die [[Kostennote]] und der [[Kostenfestsetzungsbeschluss]] gehen an die [[Mandantin]].",
    ],
    "VERWALTUNG": [
        "Die [[Beschlussvorlage]] für den [[Hauptausschuss]] braucht noch die [[Mitzeichnung]] der Kämmerei.",
        "Im [[Widerspruchsbescheid]] fehlt die [[Rechtsbehelfsbelehrung]], das ist ein [[Verwaltungsakt]].",
        "Die [[Federführung]] liegt beim [[Ordnungsamt]], laut [[Geschäftsverteilungsplan]] ist das so geregelt.",
        "Für die [[Verpflichtungsermächtigung]] brauchen wir einen Beschluss zum [[Haushaltsplan]].",
        "Das [[Vergabeverfahren]] nach [[UVgO]] startet, das [[Leistungsverzeichnis]] ist fertig.",
        "Nach dem [[Onlinezugangsgesetz]] stellen wir die [[E-Akte]] bis Jahresende um.",
        "Der [[Personalrat]] muss der [[Eingruppierung]] nach [[TVöD]] zustimmen.",
        "Die [[Allgemeinverfügung]] erscheint im [[Amtsblatt]], die [[Gebührensatzung]] folgt im Herbst.",
        "Der [[Bebauungsplan]] und der [[Flächennutzungsplan]] kommen in den [[Bauausschuss]].",
        "Bei der [[Ermessensentscheidung]] gilt das [[Vier-Augen-Prinzip]] und die [[Zeichnungsbefugnis]] der Amtsleitung.",
    ],
    "MITBESTIMMUNG": [
        "Laut [[BetrVG]] hat der [[Betriebsrat]] ein [[Mitbestimmungsrecht]], wir rufen die [[Einigungsstelle]] an.",
        "Nach dem [[MVG-EKD]] braucht der [[Dienstgeber]] die Zustimmung der [[MAV]] für die [[Dienstvereinbarung]].",
        "Die [[AVR Diakonie]] und die [[MAVO]] regeln das, sonst geht es zur [[Schlichtungsstelle]].",
        "Der [[Arbeitgeber]] legt den Entwurf der [[Betriebsvereinbarung]] zur [[Mobile Arbeit]] vor.",
        "Zur [[Versetzung]] von Frau Schulz erklären wir die [[Zustimmungsverweigerung]] innerhalb einer Woche.",
        "Die [[Gefährdungsbeurteilung]] und das [[Betriebliches Eingliederungsmanagement]] stehen auf der Tagesordnung.",
        "Die [[Beschlussfähigkeit]] ist festgestellt, die [[Anwesenheitsliste]] geht an die [[Sitzungsniederschrift]].",
        "Wir verhandeln einen [[Interessenausgleich]] und einen [[Sozialplan]] wegen der [[Betriebsänderung]].",
        "Die [[Mitarbeiterversammlung]] findet im Mai statt, die [[Gesamtmitarbeitervertretung]] ist eingeladen.",
        "Bei der [[Eingeschränkte Mitbestimmung]] gilt die [[Zustimmungsfiktion]], wenn die [[Dienststellenleitung]] nicht reagiert.",
        "Das [[Kirchengericht]] hat entschieden, die [[Arbeitsrechtliche Kommission]] tagt im Herbst.",
        "Die [[Schwerbehindertenvertretung]] und die [[Jugend- und Auszubildendenvertretung]] werden angehört.",
    ],
    "VEREIN": [
        "Die [[Mitgliederversammlung]] hat dem Vorstand die [[Entlastung des Vorstands]] erteilt.",
        "Die [[Kassenprüfer]] haben die [[Zuwendungsbestätigung]] und den [[Kassenbericht]] geprüft.",
        "Für die [[Satzungsänderung]] brauchen wir eine [[Zweidrittelmehrheit]] und die Eintragung im [[Vereinsregister]].",
        "Der [[Freistellungsbescheid]] vom Finanzamt bestätigt die [[Gemeinnützigkeit]].",
        "Die [[Übungsleiterpauschale]] und die [[Ehrenamtspauschale]] werden im Dezember ausgezahlt.",
        "Die [[Schatzmeisterin]] stellt den [[Jahresabschluss]] und die [[Rücklagen]] vor.",
        "Wir beschließen die [[Beitragserhöhung]] nach der neuen [[Beitragsordnung]] mit einer [[Stimmenthaltung]].",
        "Der [[Wahlleiter]] eröffnet den ersten [[Wahlgang]] zur [[Neuwahl]] des Vorstands.",
        "Die [[Einladungsfrist]] steht in der [[Geschäftsordnung]], das [[Registergericht]] will die Unterlagen.",
        "Der [[Förderverein]] und der [[Dachverband]] unterstützen den [[Zweckbetrieb]].",
    ],
}

# Normale Sätze mit Wörtern, die Fachbegriffen ähneln oder sie enthalten: dürfen nie geändert werden
FALLEN = [
    "Die Sitzung beginnt um neun, die Prüfung der Unterlagen dauert länger.",
    "Er hat sich eine Verletzung am Knie zugezogen, die Vernetzung im Stadtteil klappt gut.",
    "Wir müssen die Hilfe planen und haben mehr Arbeit als letztes Jahr.",
    "Auf Sicht fahren wir weiter, der Besitzer des Hauses ist informiert.",
    "Die gesamte Mitarbeitervertretung war da, auch der gesamte Betriebsrat.",
    "Die Medikation wurde angepasst, Meditation hilft ihr beim Einschlafen.",
    "In der Natur fühlt er sich wohl, der Motor vom Dienstwagen ist kaputt.",
    "Die Fortsetzung folgt nächste Woche, die Satzung bleibt unverändert.",
    "Das Arbeitszeugnis ist fertig, die Arbeitszeugnisse der anderen kommen später.",
    "Die Mandanten haben angerufen, die Vorsitzenden der Ausschüsse auch.",
    "Die Hilfepläne liegen vor, die Hilfeplangespräche sind terminiert.",
    "Er hat Kummer, weil die Kammer den Antrag abgelehnt hat.",
    "Die Betreuten kommen mittwochs, im betreuten Wohnen ziehen zwei Personen ein.",
    "Der Medizinische Dienst war da, die Gutachten des Medizinischen Dienstes fehlen.",
    "Die Pflegekassen zahlen, die Pflegegrade wurden erhöht.",
    "Ihre Akte ist vollständig, die akute Lage hat sich beruhigt.",
    "Die Ausschreitung bei der Demo war schlimm, die Ausschreibung läuft noch.",
    "Wir haben ein Arztgespräch geführt, das Erstgespräch war letzte Woche.",
    "Die Schätzung ist zu hoch, laut Satzung muss der Vorstand zustimmen.",
    "Der Fachbereich und das Fachgebiet sind neu geordnet, das Sachgebiet bleibt.",
    "Die Sozialpädagogen und die Sozialarbeiter treffen sich, die Sozialarbeiterinnen auch.",
    "Die Ermittlungen dauern an, das Vermittlungsverfahren ist abgeschlossen.",
    "Die Stellenbeschreibung ist überarbeitet, die Stellenausschreibung erscheint morgen.",
    "Die Weiterführung des Projekts ist gesichert, die Federführung liegt bei uns.",
    "Die Bürgermeister der Nachbargemeinden und der Stadtrat tagen gemeinsam.",
    "Der Tätigkeitsbereich ist klar, der Tätigkeitsbericht folgt im Januar.",
    "Wir haben alle Daten erfasst, die Dienstnummer steht auf dem Ausweis.",
    "Die Ersetzung des Geräts kostet Geld, die Versetzung von Herrn Lang ist beschlossen.",
    "Teil habe ich das schon erledigt, die Teilhabe am Arbeitsleben ist das Ziel.",
    "Sie macht gerade eine Logopädie, ihre Logopädin ist sehr gut.",
]

# Gesprochene Form für die Sprachausgabe (römische Zahlen werden gesprochen, nicht buchstabiert)
SPOKEN = {"SGB XI": "SGB elf", "SGB VIII": "SGB acht", "SGB XII": "SGB zwölf"}

MARK = re.compile(r"\[\[(.+?)\]\]")
VOICES = ["thorsten-medium", "ramona-low", "karlsson-low"]


def plain(s):
    return MARK.sub(lambda m: m.group(1), s)


def spoken(s):
    t = plain(s)
    for a, b in SPOKEN.items():
        t = t.replace(a, b)
    return t


def _same(a, b):
    """Gleiche Schreibweise; Groß-/Kleinschreibung nur am Wortanfang egal ("kollegiale Beratung")."""
    return a == b or (a[1:] == b[1:] and a[:1].lower() == b[:1].lower())


def found(term, text):
    """Fachbegriff richtig geschrieben im Text. Das letzte Wort (Kern) muss genau stimmen, vorangehende
    Adjektive dürfen gebeugt sein ("der besonderen Wohnform" für "Besondere Wohnform")."""
    tw = v.WORD.findall(term)
    tt = [t.rstrip("-") if not term.endswith("-") else t for t in v.WORD.findall(text)]
    tw = [w.rstrip("-") for w in tw]
    for i in range(len(tt) - len(tw) + 1):
        ok = True
        for j, w in enumerate(tw):
            t = tt[i + j]
            if j == len(tw) - 1 or w in ("und",):
                ok = _same(t, w)
            else:
                ok = _same(t, w) or bool(v._stems(v.flat(t)) & v._stems(v.flat(w)))
            if not ok:
                break
        if ok:
            return True
    return False


def domain_terms(b):
    return branchen.terms(b, list(branchen.UNTERBEREICHE))


ALL_TERMS = v.clean_terms([t for b in branchen.BRANCHEN for t in domain_terms(b)])


def changes(a, b):
    """Geänderte Wortgruppen zwischen zwei Texten: [(alt, neu)]."""
    ta, tb = a.split(), b.split()
    out = []
    for op, i1, i2, j1, j2 in difflib.SequenceMatcher(a=ta, b=tb, autojunk=False).get_opcodes():
        if op != "equal":
            out.append((" ".join(ta[i1:i2]), " ".join(tb[j1:j2])))
    return out


def reference_texts():
    """Fehlerfreie deutsche Texte: Szenarien (inkl. Stress), Goldstandard-Szenarien, Hold-out, diese Sätze."""
    texts = []
    try:
        import scenarios as sc
        for d in list(sc.SCENARIOS.values()) + list(sc.STRESS.values()):
            texts += [ln[1] for ln in d["lines"]]
    except Exception as e:  # noqa: BLE001
        print("Szenarien nicht geladen:", e, file=sys.stderr)
    try:
        import holdout
        for d in holdout.HOLDOUT.values() if isinstance(holdout.HOLDOUT, dict) else holdout.HOLDOUT:
            texts += [ln[1] if isinstance(ln, (list, tuple)) else ln.get("text", "") for ln in d.get("lines", [])]
    except Exception as e:  # noqa: BLE001
        print("Hold-out nicht geladen:", e, file=sys.stderr)
    for lst in SAETZE.values():
        texts += [plain(s) for s in lst]
    texts += FALLEN
    # deutsche Prosa aus dem Projekt (Datenschutzerklärung, Anleitungen)
    for name in ["app/src/main/assets/legal/datenschutz.md", "README.md", "pc/README.md",
                 "docs/vertrieb/play-store.md", "docs/vertrieb/README.md"]:
        try:
            with open(os.path.join(ROOT, name), encoding="utf-8") as f:
                texts += [ln.strip("#-* ").strip() for ln in f if len(ln.split()) >= 4]
        except OSError:
            pass
    return [t for t in texts if t]


def false_on_reference():
    texts = reference_texts()
    bad = []
    for t in texts:
        c = v.correct(t, [], ALL_TERMS)
        if c != t:
            bad.append((t, c))
    return len(texts), sum(len(t.split()) for t in texts), bad


class Asr:
    def __init__(self, voices_dir, parakeet_dir, cache=None):
        import sherpa_onnx
        self.cache_file = cache
        self.cache = {}
        if cache and os.path.exists(cache):
            with open(cache, encoding="utf-8") as f:
                self.cache = json.load(f)
        self.so = sherpa_onnx
        self.vd = voices_dir
        p = parakeet_dir
        self.rec = sherpa_onnx.OfflineRecognizer.from_transducer(
            encoder=f"{p}/encoder.int8.onnx", decoder=f"{p}/decoder.int8.onnx", joiner=f"{p}/joiner.int8.onnx",
            tokens=f"{p}/tokens.txt", num_threads=4, model_type="nemo_transducer", decoding_method="greedy_search")
        self.tts = {}

    def voice(self, name):
        if name not in self.tts:
            d = f"{self.vd}/vits-piper-de_DE-{name}"
            cfg = self.so.OfflineTtsConfig(model=self.so.OfflineTtsModelConfig(
                vits=self.so.OfflineTtsVitsModelConfig(model=f"{d}/de_DE-{name}.onnx", tokens=f"{d}/tokens.txt",
                                                       data_dir=f"{d}/espeak-ng-data"), num_threads=4))
            self.tts[name] = self.so.OfflineTts(cfg)
        return self.tts[name]

    def say(self, text, voice):
        key = f"{voice}|{text}"
        if key not in self.cache:
            self.cache[key] = self._say(text, voice)
            if self.cache_file:
                with open(self.cache_file, "w", encoding="utf-8") as f:
                    json.dump(self.cache, f, ensure_ascii=False, indent=0)
        return self.cache[key]

    def _say(self, text, voice):
        import numpy as np
        import scipy.signal as ss
        a = self.voice(voice).generate(text, sid=0, speed=1.0)
        x = np.array(a.samples, dtype=np.float32)
        if a.sample_rate != 16000:
            x = ss.resample_poly(x, 16000, a.sample_rate).astype(np.float32)
        return self.recognize(x)

    def recognize(self, x):
        st = self.rec.create_stream()
        st.accept_waveform(16000, x)
        self.rec.decode_stream(st)
        return st.result.text.strip()

    def file(self, path):
        key = "datei|" + os.path.basename(path)
        if key not in self.cache:
            self.cache[key] = self._file(path)
        return self.cache[key]

    def _file(self, path):
        import numpy as np
        import soundfile as sf
        x, sr = sf.read(path, dtype="float32")
        if x.ndim > 1:
            x = x.mean(axis=1)
        out, step = [], 20 * sr   # Fenster à 20 s (wie die App 15–25 s)
        for a in range(0, len(x), step):
            out.append(self.recognize(np.ascontiguousarray(x[a:a + step])))
        return " ".join(out)


def bench(asr, voices):
    rows, details, extra = {}, [], []
    for b, lst in SAETZE.items():
        dom = domain_terms(b)
        n = ok_raw = ok_fix = worse = 0
        for s in lst:
            terms = MARK.findall(s)
            for voice in voices:
                raw = asr.say(spoken(s), voice)
                fix = v.correct(raw, [], dom)
                for t in terms:
                    a, c = found(t, raw), found(t, fix)
                    n += 1
                    ok_raw += a
                    ok_fix += c
                    worse += a and not c
                details.append({"branche": b, "voice": voice, "ref": plain(s), "raw": raw, "fix": fix})
                for old, new in changes(raw, fix):
                    if not any(t in new for t in terms):
                        extra.append({"branche": b, "voice": voice, "alt": old, "neu": new, "satz": raw})
        rows[b] = dict(n=n, ohne=ok_raw, mit=ok_fix, verschlechtert=worse)
    return rows, details, extra


def scenario_changes(asr):
    out = []
    pattern = os.path.join(ROOT, "scripts", "e2e", "scenarios", "out", "*.wav")
    words = 0
    for path in sorted(glob.glob(pattern)):
        if os.path.basename(path).startswith("en_"):   # Fachwortschatz nur für deutsche Besprechungen
            continue
        raw = asr.file(path)
        words += len(raw.split())
        fix = v.correct(raw, [], ALL_TERMS)
        for old, new in changes(raw, fix):
            out.append({"datei": os.path.basename(path), "alt": old, "neu": new})
    return words, out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--voices")
    ap.add_argument("--parakeet")
    ap.add_argument("--szenarien", action="store_true")
    ap.add_argument("--stimmen", default=",".join(VOICES))
    ap.add_argument("--json")
    ap.add_argument("--cache", help="Erkennungsergebnisse zwischenspeichern (JSON), spart TTS/ASR bei Wiederholung")
    a = ap.parse_args()
    result = {}

    n_texts, n_words, bad = false_on_reference()
    print(f"Referenztexte: {n_texts} Sätze, {n_words} Wörter, Wortschatz aller Branchen ({len(ALL_TERMS)} Begriffe): "
          f"{len(bad)} Fehlkorrekturen")
    for t, c in bad:
        print("  FEHL:", changes(t, c), "|", t)
    result["referenz"] = {"saetze": n_texts, "woerter": n_words, "fehlkorrekturen": bad}

    if a.voices and a.parakeet:
        asr = Asr(a.voices, a.parakeet, a.cache)
        rows, details, extra = bench(asr, a.stimmen.split(","))
        tn = sum(r["n"] for r in rows.values())
        to = sum(r["ohne"] for r in rows.values())
        tm = sum(r["mit"] for r in rows.values())
        print(f"\n{'Branche':<15}{'Begriffe':>9}{'ohne':>12}{'mit':>12}{'schlechter':>12}")
        for b, r in rows.items():
            print(f"{b:<15}{r['n']:>9}{r['ohne']:>7} ({100 * r['ohne'] / r['n']:3.0f}%)"
                  f"{r['mit']:>6} ({100 * r['mit'] / r['n']:3.0f}%){r['verschlechtert']:>12}")
        print(f"{'GESAMT':<15}{tn:>9}{to:>7} ({100 * to / tn:3.0f}%){tm:>6} ({100 * tm / tn:3.0f}%)"
              f"{sum(r['verschlechtert'] for r in rows.values()):>12}")
        print(f"\nÄnderungen außerhalb der Fachbegriffe (zur Durchsicht): {len(extra)}")
        for e in extra:
            print(f"  {e['branche']}/{e['voice']}: „{e['alt']}“ → „{e['neu']}“  | {e['satz']}")
        result.update(saetze=rows, details=details, sonstige_aenderungen=extra)
        if a.szenarien:
            words, ch = scenario_changes(asr)
            print(f"\nSzenario-Aufnahmen: {words} erkannte Wörter, Wortschatz aller Branchen: {len(ch)} Änderungen")
            for c in ch:
                print(f"  {c['datei']}: „{c['alt']}“ → „{c['neu']}“")
            result["szenarien"] = {"woerter": words, "aenderungen": ch}
    if a.json:
        with open(a.json, "w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
