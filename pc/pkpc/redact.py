"""Personenbezogene Angaben schwärzen (Port von privacy/Redactor.kt der App).

1. Muster (immer): Telefonnummern → „[Telefon]“, E-Mail → „[E-Mail]“, IBAN → „[IBAN]“,
   Geburtsdaten → „[Geburtsdatum]“, Straße + Hausnummer → „[Adresse]“.
2. Begriffe aus ``m.sensitive_terms``: Namen werden konsistent zu „Person A“, „Person B“ …,
   andere Begriffe zu „[geschwärzt]“ (ganze Wörter, Groß-/Kleinschreibung egal, Genitiv-s,
   Anrede wird mitersetzt; aus „Anna Müller“ werden auch „Anna“ und „Müller“ erkannt).
"""
from __future__ import annotations

import re
from dataclasses import dataclass

from .model import Meeting

REDACTED = "[geschwärzt]"
PHONE = "[Telefon]"
EMAIL = "[E-Mail]"
IBAN = "[IBAN]"
BIRTHDATE = "[Geburtsdatum]"
ADDRESS = "[Adresse]"

_WS = re.compile(r"\s+")
_NB = r"(?<![^\W_])"        # kein Buchstabe/Ziffer davor
_NA = r"(?![^\W_])"         # kein Buchstabe/Ziffer danach
_UP = "A-ZÄÖÜÀ-ÖØ-ÞĀ-Ž"   # Großbuchstaben, auch Č, É, Ł … (Straßen- und Ortsnamen)
_LET = r"(?:[^\W\d_]|[.-])"   # Buchstabe, Punkt oder Bindestrich


def normalize(s: str) -> str:
    return _WS.sub(" ", s).strip().lower()


# ------------------------------------------------------------------ feste Muster

_MONTHS = "januar|februar|märz|maerz|april|mai|juni|juli|august|september|oktober|november|dezember"
_STREET_SUFFIX = r"straße|strasse|str\.|weg|platz|allee|gasse|damm|ring|ufer|chaussee|steig|pfad|markt"
_STREET_WORD = r"Straße|Strasse|Str\.|Weg|Platz|Allee|Gasse|Damm|Ring|Ufer|Chaussee|Steig|Pfad|Markt"
_HOUSE_NO = r"\d{1,4}(?:\s?[a-zA-Z](?![^\W\d_]))?"
_UNITS = (r"Stunden|Std\.?|Minuten|Min\.?|Tage|Tagen|Wochen|Monate|Monaten|Jahre|Jahren|"
          r"km|m|Meter|Mal|mal|Prozent|%|Euro|€|Uhr|Personen|Plätze|x")

RE_EMAIL = re.compile(r"(?<![\w.%+-])[\w.%+-]+@[\w-]+(?:\.[\w-]+)*\.[^\W\d_]{2,}")
RE_IBAN = re.compile(_NB + r"(?:[A-Z]{2}|de|De)\d{2}(?: ?[A-Z0-9]{4}){3,7}(?: ?[A-Z0-9]{1,3})?" + _NA)
RE_BIRTH = re.compile(
    _NB + r"((?i:geb\.|geboren(?:\s+am)?|geburtsdatum:?|geb\.-datum:?)\s*)"
    rf"(\d{{1,2}}\.\s?\d{{1,2}}\.\s?(?:\d{{4}}|\d{{2}})|\d{{1,2}}\.\s*(?i:{_MONTHS})\s+\d{{4}}|(?:19|20)\d{{2}})(?!\d)")
RE_ADDRESS = re.compile(
    _NB + rf"(?:[{_UP}]{_LET}*(?i:{_STREET_SUFFIX})|[{_UP}]{_LET}*\s+(?:{_STREET_WORD}))"
    rf"\s*{_HOUSE_NO}(?:\s?[-–/]\s?{_HOUSE_NO})?(?!\d)"
    rf"(?!\s*(?:{_UNITS})(?![^\W\d_]))"
    rf"(?:,?\s*\d{{5}}\s+[{_UP}][\w-]+)?")
