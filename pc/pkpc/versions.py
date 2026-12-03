"""Weitere Fassungen derselben Besprechung: für Zielgruppen, Kurzfassung, E-Mail, Aktenvermerk,
Leichte Sprache, „Meine Aufgaben“ und Übersetzung.

Grundlage ist das fertige Protokoll samt Transkript (mit Zeilennummern). Strenge Belegpflicht:
Eine Fassung darf keine Namen, Zahlen oder Tatsachen enthalten, die nicht im Material stehen.
Nach dem Schreiben prüft `ground` jeden Satz; Sätze mit fremden Personennamen oder Zahlen fliegen
raus, bleibt zu wenig übrig, wird die Fassung verworfen. Für externe Zielgruppen (Angehörige,
Kostenträger …) werden die sensiblen Begriffe der Besprechung vorher anonymisiert.

Gleiche Prompts wie engine/Versions.kt der App (Prüfung: tests/test_versions.py und
app/src/test/resources/versionen_paritaet.json).
"""
from __future__ import annotations

import logging
import re
import time
import uuid
from dataclasses import dataclass
from datetime import datetime
from typing import Callable

from .generator import Cancelled
from .model import Meeting, MeetingVersion, Summary, TaskItem, Topic

log = logging.getLogger("pkpc.versions")

KINDS = ("rolle", "kurzfassung", "email", "aktenvermerk", "leichte_sprache", "meine_aufgaben", "uebersetzung")

# ISO-Code -> deutscher Name (Whisper kennt alle, Parakeet v3 die 25 europäischen, siehe ASR_PARAKEET)
LANGUAGE_NAMES = {
    "de": "Deutsch", "en": "Englisch", "fr": "Französisch", "es": "Spanisch", "it": "Italienisch",
    "pt": "Portugiesisch", "nl": "Niederländisch", "pl": "Polnisch", "cs": "Tschechisch", "sk": "Slowakisch",
    "sl": "Slowenisch", "hr": "Kroatisch", "sr": "Serbisch", "bs": "Bosnisch", "bg": "Bulgarisch",
    "ro": "Rumänisch", "hu": "Ungarisch", "el": "Griechisch", "da": "Dänisch", "sv": "Schwedisch",
    "no": "Norwegisch", "fi": "Finnisch", "et": "Estnisch", "lv": "Lettisch", "lt": "Litauisch",
    "mt": "Maltesisch", "ru": "Russisch", "uk": "Ukrainisch", "tr": "Türkisch", "ar": "Arabisch",
    "fa": "Persisch", "ku": "Kurdisch", "sq": "Albanisch", "zh": "Chinesisch", "ja": "Japanisch",
    "ko": "Koreanisch", "vi": "Vietnamesisch", "hi": "Hindi", "ur": "Urdu", "he": "Hebräisch",
}
# Parakeet TDT 0.6B v3 (PC-Modelle): 25 europäische Sprachen, Sprache wird automatisch erkannt
ASR_PARAKEET = ("bg", "cs", "da", "de", "el", "en", "es", "et", "fi", "fr", "hr", "hu", "it", "lt", "lv",
                "mt", "nl", "pl", "pt", "ro", "ru", "sk", "sl", "sv", "uk")

SYSTEM = ("Du bist eine sorgfältige Redakteurin für Besprechungsprotokolle. Du schreibst ausschließlich auf "
          "Grundlage des gegebenen Protokolls und Transkripts. Du erfindest keine Namen, Zahlen, Termine oder "
          "Tatsachen. Was nicht im Material steht, lässt du weg.")

GROUND_RULE = ("Wichtig: Verwende nur Namen, Zahlen, Termine und Tatsachen, die im Material stehen. Erfinde nichts "
               "dazu. Keine Zeilennummern in eckigen Klammern. Gib nur den fertigen Text aus, ohne Vorbemerkung.")

EXTERNAL_RULE = ("Datenschutz: Die Zielgruppe ist extern. Nenne keine Namen, Diagnosen oder sonstigen Angaben "
                 "anderer Klienten, Patienten oder Bewohner. Mit [anonym] gekennzeichnete Stellen bleiben anonym und "
                 "werden nicht erraten. Keine internen Personalangelegenheiten.")

