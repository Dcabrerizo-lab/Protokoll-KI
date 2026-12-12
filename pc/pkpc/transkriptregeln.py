"""Regeln zur Nachbearbeitung der Aufgaben anhand des Transkripts, wortgleich mit engine/TranscriptRules.kt der App
(nur der Teil, den die Aufgaben-Nachbearbeitung braucht): Zusagen und Aufträge im Gespräch erkennen und als Aufgabe
formulieren, Fristen nur übernehmen, wenn sie im Gespräch stehen, Ablauf der Sitzung und Erledigtes aussortieren.
Prüfung über app/src/test/resources/aufgaben_paritaet.json (pc/tools/make_aufgaben_golden.py)."""
from __future__ import annotations

import re
from dataclasses import dataclass, replace
from datetime import date

from . import dates

L = r"[^\W\d_]"            # \p{L}
LD = r"[^\W_]"             # [\p{L}\d]
LH = r"(?:[^\W\d_]|-)"     # [\p{L}-]
_S = r"[ \t\n\x0b\f\r]"       # \s der JVM (nur ASCII-Leerraum, anders als Pythons \s)


def _rx(pattern: str, flags: int = 0) -> re.Pattern:
    return re.compile(pattern.replace(r"\s", _S), flags)


MONTHS = "januar|februar|märz|april|mai|juni|juli|august|september|oktober|november|dezember"

# Satzgrenze: Leerraum nach ".", "?" oder "!" – aber nicht im Datum ("bis zum 20. Dezember")
SENTENCE = _rx(rf"(?<=[.?!])(?!(?<=\d\.)\s+(?i:{MONTHS})(?!{L}))\s+")


def sentences(text: str) -> list[str]:
    return SENTENCE.split(text)


_NUMBERS = {
    "null": 0, "keine": 0, "keiner": 0, "niemand": 0, "ein": 1, "eine": 1, "einer": 1,
    "eins": 1, "einen": 1, "zwei": 2, "drei": 3, "vier": 4, "fünf": 5, "sechs": 6,
    "sieben": 7, "acht": 8, "neun": 9, "zehn": 10, "elf": 11, "zwölf": 12,
    "dreizehn": 13, "vierzehn": 14, "fünfzehn": 15, "sechzehn": 16, "siebzehn": 17,
    "achtzehn": 18, "neunzehn": 19, "zwanzig": 20,
}


def number(w: str) -> int | None:
    if re.fullmatch(r"[+-]?[0-9]+", w) and 0 <= int(w) <= 999:
        return int(w)
    return _NUMBERS.get(w.lower())


_STOP = {"über", "wird", "werden", "wurde", "eine", "einen", "einem", "einer", "dass", "sich",
         "nicht", "noch", "dann", "auch", "abstimmung", "antrag", "angenommen", "abgelehnt", "beschluss",
         "beschlossen", "stimmen", "enthaltung", "enthaltungen", "einstimmig", "euro", "jahr", "danke", "euch",
         "ihnen", "gerne", "ordnung", "prima", "okay", "genau", "alles", "klar", "selbstverständlich", "selbst"}
_STEM = _rx(rf"{LD}{{4,}}")


def stems(t: str) -> set[str]:
    return {w[:5] for w in _STEM.findall(t.lower()) if w not in _STOP}


# ------------------------------------------------------------ Wer ist wer

ADDRESS = _rx(rf"\b(Frau|Herr)\s+(?:Dr\.\s+)?([A-ZÄÖÜ]{LH}{{1,30}})")


def _formal(title: str, name: str) -> str:
    return f"{'Herr' if title == 'Herrn' else title} {name}"


SELF_COMMIT = _rx(
    r"\b(mache ich|übernehme ich|erledige ich|kläre ich|das kann ich|ich kümmere mich|ich übernehme|ich mache|"
    r"ich schreibe|ich melde|ich messe|ich rufe|ich kläre|ich erstelle|ich bestelle|ich organisiere|ich trage|"
    r"ich dokumentiere|ich schicke|ich sende|ich frage|ich gebe|ich bereite|ich prüfe|ich besorge|ich hole|"
    r"ich buche|ich lade|ich sammle|ich kontrolliere|ich informiere|ich kontaktiere|ich plane|ich bringe|"
    r"ich kaufe|ich reserviere|ich verschicke|ich sorge|ich aktualisiere|ich überprüfe|ich spreche|ich bereite)\b",
    re.I)
