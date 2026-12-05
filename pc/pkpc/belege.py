"""Belege je Satz: jeder Satz des Protokolls wird nachträglich den Redebeiträgen zugeordnet, aus denen er stammt.

Gleiche Regeln wie app/src/main/java/de/protokollki/engine/Belege.kt (Golden-Datei
app/src/test/resources/belege_paritaet.json). Das Sprachmodell gibt dafür nichts zusätzlich aus:
lexikalische Ausrichtung (gewichtete Token-Überdeckung mit BM25-IDF, Namen und Zahlen stärker,
Zahlwörter → Ziffern, abgetrennte Verbteile, Ablaut/Endungen bis zwei Zeichen, wenige Synonyme, sprechende Person,
nur angesprochene Namen schwächer), vorhandene Belege (Topic.refs usw.) als bevorzugter Suchraum.

Ergebnis je Text (Schlüssel siehe :func:`items`): je Satz eine Liste von Segment-Indizes (bestes zuerst),
``[]`` = nicht im Transkript gefunden, ``None`` = nichts zu belegen (Gruß, Überschrift, „Keine.“).

Gespeichert als optionales Feld ``belege`` am Ende der Besprechung (nur wenn vorhanden):
``{"v": 2, "items": {"o": {"h": "<8 hex>", "s": [[3], [], null]}, "t0.1": …}}``.
``h`` = Anfang der SHA-256 des Textes: passt er nicht mehr (Text geändert), wird neu berechnet.
"""
from __future__ import annotations

import hashlib
import math
import re
import unicodedata

from .model import Meeting

VERSION = 2

# Schwellen (gleich in Belege.kt)
MIN_COVERAGE = 0.40          # Anteil der gewichteten Satzwörter, die im Redebeitrag vorkommen
EXTRA_GAIN = 0.15            # weiterer Beitrag (Nachbarschaft ±4) nur, wenn er so viel zusätzlich deckt
NEIGHBOURHOOD = 4
MAX_REFS = 3
PRIOR_OWN = 1.15             # vorhandener Beleg des Punkts (Sprachmodell) als bevorzugter Suchraum
PRIOR_NEAR = 1.05            # direkt daneben
PRIOR_TOPIC = 1.10           # Bereich der Belege des Themas (±3)
ABSENT_WEIGHT = 0.5          # Wort fehlt im ganzen Transkript (Umschreibung): wenig Gewicht
NAME_BOOST = 1.5             # Namen und Zahlen zählen mehr
PAIR_COVERAGE = 0.6         # zwei benachbarte Beiträge zusammen (Satz fasst mehrere Aussagen zusammen)
PAIR_MIN_WORDS = 4           # nur für längere Sätze (kurze würden aus zwei Zufallstreffern belegt)
SPEAKER_MATCH = 0.6          # Name = sprechende Person: zählt zur Abdeckung, aber nicht als eigener Treffer
PARTIAL = 0.7                # Wortanfang/-ende gleich (Komposita: „Tourenplanung“ ~ „Planung“)
FUZZY_MIN = 6                # ab dieser Länge zählt ein Zeichen Unterschied als Teiltreffer (Ablaut, Endungen)
FUZZY_TWO = 8                # ab dieser Länge zwei Zeichen (übernehm ~ übernimm)

_SPLIT_ABBREV = {
    "bzw", "ca", "dr", "nr", "fr", "hr", "prof", "str", "tel", "usw", "vgl", "ggf", "evtl", "inkl", "etc",
    "abs", "std", "min", "mio", "mrd", "ms", "mr", "mrs", "st", "no", "vs", "jan", "feb", "aug", "sep",
    "sept", "okt", "nov", "dez", "bspw", "sog", "zzgl", "max", "co", "lt", "gem", "ff",
}