ANON = "[anonym]"

PROMPTS = {
    "rolle": """Schreibe eine Fassung dieser Besprechung für folgende Zielgruppe: %s.
- Wähle aus, was für diese Zielgruppe wichtig ist, und lass weg, was sie nicht betrifft.
- Passe Ton und Fachsprache an die Zielgruppe an.
- Aufbau: ein kurzer Einleitungssatz, dann Abschnitte mit "## " als Überschrift und Stichpunkten mit "- ".
- Höchstens 250 Wörter.""",
    "kurzfassung": """Fasse die Besprechung in genau 5 Sätzen zusammen: Anlass, wichtigste Ergebnisse, Beschlüsse, wichtigste Aufgaben mit Zuständigen und nächster Schritt.
- Fließtext ohne Überschrift und ohne Aufzählung.""",
    "email": """Schreibe einen E-Mail-Entwurf an die Teilnehmenden mit den Ergebnissen der Besprechung.
- Erste Zeile: "Betreff: " und der Titel der Besprechung.
- Anrede an alle Teilnehmenden und ein Satz zum Anlass.
- Abschnitt "Beschlüsse:" mit Stichpunkten "- ".
- Abschnitt "Aufgaben:" mit Stichpunkten "- <Aufgabe> – <verantwortlich>, Frist: <Frist>".
- Offene Punkte nur, wenn es welche gibt.
- Kurzer Gruß am Ende ohne Namen.
- Sachlich und freundlich, höchstens 200 Wörter.""",
    "aktenvermerk": """Schreibe einen förmlichen Aktenvermerk über die Besprechung.
- Erste Zeilen: "Aktenvermerk", "Datum: <Datum der Besprechung>", "Anwesend: <Teilnehmende>", "Betreff: <Titel>".
- Danach sachlicher Fließtext in der dritten Person und im Präteritum (z. B. „Es wurde berichtet, dass …“), nach Themen gegliedert.
- Beschlüsse und vereinbarte Aufgaben mit Zuständigen und Fristen am Ende ausdrücklich festhalten.
- Keine Wertungen und keine Vermutungen.""",
    "leichte_sprache": """Schreibe eine Fassung der Besprechung in Leichter Sprache.
- Kurze Sätze. Jeder Satz hat nur eine Aussage.
- Einfache und bekannte Wörter. Ein schwieriges Wort oder Fachwort erklärst du direkt im nächsten Satz.
- Kein Passiv, kein Konjunktiv, keine Abkürzungen, keine Fremdwörter ohne Erklärung.
- Sprich die Leserin oder den Leser mit „Sie“ an. Zahlen als Ziffern.
- Jeder Satz steht in einer eigenen Zeile.
- Abschnitte mit "## " als Überschrift: "Worum ging es?", "Was wurde beschlossen?", "Wer macht was bis wann?".""",
}

ROLE_HINTS = {
    "leitung": "Schwerpunkt: Entscheidungen, Risiken, Ressourcen und Fristen sowie alles, was die Leitung entscheiden oder freigeben muss.",
    "team": "Schwerpunkt: was sich für die tägliche Arbeit ändert, Absprachen und wer was bis wann erledigt.",
    "angehörige": "Schwerpunkt: was für die betroffene Person vereinbart wurde und was als Nächstes passiert. Verständlich, ohne Fachsprache, wertschätzend. Keine internen Abläufe.",
    "kostenträger": "Schwerpunkt: Bedarf, vereinbarte Hilfen und Maßnahmen mit Umfang, Ziele, Zeitraum und nächste Überprüfung. Sachlich und nachprüfbar.",
}
ROLE_ALIASES = {
    "leitung": "leitung", "geschäftsführung": "leitung", "vorstand": "leitung", "bereichsleitung": "leitung",
    "team": "team", "mitarbeitende": "team", "kollegium": "team",
    "angehörige": "angehörige", "angehoerige": "angehörige", "familie": "angehörige", "eltern": "angehörige",
    "kostenträger": "kostenträger", "kostentraeger": "kostenträger",
}
# Zielgruppen außerhalb der Einrichtung: sensible Begriffe anderer Personen werden anonymisiert
EXTERNAL = {"angehörige", "angehoerige", "familie", "eltern", "kostenträger", "kostentraeger", "extern", "externe",
            "klient", "klientin", "klienten", "betreuer", "betreuerin", "jugendamt", "gericht", "krankenkasse"}

