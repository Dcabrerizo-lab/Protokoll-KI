"""Eigenes Wörterbuch und Branchen-Wortschatz: phonetische Korrektur des Transkripts
(Port von engine/Vocabulary.kt, muss gleich arbeiten)."""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from functools import cached_property, lru_cache

from . import branchen

WORD = re.compile(r"[^\W_][\w'’-]*")

PROTECTED = {
    "aber", "alle", "also", "auch", "dann", "dass", "denn", "dies", "diese", "dieser", "doch",
    "eine", "einen", "einer", "haben", "heute", "hier", "jetzt", "kann", "können", "machen",
    "mehr", "noch", "oder", "schon", "sein", "sind", "unser", "wenn", "werden", "wieder", "wird",
    "woche", "morgen", "gerne", "genau", "danke", "bitte", "termin", "frage", "fragen", "gut",
    "mache", "habe", "hatte", "würde", "sollte", "müssen", "nicht", "nichts", "etwas", "ganz",
}

# Wörter, die nie Teil eines getrennt erkannten Kompositums sind ("auf Sicht", "mehr Arbeit")
NO_JOIN = {
    "ab", "alle", "am", "an", "ans", "auch", "auf", "aus", "bei", "beim", "bis", "da", "das", "dem", "den",
    "der", "des", "die", "dort", "durch", "ein", "eine", "einen", "frei", "für", "ganz", "gegen", "gleich",
    "gut", "her", "hier", "hin", "hinter", "im", "in", "ins", "jetzt", "kein", "mehr", "mit", "nach", "neben",
    "neu", "nicht", "noch", "nur", "oder", "ohne", "schon", "sehr", "selbst", "so", "teil", "über", "um",
    "und", "unter", "viel", "voll", "vom", "von", "vor", "weiter", "wenig", "wie", "wieder", "zu", "zum",
    "zur", "zwischen",
}

# Endungen gebeugter Formen ("Hilfepläne", "Streitwerten", "medizinische"): kein Schreibfehler
INFLECTION = ["innen", "ern", "nen", "en", "er", "es", "em", "in", "e", "n", "s"]

NO, PLAIN, GENITIVE = 0, 1, 2
_NON_ALNUM = re.compile(r"[\W_]+")


@dataclass
class _Entry:
    term: str
    words: int
    norm: str
    code: str
    domain: bool = False

    @cached_property
    def term_words(self) -> list[str]:
        return WORD.findall(self.term)

    @property
    def joinable(self) -> bool:
        return self.words == 1 and len(self.norm) >= 6

    @property
    def abbreviation(self) -> bool:
        """Enthält eine Abkürzung ("MVG-EKD", "HbA1c", "E-Akte")."""
        return any(len(p) == 1 or any(c.isdigit() for c in p) or any(c.isupper() for c in p[1:])
                   for p in _NON_ALNUM.split(self.term) if p)


@dataclass
class _Span:
    text: str
    start: int
    end: int
    words: list[str]
    initial: bool = False   # am Satzanfang
    norm: str = ""
    _code: str | None = field(default=None, repr=False)

    _stem_set: frozenset[str] | None = field(default=None, repr=False)

    def __post_init__(self):
        self.norm = norm(self.text)

    @property
    def stem_set(self) -> frozenset[str]:
        if self._stem_set is None:
            self._stem_set = _stems(flat(self.norm))
        return self._stem_set

    @property
    def code(self) -> str:
        if self._code is None:
            self._code = cologne_phonetic(self.text)
        return self._code


def participant_terms(names: list[str]) -> list[str]:
    """Teilnehmende als Begriffe (wie participantTerms in ProcessingService.kt): ohne Anrede/Titel, dazu
    der Nachname einzeln („Frau Anna Becker“ → „Anna Becker“, „Becker“)."""
    out: list[str] = []
    for n in names:
        core = " ".join(w for w in n.split(" ") if w.rstrip(".").lower() not in ("frau", "herr", "dr", "prof")).strip()
        if core:
            out += [core] + [w for w in core.split(" ")[1:] if len(w) >= 4]
    return list(dict.fromkeys(out))