REQUEST = _rx(r"\b(?i:können|könnten|würden|kümmern|übernehmen|holen|schalten|erstellen|bestellen|klären|"
                     r"laden|melden|schicken|senden|prüfen|bereiten|organisieren|tragen|rufen|schreiben)\s+Sie\b")

SELF, REQUEST_KIND, ASSIGN, PLEASE = "SELF", "REQUEST", "ASSIGN", "PLEASE"


@dataclass(frozen=True)
class Commitment:
    ref: int
    sentence: str
    kind: str = SELF


STAFF_VERBS = ("übernimmt|organisiert|beantragt|kümmert sich|klärt|erstellt|bestellt|fordert|ruft|schreibt|meldet|"
               "prüft|kontaktiert|informiert|besorgt|holt|plant|dokumentiert|trägt|schickt|lädt")


def _loose(v: str) -> str:
    w = v.split(" ", 1)[0]
    return (w + "?" if w.endswith("t") else w) + v[len(w):]


# Wie STAFF_VERBS, das End-t darf fehlen („Frau Schmidt beantrag …“, Lärm)
STAFF_VERBS_LOOSE = "|".join(_loose(v) for v in STAFF_VERBS.split("|"))
STAFF_DOES = _rx(rf"\b(?:Frau|Herr)\s+(?:Dr\.\s+)?[A-ZÄÖÜ]{LH}{{1,30}}\s+(?:{STAFF_VERBS_LOOSE})\b")
PLEASE_DO = _rx(rf"\bbitte\s+(?:{LH}+\s+){{0,5}}{L}+(?:en|ern|eln)\s*[.!]?$", re.I)
ANAPHORIC = _rx(r"^(?:ja|gut|okay|gerne|klar)?\s*,?\s*(?:das|die|den|dies|es)\s+"
                       r"(?:kann|mache|übernehme|erledige|kläre|machen)\s+(?:ich|wir)\b", re.I)
DONE_BY_ME = _rx(r"^(.{8,}?),\s*(?:das|die|den|dies)\s+(?:mache|übernehme|erledige|kläre)\s+ich\s*(.*)$", re.I)
MUST_FIRST = _rx(r"^(muss|müssen|sollte|sollten)\s+(der|die|das|den|ein|eine)\s+(\S+)\s+(.+)$", re.I)
CONFIRM = _rx(r"^\s*(?:ja|jawohl|gerne|gern|mache ich|in ordnung|okay|ok|verstanden|klar|alles klar|"
                     r"wird gemacht|geht klar)\b", re.I)
AND_STAFF_VERB = _rx(rf",?\s+und\s+(?=(?:{STAFF_VERBS})\b)")


def commitments(segments) -> list[Commitment]:
    """Sätze, die eine Aufgabe vergeben oder zusagen (Selbstverpflichtung mit Inhalt, Bitte an jemanden, Zuweisung in
    dritter Person, Bitte ohne Person). Bloße Zusagen ohne Inhalt ("Ja, mache ich.") zählen nicht."""
    out: list[Commitment] = []
    for i, seg in enumerate(segments):
        for sen in (s.strip() for s in sentences(seg.text)):
            if not sen:
                continue
            content = len(stems(SELF_COMMIT.sub(" ", sen)))
            if ANAPHORIC.search(sen):
                kind = None          # "Das kann ich machen" – Inhalt steht im Beitrag davor
            elif REQUEST.search(sen):
                kind = REQUEST_KIND
            elif STAFF_DOES.search(sen):
                kind = ASSIGN
            elif SELF_COMMIT.search(sen) and content >= 2:
                kind = SELF
            elif PLEASE_DO.search(sen):
                kind = PLEASE
            else:
                kind = None
            if kind is not None:
                c = Commitment(i, sen, kind)
                out.extend(split_assignment(c) if kind == ASSIGN else [c])
    return out


def split_assignment(c: Commitment) -> list[Commitment]:
    """"Frau Wolf fordert … an und bestellt …" -> zwei Aufträge an Frau Wolf"""
    m = STAFF_DOES.search(c.sentence)
    if not m:
        return [c]
    a = ADDRESS.search(m.group(0))
    if not a:
        return [c]
    name = a.group(0)
    parts = AND_STAFF_VERB.split(c.sentence[m.start():])
    if len(parts) < 2:
        return [c]
    return [replace(c, sentence=c.sentence[:m.start()] + parts[0])] + \
        [replace(c, sentence=f"{name} {p}") for p in parts[1:]]