RE_PHONE = re.compile(
    r"(?<![\w+])"
    r"(?:(?:\+|00)[1-9]\d{0,2}[ /-]*(?:\(0\)[ /-]*)?\(?\d{1,5}\)?|\(?0[1-9]\d{1,4}\)?)"
    r"(?:[ /-]*\d){4,12}(?!\d)")


def apply_patterns(text: str, sink=None, keep: frozenset = frozenset()) -> str:
    """sink(original, ersatz): meldet jede Fundstelle (Vorschau); keep: normalisierte Fundstellen,
    die stehen bleiben sollen (in der Vorschau abgewählt)."""
    def sub(rx: re.Pattern, repl: str, t: str) -> str:
        def f(mr: re.Match) -> str:
            if normalize(mr.group(0)) in keep:
                return mr.group(0)
            if sink:
                sink(mr.group(0).strip(), repl)
            return repl
        return rx.sub(f, t)

    def birth(mr: re.Match) -> str:
        if normalize(mr.group(2)) in keep:
            return mr.group(0)
        if sink:
            sink(mr.group(2), BIRTHDATE)
        return mr.group(1) + BIRTHDATE

    t = sub(RE_EMAIL, EMAIL, text)
    t = sub(RE_IBAN, IBAN, t)
    t = RE_BIRTH.sub(birth, t)
    t = sub(RE_ADDRESS, ADDRESS, t)
    return sub(RE_PHONE, PHONE, t)


# ------------------------------------------------------------------ Begriffe

_HONORIFIC = re.compile(r"^(?:(?:frau|herrn?)\s+|(?:fr|hr|dr|prof|med)\.\s*)+", re.I)
_PREFIX = r"((?:(?i:frau|herrn?)\s+|(?i:fr|hr|dr|prof|med)\.\s*)*)"
_TRIM = "\"'„“”‚‘’,;:!?()[]{}<>«»"
_PARTICLES = {"von", "van", "vom", "de", "der", "den", "zu", "zur", "di", "da", "du", "le", "la", "ten", "ter", "y"}
_NOT_NAME = _PARTICLES | {"frau", "herr", "herrn", "dr.", "prof.", "fr.", "hr."}
_ORG_WORDS = {
    "gmbh", "ggmbh", "ag", "kg", "ohg", "e.v.", "ev", "stadt", "gemeinde", "landkreis", "kreis",
    "jugendamt", "sozialamt", "jobcenter", "finanzamt", "polizei", "caritas", "diakonie", "awo", "drk",
    "diabetes", "demenz", "depression", "krebs", "asthma", "adhs", "autismus", "epilepsie", "sucht",
    "hiv", "aids", "schizophrenie", "borderline", "alzheimer"}
_ORG_SUFFIXES = [
    "straße", "strasse", "weg", "platz", "allee", "gasse", "klinik", "klinikum", "krankenhaus",
    "pflegeheim", "altenheim", "wohnheim", "schule", "kita", "kindergarten", "praxis", "zentrum",
    "amt", "gericht", "bank", "verein", "stiftung", "verband", "station", "abteilung", "kasse",
    "versicherung", "gruppe", "tion", "sion", "ität", "ismus", "schaft", "heit", "keit", "itis", "ose"]


def letters(i: int) -> str:
    """A … Z, AA, AB, …"""
    out = ""
    n = i
    while True:
        out = chr(ord("A") + n % 26) + out
        n = n // 26 - 1
        if n < 0:
            return out


def _name_chars(w: str, extra: str = "") -> bool:
    return all(c.isalpha() or c in "-'’" + extra for c in w)


def looks_like_person(core: str) -> bool:
    if any(c.isdigit() for c in core):
        return False
    words = [w for w in core.split(" ") if w]
    if not words or len(words) > 4:
        return False
    for i, w in enumerate(words):
        lw = w.lower()
        if lw in _ORG_WORDS:
            return False
        if any((lw.endswith(s) and len(lw) >= len(s) + 3) or (lw == s and len(s) >= 5) for s in _ORG_SUFFIXES):
            return False
        if 1 <= i < len(words) - 1 and lw in _PARTICLES:
            continue
        if not w[0].isupper():
            return False
        if len(w) >= 2 and all(c.isupper() or not c.isalpha() for c in w):
            return False
        if not _name_chars(w, "."):
            return False
    return True