# Gemerkter Hörfehler im eigenen Wörterbuch: „Digitalzeichen → Vitalzeichen“ (aus „Ersetzen“ in der App)
_FIX = re.compile(r"^\s*(\S.*?)\s*(?:→|->)\s*(\S.*?)\s*$")


def fixes(terms: list[str]) -> list[tuple[str, str]]:
    """Gemerkte Hörfehler (falsch, richtig) aus dem eigenen Wörterbuch (wie Vocabulary.fixes in der App)."""
    out = []
    for t in terms:
        m = _FIX.match(t)
        if m and m.group(1).lower() != m.group(2).lower() and len(m.group(1)) >= 3:
            out.append((m.group(1), m.group(2)))
    return out


def apply_fixes(text: str, pairs: list[tuple[str, str]]) -> str:
    """Gemerkte Hörfehler als ganze Wörter ersetzen (Groß-/Kleinschreibung egal)."""
    for wrong, right in pairs:
        text = re.sub(rf"(?<![\w]){re.escape(wrong)}(?![\w])", lambda _m, r=right: r, text, flags=re.IGNORECASE)
    return text


def clean_terms(terms: list[str]) -> list[str]:
    seen, out = set(), []
    for t in terms:
        m = _FIX.match(t)
        t = (m.group(2) if m else t).strip()   # gemerkter Hörfehler: nur die richtige Schreibweise ist ein Begriff
        if len(t) >= 2 and t.lower() not in seen:
            seen.add(t.lower())
            out.append(t)
    return out


@lru_cache(maxsize=65536)
def norm(s: str) -> str:
    return "".join(c for c in s.lower().replace("ß", "ss") if c.isalnum())


@lru_cache(maxsize=65536)
def flat(s: str) -> str:
    """Normalform ohne Umlaute: "Hilfepläne" und "Hilfeplane" gleich."""
    return norm(s).replace("ä", "a").replace("ö", "o").replace("ü", "u")


def levenshtein(a: str, b: str) -> int:
    if a == b:
        return 0
    if not a:
        return len(b)
    if not b:
        return len(a)
    prev = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        cur = [i] + [0] * len(b)
        for j in range(1, len(b) + 1):
            cost = 0 if a[i - 1] == b[j - 1] else 1
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
        prev = cur
    return prev[len(b)]


@lru_cache(maxsize=262144)
def bounded_levenshtein(a: str, b: str, limit: int) -> int:
    """Editierdistanz, aber höchstens limit + 1 (bricht ab, sobald sie sicher größer ist)."""
    if abs(len(a) - len(b)) > limit:
        return limit + 1
    if a == b:
        return 0
    if not a or not b:
        return max(len(a), len(b))
    prev = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        cur = [i] + [0] * len(b)
        best = i
        for j in range(1, len(b) + 1):
            cost = 0 if a[i - 1] == b[j - 1] else 1
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            if cur[j] < best:
                best = cur[j]
        if best > limit:
            return limit + 1
        prev = cur
    return min(prev[len(b)], limit + 1)