def is_confirmation(text: str) -> bool:
    """Antwort auf eine Bitte ("Ja, mache ich bis Mittwoch.", "In Ordnung, …")"""
    return bool(CONFIRM.search(text) or SELF_COMMIT.search(text))


def _sentence_for(task_text: str, text: str) -> str:
    sens = [s for s in sentences(text) if s.strip()]
    if len(sens) <= 1 or not task_text.strip():
        return text
    w = stems(task_text)
    best = max(sens, key=lambda s: len(stems(s) & w))
    return text if not (stems(best) & w) else best


def assignee(sentence: str) -> str | None:
    """Name aus einer Zuweisung im Satz ("Frau Albers übernimmt …"), sonst None"""
    m = STAFF_DOES.search(sentence)
    a = ADDRESS.search(m.group(0)) if m else None
    return _formal(a.group(1), a.group(2)) if a else None


# Wie TranscriptRules.kt (ownerFromRef, explicitOwner, assignedName, vocativeName, selfCommittedNear): Zuständige
# aus dem passenden Satz des Belegs, nicht aus der ersten Anrede im Beitrag ("Danke, Frau X. Herr Y, können Sie …")
STAFF_VERB_AFTER = _rx(rf"^\s+(?:{STAFF_VERBS_LOOSE})\b")
BARE_VOCATIVE = _rx(r"^\s+(?:bitte\s+)?(?i:können|könnten|würden|kümmern|übernehmen|holen|schalten|erstellen|bestellen|"
                    r"klären|laden|melden|schicken|senden|prüfen|bereiten|organisieren|tragen|rufen|schreiben|wie)"
                    r"\s+(?:Sie|sieht|geht)\b")
SECOND_PERSON = _rx(r"\b(Sie|Ihnen|Ihr|Ihre|Ihren|bitte)\b")
# "Frau X, ich habe …": Anrede, aber die Sprecherin redet von sich – keine Zuweisung an Frau X
SELF_AFTER = _rx(r"^,\s*(?:ich|wir)\b", re.I)


def _sentence_around(text: str, pos: int) -> str:
    start = max(text.rfind(c, 0, max(pos - 1, 0) + 1) for c in ".?!") + 1
    ends = [i for i in (text.find(c, pos) for c in ".?!") if i >= 0]
    return text[start:(min(ends) + 1 if ends else len(text))]


def assigned_name(sentence: str) -> str | None:
    """"Frau X, …" (Anrede mit Komma/Fragezeichen) oder "Frau X beantragt …" (Zuweisung), sonst None."""
    for m in ADDRESS.finditer(sentence):
        after = sentence[m.end():]
        if SELF_AFTER.search(after):
            continue
        if after[:1] in (",", "?", "!") and after or STAFF_VERB_AFTER.search(after) or BARE_VOCATIVE.search(after):
            return _formal(m.group(1), m.group(2))
    return None


def _vocative_name(text: str) -> str | None:
    for m in ADDRESS.finditer(text):
        after = text[m.end():]
        if (after[:1] in (",", "?") and after or BARE_VOCATIVE.search(after)) and \
                SECOND_PERSON.search(_sentence_around(text, m.start())):
            return _formal(m.group(1), m.group(2))
    return None


def _first(rx: re.Pattern, s: str) -> int | None:
    m = rx.search(s)
    return m.start() if m else None


def _self_request(sentence: str) -> tuple[bool, bool, int | None, int | None]:
    self_at = _first(SELF_COMMIT, sentence)
    reqs = [x for x in (_first(REQUEST, sentence), _first(PLEASE_DO, sentence)) if x is not None]
    req_at = min(reqs) if reqs else None
    self_ = self_at is not None and (req_at is None or self_at < req_at)
    request = req_at is not None and (self_at is None or req_at < self_at)
    return self_, request, self_at, req_at


def owner_from_ref(ref: int, segments, names: dict, label, task_text: str = "") -> str | None:
    """Zuständige Person aus dem Beleg: Anrede/Zuweisung, Selbstverpflichtung oder Bitte an das Gegenüber
    (wer antwortet). None, wenn der Beleg nichts Eindeutiges hergibt."""
    if not 0 <= ref < len(segments):
        return None
    seg = segments[ref]

    def who(spk: int) -> str:
        return names.get(spk) or label(spk)

    sentence = _sentence_for(task_text, seg.text)
    name = assigned_name(sentence)
    if name and name.lower() != (names.get(seg.speaker_id) or "").lower() and name.lower() != label(seg.speaker_id).lower():
        return name
    self_, request, _, _ = _self_request(sentence)
    if self_ and not request:
        # Bloße Zusage ("Ja, das mache ich.") auf eine Bitte mit Anrede: die angesprochene Person
        if not stems(SELF_COMMIT.sub(" ", sentence)) and ref > 0:
            prev = segments[ref - 1]
            if prev.speaker_id != seg.speaker_id:
                v = _vocative_name(prev.text)
                if v:
                    return v
        return who(seg.speaker_id)
    if request and not self_:
        # Bitte ohne Namen: gemeint ist das Gegenüber (wer direkt antwortet, sonst wer zuvor sprach)
        for i in (ref + 1, ref - 1):
            if 0 <= i < len(segments) and segments[i].speaker_id != seg.speaker_id:
                return who(segments[i].speaker_id)
        return None
    return None