STOP = set("""
aber alle allem allen aller alles als also am an ans auch auf aus bei beim bin bis bitte bzw da dabei dadurch
dafuer dafür dagegen damit dann darauf darum das dass dein dem den denn der des dessen deshalb die dies diese
diesem diesen dieser dieses doch dort du durch ein eine einem einen einer eines er es etwa euch euer für fuer
gegen gibt hab habe haben hat hatte hätte ich ihm ihn ihnen ihr ihre im in ist ja jede jedem jeden jeder jedes
jetzt kann kein keine können koennen könnte man mehr mein mich mir mit muss müssen nach nicht nichts noch nun nur
ob oder ohne schon sehr sein seine seiner sich sie sind so soll sollen sollte sondern sowie über ueber um und
uns unser unter vom von vor war waren warum was weil wenn wer werden wie wieder wir wird wo wurde wurden zu zum
zur zwischen okay ok gut genau mal eben halt eigentlich ganz gerne prima danke vielen dank hallo guten liebe
lieber kolleginnen kollegen grüße grüsse grussen grüssen viele herzliche herzlichen betreff frau herr herrn hr
fr dr prof heute gestern bereits ebenfalls ggf etc sich selbst wer wurde worden sei seien beim einmal
a an the and or but if of to in on at by for with from as is are was were be been being it its this that these
those i you he she we they me him her us them my your our their will would shall should can could may might
must do does did have has had not no yes so then than there here what which who whom when where why how all
any each also just about into over under up down out more most very too only own same such thanks thank
hello hi dear regards best please mr mrs ms today
wegen aufgrund ausserdem zusätzlich zusaetzlich laut erst stattdessen because due erneut nochmals again
""".split())

_GENERIC_WORDS = ("durchführen durchgeführt durchführt erledigen erledigt machen macht gemacht kümmern kümmert "
                  "übernehmen übernimmt übernommen handle handled carry")
_HONORIFIC = {"frau", "herr", "herrn", "ms", "mr", "mrs", "dr"}

_DE_UNITS = {"null": 0, "eins": 1, "ein": 1, "zwei": 2, "zwo": 2, "drei": 3, "vier": 4, "fuenf": 5, "fünf": 5,
             "sechs": 6, "sieben": 7, "acht": 8, "neun": 9}
_DE_TEENS = {"zehn": 10, "elf": 11, "zwölf": 12, "zwoelf": 12, "dreizehn": 13, "vierzehn": 14, "fünfzehn": 15,
             "fuenfzehn": 15, "sechzehn": 16, "siebzehn": 17, "achtzehn": 18, "neunzehn": 19}
_DE_TENS = {"zwanzig": 20, "dreissig": 30, "vierzig": 40, "fünfzig": 50, "fuenfzig": 50, "sechzig": 60,
            "siebzig": 70, "achtzig": 80, "neunzig": 90}
_EN_ONES = {"zero": 0, "one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8,
            "nine": 9, "ten": 10, "eleven": 11, "twelve": 12, "thirteen": 13, "fourteen": 14, "fifteen": 15,
            "sixteen": 16, "seventeen": 17, "eighteen": 18, "nineteen": 19, "twenty": 20, "thirty": 30,
            "forty": 40, "fifty": 50, "sixty": 60, "seventy": 70, "eighty": 80, "ninety": 90,
            "hundred": 100, "thousand": 1000}
_EN_ORD = {"first": 1, "second": 2, "third": 3, "fifth": 5, "eighth": 8, "ninth": 9, "twelfth": 12}
_ORD_SPECIAL = {"er": 1, "ers": 1, "drit": 3, "sieb": 7, "ach": 8}
_ORD_SUFFIXES = ("sten", "ster", "stes", "stem", "ste", "ten", "ter", "tes", "tem", "te")
_MONTHS = {
    "januar": 1, "jänner": 1, "februar": 2, "märz": 3, "maerz": 3, "april": 4, "mai": 5, "juni": 6, "juli": 7,
    "august": 8, "september": 9, "oktober": 10, "november": 11, "dezember": 12,
    "january": 1, "february": 2, "march": 3, "may": 5, "june": 6, "july": 7, "october": 10, "december": 12,
}
_STEM_SUFFIXES = ("ing", "ed", "ern", "em", "en", "er", "es", "e", "n", "s", "t")

_TOKEN = re.compile(r"[^\W_]+")
_THOUSANDS = re.compile(r"(?<=[0-9])[.'’](?=[0-9]{3}(?![0-9]))")
_DATE = re.compile(r"(?<![0-9])([0-9]{1,2})\. ?([0-9]{1,2})\.(?![0-9])")