def _is_name_word(w: str) -> bool:
    return len(w) >= 3 and w[0].isupper() and normalize(w) not in _NOT_NAME and _name_chars(w)


@dataclass
class _Target:
    replacement: str
    person: bool


@dataclass
class _Variant:
    text: str
    explicit: bool
    target: _Target


_SZ = re.compile("ß|ss", re.I)


def fold_sz(s: str) -> str:
    """„Weiß“ und „Weiss“ gelten als derselbe Begriff (Schlüssel für die Zuordnung der Fundstelle)."""
    return s.replace("ß", "ss")


def _esc(s: str) -> str:
    """Wie re.escape, aber ß und ss treffen sich gegenseitig („Frau Weiß“ schwärzt auch „Weiss“/„WEISS“)."""
    return "(?:ß|ss)".join(re.escape(p) for p in _SZ.split(s))


def _regex_for(variants) -> re.Pattern:
    alts = []
    for v in sorted(variants, key=lambda v: -len(v.text)):
        if v.explicit:
            alts.append("(?i:" + r"\s+".join(_esc(p) for p in v.text.split(" ")) + ")")
        else:   # erster Buchstabe exakt (groß), Rest beliebig
            alts.append(re.escape(v.text[0]) + "(?i:" + _esc(v.text[1:]) + ")")
    return re.compile(r"(?<![^\W_])" + _PREFIX + "(" + "|".join(alts) + r")((?:['’][sS]|[sS])?)(?![^\W_])")