def explicit_owner(ref: int, segments, names: dict, task_text: str) -> str | None:
    """Eindeutige Zuweisung im Belegsatz, die eine Namensangabe des Modells überstimmt."""
    if not 0 <= ref < len(segments):
        return None
    seg = segments[ref]
    sentence = _sentence_for(task_text, seg.text)
    shared = len(stems(sentence) & stems(task_text))
    if shared < 1:
        return None
    name = assigned_name(sentence)
    if name and name.lower() != (names.get(seg.speaker_id) or "").lower():
        return name
    if shared < 2:
        return None
    _, _, self_at, req_at = _self_request(sentence)
    if self_at is None:
        return None
    return names.get(seg.speaker_id) if req_at is None or self_at < req_at else None


def self_committed_near(spk: int, ref: int, segments) -> bool:
    """Hat die Person spk im Umfeld des Belegs selbst etwas zugesagt?"""
    return any(0 <= i < len(segments) and segments[i].speaker_id == spk and SELF_COMMIT.search(segments[i].text)
               for i in (ref - 1, ref, ref + 1))


_BITTE = _rx(r"(?:^Bitte\s+|\bbitte\s+)")
_MIR = _rx(r"\b(?:mir|Mir|mich|Mich)\b")
# „mir … schicken“: Empfänger mit „an“ vor das Verb, sonst läse sich „Frau Albers die Angebote schicken“, als solle
# Frau Albers schicken (P2026-12-41)
# Nur Versand-Verben, nicht bei „mir und Frau Kern“ (sonst fiele ein Empfänger weg, P2026-12-53)
_MIR_SEND = _rx(r"^(.*?)\b[Mm]ir\s+(?!(?:und|oder|sowie)\b)(.*?)\s*\b(schicken|senden|zuschicken|zusenden|mailen|"
                r"weiterleiten)([.!]?)$")


def ich_bezug(text: str, speaker: str | None) -> str:
    """Aus einer Bitte gebildete Aufgabe ohne Gesprächsform: "bitte" weg, "mir"/"mich" = wer bat (wenn namentlich
    bekannt): "Mir bitte die Angebote schicken" -> "Die Angebote an Frau Albers schicken"."""
    t = _BITTE.sub("", text)
    if speaker and not re.match(r"^(?:Person|Sprecher(?:in)?) \d+$", speaker):
        speaker = re.sub(r"^Herr ", "Herrn ", speaker)          # mir/mich: Dativ/Akkusativ
        m = _MIR_SEND.match(t.strip())
        if m and not _MIR.search(m.group(1) + m.group(2)):
            t = _WS.sub(" ", f"{m.group(1)} {m.group(2)} an {speaker} {m.group(3)}{m.group(4)}")
        else:
            t = _MIR.sub(lambda _m: speaker, t)
    return _cap(t.strip()) if t.strip() else text


# ------------------------------------------------------------ Aufgabentext aus einem Satz

FILLER = _rx(r"^(?:dann vereinbaren wir|dann beschließen wir|wir vereinbaren|wir beschließen|vereinbaren wir|"
                    r"beschließen wir|noch ein hinweis|unter verschiedenes|in ordnung|sehr gut|vereinbart|allgemein|"
                    r"außerdem|ja|gut|prima|okay|ok|genau|also|und|dann|danke)\s*[,:]?\s+", re.I)