MAX_TOKENS = {"rolle": 700, "kurzfassung": 350, "email": 700, "aktenvermerk": 900, "leichte_sprache": 900}

TRANSLATE_SYSTEM = ("Du bist ein professioneller Übersetzer für Besprechungsprotokolle. Du übersetzt genau und "
                    "vollständig und fügst nichts hinzu.")

TRANSLATE_PROMPT = """Übersetze jede Zeile. Ausgangssprache: %s. Zielsprache: %s.
- Jede Zeile beginnt mit einer Kennung wie "T1.2:". Gib jede Kennung genau einmal und unverändert zurück, danach die Übersetzung, eine Zeile je Kennung.
- Namen von Personen, Orten und Einrichtungen, Zahlen, Datumsangaben und Abkürzungen unverändert übernehmen.
- Nichts hinzufügen, nichts weglassen, keine Erklärungen.

Zeilen:
%s"""

# Überschriften der Übersetzung (werden mitübersetzt)
HEADINGS = (("H0", "Protokoll"), ("H1", "Zusammenfassung"), ("H2", "Besprochene Themen"), ("H3", "Beschlüsse"), ("H4", "Offene Punkte"),
            ("H5", "Aufgaben"), ("H6", "Verantwortlich"), ("H7", "Frist"), ("H8", "offen"))

TRANSLATE_BATCH_CHARS = 2500

_WEEKDAY_LONG = ["Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"]


@dataclass
class VersionRequest:
    kind: str
    role: str = ""
    lang: str = ""


# ------------------------------------------------------------------ Anfragen

def requests_from_json(items, meeting_lang: str = "de") -> list[VersionRequest]:
    """settings.versions aus dem Paket: [{kind, role, lang}]; Ungültiges und Doppeltes fällt weg."""
    out: list[VersionRequest] = []
    seen = set()
    for o in items or []:
        if not isinstance(o, dict):
            continue
        r = VersionRequest(str(o.get("kind") or "").strip(), str(o.get("role") or "").strip()[:80],
                           str(o.get("lang") or "").strip().lower())
        if r.kind not in KINDS:
            continue
        if r.kind in ("rolle", "meine_aufgaben") and not r.role:
            continue
        if r.kind == "uebersetzung" and (r.lang not in LANGUAGE_NAMES or r.lang == _base_lang(meeting_lang)):
            continue
        if r.lang and r.lang not in LANGUAGE_NAMES:
            r.lang = ""
        key = version_key(r.kind, r.role, r.lang or _base_lang(meeting_lang))
        if key not in seen:
            seen.add(key)
            out.append(r)
    return out


def request_to_json(r: VersionRequest) -> dict:
    return {"kind": r.kind, "role": r.role, "lang": r.lang}


def version_key(kind: str, role: str, lang: str) -> tuple[str, str, str]:
    return kind, role.strip().lower(), lang


def merge(existing: list[MeetingVersion], new: list[MeetingVersion]) -> list[MeetingVersion]:
    """Neue Fassungen ersetzen ältere gleicher Art, Zielgruppe und Sprache."""
    keys = {version_key(v.kind, v.role, v.lang) for v in new}
    return [v for v in existing if version_key(v.kind, v.role, v.lang) not in keys] + list(new)


def _base_lang(lang: str) -> str:
    return lang if lang in LANGUAGE_NAMES else "de"


def language_name(code: str) -> str:
    return LANGUAGE_NAMES.get(code, code)


def label(v: MeetingVersion) -> str:
    """Bezeichnung für Oberfläche und Export."""
    return {
        "rolle": f"Fassung für {v.role}",
        "kurzfassung": "Kurzfassung",
        "email": "E-Mail-Entwurf",
        "aktenvermerk": "Aktenvermerk",
        "leichte_sprache": "Leichte Sprache",
        "meine_aufgaben": f"Aufgaben von {v.role}",
        "uebersetzung": language_name(v.lang),
    }.get(v.kind, v.kind)


# ------------------------------------------------------------------ Material