# ------------------------------------------------------------------ Sätze

_LIST_MARK = re.compile(r"^[ \t]*(?:[-*•–][ \t]+|[0-9]{1,2}[.)][ \t]+|#+[ \t]*)")
_WS = " \t\r\f\v   "
_END = re.compile(r"[.!?…]+[\"'”“’)\]]*")


def split_sentences(text: str) -> list[tuple[int, int]]:
    """Sätze als (Anfang, Ende) im Text: Zeilen einzeln, Listenzeichen weg, keine Trennung nach Abkürzungen,
    einzelnen Buchstaben („z. B.“) und ein-/zweistelligen Zahlen („am 1. Februar“)."""
    out: list[tuple[int, int]] = []
    pos = 0
    for line in text.split("\n"):
        start = pos
        pos += len(line) + 1
        mark = _LIST_MARK.match(line)
        s = mark.end() if mark else 0
        i = s
        while True:
            m = _END.search(line, i)
            if not m:
                break
            end = m.end()
            i = end
            if end < len(line) and line[end] not in _WS:
                continue
            j = end
            while j < len(line) and line[j] in _WS:
                j += 1
            if j >= len(line):
                break
            nxt = line[j]
            if not (nxt.isupper() or nxt.isdecimal() or nxt in "„\"'(«‚"):
                continue
            if line[m.start()] == "." and _no_break_before(line, m.start()):
                continue
            _add(out, line, start, s, end)
            s = j
        _add(out, line, start, s, len(line))
    return out


def _no_break_before(line: str, dot: int) -> bool:
    k = dot
    while k > 0 and (line[k - 1].isalnum()):
        k -= 1
    word = line[k:dot]
    if not word:
        return False
    if word.isdecimal():
        return len(word) <= 2
    return len(word) == 1 or word.lower() in _SPLIT_ABBREV


def _add(out: list, line: str, offset: int, a: int, b: int) -> None:
    while a < b and line[a] in _WS:
        a += 1
    while b > a and line[b - 1] in _WS:
        b -= 1
    if b > a:
        out.append((offset + a, offset + b))


def sentences(text: str) -> list[str]:
    return [text[a:b] for a, b in split_sentences(text)]


# ------------------------------------------------------------------ Wörter

def _de_number(w: str) -> int | None:
    if not w:
        return None
    if "tausend" in w:
        left, _, right = w.partition("tausend")
        lv = 1 if left in ("", "ein", "eins") else _de_number(left)
        rv = 0 if right == "" else _de_number(right.removeprefix("und"))
        return lv * 1000 + rv if lv is not None and rv is not None and rv < 1000 else None
    if "hundert" in w:
        left, _, right = w.partition("hundert")
        lv = 1 if left in ("", "ein", "eins") else _de_number(left)
        rv = 0 if right == "" else _de_number(right.removeprefix("und"))
        return lv * 100 + rv if lv is not None and rv is not None and rv < 100 and lv < 100 else None
    for table in (_DE_UNITS, _DE_TEENS, _DE_TENS):
        if w in table:
            return table[w]
    if "und" in w:
        left, _, right = w.partition("und")
        if left in _DE_UNITS and left not in ("null", "eins") and right in _DE_TENS:
            return _DE_UNITS[left] + _DE_TENS[right]
    return None


def _number(w: str) -> int | None:
    """Zahlwort (deutsch/englisch, auch Ordnungszahl und Monat) → Zahl; Artikel „ein/eine“ nicht."""
    if w in ("ein", "eine", "einen", "einem", "einer", "eines"):
        return None
    if w in _EN_ONES:
        return _EN_ONES[w]
    if w in _EN_ORD:
        return _EN_ORD[w]
    if w.endswith("ieth") and w[:-4] + "y" in _EN_ONES:
        return _EN_ONES[w[:-4] + "y"]
    if w.endswith("th") and w[:-2] in _EN_ONES:
        return _EN_ONES[w[:-2]]
    v = _de_number(w)
    if v is not None:
        return v
    for suf in _ORD_SUFFIXES:
        if w.endswith(suf) and len(w) > len(suf):
            base = w[: -len(suf)]
            if base in _ORD_SPECIAL:
                return _ORD_SPECIAL[base]
            v = _de_number(base)
            if v is not None and base not in ("ein", "eins"):
                return v
    return None