VOCATIVE_START = _rx(rf"^(?:Frau|Herr)\s+(?:Dr\.\s+)?{LH}+(?:\s*,\s*|\s+(?=(?:bitte\s+)?{L}+\s+Sie\b))")
MODAL_Q = _rx(r"^(?:können|könnten|würden)\s+Sie\s+(?:bitte\s+)?(.+)$", re.I)
IMPERATIVE = _rx(rf"^(?:bitte\s+)?({L}+(?:en|ern|eln))\s+Sie\s+(sich\s+)?(?:bitte\s+)?(.+)$", re.I)
FIRST_PERSON = _rx(rf"^(?:das\s+)?ich\s+({L}+e)\s+(mich\s+)?(.+)$", re.I)
AND_FIRST = _rx(rf"^({L}+e)\s+(.+)$")
THIRD_PERSON = _rx(rf"\b(?:Frau|Herr)\s+(?:Dr\.\s+)?[A-ZÄÖÜ]{LH}{{1,30}}\s+({STAFF_VERBS})\s+(.+)$")
AND_THIRD = _rx(rf"^({STAFF_VERBS})\s+(.+)$")
PLEASE_TAIL = _rx(r"^(.*?),?\s*bitte\s+(.+)$", re.I)
_UND = _rx(r"\s+und\s+")
_WS = _rx(r"\s+")
PARTICLES = {"an", "auf", "aus", "ab", "ein", "zu", "vor", "nach", "mit", "weiter", "fest", "zurück",
             "um", "her", "hin", "weg", "los", "durch", "bereit", "fertig", "vorbei"}
IRREGULAR_3SG = {"übernimmt": "übernehmen", "trägt": "tragen", "lädt": "laden",
                 "nimmt": "nehmen", "gibt": "geben", "hält": "halten", "kümmert sich": "kümmern"}
NOT_VERB = {"eine", "keine", "seine", "ihre", "meine", "deine", "unsere", "alle", "beide", "diese",
            "jede", "welche", "einige", "viele", "andere", "dieselbe", "solche", "manche", "jene", "derselbe", "sowie",
            "ebenfalls"}


def _inf_1sg(v: str) -> str:
    if not v.endswith("iere") and (v.endswith("ere") or v.endswith("ele")):
        return v[:-1] + "n"            # kümmere -> kümmern
    if len(v) > 3 and v.endswith("le") and v[-3] not in "aeiouäöü":
        return v[:-2] + "eln"          # sammle -> sammeln
    return v + "n"


def _inf_3sg(v: str) -> str:
    irr = IRREGULAR_3SG.get(v.lower())
    if irr is not None:
        return irr
    if v.endswith("iert"):
        return v[:-1] + "en"
    if v.endswith("ert") or v.endswith("elt"):
        return v[:-1] + "n"
    if v.endswith("det") or v.endswith("tet"):
        return v[:-2] + "en"
    if v.endswith("t"):
        return v[:-1] + "en"
    return v


def _verb_last(rest: str, verb: str, reflexive: bool) -> str:
    """"alle bis Freitag ein" + "laden" -> "alle bis Freitag einladen" """
    words = _WS.split(rest.strip())
    particle = words[-1].lower() if words and words[-1].lower() in PARTICLES and len(words) > 1 else None
    if particle is not None:
        words.pop()
    v = (particle or "") + verb.lower()
    return ("sich " if reflexive else "") + " ".join(words + [v])


def _cap(s: str) -> str:
    return s[:1].upper() + s[1:]


