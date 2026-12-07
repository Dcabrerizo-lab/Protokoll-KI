"""Zweiter Korrekturschritt für den Branchen-Wortschatz (Port von engine/Fachkorrektur.kt, muss gleich arbeiten).

Nach der vorsichtigen Korrektur (vocabulary.correct) bleiben vor allem drei Fehlerarten übrig:
  1. buchstabierte Abkürzungen ("be te ha ge", "B T H G", "WFBN" für WfbM),
  2. lange Fachwörter mit mehreren Lautfehlern oder zerlegt in normale Wörter
     ("Mitarbeit der Versammlung", "Zugebinn Ausgleich", "Kostenträge"),
  3. abgeschnittene Endungen ("Blutentnah", "Quartalsabrechn").
Abgleich über Fenster aus 1–4 Wörtern: Schreibweise (Editierdistanz) UND Klang (Kölner Phonetik, als
Folge verglichen) müssen nah sein; häufige richtige Wörter (Schutzliste) werden nie ersetzt.
"""
from __future__ import annotations

import re
import unicodedata
from dataclasses import dataclass
from functools import lru_cache

from . import branchen
from .vocabulary import WORD, NO_JOIN, _inflected, _other_compound, _stems, adjective_like, bounded_levenshtein, \
    cologne_phonetic, exact_join, flat, norm, sentence_initial

# Deutsche Buchstabennamen, wie die Spracherkennung sie schreibt
LETTERS = {
    "a": "a", "ah": "a", "be": "b", "beh": "b", "ce": "c", "ze": "c", "zeh": "c", "tse": "c", "de": "d", "deh": "d",
    "e": "e", "eh": "e", "ef": "f", "eff": "f", "ge": "g", "geh": "g", "ha": "h", "hah": "h", "i": "i", "ih": "i",
    "jot": "j", "ka": "k", "kah": "k", "el": "l", "ell": "l", "em": "m", "emm": "m", "en": "n", "enn": "n",
    "o": "o", "oh": "o", "pe": "p", "peh": "p", "ku": "q", "kuh": "q", "er": "r", "err": "r", "es": "s", "ess": "s",
    "te": "t", "teh": "t", "u": "u", "uh": "u", "vau": "v", "fau": "v", "we": "w", "weh": "w", "ix": "x",
    "zett": "z", "ä": "a", "ö": "o", "ü": "u",
}
# Buchstaben, die beim Buchstabieren leicht verwechselt werden (m/n, b/p, d/t, f/v/w, g/k/c, s/z/c)
CONFUSABLE = ["mn", "bp", "dt", "fvw", "gkc", "scz"]
# Präpositionen, die die Erkennung in zerlegte Komposita einschiebt ("Folge für Ordnung", "Zustimmung zur
# Weigerung"); innen erlaubt, Artikel und Konjunktionen nie ("die Mitarbeit der Vertretung" bleibt)
INNER = {"an", "auf", "aus", "bei", "für", "im", "in", "mit", "nach", "um", "unter", "über", "vom", "von", "vor",
         "zu", "zum", "zur"}
_SEP = re.compile(r"^[\s\-–./]*$")
_NON_ALNUM = re.compile(r"[\W_]+")


@dataclass(frozen=True)
class _Term:
    term: str
    key: str                 # Buchstabenfolge ohne Umlaute/Trennzeichen ("mvgekd", "pflegegrad")
    code: str                # Kölner Phonetik
    abbrev: str              # Buchstaben der Abkürzungsteile ("ti" bei TI-Konnektor), leer ohne Abkürzung
    mixed: bool              # Abkürzung plus Wort ab 5 Buchstaben ("TI-Konnektor", "Langzeit-EKG")
    spelled: str             # reine Abkürzung buchstabiert ("btrvg" für BetrVG), sonst leer
    words: tuple[str, ...]


@lru_cache(maxsize=65536)
def key(s: str) -> str:
    """Vergleichsform: klein, ohne Umlaute, Akzente und Trennzeichen ("Demenzcafé" → "demenzcafe")."""
    return "".join(c for c in unicodedata.normalize("NFD", flat(s)) if not unicodedata.combining(c))


def _spelled(t: str) -> str:
    """Abkürzung buchstabiert: kleine Selbstlaute im Inneren fallen weg ("BetrVG" → "btrvg")."""
    out = [c for i, c in enumerate(t) if c.isalnum() and not (i > 0 and c in "aeiouäöü")]
    return key("".join(out))