@lru_cache(maxsize=65536)
def cologne_phonetic(inp: str) -> str:
    s = inp.lower().replace("ä", "a").replace("ö", "o").replace("ü", "u").replace("ß", "s")
    s = "".join(c for c in s if "a" <= c <= "z")
    if not s:
        return ""
    codes = []
    for i, c in enumerate(s):
        prev = s[i - 1] if i > 0 else " "
        nxt = s[i + 1] if i < len(s) - 1 else " "
        if c in "aeijouy":
            code = "0"
        elif c == "h":
            code = ""
        elif c == "b":
            code = "1"
        elif c == "p":
            code = "3" if nxt == "h" else "1"
        elif c in "dt":
            code = "8" if nxt in "csz" else "2"
        elif c in "fvw":
            code = "3"
        elif c in "gkq":
            code = "4"
        elif c == "c":
            if i == 0:
                code = "4" if nxt in "ahkloqrux" else "8"
            elif prev in "sz":
                code = "8"
            elif nxt in "ahkoqux":
                code = "4"
            else:
                code = "8"
        elif c == "x":
            code = "8" if prev in "ckq" else "48"
        elif c == "l":
            code = "5"
        elif c in "mn":
            code = "6"
        elif c == "r":
            code = "7"
        elif c in "sz":
            code = "8"
        else:
            code = ""
        codes.append(code)
    dedup = []
    for ch in "".join(codes):
        if not dedup or dedup[-1] != ch:
            dedup.append(ch)
    if not dedup:
        return ""
    return dedup[0] + "".join(ch for ch in dedup[1:] if ch != "0")


def _fuzzy(code: str, n: str, e: _Entry) -> bool:
    if abs(len(n) - len(e.norm)) > 4:
        return False
    dist = bounded_levenshtein(n, e.norm, 4)
    ratio = dist / max(len(n), len(e.norm), 1)
    if dist > 4:
        return False
    if e.domain:
        # Branchenbegriffe strenger: Abkürzungen nie unscharf, sonst kleine Abweichungen
        if e.abbreviation:
            return False
        ln = len(e.norm)
        if code == e.code:
            return (ln >= 5 and dist <= 1) or (ln >= 10 and ratio <= 0.25)
        return (ln >= 9 and dist <= 1) or (ln >= 14 and ratio <= 0.15)
    if code == e.code:
        return dist <= 1 if len(e.norm) < 5 else ratio <= 0.4
    return len(e.norm) >= 8 and ratio <= 0.15


def _inflected(words: list[str], term_words: list[str]) -> bool:
    """Ob die Wörter eine gebeugte Form des Begriffs sind (jedes Wort gleich oder mit anderer Beugungsendung)."""
    if len(term_words) != len(words):
        return False
    found = False
    for a, b in zip(words, term_words):
        fa, fb = flat(a), flat(b)
        if fa == fb:
            continue
        # gleicher Stamm, andere Endung ("betreuten" ~ "Betreutes", "Hilfepläne" ~ "Hilfeplan")
        if not (_stems(fa) & _stems(fb)):
            return False
        found = True
    return found


def _other_compound(long: str, short: str) -> bool:
    """[long] enthält [short] als Teil eines anderen Kompositums (vorn ergänzt oder mind. 3 Buchstaben hinten)."""
    if len(long) <= len(short) or short not in long:
        return False
    return not long.startswith(short) or len(long) - len(short) >= 3


# Endungen, an denen ein Adjektiv zu erkennen ist ("erste", "volle", "sozialgerechtes")
ADJ_END = ("e", "en", "es", "em")


def adjective_like(w: str, initial: bool) -> bool:
    """Wort sieht aus wie ein Adjektiv: klein geschrieben (oder am Satzanfang) mit Adjektivendung."""
    return len(w) >= 3 and (w[0].islower() or initial) and w.lower().endswith(ADJ_END)


def exact_join(words: list[str], target: str) -> bool:
    """Die Wörter ergeben den Begriff genau, auch ohne Adjektivendung vorn ("kommunale Aufsicht" →
    Kommunalaufsicht, "klage Schrift" → Klageschrift); "volle Verantwortung" ≠ Fallverantwortung."""
    rest = "".join(flat(w) for w in words[1:])
    first = flat(words[0])
    if first + rest == target:
        return True
    return any(first.endswith(e) and first[:-len(e)] + rest == target for e in ADJ_END)


def sentence_initial(text: str, start: int) -> bool:
    """Ob an [start] ein Satz beginnt (davor nichts oder Satzzeichen)."""
    before = text[:start].rstrip()
    return not before or before[-1] in ".!?:"