def phrase_task(sentence: str) -> str:
    """Formuliert eine Zusage oder einen Auftrag als Aufgabe im Infinitiv, ohne Sprachmodell
    ("Können Sie den Dienstplan bis Mittwoch aushängen?" -> "Den Dienstplan bis Mittwoch aushängen")."""
    t = sentence.strip().rstrip(".!? ")
    for _ in range(4):
        t = FILLER.sub("", t)
    t = VOCATIVE_START.sub("", t)
    for _ in range(2):
        t = FILLER.sub("", t)
    out = None
    m = DONE_BY_ME.search(t)
    if m:
        tail = m.group(2).strip()
        body = MUST_FIRST.sub(lambda x: f"{x.group(2)} {x.group(3)} {x.group(1).lower()} {x.group(4)}", m.group(1).strip())
        out = body + (f" ({tail})" if tail else "")
    if out is None:
        m = MODAL_Q.search(t)
        if m:
            out = m.group(1)
    if out is None:
        m = IMPERATIVE.search(t)
        if m:
            parts = _UND.split(m.group(3), maxsplit=1)
            first = _verb_last(parts[0], m.group(1), bool((m.group(2) or "").strip()))
            if len(parts) == 2:
                m2 = IMPERATIVE.search(parts[1].strip())
                out = (f"{first} und {_verb_last(m2.group(3), m2.group(1), bool((m2.group(2) or '').strip()))}"
                       if m2 else f"{first} und {parts[1]}")
            else:
                out = first
    if out is None:
        m = FIRST_PERSON.search(t)
        if m:
            parts = _UND.split(m.group(3).split(", bitte ", 1)[0], maxsplit=1)
            first = _verb_last(parts[0], _inf_1sg(m.group(1)), bool((m.group(2) or "").strip()))
            if len(parts) == 2:
                m2 = AND_FIRST.search(parts[1].strip())
                if m2 and not (len(m2.group(1)) >= 4 and m2.group(1).lower() not in NOT_VERB
                               and m2.group(1)[0].islower()):
                    m2 = None
                out = (f"{first} und {_verb_last(m2.group(2), _inf_1sg(m2.group(1)), False)}"
                       if m2 else f"{first} und {parts[1]}")
            else:
                out = first
    if out is None:
        m = THIRD_PERSON.search(t)
        if m:
            prefix = t[:m.start()].strip().rstrip(",: ")
            verb = m.group(1)
            parts = _UND.split(m.group(2).split(", bitte ", 1)[0], maxsplit=1)
            first = _verb_last(parts[0], _inf_3sg(verb), verb.startswith("kümmert"))
            if len(parts) == 2:
                m2 = AND_THIRD.search(parts[1].strip())
                body = (f"{first} und {_verb_last(m2.group(2), _inf_3sg(m2.group(1)), False)}"
                        if m2 else f"{first} und {parts[1]}")
            else:
                body = first
            out = f"{body} ({prefix})" if prefix and not FILLER.search(prefix + " ") else body
    if out is None:
        m = PLEASE_TAIL.search(t)
        if m and PLEASE_DO.search(t):
            ctx = m.group(1).strip().rstrip(",:")
            todo = m.group(2).strip()
            out = todo if not ctx else f"{todo} ({ctx})" if " " in todo else f"{ctx}: {todo}"
    if out is None:
        out = t
    return _cap(_WS.sub(" ", out.replace(",", "")).strip())


# ------------------------------------------------------------ Fristen

DEADLINE = _rx(r"\bbis\s+(?=((?:zum|zur|spätestens|ende|anfang|mitte|nächsten|nächste|kommenden|kommende|"
                      r"übermorgen|morgen|heute)?\s*[^.,;!?]{2,28}))", re.I)
ORDINALS = ["erst", "zweit", "dritt", "viert", "fünft", "sechst", "siebt", "acht", "neunt", "zehnt",
            "elft", "zwölft", "dreizehnt", "vierzehnt", "fünfzehnt", "sechzehnt", "siebzehnt", "achtzehnt", "neunzehnt",
            "zwanzigst", "einundzwanzigst", "zweiundzwanzigst", "dreiundzwanzigst", "vierundzwanzigst",
            "fünfundzwanzigst", "sechsundzwanzigst", "siebenundzwanzigst", "achtundzwanzigst", "neunundzwanzigst",
            "dreißigst", "einunddreißigst"]
_ORD_ALT = "|".join(sorted(ORDINALS, key=len, reverse=True))
ORDINAL_DATE = _rx(rf"\b({_ORD_ALT})(?:e|en|er|es|em)\s+({MONTHS})\b", re.I)
MONTH_END = _rx(rf"\b({MONTHS})ende\b", re.I)
DAY_ONLY = _rx(r"zum\s+\d{1,2}\.?", re.I)            # nur als Ganzes (fullmatch)
DOTTED_DATE = _rx(rf"(\d{{1,2}})\.\s+({MONTHS})\b", re.I)
DAY_MONTH = _rx(rf"(\d{{1,2}})\s+({MONTHS})\b", re.I)
THIS_WEEK = _rx(r"\b(?:in\s+)?(?:noch\s+)?diese[rn]?\s+woche\b", re.I)
ORDINAL_DAY = _rx(rf"\b(zum|am|ab)\s+({_ORD_ALT})(?:e|en|er|es|em)\b(?!\s+(?:mal|schritt|punkt|teil|termin))",
                         re.I)
DAY_PART = _rx(r"\b(montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag)"
                      r"(morgen|vormittag|mittag|nachmittag|abend)\b", re.I)
_CARD = "zwei|drei|vier|fünf|sechs|sieben|acht|neun|zehn|elf|zwölf|dreizehn|vierzehn|fünfzehn|sechzehn|siebzehn|" \
        "achtzehn|neunzehn|zwanzig"