def date_text(ms: int) -> str:
    dt = datetime.fromtimestamp(ms / 1000)
    return f"{_WEEKDAY_LONG[dt.weekday()]}, {dt:%d.%m.%Y}"


def participants(m: Meeting) -> list[str]:
    ids = list(dict.fromkeys(s.speaker_id for s in m.segments))
    names = [m.speaker_name(i) for i in ids] or [s.name for s in m.speakers]
    return list(dict.fromkeys(n for n in names if n.strip()))


def is_external(role: str) -> bool:
    return any(w in EXTERNAL for w in _words_lower(role))


def role_hint(role: str) -> str | None:
    for w in _words_lower(role):
        if w in ROLE_ALIASES:
            return ROLE_HINTS[ROLE_ALIASES[w]]
    return None


def _words_lower(s: str) -> list[str]:
    return re.findall(r"[^\W\d_]+", s.lower())


def redact_terms(m: Meeting, role: str) -> list[str]:
    """Sensible Begriffe, die für eine externe Zielgruppe anonymisiert werden (nicht die in der Rolle genannten)."""
    role_l = role.lower()
    terms = [t.strip() for t in m.sensitive_terms if len(t.strip()) >= 2 and t.strip().lower() not in role_l]
    return sorted(dict.fromkeys(terms), key=lambda t: (-len(t), t))


def redact(text: str, terms: list[str]) -> str:
    for t in terms:
        text = re.sub(re.escape(t), ANON, text, flags=re.IGNORECASE)
    return text


def _ref(r: int) -> str:
    return f" [{r}]" if r >= 0 else ""


def protocol_text(m: Meeting, date: str) -> str:
    """Kopf und Protokoll mit Quellenangaben (ohne Transkript)."""
    s = m.summary
    out = [f"Besprechung: {m.title}", f"Datum: {date}", f"Teilnehmende: {', '.join(participants(m)) or '–'}", "",
           "Protokoll:"]
    if s.overview.strip():
        out.append(f"Zusammenfassung: {s.overview.strip()}")
    for t in s.topics:
        out.append(f"Thema: {t.title}")
        out += [f"- {p}{_ref(t.refs[j] if j < len(t.refs) else -1)}" for j, p in enumerate(t.points) if p.strip()]
    if s.decisions:
        out.append("Beschlüsse:")
        out += [f"- {d}{_ref(s.decision_refs[j] if j < len(s.decision_refs) else -1)}"
                for j, d in enumerate(s.decisions)]
    if s.open_points:
        out.append("Offene Punkte:")
        out += [f"- {d}{_ref(s.open_point_refs[j] if j < len(s.open_point_refs) else -1)}"
                for j, d in enumerate(s.open_points)]
    if m.tasks:
        out.append("Aufgaben:")
        out += [f"- {t.text} (verantwortlich: {t.owner}, Frist: {t.due}{', erledigt' if t.done else ''}){_ref(t.ref)}"
                for t in m.tasks]
    return "\n".join(out)


def transcript_text(m: Meeting, max_chars: int) -> str:
    """Transkript mit Zeilennummern, an Zeilengrenzen auf max_chars gekürzt; leer bei max_chars <= 0."""
    if max_chars <= 0 or not m.segments:
        return ""
    lines, used = [], 0
    for i, g in enumerate(m.segments):
        line = f"[{i}] {m.speaker_name(g.speaker_id)}: {g.text}"
        if used + len(line) + 1 > max_chars:
            lines.append("[…]")
            break
        lines.append(line)
        used += len(line) + 1
    return "Transkript (Zeilennummer, Sprecher: Text):\n" + "\n".join(lines)


def transcript_budget(context_size: int, max_tokens: int, base_chars: int) -> int:
    """Zeichen fürs Transkript (rund 3 Zeichen je Token); 0 = Transkript weglassen."""
    chars = min(60000, (context_size - max_tokens - 700) * 3 - base_chars)
    return chars if chars >= 500 else 0


def material(m: Meeting, date: str, context_size: int, max_tokens: int, terms: list[str]) -> str:
    base = protocol_text(m, date)
    tr = transcript_text(m, transcript_budget(context_size, max_tokens, len(base)))
    text = base + ("\n\n" + tr if tr else "")
    return redact(text, terms) if terms else text