# abtrennbare Verbteile am Satzende: „ich sammle das Geld ein“ ~ „einsammeln“
_PARTICLES = {"ab", "an", "auf", "aus", "bei", "durch", "ein", "fest", "fort", "her", "hin", "los", "mit", "nach",
              "um", "vor", "weg", "weiter", "zu", "zurück", "zusammen"}
_PARTICLE_ORDER = tuple(sorted(_PARTICLES, key=lambda p: (-len(p), p)))


def stem(w: str, lower_case: bool = False) -> str:
    """Grobe Grundform: bis zu zwei Endungen ab (Anbieters → anbiet); klein geschriebenes Partizip ohne „ge“
    (gemessen → mess). [lower_case]: Wort stand klein im Text (kein Substantiv wie „Gemeinden“)."""
    if w.isdecimal() or w.startswith("m") and w[1:].isdecimal():
        return w
    if lower_case and len(w) >= 7 and w.startswith("ge") and (w.endswith("t") or w.endswith("en")):
        w = w[2:]
    elif lower_case and len(w) >= 8 and (w.endswith("t") or w.endswith("en")):
        # Partizip trennbarer Verben: angerufen → anrufen, ausgehängt → aushängt
        for p in _PARTICLE_ORDER:
            if w.startswith(p + "ge") and len(w) - len(p) >= 7:
                w = p + w[len(p) + 2:]
                break
    for _ in range(2):
        for suf in _STEM_SUFFIXES:
            if w.endswith(suf) and len(w) - len(suf) >= 4:
                w = w[: -len(suf)]
                break
        else:
            break
    return w


_GENERIC = frozenset(stem(w.replace("ß", "ss"), True) for w in _GENERIC_WORDS.split())

# gleichbedeutende Wörter, die Protokolle oft statt des gesagten Worts schreiben (erstes = Grundwort)
_SYNONYMS = (
    "kaputt defekt beschädigt", "verspätung verzug verzögerung verzögert verspätet", "anrufen telefonieren",
    "beginnen anfangen starten begin start", "prüfen überprüfen kontrollieren checken check verify",
    "informieren benachrichtigen inform notify", "bestellen ordern order", "broken faulty damaged",
    "delay delayed", "finish complete",
)


def _syn_map() -> dict[str, str]:
    out: dict[str, str] = {}
    for group in _SYNONYMS:
        ws = group.split()
        base = stem(ws[0].replace("ß", "ss"), True)
        for w in ws:
            w = w.replace("ß", "ss")
            for low in (True, False):
                out.setdefault(stem(w, low), base)
    return out


_SYN = _syn_map()


class Token:
    __slots__ = ("stem", "number", "name")

    def __init__(self, stem_: str, number: bool, name: bool):
        self.stem = stem_
        self.number = number
        self.name = name


def _norm(text: str) -> str:
    return _DATE.sub(lambda mr: f"{mr.group(1)} m{int(mr.group(2))} ",
                     _THOUSANDS.sub("", unicodedata.normalize("NFC", text)))


def _words(text: str) -> list[tuple[str, bool]]:
    """(Wort klein, ß → ss; stand klein im Text), Tausenderpunkte entfernt (2.000 → 2000), Datum 20.12. → 20 m12."""
    return [(w.lower().replace("ß", "ss"), w[0].islower()) for w in _TOKEN.findall(_norm(text))]


_CLAUSE = re.compile(r"[,;:.!?…()\[\]\"„“”–—\n]")