CLOCK = _rx(rf"\b(?:{_CARD})\s+uhr\b", re.I)
PAST = _rx(r"\b(?:hat|hatte|hatten|haben|war|waren|wurde|wurden)\b", re.I)
CARDINAL = _rx(rf"\b({_CARD})\b", re.I)
SOFT_DUE = _rx(rf"(?<!guten\s)\b(in\s+(?:einem|einer|zwei|drei|vier|fünf|sechs|acht|zehn|\d+)\s+"
                      rf"(?:tagen|tag|wochen|woche|monaten|monat)|heute(?:\s+noch)?|übermorgen|morgen(?:\s+früh)?|"
                      rf"nächste[nr]?\s+woche|(?:noch\s+)?diese\s+woche|täglich|um\s+(?:\d{{1,2}}|{_CARD})\s+uhr)\b",
                      re.I)
DUE_FILLER = {"bis", "zum", "zur", "ende", "anfang", "mitte", "spätestens", "noch", "nach", "der",
              "dem", "den", "des", "möglichst", "etwa", "ca", "am", "im", "in"}
TIME_WORD = _rx(
    rf"\d|\b(?:{MONTHS}|montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag|heute|morgen|übermorgen|woche|"
    rf"wochen|monat|monats|monaten|tag|tagen|jahr|jahres|quartal|sitzung|treffen|besprechung|uhr|ende|anfang|mitte|"
    rf"täglich|wöchentlich|monatlich|sofort|umgehend|zeitnah|bald|nächste{L}*|kommende{L}*|vor|"
    rf"nach\s+(?:der|dem)\s+(?:sitzung|treffen|besprechung|urlaub|ferien)|ferien|urlaub|wochenende|feiertag{L}*|"
    rf"weihnacht{L}*|ostern|silvester|früh|mittag|abend|nachmittag|vormittag)\b", re.I)
BARE_MONTH = _rx(rf"^\s*(?:im\s+|bis\s+)?({MONTHS})\s*$", re.I)
_LDS = _rx(rf"{LD}+")


def _cardinals(text: str) -> str:
    """"um vierzehn Uhr" -> "um 14 Uhr" (nur für Vergleiche und Uhrzeiten)"""
    return CARDINAL.sub(lambda m: str(number(m.group(0))) if number(m.group(0)) is not None else m.group(0), text)


def normalize_ordinals(text: str) -> str:
    """"zum zwanzigsten Dezember" -> "zum 20. Dezember", "bis zum fünfzehnten" -> "bis zum 15." """
    t = ORDINAL_DATE.sub(lambda m: f"{ORDINALS.index(m.group(1).lower()) + 1}. {m.group(2)}",
                         DAY_PART.sub(r"\1 \2", text))
    return ORDINAL_DAY.sub(lambda m: f"{m.group(1)} {ORDINALS.index(m.group(2).lower()) + 1}.", t)


def normalize_due(text: str) -> str:
    """Frist: "zwanzigsten Dezember" -> "20. Dezember", "möglichst diese Woche" -> "Ende dieser Woche"."""
    t = MONTH_END.sub(lambda m: f"Ende {_cap(m.group(1))}", normalize_ordinals(text))
    if THIS_WEEK.search(t) and "ende" not in t.lower():
        t = "Ende dieser Woche"
    return CLOCK.sub(lambda m: _cardinals(m.group(0)), t)


def expand_month(due: str, context: str) -> str:
    """"Januar", obwohl "bis Ende Januar" gesagt wurde -> "Ende Januar" """
    m = BARE_MONTH.search(due)
    if not m:
        return due
    month = m.group(1)
    q = list(dict.fromkeys(x.group(1).lower() for x in
                           _rx(rf"\b(Ende|Anfang|Mitte)\s+{month}\b", re.I).finditer(context)))
    return f"{_cap(q[0])} {_cap(month)}" if len(q) == 1 else due


def due_supported(due: str, context: str) -> bool:
    """Steht die Frist des Modells so im Gespräch? Erfundene oder umgerechnete Angaben gelten als nicht belegt."""
    words = [w for w in _LDS.findall(normalize_due(due).lower())
             if w not in DUE_FILLER and (len(w) >= 2 or w[0].isdigit())]
    if not words:
        return True
    if not TIME_WORD.search(normalize_due(due)):
        return False
    ctx = _cardinals(normalize_ordinals(DAY_PART.sub(r"\1 \2", context))).lower()
    ctx_numbers = {x.lstrip("0") for x in re.findall(r"\d+", ctx)}
    numbers = [w.lstrip("0") for w in words if all(c.isdigit() for c in w)]
    if any(n not in ctx_numbers for n in numbers if n):
        return False
    ctx_words = set(_LDS.findall(ctx))
    return any(x == w or (min(len(x), len(w)) >= 4 and (x.startswith(w) or w.startswith(x))
                          and abs(len(x) - len(w)) <= 2)
               for w in words for x in ctx_words)