class RedactionPlan:
    def __init__(self, regex: re.Pattern | None, targets: dict[str, _Target]):
        self.regex, self.targets = regex, targets
        self._folded = {fold_sz(k): v for k, v in reversed(list(targets.items()))}
        self.keep: frozenset = frozenset()      # normalisierte Fundstellen, die stehen bleiben

    def apply(self, text: str, sink=None) -> str:
        if not text or not text.strip():
            return text
        t = apply_patterns(text, sink, self.keep)
        if self.regex is None:
            return t

        def rep(mr: re.Match) -> str:
            target = self._target(mr.group(2))
            if target is None or normalize(mr.group(2)) in self.keep:
                return mr.group(0)
            if sink:
                sink(_WS.sub(" ", mr.group(2)), target.replacement)
            if target.person:
                return target.replacement + ("s" if mr.group(3) else "")
            return mr.group(1) + target.replacement
        return self.regex.sub(rep, t)

    def _target(self, found: str):
        n = normalize(found)
        return self.targets.get(n) or self._folded.get(fold_sz(n))

    def speaker_name(self, name: str, sink=None) -> str:
        if self.regex is None:
            return name
        mr = self.regex.search(name)
        if not mr or normalize(name) in self.keep or normalize(mr.group(2)) in self.keep:
            return name
        target = self._target(mr.group(2))
        if target is None:
            return name
        if sink:
            sink(name.strip(), target.replacement)
        return target.replacement

    @staticmethod
    def build(terms: list[str], participant_names: list[str], labeler=None) -> "RedactionPlan":
        """labeler: Platzhalter je Person (Name ohne Anrede, klein → „Person A“), None = A, B, … der Reihe nach."""
        entries = []     # (index, term, core, person)
        seen: set[str] = set()
        for raw in terms:
            term = _WS.sub(" ", raw).strip().strip(_TRIM).strip()
            if term.endswith(".") and len(term.rsplit(" ", 1)[-1]) > 5:
                term = term[:-1]
            if len(term) < 2 or normalize(term) in seen:
                continue
            seen.add(normalize(term))
            stripped = _HONORIFIC.sub("", term).strip()
            had = len(stripped) < len(term) and len(stripped) >= 2
            core = stripped if had else term
            entries.append((len(entries), term, core, had or looks_like_person(core)))
        if not entries:
            return RedactionPlan(None, {})

        multi = list(dict.fromkeys("p:" + normalize(c) for _, _, c, p in entries if p and " " in c))

        def key_of(e) -> str:
            _, _, core, person = e
            if not person:
                return "x:" + normalize(core)
            n = normalize(core)
            if " " in core:
                return "p:" + n
            hits = [k for k in multi if k[2:].split(" ")[0] == n or k[2:].split(" ")[-1] == n]
            return hits[0] if len(hits) == 1 else "p:" + n

        keys = {e[0]: key_of(e) for e in entries}
        labels: dict[str, str] = {}
        for e in entries:
            k = keys[e[0]]
            if e[3] and k not in labels:
                labels[k] = labeler(k[2:]) if labeler else "Person " + letters(len(labels))

        def target_of(e) -> _Target:
            return _Target(labels[keys[e[0]]], True) if e[3] else _Target(REDACTED, False)

        variants: dict[str, _Variant] = {}
        for e in entries:
            t = target_of(e)
            for v in (e[1], e[2]):
                n = normalize(v)
                if len(n) >= 2 and n not in variants:
                    variants[n] = _Variant(v, True, t)

        explicit = _regex_for(variants.values())
        protected: set[str] = set()
        for name in participant_names:
            if name.strip() and not explicit.search(name):
                protected |= {normalize(w) for w in name.split()}
        for name in participant_names:
            if not name.strip():
                continue
            mr = explicit.search(name)
            v = variants.get(normalize(mr.group(2))) if mr else None
            if v is None:
                continue
            clean = _WS.sub(" ", name).strip()
            n = normalize(clean)
            if len(n) >= 2 and n not in variants:
                variants[n] = _Variant(clean, True, v.target)

        derived: dict[str, tuple[str, set[str]]] = {}
        for e in entries:
            if not e[3] or " " not in e[2]:
                continue
            words = e[2].split(" ")
            for w in dict.fromkeys([words[0], words[-1]]):
                n = normalize(w)
                if not _is_name_word(w) or n in protected or n in variants:
                    continue
                derived.setdefault(n, (w, set()))[1].add(keys[e[0]])
        for n, (w, owners) in derived.items():
            t = _Target(labels[next(iter(owners))], True) if len(owners) == 1 else _Target(REDACTED, False)
            variants[n] = _Variant(w, False, t)
        return RedactionPlan(_regex_for(variants.values()), {k: v.target for k, v in variants.items()})


def _plan(m: Meeting, extra_terms, keep, terms, labeler=None) -> RedactionPlan:
    base = list(m.sensitive_terms) if terms is None else list(terms)
    plan = RedactionPlan.build(base + list(extra_terms or []), [s.name for s in m.speakers], labeler)
    plan.keep = frozenset(normalize(k) for k in (keep or []) if str(k).strip())
    return plan