def _separable(text: str) -> list[str]:
    """Zusammengesetzte Verben aus Teilsätzen, die mit einem Verbteil enden: Verbteil + jedes klein geschriebene
    Inhaltswort davor (lade … ein → einlade)."""
    out: list[str] = []
    for clause in _CLAUSE.split(_norm(text)):
        ws = [(w.lower().replace("ß", "ss"), w[0].islower()) for w in _TOKEN.findall(clause)]
        if len(ws) < 2 or ws[-1][0] not in _PARTICLES:
            continue
        part = ws[-1][0]
        for w, low in ws[:-1]:
            if low and len(w) >= 3 and w not in STOP and w not in _PARTICLES and not w.isdecimal():
                out.append(part + w)
    return out


def raw_tokens(text: str) -> list[str]:
    """Kleingeschriebene Wörter (siehe _words)."""
    return [w for w, _ in _words(text)]


def tokens(text: str, names: set[str] | frozenset = frozenset()) -> list[Token]:
    """Inhaltswörter eines Textes (ohne Füllwörter), Zahlwörter als Ziffern, mit Namens-/Zahl-Merker.

    Name: Wort hinter einer Anrede (Frau, Herr, Ms …) oder aus [names] (Sprecher, Teilnehmende).
    """
    out: list[Token] = []
    prev = ""
    for w, low in _words(text):
        after_honorific = prev in _HONORIFIC
        prev = w
        if w.isdecimal():
            out.append(Token(str(int(w)) if len(w) <= 9 else w, True, False))
            continue
        if w in STOP or len(w) < 2:
            continue
        if w in _MONTHS or (w[0] == "m" and w[1:].isdecimal() and len(w) <= 3):
            out.append(Token(f"m{_MONTHS[w]}" if w in _MONTHS else w, True, False))
            continue
        n = _number(w)
        if n is not None:
            out.append(Token(str(n), True, False))
            continue
        st = stem(w, low)
        out.append(Token(_SYN.get(st, st), False, after_honorific or w in names))
    for w in _separable(text):
        st = stem(w, True)
        out.append(Token(_SYN.get(st, st), False, False))
    return out


def token_strings(text: str) -> list[str]:
    """Für die Golden-Datei: Stämme, Zahlen mit „#“, Namen mit „@“."""
    return [("#" if t.number else "@" if t.name else "") + t.stem for t in tokens(text)]


def _edits(a: str, b: str, limit: int) -> int:
    """Levenshtein-Abstand, abgebrochen über [limit] (dann limit + 1)."""
    if abs(len(a) - len(b)) > limit:
        return limit + 1
    prev = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        cur = [i] + [0] * len(b)
        low = cur[0]
        for j in range(1, len(b) + 1):
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (a[i - 1] != b[j - 1]))
            low = min(low, cur[j])
        if low > limit:
            return limit + 1
        prev = cur
    return prev[len(b)]


def _match(q: str, d: str) -> float:
    if q == d:
        return 1.0
    if len(q) >= 5 and len(d) >= 5 and not q.isdecimal() and not d.isdecimal():
        if d.startswith(q) or q.startswith(d) or d.endswith(q) or q.endswith(d):
            return PARTIAL
        short = min(len(q), len(d))
        if short >= FUZZY_MIN and _edits(q, d, 2 if short >= FUZZY_TWO else 1) <= (2 if short >= FUZZY_TWO else 1):
            return PARTIAL
    return 0.0


def _q(x: float) -> int:
    """Auf 1e-6 gerundet (gleiche Vergleiche in Kotlin und Python)."""
    return math.floor(x * 1_000_000 + 0.5)


# ------------------------------------------------------------------ Ausrichtung

_ADDRESS = re.compile(r"(?:^|[,.!?:;] *)(?:danke|vielen dank|thanks|thank you)?[, ]*(?:frau|herr|herrn|ms|mr|mrs|dr)\.? +"
                      r"([^\W_]+)(?= *[,?!.])", re.IGNORECASE)


def _name_stems(name: str) -> frozenset:
    return frozenset(stem(w) for w in raw_tokens(name or "")
                     if len(w) >= 2 and w not in STOP and not w.isdecimal() and w != "person")