def _is_abbrev_part(p: str) -> bool:
    return len(p) == 1 or any(c.isdigit() for c in p) or any(c.isupper() for c in p[1:])


@lru_cache(maxsize=16)
def _terms(domain: tuple[str, ...]) -> tuple[_Term, ...]:
    out = []
    for t in domain:
        parts = [p for p in _NON_ALNUM.split(t) if p]
        k = key(t)
        if len(k) < 2:
            continue
        ab = "".join(key(p) for p in parts if _is_abbrev_part(p))
        mixed = bool(ab) and any(not _is_abbrev_part(p) and len(p) >= 5 for p in parts)
        sp = _spelled(t) if ab and not mixed else ""
        out.append(_Term(t, k, cologne_phonetic(t), ab, mixed, sp if sp != k else "", tuple(WORD.findall(t))))
    return tuple(out)


def _loose(s: str) -> str:
    return _NON_ALNUM.sub(" ", s.lower()).strip()


def _confusable(a: str, b: str) -> bool:
    return any(a in g and b in g for g in CONFUSABLE)


def _caps_token(w: str) -> bool:
    """Wie eine Abkürzung geschrieben: mind. 2 Großbuchstaben oder Ziffer mit Buchstaben ("WFBN", "A1K", "TfÖD")."""
    return sum(c.isupper() for c in w) >= 2 or (any(c.isdigit() for c in w) and any(c.isalpha() for c in w))


def _letter_form(words: list[str]) -> tuple[str, int, int]:
    """Fenster als Buchstabenfolge: Buchstabennamen → Buchstabe, sonst Wort ohne Umlaute.
    Gibt (Folge, Zahl der Buchstabennamen, Zahl der Abkürzungs-Wörter) zurück."""
    out, names, caps = [], 0, 0
    for w in words:
        lw = w.lower()
        if lw in LETTERS and len(words) > 1:
            out.append(LETTERS[lw])
            names += 1
        else:
            out.append(key(w))
            caps += _caps_token(w)
    return "".join(out), names, caps


def _abbrev_match(form: str, names: int, caps: int, t: _Term, prefixes: dict[str, int]) -> bool:
    """Buchstabierte oder ähnlich geschriebene Abkürzung (nur Abkürzungen ohne langes Wort).
    [prefixes]: wie viele Begriffe mit dieser Buchstabenfolge beginnen."""
    if form == t.key or (form == t.spelled and caps >= 1):
        return names >= 2 or caps >= 1
    # letzter Buchstabe verschluckt, als Abkürzung geschrieben ("BTH" → BTHG)
    if caps >= 1 and names == 0 and len(form) >= 3 and len(t.key) == len(form) + 1 and t.key.startswith(form):
        return prefixes.get(form, 0) == 1   # eindeutig ("SGB" passt zu vielen Büchern: bleibt)
    # ein verwechselbarer Buchstabe bei längeren, groß geschriebenen Abkürzungen ("WFBN" → WfbM)
    if len(form) == len(t.key) >= 4 and caps >= 1 and names == 0:
        diff = [(a, b) for a, b in zip(form, t.key) if a != b]
        return len(diff) == 1 and _confusable(*diff[0])
    return False


def _head(s: str) -> str:
    """Anlaut ("pf" klingt wie "f": "Fliegekasse" ~ Pflegekasse)."""
    return "f" if s.startswith("pf") else s[:1]


_ORTHO = (("chs", "x"), ("cks", "x"), ("ks", "x"), ("th", "t"), ("ph", "f"), ("dt", "t"), ("y", "i"))


@lru_cache(maxsize=8192)
def ortho(s: str) -> str:
    """Schreibvarianten gleichen Klangs angeglichen (th/t, ph/f, chs/x, y/i, Doppelbuchstaben):
    "Tromboseprofylachse" und "Thromboseprophylaxe" werden gleich."""
    for a, b in _ORTHO:
        s = s.replace(a, b)
    return re.sub(r"(.)\1+", r"\1", s)


def _ortho_close(n: str, key_: str) -> bool:
    """Nach Angleichung der Schreibvarianten höchstens 15 % verschieden."""
    o, ot = ortho(n), ortho(key_)
    return bounded_levenshtein(o, ot, 3) / max(len(o), len(ot)) <= 0.15