def prompt_parts(m: Meeting, kind: str, role: str, lang: str, date: str, context_size: int) -> tuple[str, str]:
    """(Material, Anweisungen) einer Fassung. Das Material steht vorn: gleicher Anfang für alle Fassungen."""
    terms = redact_terms(m, role) if is_external(role) else []
    head = material(m, date, context_size, MAX_TOKENS[kind], terms)
    rules = [PROMPTS[kind] % role if kind == "rolle" else PROMPTS[kind]]
    hint = role_hint(role) if kind == "rolle" else None
    if hint:
        rules.append(hint)
    if is_external(role):
        rules.append(EXTERNAL_RULE)
    rules.append(f"Schreibe den Text auf {language_name(lang)}.")
    rules.append(GROUND_RULE)
    return head, "\n".join(rules)


def build_prompt(m: Meeting, kind: str, role: str, lang: str, date: str, context_size: int) -> tuple[str, str]:
    """(System, Nutzer) für eine Fassung (nicht für meine_aufgaben und uebersetzung)."""
    head, rules = prompt_parts(m, kind, role, lang, date, context_size)
    return SYSTEM, head + "\n\n" + rules


# ------------------------------------------------------------------ Belegprüfung

# Großgeschriebene Satzanfänge, die nie zu einem Personennamen gehören
STARTERS = {"die", "der", "das", "den", "dem", "des", "ein", "eine", "einen", "einem", "einer", "alle", "auch",
            "am", "im", "in", "ab", "bis", "bei", "für", "mit", "nach", "von", "vor", "zur", "zum", "zu", "es", "er",
            "sie", "wir", "ich", "ihr", "man", "dies", "diese", "dieser", "dieses", "jede", "jeder", "jedes", "neue",
            "neuer", "neues", "nächste", "nächster", "wichtig", "wichtige", "weitere", "liebe", "lieber", "hallo",
            "guten", "viele", "beste", "the", "a", "an", "this", "these", "all", "our", "we", "it", "on", "at",
            "for", "from", "by", "next", "new", "dear"}
_TITLE_NAME = re.compile(r"(?<![^\W\d_])(?:Frau|Herrn?|Mrs?\.?|Ms\.?|Dr\.|Prof\.)\s+(?:Dr\.\s+)?([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)")
_CAP_PAIR = re.compile(r"(?<![^\s(„\"'])([A-ZÄÖÜ][a-zäöüß]+)\s+([A-ZÄÖÜ][a-zäöüß]+)(?![^\W\d_])")
_NUMBER = re.compile(r"[0-9]+")
# Satzende, aber nicht nach Ordnungszahlen („15. Januar“) und Abkürzungen („z. B.“, „Dr.“)
_SENTENCE = re.compile(r"(?<=[.!?])(?<![0-9]\.)(?<!\s[^\W\d_]\.)(?<!Dr\.)(?<!Nr\.)(?<!Prof\.)(?<!bzw\.)(?<!ca\.)"
                       r"(?<!vgl\.)(?<!Mr\.)(?<!Ms\.)(?<!Mrs\.)\s+")
_LIST_MARK = re.compile(r"^\s*(?:#{1,6}\s+|[-*•]\s+|[0-9]{1,2}[.)]\s+)")
_REF_OUT = re.compile(r"\s*\[[0-9]{1,5}(?:\s*[,;–-]\s*[0-9]{1,5})*]")


def source_index(source: str) -> tuple[set[str], set[int]]:
    words = {w.lower() for w in re.findall(r"[^\W_]+", source)}
    nums = {int(n) for n in _NUMBER.findall(source) if len(n) <= 9}
    return words, nums


def _known(name: str, words: set[str]) -> bool:
    n = name.lower()
    return n in words or (n.endswith("s") and n[:-1] in words) or all(p in words for p in n.split("-"))