def _apply_plan(m: Meeting, plan: RedactionPlan, sink=None) -> Meeting:
    """Alle Texte der Besprechung in derselben Reihenfolge wie Redactor.applyPlan der App
    (danach die Felder, die nur der PC hat: Ort, Leitung, Protokoll, weitere Fassungen)."""
    def r(text):
        return plan.apply(text, sink) if text else text

    def summary(s):
        return type(s)(r(s.overview),
                       [type(t)(r(t.title), [r(p) for p in t.points], list(t.refs)) for t in s.topics],
                       [r(d) for d in s.decisions], [r(d) for d in s.open_points],
                       list(s.decision_refs), list(s.open_point_refs))

    def task(t):
        return type(t)(**{**t.__dict__, "text": r(t.text), "owner": r(t.owner), "due": r(t.due),
                          "done_note": r(t.done_note)})

    title = r(m.title)
    agenda = [r(a) for a in m.agenda]
    speakers = [type(p)(p.id, plan.speaker_name(p.name, sink), p.profile_id) for p in m.speakers]
    s = summary(m.summary)
    tasks = [task(t) for t in m.tasks]
    follow = [type(f)(**{**f.__dict__, "text": r(f.text), "owner": r(f.owner)}) for f in m.follow_ups]
    segments = [type(g)(**{**g.__dict__, "text": r(g.text)}) for g in m.segments]
    error = r(m.error)
    loc, chair, taker = r(m.location), r(m.chair), r(m.minute_taker)
    versions = [type(v)(**{**v.__dict__, "role": r(v.role), "text": r(v.text),
                           "summary": summary(v.summary) if v.summary is not None else None,
                           "tasks": [task(t) for t in v.tasks]}) for v in m.versions]
    # Einwilligung: die Namen stünden sonst im Vermerk des Exports (wie die App)
    consent = (type(m.consent)(**{**m.consent.__dict__, "participants": [r(p) for p in m.consent.participants],
                                  "text": r(m.consent.text)}) if m.consent is not None else None)
    # vorab eingegebene Namen (Kalender/Aufnahme-Dialog) stünden sonst im Klartext in der Datei (wie die App)
    participants = [r(p) for p in m.participants]
    # Notizen und erkannter Fototext stehen im Export (note_block); Fotos selbst lassen sich nicht schwärzen:
    # der geschwärzte Export lässt sie weg (image=None, wie die App)
    notes = [type(n)(**{**n.__dict__, "text": r(n.text), "ocr": r(n.ocr)}) for n in m.notes]
    return m.copy(notes=notes, title=title, agenda=agenda, speakers=speakers, summary=s, tasks=tasks, follow_ups=follow,
                  segments=segments, error=error, location=loc, chair=chair, minute_taker=taker,
                  versions=versions, consent=consent, participants=participants, sensitive_terms=[])


def redact(m: Meeting, extra_terms: list[str] | None = None, keep: list[str] | None = None,
           terms: list[str] | None = None, labeler=None) -> Meeting:
    """Kopie der Besprechung mit geschwärzten Texten; ``sensitive_terms`` wird geleert.

    terms: ersetzt ``m.sensitive_terms`` (Auswahl aus der Vorschau, None = Begriffe der Besprechung);
    keep: Fundstellen, die stehen bleiben (in der Vorschau abgewählt, z. B. eine Telefonnummer der Einrichtung).
    """
    return _apply_plan(m, _plan(m, extra_terms, keep, terms, labeler))


def preview(m: Meeting, extra_terms: list[str] | None = None, keep: list[str] | None = None,
            terms: list[str] | None = None) -> list[tuple[str, str]]:
    """Was beim Schwärzen ersetzt würde: (Original, Ersatz), je Fundstelle einmal (Groß-/Kleinschreibung
    egal), in Reihenfolge des Auftretens (wie Redactor.preview der App)."""
    found: dict[str, tuple[str, str]] = {}

    def sink(original: str, replacement: str) -> None:
        k = normalize(original)
        if k and k not in found:
            found[k] = (original, replacement)
    _apply_plan(m, _plan(m, extra_terms, keep, terms), sink)
    return list(found.values())


_GENERIC_SPEAKER = re.compile(r"^(?:person|sprecher(?:in)?|speaker|teilnehmer(?:in)?)\s*\d+$|^ich$", re.I)


def suggested_terms(m: Meeting) -> list[dict]:
    """Vorschlag für „Geschwärzt exportieren“: erkannte sensible Begriffe und die Namen der Teilnehmenden
    (auch Leitung und Protokollführung). Allgemeine Namen wie „Person 2“ bleiben weg."""
    out: list[dict] = []
    seen: set[str] = set()

    def add(term: str, source: str) -> None:
        t = _WS.sub(" ", term or "").strip()
        if len(t) >= 2 and normalize(t) not in seen and not _GENERIC_SPEAKER.match(t):
            seen.add(normalize(t))
            out.append({"term": t, "source": source})
    for t in m.sensitive_terms:
        add(t, "Erkannt")
    for p in m.speakers:
        add(p.name, "Teilnehmende")
    for t in (m.chair, m.minute_taker):
        add(t, "Teilnehmende")
    return out