def _addressed(segment: str) -> frozenset:
    """Stämme der Namen, die im Beitrag nur angesprochen werden (Anrede am Satzanfang, danach Komma/Fragezeichen)."""
    t = _norm(segment)
    found = {stem(m.group(1).lower().replace("ß", "ss")) for m in _ADDRESS.finditer(t)}
    if not found:
        return frozenset()
    count: dict[str, int] = {}
    for w, _ in _words(segment):
        st = stem(w)
        if st in found:
            count[st] = count.get(st, 0) + 1
    return frozenset(x for x in found if count.get(x, 0) == 1)

class Aligner:
    """Index über die Redebeiträge einer Besprechung; [align] belegt einen Text Satz für Satz."""

    def __init__(self, segments: list[str], names: list[str] = (), speakers: list[str] | None = None):
        """speakers: Name der sprechenden Person je Beitrag („ich mache das“ belegt einen Satz über sie)."""
        name_set: set[str] = set()
        for n in [*names, *(speakers or [])]:
            for w in raw_tokens(n):
                if len(w) >= 2 and w not in STOP and not w.isdecimal() and w != "person":
                    name_set.add(w)
        # Wörter hinter einer Anrede im Transkript gelten ebenfalls als Namen
        for s in segments:
            raw = raw_tokens(s)
            for a, b in zip(raw, raw[1:]):
                if a in _HONORIFIC and b not in STOP and not b.isdecimal():
                    name_set.add(b)
        self.names = frozenset(name_set)
        self.docs = [sorted({t.stem for t in tokens(s, self.names)}) for s in segments]
        # nur angesprochene Namen („Frau Becker, können Sie …“): Treffer zählt weniger als eine Aussage über sie
        self.addressed = [_addressed(s) for s in segments]
        self.speaker = [_name_stems(speakers[i]) if speakers and i < len(speakers) else frozenset()
                        for i in range(len(segments))]
        self.n = len(segments)
        self._df: dict[str, int] = {}

    def df(self, q: str) -> int:
        v = self._df.get(q)
        if v is None:
            v = sum(1 for d in self.docs if any(_match(q, x) > 0 for x in d))
            self._df[q] = v
        return v

    def idf(self, df: int) -> float:
        return math.log(1.0 + (self.n - df + 0.5) / (df + 0.5))

    def _seg_match(self, q: str, i: int, name: bool = False) -> float:
        best = 0.0
        for x in self.docs[i]:
            m = _match(q, x)
            if m > best:
                best = m
                if best >= 1.0:
                    break
        if best >= 1.0 and q in self.addressed[i]:
            return PARTIAL
        if name and best < SPEAKER_MATCH and q in self.speaker[i]:
            return SPEAKER_MATCH
        return best

    def sentence(self, text: str, prior: dict[int, float] | None = None) -> list[int] | None:
        """Belege eines Satzes: Segment-Indizes (bestes zuerst), [] = nicht gefunden, None = nichts zu belegen.

        prior: bevorzugte Redebeiträge mit Faktor (vorhandener Beleg, Bereich des Themas).
        """
        prior = prior or {}
        seen: dict[str, Token] = {}
        for t in tokens(text, self.names):
            if t.stem not in seen:
                seen[t.stem] = t
            elif t.name and not seen[t.stem].name:
                seen[t.stem] = t
        q = list(seen.values())
        if len(q) < 2 and not any(t.number or t.name for t in q):
            return None
        if self.n == 0:
            return []
        weights = []
        for t in q:
            df = self.df(t.stem)
            if df == 0:
                w = self.idf(0) if (t.number or t.name) else ABSENT_WEIGHT
            else:
                w = self.idf(df) * (NAME_BOOST if (t.number or t.name) else 1.0)
            weights.append(w)
        total = sum(weights)
        # allgemeine Tätigkeitswörter („durchführen“) zählen nicht als eigener Treffer
        need = max(1, min(sum(1 for t in q if t.stem not in _GENERIC), 2))
        matches = [[self._seg_match(t.stem, i, t.name) for t in q] for i in range(self.n)]

        def score(i: int, mask: list[bool] | None = None) -> tuple[int, int]:
            got = 0.0
            hits = 0
            for k, m in enumerate(matches[i]):
                if m > 0 and (mask is None or not mask[k]):
                    got += weights[k] * m
                    if m >= PARTIAL:
                        hits += 1
            return _q(got / total), hits

        best, best_s = -1, -1
        for i in range(self.n):
            s, h = score(i)
            if h < need:
                continue
            boost = prior.get(i)
            if boost:
                s = min(_q(1.0), _q(s / 1_000_000 * boost))
            if s > best_s:
                best, best_s = i, s
        if best >= 0 and best_s >= _q(MIN_COVERAGE):
            refs = [best]
        else:
            refs = self._pair(matches, weights, total, need) if len(q) >= PAIR_MIN_WORDS else []
            if not refs:
                return []
            best = refs[0]
        covered = [any(matches[r][k] >= PARTIAL for r in refs) for k in range(len(q))]
        while len(refs) < MAX_REFS:
            cand, cand_s = -1, -1
            for i in range(max(0, best - NEIGHBOURHOOD), min(self.n, best + NEIGHBOURHOOD + 1)):
                if i in refs:
                    continue
                s, h = score(i, covered)
                if h >= 1 and s > cand_s:
                    cand, cand_s = i, s
            if cand < 0 or cand_s < _q(EXTRA_GAIN):
                break
            refs.append(cand)
            covered = [c or m >= PARTIAL for c, m in zip(covered, matches[cand])]
        return refs

    def _pair(self, matches: list[list[float]], weights: list[float], total: float, need: int) -> list[int]:
        """Zwei nahe Beiträge, die den Satz erst zusammen decken (je mindestens ein eigener Treffer)."""
        best, best_s = [], -1
        for i in range(self.n):
            for j in range(i + 1, min(self.n, i + NEIGHBOURHOOD + 1)):
                got, hits, own_i, own_j = 0.0, 0, 0, 0
                for k in range(len(weights)):
                    a, b = matches[i][k], matches[j][k]
                    m = max(a, b)
                    if m > 0:
                        got += weights[k] * m
                    if m >= PARTIAL:
                        hits += 1
                        if a >= PARTIAL and b < PARTIAL:
                            own_i += 1
                        if b >= PARTIAL and a < PARTIAL:
                            own_j += 1
                s = _q(got / total)
                if hits < max(3, (len(weights) + 1) // 2) or own_i == 0 or own_j == 0 or s < _q(PAIR_COVERAGE):
                    continue
                if s > best_s:
                    si = sum(weights[k] * matches[i][k] for k in range(len(weights)))
                    sj = sum(weights[k] * matches[j][k] for k in range(len(weights)))
                    best, best_s = ([i, j] if _q(si) >= _q(sj) else [j, i]), s
        return best

    def align(self, text: str, prior: dict[int, float] | None = None) -> list[list[int] | None]:
        return [self.sentence(text[a:b], prior) for a, b in split_sentences(text)]


# ------------------------------------------------------------------ Besprechung

def text_hash(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()[:8]


def prior_for(own: list[int], n: int, topic: list[int] = ()) -> dict[int, float]:
    """Bevorzugter Suchraum: eigener Beleg ×1,15, Nachbarn ×1,05, Bereich der Themenbelege (±3) ×1,10."""
    out: dict[int, float] = {}
    tv = [r for r in topic if 0 <= r < n]
    if tv:
        for x in range(max(0, min(tv) - 3), min(n, max(tv) + 4)):
            out[x] = PRIOR_TOPIC
    for r in own:
        if 0 <= r < n:
            for x in (r - 1, r + 1):
                if 0 <= x < n:
                    out[x] = max(out.get(x, 0.0), PRIOR_NEAR)
    for r in own:
        if 0 <= r < n:
            out[r] = PRIOR_OWN
    return out


def _base_lang(code: str) -> str:
    return "en" if (code or "").lower().startswith("en") else "de"


def items(m: Meeting) -> list[tuple[str, str, dict[int, float]]]:
    """Alle zu belegenden Texte: (Schlüssel, Text, bevorzugter Suchraum).

    o = Überblick, tI.J = Punkt J von Thema I, dI = Beschluss, pI = offener Punkt, aI = Aufgabe,
    v:<id> = Text einer weiteren Fassung in der Besprechungssprache (Übersetzungen erben die Belege).
    """
    n = len(m.segments)
    s = m.summary
    out: list[tuple[str, str, dict[int, float]]] = []
    if s.overview.strip():
        out.append(("o", s.overview, {}))
    for i, t in enumerate(s.topics):
        for j, p in enumerate(t.points):
            if p.strip():
                own = t.refs[j] if j < len(t.refs) else -1
                out.append((f"t{i}.{j}", p, prior_for([own], n, t.refs)))
    for i, d in enumerate(s.decisions):
        if d.strip():
            out.append((f"d{i}", d, prior_for([s.decision_refs[i] if i < len(s.decision_refs) else -1], n)))
    for i, d in enumerate(s.open_points):
        if d.strip():
            out.append((f"p{i}", d, prior_for([s.open_point_refs[i] if i < len(s.open_point_refs) else -1], n)))
    for i, t in enumerate(m.tasks):
        if t.text.strip():
            out.append((f"a{i}", t.text, prior_for([t.ref], n)))
    lang = _base_lang(m.language)
    for v in m.versions:
        if v.kind != "uebersetzung" and v.text.strip() and _base_lang(v.lang) == lang:
            out.append((f"v:{v.id}", v.text, {}))
    return out


def names_of(m: Meeting) -> list[str]:
    return [*(sp.name for sp in m.speakers), *m.participants, m.chair, m.minute_taker]


def compute(m: Meeting) -> dict | None:
    """Belege für alle Texte der Besprechung (Format siehe Moduldoku); None ohne Transkript oder Texte."""
    its = items(m)
    if not m.segments or not its:
        return None
    al = Aligner([g.text for g in m.segments], names_of(m), [m.speaker_name(g.speaker_id) for g in m.segments])
    out = {}
    for key, text, prior in its:
        out[key] = {"h": text_hash(text), "s": al.align(text, prior)}
    return {"v": VERSION, "items": out}


def resolve(m: Meeting, stored: dict | None = None) -> dict[str, list[list[int] | None]]:
    """Belege je Schlüssel: gespeicherte, solange der Text gleich ist, sonst frisch berechnet."""
    stored = stored if stored is not None else (m.evidence or {})
    have = (stored.get("items") or {}) if isinstance(stored, dict) and stored.get("v") == VERSION else {}
    n = len(m.segments)
    out: dict[str, list[list[int] | None]] = {}
    al = None
    for key, text, prior in items(m):
        e = have.get(key)
        if isinstance(e, dict) and e.get("h") == text_hash(text) and isinstance(e.get("s"), list):
            out[key] = [None if x is None else [int(r) for r in x if 0 <= int(r) < n] for x in e["s"]]
            continue
        if al is None:
            al = Aligner([g.text for g in m.segments], names_of(m), [m.speaker_name(g.speaker_id) for g in m.segments])
        out[key] = al.align(text, prior)
    return out


def attach(m: Meeting) -> Meeting:
    """Besprechung mit frisch berechneten Belegen (nach Verarbeitung, Schwärzen, neuen Fassungen)."""
    return m.copy(evidence=compute(m))


def stats(ev: dict[str, list]) -> dict[str, int]:
    """Zählung für Anzeige und Messung: belegt, unbelegt, neutral."""
    c = {"belegt": 0, "unbelegt": 0, "neutral": 0}
    for sents in ev.values():
        for s in sents:
            c["neutral" if s is None else "belegt" if s else "unbelegt"] += 1
    return c


def fmt_time(sec: float) -> str:
    t = max(0, int(sec))
    h, rest = divmod(t, 3600)
    return f"{h}:{rest // 60:02d}:{rest % 60:02d}" if h else f"{rest // 60:02d}:{rest % 60:02d}"


def footnoted(text: str, refs: list[list[int] | None], marker) -> str:
    """Text mit Marken hinter jedem Satz (für den Export): marker(refs) liefert z. B. „[1]“, „[?]“ oder „“."""
    spans = split_sentences(text)
    if not spans or len(spans) != len(refs):
        return text
    out, last = [], 0
    for (a, b), r in zip(spans, refs):
        out.append(text[last:b])
        out.append(marker(r))
        last = b
    out.append(text[last:])
    return "".join(out)