def sentence_problems(sentence: str, words: set[str], nums: set[int], forbidden: list[str]) -> list[str]:
    """Fremde Namen, Zahlen oder verbotene Begriffe in einem Satz (leer = in Ordnung)."""
    out = []
    for mt in _TITLE_NAME.finditer(sentence):
        if not _known(mt.group(1), words):
            out.append(mt.group(0))
    body = _LIST_MARK.sub("", sentence)
    for mt in _CAP_PAIR.finditer(body):
        initial = mt.start() == 0 or body[:mt.start()].rstrip().endswith(":")
        if initial and mt.group(1).lower() in STARTERS:
            continue                    # Satzanfang mit Artikel, Pronomen usw.: kein Name
        if not _known(mt.group(1), words) and not _known(mt.group(2), words):
            out.append(mt.group(0))
    for n in _NUMBER.findall(body):
        if len(n) > 9 or (int(n) > 12 and int(n) not in nums):
            out.append(n)
    low = sentence.lower()
    out += [t for t in forbidden if t.lower() in low]
    return out


def ground(text: str, source: str, forbidden: list[str] | None = None) -> tuple[str | None, list[str]]:
    """Entfernt Sätze mit Namen/Zahlen, die nicht im Material stehen. None = Fassung verwerfen."""
    words, nums = source_index(source)
    forbidden = forbidden or []
    kept_lines, dropped, total = [], [], 0
    for line in text.split("\n"):
        if not line.strip():
            kept_lines.append("")
            continue
        parts = _SENTENCE.split(line)
        keep = []
        for p in parts:
            total += 1
            bad = sentence_problems(p, words, nums, forbidden)
            if bad:
                dropped.append(p)
                log.info("Fassung: Satz ohne Beleg entfernt (%s)", ", ".join(bad))
            else:
                keep.append(p)
        if keep:
            kept_lines.append(" ".join(keep))
    out = re.sub(r"\n{3,}", "\n\n", "\n".join(kept_lines)).strip()
    if not out or len(dropped) * 2 > total:
        return None, dropped
    return out, dropped


def clean_output(raw: str) -> str:
    t = re.sub(r"(?s)<think>.*?</think>", "", raw)
    t = re.sub(r"(?m)^\s*```[a-zA-Z]*\s*$", "", t)
    t = _REF_OUT.sub("", t)
    t = re.sub(r"[ \t]+\n", "\n", t)
    return re.sub(r"\n{3,}", "\n\n", t).strip()


# ------------------------------------------------------------------ Meine Aufgaben (ohne Sprachmodell)

_TITLES = {"frau", "herr", "herrn", "dr", "prof", "mr", "mrs", "ms"}
COMMON_OWNERS = {"alle", "team", "gemeinsam", "all", "everyone", "everybody"}


def _name_tokens(s: str) -> set[str]:
    return {w for w in _words_lower(s) if len(w) >= 3 and w not in _TITLES}


def owner_matches(owner: str, person: str) -> bool:
    a, b = _name_tokens(owner), _name_tokens(person)
    return bool(a and b and a & b)


def my_tasks_text(m: Meeting, person: str, date: str) -> str:
    mine = [t for t in m.tasks if owner_matches(t.owner, person)]
    common = [t for t in m.tasks if t.owner.strip().lower() in COMMON_OWNERS]

    def line(t: TaskItem) -> str:
        due = "ohne Frist" if t.due.strip().lower() in ("", "offen") else f"Frist: {t.due}"
        return f"- {t.text} – {due}" + (" (erledigt)" if t.done else "")

    out = [f"Aufgaben von {person} aus der Besprechung „{m.title}“ vom {date}:"]
    out += [line(t) for t in mine] or [f"Für {person} wurden in dieser Besprechung keine Aufgaben vereinbart."]
    if common:
        out += ["", "Gemeinsame Aufgaben:"] + [line(t) for t in common]
    return "\n".join(out)


# ------------------------------------------------------------------ Übersetzung

def translation_lines(m: Meeting) -> list[tuple[str, str]]:
    s = m.summary
    out: list[tuple[str, str]] = list(HEADINGS)
    out.append(("TITEL", m.title.strip() or "Besprechung"))
    if s.overview.strip():
        out.append(("U", s.overview.strip()))
    for i, t in enumerate(s.topics):
        out.append((f"T{i + 1}", t.title))
        out += [(f"T{i + 1}.{j + 1}", p) for j, p in enumerate(t.points)]
    out += [(f"B{i + 1}", d) for i, d in enumerate(s.decisions)]
    out += [(f"O{i + 1}", d) for i, d in enumerate(s.open_points)]
    out += [(f"A{i + 1}", t.text) for i, t in enumerate(m.tasks)]
    return [(k, " ".join(v.split())) for k, v in out]