def _close(n: str, code: str, t: _Term, k: int) -> tuple[int, int] | None:
    """Schreibweise und Klang nah genug: (Distanz, Klangdistanz) oder None. Strenger für mehrere Wörter."""
    ln = len(t.key)
    # abgeschnittenes Ende ("Blutentnah", "Quartalsabrechn"): höchstens 3 Buchstaben fehlen
    trunc = k == 1 and ln >= 10 and ln - len(n) <= 3 and t.key.startswith(n)
    if abs(len(n) - ln) > max(2, ln // 6) and not trunc:
        return None
    if _head(n) != _head(t.key) and code[:1] != t.code[:1]:
        return None
    d = bounded_levenshtein(n, t.key, 6)
    if d > 6:
        # gleicher Klang, nur Schreibvarianten ("Tromboseprofylachse"): höchstens 15 % nach Angleichung
        if k == 1 and ln >= 10 and code == t.code and _ortho_close(n, t.key):
            return d, 0
        return None
    dc = bounded_levenshtein(code, t.code, 3)
    r = d / max(len(n), ln)
    if k == 1:
        if ln < 10:   # kurze Begriffe (7–9 Buchstaben): nur ein Fehler
            ok = d <= 1 and dc <= 1
        else:   # längere bis ein Viertel, bei gleichem Klang 30 %
            ok = (r <= 0.25 and dc <= 1) or (r <= 0.3 and dc == 0)
            # gleicher Klang, nur Schreibvarianten ("Tromboseprofylachse"): höchstens 15 % nach Angleichung
            ok = ok or (dc == 0 and _ortho_close(n, t.key))
        ok = ok or trunc
    else:
        ok = d <= 1 or (r <= 0.15 and dc == 0) or (r <= 0.25 and dc == 0 and ln >= 12)
    return (d, dc) if ok else None


def part_of(words: list[str], t: _Term) -> bool:
    """Kurze Wörter des Fensters gehören zum Begriff ("Jugend und Auszubildendenvertretung")."""
    own = {w.lower() for w in t.words}
    return all(len(key(w)) >= 4 or w.lower() in INNER or w.lower() in own for w in words)


_AFTER_TITLE = re.compile(r"(?<![^\W\d_])(?:Frau|Herrn?)\s+(?:Dr\.\s+)?$")


def correct(text: str, domain: list[str], own: list[str] | None = None) -> str:
    """Zweiter Korrekturschritt (nach vocabulary.correct) mit dem Branchen-Wortschatz [domain].
    Eigene Begriffe und Namen ([own]) werden nie ersetzt."""
    if not text.strip() or not domain:
        return text
    terms = _terms(tuple(domain))
    mine = _terms(tuple(own or ()))
    exact = {t.term for t in terms} | {t.term for t in mine}
    keys = {t.key for t in terms} | {t.key for t in mine}
    forms = {x for t in terms + mine for x in _stems(t.key)}
    by_len: dict[int, list[_Term]] = {}
    for t in terms:
        by_len.setdefault(len(t.key), []).append(t)
    abbrevs = [t for t in terms if t.abbrev and not t.mixed]
    prefixes: dict[str, int] = {}
    for t in terms:
        for j in range(3, len(t.key)):
            prefixes[t.key[:j]] = prefixes.get(t.key[:j], 0) + 1
    protected = branchen.protected_norms()
    tokens = list(WORD.finditer(text))
    out, pos, i = [], 0, 0
    while i < len(tokens):
        if _AFTER_TITLE.search(text, max(0, tokens[i].start() - 16), tokens[i].start()):
            i += 1   # nach „Frau/Herr“ steht ein Name, kein Fachbegriff („Frau G-Maf“ ≠ GMAV)
            continue
        best = None   # ((Distanz, Klangdistanz, -Wörter), Wörter, Begriff)
        skip = 0
        for k in range(1, min(6, len(tokens) - i) + 1):
            if k > 1 and not _SEP.match(text[tokens[i + k - 2].end():tokens[i + k - 1].start()]):
                break
            words = [m.group() for m in tokens[i:i + k]]
            span = text[tokens[i].start():tokens[i + k - 1].end()]
            if span in exact:
                skip = k
            n = key(span)
            if not n:
                continue
            form, names, caps = _letter_form(words)
            if names + caps:
                for t in abbrevs:
                    if abs(len(form) - len(t.key)) <= 1 and _abbrev_match(form, names, caps, t, prefixes):
                        cand = ((0, 0, -k), k, t.term)
                        if best is None or cand[0] < best[0]:
                            best = cand
            # Funktionswörter nie am Rand, innen nur eingeschobene Präpositionen (oder Teil des Begriffs, s. u.)
            lows = [w.lower() for w in words]
            if k > 4 or (k > 1 and (lows[0] in NO_JOIN or lows[-1] in NO_JOIN)):
                continue
            inner = {w for w in lows[1:-1] if w in NO_JOIN}
            part = False   # enthält ein Wort, das selbst ein Begriff ist
            initial = sentence_initial(text, tokens[i].start())
            # Abkürzung mit Bindestrich davor ("EU-Haushaltsmittel", "GATT-Verhandlungen")
            hyphen = any("-" in w and any(_caps_token(p) for p in w.split("-")) for w in words)
            # zerlegt erkannte Teile sind Inhaltswörter ("man dann" ≠ Mandant, "Personal hat" ≠ Personalrat)
            short = k > 1 and any(len(key(w)) < 4 and w.lower() not in INNER for w in words)
            if k == 1:
                # gebeugte Form eines Begriffs bleibt, abgeschnittene ("Kostenträge") nicht
                if norm(span) in protected or n in keys or (_stems(n) & forms and not any(
                        x.startswith(n) for x in keys if len(x) > len(n))):
                    continue
            elif _stems(n) & forms and n not in keys:
                continue   # gebeugte Form eines Begriffs, getrennt geschrieben
            else:
                part = any(key(w) in keys or (len(key(w)) >= 6 and _stems(key(w)) & forms) for w in words)
            code = None
            tol = max(2, len(n) // 3)
            for ln in range(len(n) - tol, len(n) + tol + 1):
                for t in by_len.get(ln, ()):
                    if len(t.key) < 7 or (t.abbrev and not t.mixed):
                        continue
                    if n == t.key and _loose(span) == _loose(t.term):
                        continue   # nur Groß-/Kleinschreibung ("die medizinische Fachangestellte")
                    if k > 1:
                        if inner - INNER - {w.lower() for w in t.words}:
                            continue   # Artikel/Konjunktion innen, die nicht zum Begriff gehört
                        if _inflected(words, list(t.words)):
                            continue   # gebeugt ("der medizinische Dienst")
                        if len(t.words) > 1 and key(words[0]) != key(t.words[0]) and \
                                _stems(key(words[0])) & _stems(key(t.words[0])):
                            continue   # gebeugtes Adjektiv ("der eingeschränkten Mitbestimmung") bleibt
                        # Teil ist selbst ein Begriff ("die gesamte Mitarbeitervertretung"): nur ein vertauschter
                        # Laut ("Differential Blutbild"), keine angehängte Endung
                        if part and (len(n) != len(t.key) or bounded_levenshtein(n, t.key, 1) > 1):
                            continue
                    if not t.mixed:
                        if hyphen and "-" not in t.term:
                            continue   # "EU-Haushaltsmittel", "GATT-Verhandlungen" bleiben
                        if (n.startswith(t.key) and len(n) > len(t.key)) or _other_compound(n, t.key):
                            continue   # anderes Kompositum ("Initiativbericht" ≠ Initiativrecht)
                        if k == 1 and t.term[:1].isupper() and adjective_like(span, False):
                            continue   # klein geschriebenes Adjektiv
                        if k > 1 and (len(t.key) < 10 or (short and not part_of(words, t)) or
                                      (len(t.words) == 1 and adjective_like(words[0], initial) and
                                       not exact_join(words, t.key))):
                            continue   # "volle Verantwortung", "Erste Gespräche" bleiben
                    if t.mixed:
                        # Abkürzungsteil muss stimmen ("TI-Connector", "Landzeit EKG")
                        if not (form.startswith(t.abbrev) or form.endswith(t.abbrev)):
                            continue
                        m = _close(form, cologne_phonetic(form), t, 1)
                    else:
                        if code is None:
                            code = cologne_phonetic(span)
                        m = _close(n, code, t, k)
                    if m is not None:
                        cand = ((m[0], m[1], -k), k, t.term)
                        if best is None or cand[0] < best[0]:
                            best = cand
        if skip:   # schon richtig geschrieben: nie in ein längeres Fenster ziehen
            i += skip
        elif best is not None:
            k = best[1]
            out.append(text[pos:tokens[i].start()])
            out.append(best[2])
            pos = tokens[i + k - 1].end()
            i += k
        else:
            i += 1
    out.append(text[pos:])
    return "".join(out)