def soft_deadline(text: str) -> str | None:
    """Zeitangabe ohne "bis" ("in zwei Wochen", "heute noch", "um vierzehn Uhr", "täglich"), nur wenn eindeutig."""
    found: dict[str, str] = {}
    for m in SOFT_DUE.finditer(text):
        found.setdefault(m.group(0).strip().lower(), m.group(0).strip())
    if len(found) != 1:
        return None
    one = next(iter(found.values()))
    return normalize_due(_cardinals(one) if one.lower().endswith("uhr") else one)


def event_deadline(sentence: str) -> str | None:
    """Zeitangabe aus dem ganzen Satz, wenn er kein Geschehen schildert ("kommt morgen früh, bitte annehmen")"""
    return None if PAST.search(sentence) else soft_deadline(sentence)


def deadline_from_ref(raw: str, meeting: date) -> str | None:
    """Eindeutige Frist aus dem Beleg ("bis Freitag", "bis Ende März"), sonst None."""
    text = DOTTED_DATE.sub(r"\1 \2", normalize_ordinals(raw))
    found: list[str] = []
    for m in DEADLINE.finditer(text):
        words = _WS.split(m.group(1).strip())
        cands = [" ".join(words[:k]) for k in range(1, min(4, len(words)) + 1)]
        hit = next((c for c in cands if dates.parse(c, meeting) is not None or c.lower().endswith("sitzung")), None)
        if hit is None:
            hit = next((c for c in cands if DAY_ONLY.fullmatch(c)), None)
        if hit is not None and hit not in found:
            found.append(hit)
    if len(found) != 1:
        return None
    it = DAY_MONTH.sub(r"\1. \2", found[0])
    return it + "." if DAY_ONLY.fullmatch(it) and not it.endswith(".") else it


# ------------------------------------------------------------ Erledigtes, Ablauf

STATE_DONE = _rx(rf"\b(?:ist|sind)\s+(?:schon\s+|bereits\s+)?(?:unterschrieben|abgeschlossen|erledigt|bestellt|"
                        rf"verschickt|eingereicht|ge{L}{{2,}}(?:t|en))\s*(?:[.!;,]|$)", re.I)
REPORTED = _rx(rf"\b(?:(?:habe|haben)\s+(?:ich|wir)|(?:ich|wir)\s+(?:habe|haben))\b"
                      rf"(?![^,.;]*\b(?:bis|noch nicht|nicht)\b)[^,.;]*\b(?:ge{L}{{2,}}(?:t|en)|{L}{{2,}}ge{L}{{2,}}en|"
                      rf"{L}{{3,}}iert|abgeschlossen|erledigt)\s*(?:[,.;!]|$)", re.I)


def reported_done(task_text: str, text: str) -> bool:
    """Der Belegsatz berichtet nur über bereits Geschehenes: daraus folgt keine neue Aufgabe."""
    s = _sentence_for(task_text, text)
    return bool((REPORTED.search(s) or STATE_DONE.search(s)) and not SELF_COMMIT.search(s)
                and not REQUEST.search(s) and not PLEASE_DO.search(s))


PROCEDURAL = _rx(rf"^(?:{L}+\s+){{0,3}}?(?:eröffne{L}*|begrüße{L}*|schließe{L}*|beende{L}*)\s+(?:{L}+\s+){{0,3}}"
                        r"(?:sitzung|besprechung|elternabend|versammlung|treffen|runde|teambesprechung|qualitätszirkel|"
                        r"abend)\b|"
                        # auch umgekehrt: „Den Elternabend eröffnen“, „Die Sitzung schließen“
                        rf"^(?:{L}+\s+){{0,2}}(?:sitzung|besprechung|elternabend|versammlung|treffen|runde|"
                        rf"teambesprechung|qualitätszirkel|abend)\s+(?:eröffne{L}*|begrüße{L}*|schließe{L}*|beende{L}*)$", re.I)


def procedural(task_text: str) -> bool:
    """Ablauf der Sitzung selbst ("Den Elternabend eröffnen") ist keine Aufgabe."""
    return bool(PROCEDURAL.search(task_text.strip()))