def translation_batches(lines: list[tuple[str, str]], max_chars: int = TRANSLATE_BATCH_CHARS) -> list[list[tuple[str, str]]]:
    batches: list[list[tuple[str, str]]] = []
    cur, used = [], 0
    for k, v in lines:
        n = len(k) + len(v) + 3
        if cur and used + n > max_chars:
            batches.append(cur)
            cur, used = [], 0
        cur.append((k, v))
        used += n
    if cur:
        batches.append(cur)
    return batches


def translate_prompt(batch: list[tuple[str, str]], source_lang: str, target_lang: str) -> tuple[str, str]:
    text = "\n".join(f"{k}: {v}" for k, v in batch)
    return TRANSLATE_SYSTEM, TRANSLATE_PROMPT % (language_name(source_lang), language_name(target_lang), text)


_LINE_ID = re.compile(r"^\s*[*_]{0,2}\s*([A-Z]+[0-9]*(?:\.[0-9]+)?)\s*[*_]{0,2}\s*[:：]\s*(.*)$")


def parse_translation(raw: str, expected: list[str]) -> dict[str, str]:
    want, out = set(expected), {}
    for line in raw.split("\n"):
        mt = _LINE_ID.match(line)
        if mt and mt.group(1) in want and mt.group(1) not in out and mt.group(2).strip():
            out[mt.group(1)] = mt.group(2).strip()
    return out


def check_translated_line(src: str, dst: str) -> bool:
    """Übersetzte Zeile: keine neuen Namen mit Anrede, keine neuen Zahlen."""
    words, nums = source_index(src)
    for mt in _TITLE_NAME.finditer(dst):
        if not _known(mt.group(1), words):
            return False
    return all(int(n) in nums or int(n) <= 12 for n in _NUMBER.findall(dst) if len(n) <= 9)


def apply_translation(m: Meeting, tr: dict[str, str]) -> tuple[Summary, list[TaskItem], str]:
    """Übersetztes Protokoll (Belege, Kennungen, Zuständige und Fristen unverändert) und Markdown-Text."""
    def t(k: str, default: str) -> str:
        return tr.get(k) or default
    s = m.summary
    topics = [Topic(t(f"T{i + 1}", tp.title), [t(f"T{i + 1}.{j + 1}", p) for j, p in enumerate(tp.points)],
                    list(tp.refs)) for i, tp in enumerate(s.topics)]
    summary = Summary(t("U", s.overview.strip()), topics, [t(f"B{i + 1}", d) for i, d in enumerate(s.decisions)],
                      [t(f"O{i + 1}", d) for i, d in enumerate(s.open_points)], list(s.decision_refs),
                      list(s.open_point_refs))
    open_word = t("H8", "offen")

    def keep(v: str) -> str:
        return open_word if v.strip().lower() == "offen" else v
    tasks = [TaskItem(t(f"A{i + 1}", x.text), keep(x.owner), keep(x.due), x.done, id=x.id, ref=x.ref,
                      done_note=x.done_note) for i, x in enumerate(m.tasks)]
    md = [f"# {t('H0', 'Protokoll')}: {t('TITEL', m.title.strip() or 'Besprechung')}", ""]
    if summary.overview:
        md += [f"## {t('H1', 'Zusammenfassung')}", "", summary.overview, ""]
    if topics:
        md += [f"## {t('H2', 'Besprochene Themen')}", ""]
        for tp in topics:
            md += [f"### {tp.title}", ""] + [f"- {p}" for p in tp.points if p.strip()] + [""]
    if summary.decisions:
        md += [f"## {t('H3', 'Beschlüsse')}", ""] + [f"{i + 1}. {d}" for i, d in enumerate(summary.decisions)] + [""]
    if summary.open_points:
        md += [f"## {t('H4', 'Offene Punkte')}", ""] + [f"- {d}" for d in summary.open_points] + [""]
    if tasks:
        md += [f"## {t('H5', 'Aufgaben')}", ""]
        md += [f"- {x.text} – {t('H6', 'Verantwortlich')}: {x.owner}, {t('H7', 'Frist')}: {x.due}" for x in tasks]
    return summary, tasks, "\n".join(md).strip()