def _rest_far(a: str, b: str) -> bool:
    """Rest nach dem Adjektiv weicht mehr als einen Laut je 8 Buchstaben ab ("Gegebenheiten" ≠ Angelegenheiten)."""
    lim = max(1, len(b) // 8)
    return bounded_levenshtein(a, b, lim) > lim


def _match(s: _Span, e: _Entry, known: set[str], forms: set[str] = frozenset()) -> int:
    n = s.norm
    if n == e.norm:
        if s.text == e.term:
            return NO
        # Branchenbegriff: nur Groß-/Kleinschreibung des ersten Buchstabens
        if e.domain and len(s.text) == len(e.term) and s.text[1:] == e.term[1:]:
            return NO
        return PLAIN
    if abs(len(n) - len(e.norm)) > 5:   # schneller Ausschluss (Abstand > 4)
        return NO
    if e.words == 1 and n in PROTECTED:
        return NO
    if n in known:
        return NO
    if e.domain and (n in branchen.protected_norms() or _inflected(s.words, e.term_words)):
        return NO
    if e.domain and len(s.words) == 1 and s.stem_set & forms:
        return NO
    # anderes Kompositum mit dem Begriff darin ("Absturzprotokoll" ≠ "Sturzprotokoll"); einzelne
    # angehängte Laute ("Bradenskalar") sind dagegen Erkennungsfehler
    if e.domain and (_other_compound(n, e.norm) or _other_compound(e.norm, n)):
        return NO
    if e.domain and len(s.words) == 1 and e.term[:1].isupper() and adjective_like(s.text, False):
        return NO   # klein geschriebenes Adjektiv ("sozialgerechtes") wird kein Fachbegriff
    if e.domain and len(s.words) > 1:
        tw = e.term_words
        if any(norm(a) != norm(b) for a, b in zip(s.words, tw) if norm(b) in NO_JOIN):
            return NO   # Artikel gehört zum Begriff ("Der Paritätische"), "die Paritätische …" bleibt
        if flat(s.words[0]) != flat(tw[0]) and _stems(flat(s.words[0])) & _stems(flat(tw[0])) and \
                _rest_far(flat("".join(s.words[1:])), flat("".join(tw[1:]))):
            return NO   # gebeugtes Adjektiv vor anderem Wort ("sozialen Gegebenheiten") bleibt
    if _fuzzy(s.code, n, e):
        return PLAIN
    if n.endswith("s") and not e.norm.endswith("s") and len(n) > 4:
        base = n[:-1]
        if base == e.norm:
            return GENITIVE if s.text[:-1] != e.term else NO
        if _fuzzy(cologne_phonetic(s.text[:-1]), base, e):
            return GENITIVE
    return NO


def _joined(s: _Span, e: _Entry, forms: set[str] = frozenset()) -> str | None:
    """Getrennt erkanntes Kompositum ("Pflege Kasse") als Einwortbegriff (siehe Vocabulary.kt)."""
    n = s.norm
    if abs(len(n) - len(e.norm)) > 4:
        return None
    if any(norm(w) in NO_JOIN for w in s.words):   # "Mitarbeit der Vertretung" bleibt
        return None
    if e.domain and adjective_like(s.words[0], s.initial) and not exact_join(s.words, flat(e.norm)):
        return None   # "volle Verantwortung", "Erste Gespräche" bleiben
    if n == e.norm:
        return e.term
    if not e.domain or len(e.norm) < 10 or s.code != e.code:
        return None
    if n in branchen.protected_norms() or _inflected([n], [e.norm]):
        return None
    # ein Teil ist selbst ein Begriff: richtig getrennt ("die gesamte Mitarbeitervertretung")
    if any(x in forms for w in s.words for x in _stems(flat(w))):
        return None
    dist = bounded_levenshtein(n, e.norm, 4)
    return e.term if dist <= 4 and dist / max(len(n), len(e.norm)) <= 0.2 else None


def _entries(terms: list[str], domain: bool) -> list[_Entry]:
    return list(_entries_cached(tuple(terms), domain))


@lru_cache(maxsize=16)
def _entries_cached(terms: tuple[str, ...], domain: bool) -> tuple[_Entry, ...]:
    out = []
    for t in terms:
        words = WORD.findall(t)
        if words and len(t) >= 4:
            out.append(_Entry(t, len(words), norm(t), cologne_phonetic(t), domain))
    return tuple(out)


NUMBER_WORDS = ["eins", "zwei", "drei", "vier", "fünf", "sechs", "sieben", "acht", "neun",
                "zehn", "elf", "zwölf", "dreizehn", "vierzehn"]
ROMAN = ["I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X", "XI", "XII", "XIII", "XIV"]
_SGB = re.compile(r"(?<![^\W_])(SGB|Sozialgesetzbuch)[ -]+(1[0-4]|[1-9]|" + "|".join(NUMBER_WORDS) +
                  r")(?![^\W_])", re.IGNORECASE)


def sgb_numerals(text: str) -> str:
    """"SGB 11", "SGB elf" → "SGB XI"."""
    def repl(m: re.Match) -> str:
        v = m.group(2).lower()
        n = int(v) if v.isdigit() else NUMBER_WORDS.index(v) + 1
        book = "SGB" if m.group(1).lower() == "sgb" else "Sozialgesetzbuch"
        return f"{book} {ROMAN[n - 1]}"
    return _SGB.sub(repl, text)


def correct(text: str, own: list[str], domain: list[str] | None = None, second: bool = True) -> str:
    """Eigene Begriffe ([own], Vorrang) und Branchen-Wortschatz ([domain], strengere Regeln).
    Mit Branchen-Wortschatz folgt der zweite Schritt (fachkorrektur.correct); [second]=False nur für Messungen."""
    domain = domain or []
    out = _correct(text, own, domain)
    if domain and second:
        from . import fachkorrektur
        out = fachkorrektur.correct(out, domain, own)
    return out


_AFTER_TITLE = re.compile(r"(?<![^\W\d_])(?:Frau|Herrn?)\s+(?:Dr\.\s+)?$")


_NAME_PART = re.compile(r"[A-ZÄÖÜ][a-zäöüß]")


def _name_like(term: str) -> bool:
    """Kann [term] ein Name sein (ein Wortteil groß-klein wie „Graf“, „de Vries“, „McDonald“; nicht „GMAV“)?"""
    return bool(_NAME_PART.search(term))


def _correct(text: str, own: list[str], domain: list[str]) -> str:
    if not text.strip() or (not own and not domain):
        return text
    src = sgb_numerals(text) if domain else text
    own_entries = _entries(own, False)
    own_norms = {e.norm for e in own_entries}
    entries = own_entries + [e for e in _entries(domain, True) if e.norm not in own_norms]
    # nach „Frau/Herr“ nur Namen einsetzen: kein Fachbegriff, auch nicht aus dem eigenen Wörterbuch („GMAV“)
    domain_norms = {norm(t) for t in domain}
    no_name = {id(e) for e in entries if e.domain or e.norm in domain_norms or not _name_like(e.term)}
    entries.sort(key=lambda e: -e.words)   # stabil: eigene Begriffe vor Branchenbegriffen
    if not entries:
        return src
    known = {e.norm for e in entries}
    forms = {x for e in entries for x in _stems(flat(e.norm))} if domain else set()
    tokens = list(WORD.finditer(src))
    cache: dict[tuple[int, int], _Span | None] = {}

    def span(i: int, n: int) -> _Span | None:
        key = (i, n)
        if key not in cache:
            first, last = tokens[i], tokens[i + n - 1]
            t = src[first.start():last.end()]
            cache[key] = None if n > 1 and any(c in ".,;:!?" for c in t) else \
                _Span(t, first.start(), last.end(), [m.group() for m in tokens[i:i + n]],
                      sentence_initial(src, first.start()))
        return cache[key]

    # Kandidaten nach Wortzahl und Länge vorsortiert: nur Einträge mit ähnlicher Länge werden geprüft
    by_len: dict[tuple[int, int], list[int]] = {}
    for idx, e in enumerate(entries):
        by_len.setdefault((e.words, len(e.norm)), []).append(idx)
    word_counts = list(dict.fromkeys(e.words for e in entries))

    def candidates(words: int, ln: int, tol: int, offset: int, out_: list[int]) -> None:
        for x in range(ln - tol, ln + tol + 1):
            for idx in by_len.get((words, x), ()):
                if offset == 0 or entries[idx].joinable:
                    out_.append(idx * 4 + offset)

    out, pos, i = [], 0, 0
    while i < len(tokens):
        used, replacement = 0, ""
        pairs: list[int] = []
        for k in word_counts:
            if i + k > len(tokens):
                continue
            s = span(i, k)
            if s is None:
                continue
            candidates(k, len(s.norm), 5, 0, pairs)
            if k == 1:
                for extra in (1, 2):
                    if i + 1 + extra > len(tokens):
                        break
                    sj = span(i, 1 + extra)
                    if sj is None:
                        break
                    candidates(1, len(sj.norm), 4, extra, pairs)
        titled = bool(_AFTER_TITLE.search(src, max(0, tokens[i].start() - 16), tokens[i].start()))
        for p in sorted(pairs):
            e = entries[p // 4]
            if titled and id(e) in no_name:   # nach „Frau/Herr“ steht ein Name, kein Fachbegriff („Frau Gmav“ ≠ GMAV)
                continue
            w = e.words + p % 4
            s = span(i, w)
            if w == e.words:
                m = _match(s, e, known, forms)
                r = e.term if m == PLAIN else e.term + "s" if m == GENITIVE else None
            else:
                r = _joined(s, e, forms)
            if r is not None:
                used, replacement = w, r
                break
        if used:
            s = span(i, used)
            out.append(src[pos:s.start])
            out.append(replacement)
            pos = s.end
            i += used
        else:
            i += 1
    out.append(src[pos:])
    names = [e for e in own_entries if id(e) not in no_name]
    return _addressed_names(_garbled_address("".join(out), names), names, known)


_GARBLED = re.compile(r"(?<![^\W\d_])(Rau|Fau|Frao|Hehr|Her)([^\W\d_A-ZÄÖÜ]*)(?:\s+([^\W\d_](?:[^\W\d_]|-)*))?(?![^\W\d_])")


def _garbled_address(text: str, own: list[_Entry]) -> str:
    """Verstümmelte Anrede vor einem eigenen Namen („Rau Wolf“, „Rausch mit“ für Frau Schmidt) wird zu
    „Frau/Herr <Name>“ (gleich geschrieben oder gleich klingend). Wie Vocabulary.garbledAddress."""
    names = [e for e in own if e.words == 1 and e.term[:1].isupper() and len(e.norm) >= 4]
    if not names:
        return text

    def name_of(rest: str) -> str | None:
        n = norm(rest)
        if len(n) < 4:
            return None
        hit = next((e.term for e in names if e.norm == n), None)
        if hit:
            return hit
        s = sound(rest)
        same = [e.term for e in names if sound(e.term) == s]
        return same[0] if len(same) == 1 else None

    def repl(m: re.Match) -> str:
        head, tail, nxt = m.group(1), m.group(2), m.group(3) or ""
        title = "Herr" if head.startswith("H") else "Frau"
        if not tail and nxt and nxt[0].isupper():
            n = name_of(nxt)
            return f"{title} {n}" if n else m.group(0)
        if tail and head == "Rau":
            n = name_of(tail + nxt)
            if n:
                return f"Frau {n}"
            n = name_of(tail)
            if n:
                return f"Frau {n}" + (f" {nxt}" if nxt else "")
        return m.group(0)
    return _GARBLED.sub(repl, text)


_ADDRESSED = re.compile(r"(?<![^\W\d_])(Frau|Herrn?)\s+([A-ZÄÖÜ][^\W\d_-]*(?:-[^\W\d_]+)*)(?![^\W\d_])")


def _addressed_names(text: str, own: list[_Entry], known: set[str]) -> str:
    """Name nach "Frau"/"Herr", der in keiner Liste steht: klanglich eindeutig ein eigener Name ([sound],
    höchstens 2 Abweichungen und 30 %) wird ersetzt ("Herr Jemats" für Yilmaz). Wie Vocabulary.kt."""
    names = [e for e in own if e.words == 1 and e.term[:1].isupper() and len(e.norm) >= 4]
    if not names:
        return text

    def repl(m: re.Match) -> str:
        heard = m.group(2)
        if not 3 <= len(heard) <= 31:
            return m.group(0)
        n = norm(heard)
        if n in known or n in PROTECTED:
            return m.group(0)
        best = _sound_match(heard, names)
        return f"{m.group(1)} {best.term}" if best else m.group(0)
    return _ADDRESSED.sub(repl, text)


def _sound_match(heard: str, names: list[_Entry]) -> _Entry | None:
    """Klanglich eindeutig nächster Name (höchstens 2 Abweichungen und 30 %, kein Gleichstand) oder None."""
    if not names:
        return None
    n, h = norm(heard), sound(heard)
    scored = sorted(((e, levenshtein(h, sound(e.term))) for e in names), key=lambda x: x[1])
    best, dist = scored[0]
    second = scored[1][1] if len(scored) > 1 else 1 << 30
    ok = dist <= 2 and best.norm != n and dist / max(len(h), len(sound(best.term))) <= 0.3 and second > dist
    return best if ok else None


def name_for(heard: str, names: list[str]) -> str | None:
    """Ein nach "Herr"/"Frau" gehörtes Wort als Name aus names: gleich geschrieben oder klanglich eindeutig
    (wie Vocabulary.nameFor)."""
    n = norm(heard)
    if len(n) < 2:
        return None
    single = [x.strip() for x in names if " " not in x.strip() and _name_like(x.strip())]
    for x in single:
        if norm(x) == n:
            return x
    if not 3 <= len(heard) <= 31 or n in PROTECTED:
        return None
    best = _sound_match(heard, _entries([x for x in single if len(norm(x)) >= 4], False))
    return best.term if best else None


def sound(name: str) -> str:
    """Lautschrift für Namen: y/j, z/ts, dt/t, ph/f, v/f, ck/k, Dehnungs-h und Doppelbuchstaben angeglichen."""
    s = flat(name)
    for a, b in (("sch", "S"), ("ph", "f"), ("th", "t"), ("dt", "t"), ("tz", "z"), ("ck", "k"), ("v", "f"),
                 ("w", "v"), ("z", "ts"), ("ie", "i")):
        s = s.replace(a, b)
    s = re.sub(r"^y(?=[aeiou])", "j", s).replace("y", "i")
    s = re.sub(r"(?<=[aeiou])h(?![aeiou])", "", s)
    out = []
    for c in s:
        if not out or out[-1] != c:
            out.append(c)
    return "".join(out)


@lru_cache(maxsize=65536)
def _stems(w: str) -> frozenset[str]:
    """Wort und seine Formen ohne Beugungsendung (Stamm mindestens 4 Buchstaben)."""
    out = {w}
    for suf in INFLECTION:
        if w.endswith(suf) and len(w) - len(suf) >= 4:
            out.add(w[:-len(suf)])
    return frozenset(out)


NAH_SCHWELLE = 0.85   # wie FachStellen.HOCH_AEHNLICH: so ähnlich, dass ein Hörfehler naheliegt
NAH_MAX = 8


def nahe_begriffe(text: str, domain: list[str], schon: set[str] | None = None) -> list[str]:
    """Branchenbegriffe, die im Transkript wohl verhört wurden („neuen Sitzer“ → Neunsitzer, „Pflegekart“ →
    Pflegegrad): beste Vorschläge der offenen Fachbegriff-Stellen (fach_zweitdurchgang.stellen, Satz für Satz) ab
    NAH_SCHWELLE. Sie gehen nur als richtige Schreibweise an das Sprachmodell, das sie im Protokoll verwendet,
    wenn sie zum Zusammenhang passen; das Transkript bleibt unverändert. Nicht vorgeschlagen: gebeugte Formen
    eines Branchenbegriffs und Stellen, die selbst einen (Ein-Wort-)Begriff enthalten („Eingruppierung“ ist kein verhörtes
    „Umgruppierung“), einzelne kleingeschriebene Wörter („eigentlich“ ≠ Eigenmittel) und Stellen mit anderem Anlaut
    („Einstellung“ ≠ Freistellung)."""
    from . import fach_zweitdurchgang as fz
    if not domain:
        return []
    dom_stems: set[str] = set()
    for t in domain:
        ws = WORD.findall(t)
        if len(ws) == 1:                 # nur Ein-Wort-Begriffe („Neues Begutachtungsassessment“ sperrt nicht „neuen“)
            dom_stems |= _stems(flat(ws[0]))
    seen = {x.lower() for x in schon or ()}
    # schon erkannte Begriffe als Wortfolgen: eine Stelle, die einen davon enthält, ist kein Hörfehler („SGB XI“ ≠ SGB XII)
    da = [f" {' '.join(flat(w) for w in WORD.findall(x))} " for x in schon or () if WORD.findall(x)]
    out: list[str] = []
    for line in text.split("\n"):
        if len(out) >= NAH_MAX:
            break
        for st in fz.stellen(line, domain):
            term, score = st.vorschlaege[0]
            ws = WORD.findall(st.window)
            if score < NAH_SCHWELLE or term.lower() in seen or not ws:
                continue
            if any(_stems(flat(w)) & dom_stems for w in ws):
                continue
            fenster = f" {' '.join(flat(w) for w in ws)} "
            if any(d in fenster for d in da):
                continue
            if len(ws) == 1 and not ws[0][:1].isupper():
                continue
            if flat(ws[0])[:1] != flat(term)[:1]:   # Hörfehler behalten fast immer den Anlaut
                continue
            seen.add(term.lower())
            out.append(term)
    return out[:NAH_MAX]


def for_prompt(text: str, own: list[str], domain: list[str], limit: int = 60) -> list[str]:
    """Eigene Begriffe plus die Branchenbegriffe, die im Transkript vorkommen (auch gebeugt), plus
    wohl verhörte Branchenbegriffe (nahe_begriffe)."""
    own_clean = clean_terms(own)
    if not domain:
        return own_clean[:limit]
    own_norms = {norm(t) for t in own_clean}
    tokens = [flat(m.group()) for m in WORD.finditer(text)]
    token_stems = [_stems(t) for t in tokens]
    index: dict[str, set[int]] = {}
    for i, st in enumerate(token_stems):
        for x in st:
            index.setdefault(x, set()).add(i)

    def at(i: int, w: str) -> bool:
        return i < len(tokens) and (tokens[i] == w or (len(w) > 3 and any(x in token_stems[i] for x in _stems(w))))

    hits, seen = [], set()
    for term in domain:
        words = [flat(x) for x in WORD.findall(term)]
        if not words or norm(term) in own_norms or term.lower() in seen:
            continue
        first = words[0]
        if len(first) > 3:
            starts = {p for x in _stems(first) for p in index.get(x, ())}
        else:
            starts = {p for p in index.get(first, ()) if tokens[p] == first}
        if any(all(at(s + j, words[j]) for j in range(len(words))) for s in starts):
            hits.append(term)
            seen.add(term.lower())
    nah = nahe_begriffe(text, domain, hits + own_clean)
    return (own_clean + hits + nah)[:limit]