# ------------------------------------------------------------------ Erzeugen

def _new(m: Meeting, r: VersionRequest, lang: str, text: str, model: str, **kw) -> MeetingVersion:
    return MeetingVersion(str(uuid.uuid4()), r.kind, r.role, lang, text, int(time.time() * 1000), model, **kw)


def generate(m: Meeting, r: VersionRequest, llm, model_name: str = "", date: str | None = None,
             progress: Callable[[float], bool] | None = None) -> MeetingVersion | None:
    """Eine Fassung erzeugen. None, wenn sie die Belegprüfung nicht besteht."""
    date = date or date_text(m.created_at)
    meeting_lang = _base_lang(m.language)
    lang = r.lang or meeting_lang
    if r.kind == "meine_aufgaben":
        return _new(m, r, lang, my_tasks_text(m, r.role, date), "")
    if r.kind == "uebersetzung":
        return translate(m, r, llm, model_name, progress)
    head, rules = prompt_parts(m, r.kind, r.role, lang, date, llm.context_size)
    system, user = SYSTEM, head + "\n\n" + rules
    source = head + "\n" + r.role
    forbidden = redact_terms(m, r.role) if is_external(r.role) else []
    for temp in (0.2, 0.0):
        raw = llm.complete(system, user, MAX_TOKENS[r.kind], temp, None, progress)
        text, dropped = ground(clean_output(raw), source, forbidden)
        if text is not None:
            return _new(m, r, lang, text, model_name)
        log.info("Fassung %s verworfen (%d Sätze ohne Beleg)", r.kind, len(dropped))
    return None


def translate(m: Meeting, r: VersionRequest, llm, model_name: str = "",
              progress: Callable[[float], bool] | None = None) -> MeetingVersion | None:
    lines = translation_lines(m)
    src = dict(lines)
    tr: dict[str, str] = {}
    batches = translation_batches(lines)
    for i, b in enumerate(batches):
        system, user = translate_prompt(b, _base_lang(m.language), r.lang)
        chars = sum(len(v) for _, v in b)
        raw = llm.complete(system, user, min(max(256, llm.context_size // 2), chars // 2 + 300), 0.1, None,
                           (lambda f, i=i: progress((i + f) / len(batches))) if progress else None)
        got = parse_translation(raw, [k for k, _ in b])
        tr.update({k: v for k, v in got.items() if check_translated_line(src[k], v)})
    content = [k for k, _ in lines if k not in dict(HEADINGS)]
    if content and sum(1 for k in content if k in tr) * 2 < len(content):
        log.info("Übersetzung verworfen: nur %d von %d Zeilen übersetzt", sum(1 for k in content if k in tr), len(content))
        return None
    summary, tasks, text = apply_translation(m, tr)
    return _new(m, r, r.lang, text, model_name, summary=summary, tasks=tasks)


def generate_all(m: Meeting, reqs: list[VersionRequest], llm, model_name: str = "",
                 progress: Callable[[float, str], bool] = lambda f, t: True) -> tuple[list[MeetingVersion], dict]:
    """Alle gewünschten Fassungen; eine fehlgeschlagene hält die anderen nicht auf."""
    out: list[MeetingVersion] = []
    stats = {"erbeten": len(reqs), "erstellt": 0, "verworfen": 0}
    for i, r in enumerate(reqs):
        text = f"Weitere Fassung {i + 1} von {len(reqs)} …"
        if not progress(i / max(1, len(reqs)), text):
            raise Cancelled()
        try:
            v = generate(m, r, llm, model_name,
                         progress=lambda f, i=i: progress((i + f) / max(1, len(reqs)), text))
        except Cancelled:
            raise
        except Exception:  # noqa: BLE001
            log.warning("Fassung %s fehlgeschlagen", r.kind, exc_info=True)
            v = None
        if v is None:
            stats["verworfen"] += 1
        else:
            stats["erstellt"] += 1
            out.append(v)
    return out, stats
