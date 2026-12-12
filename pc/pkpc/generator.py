"""Protokoll, Aufgaben, Quellenbelege, Aufgaben-Abgleich und sensible Begriffe aus dem Transkript.

Port von engine/ProtocolGenerator.kt der Android-App. Prompts und Grammatiken sind wortgleich
(geprüft durch tests/test_parity.py), damit Handy und PC gleich gute Protokolle schreiben.
"""
from __future__ import annotations

import json
import re
from dataclasses import dataclass, field, replace
from datetime import date, datetime
from typing import Callable, Protocol

from . import dates
from . import context
from . import fremdnamen
from . import transkriptregeln as TR
from .model import MeetingNote, Segment, Speaker, Summary, TaskItem, Topic, highlighted_segments, template_of
from .templates import CustomTemplate, Section, clean_title


class LlmError(Exception):
    pass


class TextModel(Protocol):
    context_size: int

    def count_tokens(self, text: str) -> int: ...

    def complete(self, system: str, user: str, max_tokens: int, temperature: float,
                 grammar: str | None, progress: Callable[[float], bool] | None) -> str: ...


@dataclass
class OpenTask:
    key: str
    task_id: str
    meeting_id: str
    text: str
    owner: str


@dataclass
class Result:
    summary: Summary
    tasks: list[TaskItem]
    completed: list[OpenTask] = field(default_factory=list)
    completed_refs: dict[str, int] = field(default_factory=dict)
    sensitive_terms: list[str] = field(default_factory=list)


_WEEKDAY_LONG = ["Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag"]

SYSTEM = ("Du bist ein erfahrener, sorgfältiger Protokollführer in deutschen "
          "Unternehmen und Einrichtungen. Du schreibst sachlich, präzise und in korrektem "
          "Deutsch. Du hältst dich strikt an das Transkript und erfindest nichts. Erkennbare "
          "Fehler der automatischen Spracherkennung korrigierst du stillschweigend sinngemäß.")

NOTES_PROMPT = """%s

Hier ist Teil %d von %d des Transkripts. Notiere knapp in Stichpunkten:
- besprochene Themen mit den wesentlichen Aussagen (wer vertritt welche Position),
- Entscheidungen und Beschlüsse,
- offene Fragen,
- vereinbarte Aufgaben (wer, was, bis wann),
- Aussagen, dass frühere Aufgaben erledigt sind,
- Namen von Klienten, Patienten oder Bewohnern sowie Adressen und Diagnosen.
Behalte hinter jedem Stichpunkt die Zeilennummer aus dem Transkript in eckigen Klammern bei, z. B. [12]. Keine Einleitung.

Transkript:
%s"""

CITE_RULE = """Quellenangabe: Setze an das Ende JEDES Punkts, Beschlusses, offenen Punkts und jeder Aufgabe die Nummer der Transkriptzeile, die ihn belegt, in eckigen Klammern, Muster: "<Aussage>. [8]"."""

TASK_RULES = """Regeln für "aufgaben" (alles, was jemand erledigen soll oder zugesagt hat):
- "aufgabe": kurz und konkret, mit dem Verb am Ende, Muster: "<Gegenstand> <Verb> [Zeilennummer]".
- "verantwortlich": Name der Person, die die Aufgabe übernimmt, wie er im Gespräch fällt. Wird jemand mit "Frau …" oder "Herr …" angesprochen oder genannt, diesen Namen verwenden. Sagt jemand "mache ich" oder "ich kümmere mich", ist es die sprechende Person (Name vor dem Doppelpunkt). Unklar: "offen".
- "frist": die Zeitangabe GENAU so, wie sie im Gespräch genannt wurde (z. B. "Freitag", "Ende Januar", "15. Januar", "nächste Sitzung"). NICHT selbst in ein Datum umrechnen. Keine Angabe: "offen".
- Nur echte Aufgaben, nichts erfinden.
Regeln für "sensible_daten": Namen von Klienten, Patienten, Bewohnern oder anderen Personen, über die gesprochen wird (NICHT die Teilnehmenden), sowie Adressen, Telefonnummern, Geburtsdaten und Diagnosen, jeweils genau so geschrieben wie im Transkript. Leere Liste, wenn keine."""

AGENDA_RULE = """Tagesordnung: Gliedere "themen" nach der Tagesordnung, Titel jeweils "TOP 1: …", "TOP 2: …". Nicht besprochene TOPs trotzdem aufführen mit dem einzigen Punkt "Nicht besprochen.". Zusätzliche Themen danach unter "Sonstiges"."""

MARK = "[MARKIERT] "

HIGHLIGHT_RULE = """Markierte Stellen: Mit "[MARKIERT]" gekennzeichnete Stellen hat die Nutzerin oder der Nutzer während der Aufnahme als besonders wichtig markiert. Ihr Inhalt muss im Protokoll berücksichtigt werden, ohne etwas hinzuzuerfinden."""

HIGHLIGHT_NOTES_RULE = """Mit "[MARKIERT]" gekennzeichnete Zeilen wurden als besonders wichtig markiert: Beginne Stichpunkte, die darauf beruhen, ebenfalls mit "[MARKIERT]"."""

FOLLOWUP_RULE = """Regeln für "erledigte_aufgaben": Kennungen (z. B. "A2 [14]") der offenen Aufgaben aus früheren Besprechungen, von denen im Gespräch gesagt wird, dass sie erledigt sind, jeweils mit der belegenden Zeilennummer. Nur bei klarer Aussage. Leere Liste, wenn keine."""

TEMPLATE_RULES = {
    "DIENSTBESPRECHUNG": """Vorlage Dienstbesprechung: Gliedere "themen" nach Bereichen wie "Informationen", "Organisation und Dienstplan", "Termine", "Sonstiges" (nur Bereiche, die vorkamen; passende eigene Titel erlaubt). Termine immer mit Datum bzw. Zeitangabe nennen.""",
    "FALLBESPRECHUNG": """Vorlage Fallbesprechung: Je besprochenem Fall (Klient, Patient, Bewohner) ein Thema mit dem Titel "Fall: <Name oder Kürzel wie im Gespräch>". Punkte, soweit besprochen, in dieser Reihenfolge und mit diesen Anfängen: "Ausgangslage: …", "Einschätzung: …", "Vereinbarte Maßnahmen: …", "Nächste Überprüfung: …". Fachlich und wertschätzend formulieren, keine Vermutungen.""",
    "UEBERGABE": """Vorlage Übergabe: Je Person (Klient, Patient, Bewohner) ein Thema mit dem Namen als Titel. Punkte, soweit genannt: "Befinden: …", "Besonderheiten: …", "Pflege/Medikation: …", "Für den nächsten Dienst: …". Allgemeine Informationen unter dem Titel "Allgemein". Kurz und eindeutig.""",
    "VEREINSSITZUNG": """Vorlage Vereinssitzung: Formales Sitzungsprotokoll. Erstes Thema "Eröffnung und Formalien" (Begrüßung, Beschlussfähigkeit, Genehmigung der Tagesordnung und des letzten Protokolls), soweit erwähnt. Jede Abstimmung gehört in "beschluesse" im Format "<Beschlusstext> – Abstimmung: X Ja, Y Nein, Z Enthaltungen, angenommen." bzw. "… einstimmig angenommen." oder "… abgelehnt.". Zahlen nur, wenn sie genannt wurden.""",
    "GREMIENSITZUNG": """Vorlage Betriebsrats-/MAV-Sitzung: Formale Sitzungsniederschrift. Erstes Thema "Eröffnung und Formalien" (ordnungsgemäße Ladung, Anwesenheit, Beschlussfähigkeit, Genehmigung der Tagesordnung und der letzten Niederschrift), soweit erwähnt. Danach je Tagesordnungspunkt ein Thema. Jeder Beschluss gehört in "beschluesse" im Format "<Beschlusstext> – Abstimmung: X Ja, Y Nein, Z Enthaltungen, angenommen." bzw. "… einstimmig angenommen." oder "… abgelehnt.". Bei beteiligungspflichtigen Maßnahmen (z. B. Einstellung, Versetzung, Kündigung, Betriebs- oder Dienstvereinbarung) die Entscheidung des Gremiums nennen: Zustimmung, Zustimmungsverweigerung mit Grund oder Einwendungen. Zahlen und Gründe nur, wenn sie genannt wurden.""",
    "HILFEPLANGESPRAECH": """Vorlage Hilfeplangespräch (§ 36 SGB VIII): Themen mit diesen Titeln, soweit besprochen: "Ausgangslage und Verlauf", "Sichtweisen der Beteiligten", "Ziele", "Vereinbarte Hilfen", "Zuständigkeiten", "Nächster Termin". Ziele konkret und überprüfbar, Hilfen mit Art und Umfang, Zuständigkeiten mit Name oder Stelle, den nächsten Termin mit Datum bzw. Zeitangabe. Das Kind bzw. die jugendliche Person nur mit Vornamen oder Kürzel wie im Gespräch nennen. Fachlich und wertschätzend formulieren, keine Vermutungen.""",
    "TEAMSITZUNG": """Vorlage Teamsitzung: Ein Thema je besprochenem Punkt, in zeitlicher Reihenfolge, mit kurzem sachlichem Titel. Absprachen, die für alle gelten, gehören in "beschluesse". Termine immer mit Datum bzw. Zeitangabe nennen.""",
    "ELTERNGESPRAECH": """Vorlage Elterngespräch: Themen mit diesen Titeln, soweit besprochen: "Anlass", "Sichtweise der Fachkräfte", "Sichtweise der Eltern", "Vereinbarungen", "Nächster Termin". Sichtweisen getrennt und neutral wiedergeben. Jede Vereinbarung auch in "beschluesse". Wertschätzend formulieren, keine Bewertung von Eltern oder Kind.""",
    "TELEFONAT": """Vorlage Telefonat/Gesprächsnotiz: Gespräch zwischen zwei Personen. Themen mit diesen Titeln, soweit besprochen: "Anlass und Anliegen", "Besprochene Punkte", "Absprachen", "Rückruf und nächste Schritte". Bei jeder Aussage und Zusage klar angeben, welche der beiden Personen sie macht. Telefonnummern, Termine und Fristen genau so übernehmen, wie sie genannt wurden.""",
    "SUPERVISION": """Vorlage Supervision: Je Fall oder Anliegen ein Thema mit dem Titel "Fall: <Kürzel>" bzw. "Anliegen: <kurzer Titel>". Punkte, soweit besprochen: "Fragestellung: …", "Erkenntnisse: …", "Nächste Schritte: …". Klienten, Patienten und Bewohner nie mit vollem Namen, nur mit Kürzel (z. B. "Frau M."). Persönliches aus dem Team nur sinngemäß und ohne Wertung.""",
}

SUMMARY_PROMPT = """Erstelle aus dem Material am Ende ein professionelles Ergebnisprotokoll als JSON:
- "zusammenfassung": 3 bis 5 Sätze, worum es ging und was herauskam (ohne Quellenangabe).
- "themen": die besprochenen Themen in zeitlicher Reihenfolge. Je Thema ein kurzer "titel" und 2 bis 6 "punkte" mit Ergebnissen, Argumenten und Zahlen (vollständige, knappe Sätze).
- "beschluesse": Entscheidungen, die die Runde getroffen hat, und jede Abstimmung mit ihrem Ergebnis (angenommen/abgelehnt). Reine Aufgabenverteilungen gehören NICHT hierher, sondern zu "aufgaben". Leere Liste, wenn keine.
- "offene_punkte": ungeklärte Fragen und vertagte Themen. Leere Liste, wenn keine.
- "aufgaben", "erledigte_aufgaben", "sensible_daten": siehe Regeln.

%s

%s

%s"""

TASKS_PROMPT = """Extrahiere alle Aufgaben, die im Gespräch am Ende vereinbart, zugesagt oder jemandem zugewiesen wurden, als JSON. Keine Aufgaben: "aufgaben": []

%s

%s

Transkript:
%s"""

# Feste Form (Einrückung zwei Leerzeichen) wie in der App: dort spult llm_jni.cpp die eindeutig vorgegebenen
# Teile vor. llama-server kennt das Vorspulen nicht; die Form bleibt trotzdem gleich (wortgleich mit der App).
JSON_STRING = r"""string ::= "\"" ( [^"\\\x7F\x00-\x1F] | "\\" (["\\/bfnrt] | "u" [0-9a-fA-F]{4}) )* "\""
strlist ::= "[]" | "[\n    " string (",\n    " string)* "\n  ]"
punktliste ::= "[]" | "[\n        " string (",\n        " string)* "\n      ]"
tasks ::= "[]" | "[\n    " task (",\n    " task)* "\n  ]"
task ::= "{\n      \"aufgabe\": " string ",\n      \"verantwortlich\": " string ",\n      \"frist\": " string "\n    }"
tail ::= ",\n  \"erledigte_aufgaben\": " strlist ",\n  \"sensible_daten\": " strlist"""

SUMMARY_GRAMMAR = r"""root ::= "{\n  \"zusammenfassung\": " string ",\n  \"themen\": " themen ",\n  \"beschluesse\": " strlist ",\n  \"offene_punkte\": " strlist ",\n  \"aufgaben\": " tasks tail "\n}"
themen ::= "[\n    " thema (",\n    " thema)* "\n  ]"
thema ::= "{\n      \"titel\": " string ",\n      \"punkte\": " punktliste "\n    }"
""" + JSON_STRING

TASKS_GRAMMAR = r'root ::= "{\n  \"aufgaben\": " tasks tail "\n}"' + "\n" + JSON_STRING


def without_tasks(grammar: str) -> str:
    """„Aufgaben erkennen“ aus: "aufgaben": [] fest vorgegeben (wie ProtocolGenerator.withoutTasks). Der Prompt bleibt
    gleich, damit vorberechnete Anfänge weiter passen."""
    return grammar.replace('" tasks tail', '[]" tail')


def extra_rules(has_agenda: bool, has_open_tasks: bool, template: str = "ALLGEMEIN",
                has_highlights: bool = False) -> str:
    out = TASK_RULES
    rule = TEMPLATE_RULES.get(template)
    if rule:
        out += "\n" + rule
    if has_agenda:
        out += "\n" + AGENDA_RULE
    out += "\n" + (FOLLOWUP_RULE if has_open_tasks else '"erledigte_aufgaben": immer leere Liste.')
    if has_highlights:
        out += "\n" + HIGHLIGHT_RULE
    out += "\n" + CITE_RULE
    return out


CUSTOM_RULE_HEAD = """Gliedere "themen" genau in diese Abschnitte, in dieser Reihenfolge und mit genau diesen Titeln:"""

CUSTOM_RULE_TAIL = """Je Abschnitt alle passenden Punkte aus dem Gespräch als vollständige, knappe Sätze. Wurde zu einem Abschnitt nichts gesagt: "punkte": []. Was in keinen Abschnitt passt, danach als weiteres Thema mit eigenem Titel."""

NO_ENTRY = "Keine Angaben."

# Besprechung in einer weiteren Sprache (nicht Deutsch/Englisch): Protokoll in derselben Sprache (nur PC/Hausserver)
# Deutsches Protokoll aus fremdsprachigem Transkript (wie ProtocolGenerator.crossLingualRule in der App)
CROSS_LANGUAGE_RULE = "Sprache des Transkripts: %s. Schreibe das gesamte Protokoll auf Deutsch; Namen bleiben, wie sie im Gespräch genannt werden."
CROSS_LANGUAGES_RULE = "Sprachen des Transkripts: %s. Schreibe das gesamte Protokoll auf Deutsch; Namen bleiben, wie sie im Gespräch genannt werden."


def cross_language_rule(spoken: str, also: list[str] | None = None) -> str:
    """Kopfdaten-Zeile: Transkript in [spoken] (bei Sprachwechsel auch in [also]), Protokoll auf Deutsch (wie
    ProtocolGenerator.crossLingualRule in der App)."""
    from .versions import language_name
    langs = list(dict.fromkeys([spoken] + list(also or [])))
    if len(langs) == 1:
        return CROSS_LANGUAGE_RULE % language_name(spoken)
    names = [language_name(x) for x in langs]
    return CROSS_LANGUAGES_RULE % (", ".join(names[:-1]) + " und " + names[-1])
LANGUAGE_RULE = """Sprache: Das Gespräch wurde auf %s geführt. Schreibe alle Texte im JSON ("zusammenfassung", "titel", "punkte", "beschluesse", "offene_punkte", "aufgabe") auf %s. Namen, Zahlen und Zeitangaben unverändert übernehmen."""


def custom_rule(t: CustomTemplate) -> str | None:
    """Regel einer eigenen Vorlage (wie customRule in der App); steht hinter dem gleichbleibenden Prompt-Anfang."""
    secs = t.used_sections
    if not secs:
        return None
    out = f"Vorlage „{clean_title(t.name)}“: {CUSTOM_RULE_HEAD}"
    for i, sec in enumerate(secs):
        out += f'\n{i + 1}. "{sec.title}"'
        if sec.hint:
            out += f": {sec.hint}"
    return out + "\n" + CUSTOM_RULE_TAIL


def english_note_rule() -> str:
    from .notiz import RULE_EN
    return RULE_EN


def template_head(rule: str | None, header: str) -> str:
    return header if rule is None else f"{rule}\n\n{header}"


def sections_grammar(sections: list[Section]) -> str:
    """Abschnitte mit festem Titel in fester Reihenfolge, danach beliebig viele weitere Themen."""
    themen = next(line for line in SUMMARY_GRAMMAR.split("\n") if line.startswith("themen ::="))
    fixed = r' ",\n    " '.join(f"abschnitt{i + 1}" for i in range(len(sections)))
    rule = r'themen ::= "[\n    " ' + fixed + r' (",\n    " thema)* "\n  ]"'
    for i, sec in enumerate(sections):
        rule += (f"\nabschnitt{i + 1} ::= " + r'"{\n      \"titel\": \"' + sec.title
                 + r'\",\n      \"punkte\": " punktliste "\n    }"')
    return SUMMARY_GRAMMAR.replace(themen, rule)


def align_sections(s: Summary, sections: list[Section], no_entry: str = NO_ENTRY) -> Summary:
    """Themen in die Abschnitte der Vorlage bringen; leere Abschnitte mit NO_ENTRY, weitere Themen danach."""
    def key(t: str) -> str:
        return t.lower().strip().rstrip(":.").strip()
    points: list[list[str]] = [[] for _ in sections]
    refs: list[list[int]] = [[] for _ in sections]
    rest: list[Topic] = []
    for t in s.topics:
        i = next((i for i, sec in enumerate(sections) if key(sec.title) == key(t.title)), -1)
        if i < 0:
            if t.points:
                rest.append(t)
            continue
        for j, p in enumerate(t.points):
            if p.strip():
                points[i].append(p)
                refs[i].append(t.refs[j] if j < len(t.refs) else -1)
    fixed = [Topic(sec.title, points[i] or [no_entry], refs[i] if points[i] else [-1])
             for i, sec in enumerate(sections)]
    return Summary(s.overview, fixed + rest, s.decisions, s.open_points, s.decision_refs, s.open_point_refs)


class Cancelled(LlmError):
    def __init__(self):
        super().__init__("Abgebrochen")


def compact(grammar: str) -> str:
    """Dieselbe Grammatik in einer Zeile (wie die App bei „Kompakt“): weniger Tokens, das kleine Modell
    wiederholt sich seltener (Bewertung 26.11.)."""
    return re.sub(r"(,?)\\n *", lambda m: ", " if m.group(1) else "", grammar)


class ProtocolGenerator:
    def __init__(self, model: TextModel, compact_json: bool = False, language: str = "de", spoken: str | None = None,
                 also_spoken: list[str] | None = None, tasks_on: bool = True):
        self.model = model
        self.tasks_on = tasks_on          # Einstellung „Aufgaben erkennen“ (aus: keine Aufgabenliste, schneller)
        self.compact_json = compact_json
        self.language = language          # Protokollsprache: "de" (Standard), "en" oder eine weitere Sprache
        self.spoken = spoken or language  # gesprochene Sprache (Transkript); anders als language: deutsches Protokoll
        self.also_spoken = [x for x in (also_spoken or []) if x != self.spoken]   # Sprachwechsel: weitere Sprachen
        self.summary_grammar = compact(SUMMARY_GRAMMAR) if compact_json else SUMMARY_GRAMMAR
        self.tasks_grammar = compact(TASKS_GRAMMAR) if compact_json else TASKS_GRAMMAR

    def generate(self, title: str, date_millis: int, segments: list[Segment],
                 speakers: list[Speaker], want_summary: bool, agenda: list[str] | None = None,
                 open_tasks: list[OpenTask] | None = None, template: str = "ALLGEMEIN",
                 vocabulary: list[str] | None = None,
                 custom: CustomTemplate | None = None,
                 highlights: list[float] | None = None,
                 progress: Callable[[float, str], bool] = lambda f, t: True,
                 notes: list[MeetingNote] | None = None,
                 note_rule: str | None = None, participants: list[str] | None = None) -> Result:
        """note_rule: Zusatzregel hinter dem vorberechneten Anfang (Sprachnotiz: notiz.RULE), None = keine.
        participants: Teilnehmerliste (Einladung/von Hand, wie ProtocolGenerator.kt)."""
        invited = list(dict.fromkeys(p.strip() for p in participants or [] if p.strip()))
        if not self.tasks_on and not want_summary:      # Aufgaben aus und Wortprotokoll: nichts zu schreiben
            return Result(Summary(), [])
        agenda = agenda or []
        open_tasks = open_tasks or []
        vocabulary = vocabulary or []
        notes = notes or []
        if self.language == "en":
            from . import english
            return english.generate(self, title, date_millis, segments, speakers, want_summary, agenda, open_tasks,
                                    template, vocabulary, custom, progress, highlights or [], notes,
                                    english_note_rule() if note_rule else None)
        names = {s.id: s.name for s in speakers}
        cross = self.language == "de" and (self.spoken not in ("de", "en", "", "auto")
                                           or any(x != "de" for x in self.also_spoken))
        # Fremdsprachiges Transkript: Sprecherbezeichnungen mit Namen aus direkter Anrede ("Pani Nowak")
        known = {k: v for k, v in fremdnamen.speaker_names(segments).items()
                 if re.fullmatch(r"Person \d+", names.get(k, "Person")) or k not in names} if cross else {}

        def name_of(i: int) -> str:
            return known.get(i) or names.get(i, f"Person {i + 1}")

        # Während der Aufnahme markierte Stellen kennzeichnen (ohne Markierungen bleibt der Prompt unverändert)
        marked = highlighted_segments(segments, highlights or [])
        lines = [f"[{i}] {MARK if i in marked else ''}{name_of(s.speaker_id)}: {s.text}"
                 for i, s in enumerate(segments)]
        participants = list(dict.fromkeys(name_of(s.speaker_id) for s in segments))
        dt = datetime.fromtimestamp(date_millis / 1000)
        date_text = f"{_WEEKDAY_LONG[dt.weekday()]}, {dt:%d.%m.%Y}"
        tpl = template_of(template)
        sections = custom.used_sections if custom is not None else []
        base = custom.base if custom is not None else tpl.name
        header = f"Besprechung: {title}\nDatum: {date_text}\nTeilnehmende: {', '.join(participants)}"
        if invited:
            header += f"\nTeilnehmende laut Einladung: {', '.join(invited)}"
        if custom is not None:
            header += f"\nArt: {clean_title(custom.name)}"
        elif tpl.name != "ALLGEMEIN":
            header += f"\nArt: {tpl.label}"
        if vocabulary:
            header += "\nRichtige Schreibweise von Namen und Fachbegriffen: " + ", ".join(vocabulary[:60])
        if agenda:
            header += "\nTagesordnung:\n" + "".join(f"TOP {i + 1}: {t}\n" for i, t in enumerate(agenda))
        if open_tasks:
            header += "\nOffene Aufgaben aus früheren Besprechungen:\n" + \
                "".join(f"{t.key}: {t.text} ({t.owner})\n" for t in open_tasks)
        # Notizen und Fotos (erkannter Text): begrenzt, hinter dem vorberechneten Anfang
        block = context.prompt_block(notes, segments, "de")
        if block:
            header += "\n" + block
        if cross:
            header += "\n" + cross_language_rule(self.spoken, self.also_spoken)
            # Angeredete Personen ohne eigene Sprecherbezeichnung: als mögliche Verantwortliche
            extra = [n for n in fremdnamen.addressed_all(segments) if all(n.lower() != k.lower() for k in known.values())]
            if extra:
                header += "\nIm Gespräch angeredet: " + ", ".join(extra)
        header = header.rstrip()
        rules = [r for r in (custom_rule(custom) if custom is not None else None, note_rule) if r]
        head = template_head("\n\n".join(rules) or None, header)

        # Platz für Systemprompt, Anweisungen und Antwort freihalten
        # Antwortlängen passend zum Kontext (bei kleinem Kontext sonst "Text zu lang")
        ctx = self.model.context_size
        # Sprachnotiz: kurzer Vermerk, Antwortlänge begrenzt (bestimmt am Handy fast die ganze Rechenzeit)
        from .notiz import MAX_TOKENS as NOTE_MAX
        summary_max = min(NOTE_MAX if note_rule else 2600, ctx // 3)
        notes_max = min(1000, ctx // 5)
        tasks_max = min(1400, ctx // 4)
        reserve = summary_max + 900 + self.model.count_tokens(head)
        budget = max(1500, self.model.context_size - reserve)
        chunks = self.chunk(lines, budget)

        steps = (len(chunks) if len(chunks) > 1 and want_summary else 0) + \
            (1 if want_summary else len(chunks))
        state = {"step": 0}

        def prog(text: str, inner: float = 0.0) -> bool:
            return progress(min(1.0, max(0.0, (state["step"] + inner) / steps)), text)

        def inner(label: str):
            return lambda f: prog(label, f)

        if custom is None:
            extras = extra_rules(bool(agenda), bool(open_tasks), tpl.name, bool(marked))
            s_grammar = self.summary_grammar
        else:
            # Vorlagen-Regel steht hinter dem gleichbleibenden Anfang: der bleibt der von „Allgemein“
            extras = extra_rules(bool(agenda) and not sections, bool(open_tasks), "ALLGEMEIN", bool(marked))
            s_grammar = self.summary_grammar
            if sections:
                g = sections_grammar(sections)
                if note_rule:
                    from .notiz import limit_grammar
                    g = limit_grammar(g)
                s_grammar = compact(g) if self.compact_json else g
        if not self.tasks_on:
            s_grammar = without_tasks(s_grammar)
        if self.language not in ("de", "en", "", "auto"):
            from .versions import language_name
            extras += "\n" + LANGUAGE_RULE % (language_name(self.language), language_name(self.language))
        notes_header = header + "\n" + HIGHLIGHT_NOTES_RULE if marked else header
        raws: list[str] = []
        if want_summary:
            if len(chunks) == 1:
                material = "Transkript:\n" + chunks[0]
            else:
                notes = []
                for i, c in enumerate(chunks):
                    label = f"Fasse Abschnitt {i + 1} von {len(chunks)} zusammen …"
                    if not prog(label):
                        raise Cancelled()
                    n = self.model.complete(SYSTEM, NOTES_PROMPT % (notes_header, i + 1, len(chunks), c),
                                            notes_max, 0.2, None, inner(label))
                    state["step"] += 1
                    notes.append(f"Notizen zu Teil {i + 1}:\n{n}")
                material = "\n\n".join(notes)
            label = "Schreibe Protokoll und Aufgaben …"
            if not prog(label):
                raise Cancelled()
            # Notizen vieler Abschnitte können zusammen zu lang werden: dann gleichmäßig kürzen
            fitted = material
            for _ in range(12):
                tokens = self.model.count_tokens(SYSTEM) + \
                    self.model.count_tokens(SUMMARY_PROMPT % (extras, head, fitted))
                if tokens + summary_max + 64 <= ctx:
                    break
                fitted = shorten_evenly(fitted, 0.8)
            raws.append(self.model.complete(SYSTEM, SUMMARY_PROMPT % (extras, head, fitted),
                                            summary_max, 0.2, s_grammar, inner(label)))
            state["step"] += 1
        else:
            for i, c in enumerate(chunks):
                label = (f"Ermittle Aufgaben ({i + 1}/{len(chunks)}) …" if len(chunks) > 1
                         else "Ermittle Aufgaben …")
                if not prog(label):
                    raise Cancelled()
                raws.append(self.model.complete(SYSTEM, TASKS_PROMPT % (extras, header, c),
                                                tasks_max, 0.0, self.tasks_grammar, inner(label)))
                state["step"] += 1

        def safe_tasks(r: str) -> list[TaskItem]:
            try:
                return parse_tasks(r, len(segments))
            except Exception:
                return []

        meeting_date = dt.date()
        n = len(segments)
        summary = Summary()
        if want_summary:
            try:
                summary = parse_summary(raws[0], n)
            except Exception:
                summary = Summary()
            if sections:
                summary = align_sections(summary, sections)

        def owner(t: TaskItem) -> str:
            o = resolve_owner(t.owner, t.ref, segments, name_of, t.text)
            return fremdnamen.owner(o, t.text, segments, known, t.ref) if cross else o

        # Abschrift einer offenen Aufgabe früherer Besprechungen ohne Grundlage im Transkript (auch beim
        # gezielten Nachfassen): wird schon als offen geführt
        def copied(t: TaskItem) -> bool:
            return is_copied_open_task(t, open_tasks, segments)

        # Wie ProtocolGenerator.kt: Beleg und Frist prüfen, inhaltsleere Aufgaben verwerfen, Zusagen und Aufträge im
        # Transkript, die keine Aufgabe abdeckt, ohne weitere Modellrunde als Aufgabe ergänzen
        tasks, pending = nachbearbeiten([t for r in raws for t in safe_tasks(r)], segments, meeting_date, cross,
                                        owner, copied, name_of)
        if not self.tasks_on:
            tasks = []
        if self.tasks_on and not pending and want_summary and not tasks:
            # Keine Aufgaben und keine erkennbaren Zusagen: zur Sicherheit gezielt nachfassen (nur Aufgaben, je Abschnitt)
            commitments = TR.commitments(segments)
            for c in chunks:
                if not progress(0.97, "Prüfe Aufgaben …"):
                    raise Cancelled()
                r = self.model.complete(SYSTEM, TASKS_PROMPT % (extras, header, c),
                                        tasks_max, 0.0, self.tasks_grammar, None)
                raws.append(r)
                tasks += [t for t in refine_tasks(safe_tasks(r), segments, commitments, meeting_date, cross, owner)
                          if not copied(t)]
        done_keys: dict[str, int] = {}
        for r in raws:
            try:
                for k, ref in parse_completed(r, n):
                    done_keys.setdefault(k, ref)
            except Exception:
                pass
        completed = [t for t in open_tasks if t.key in done_keys]
        final_tasks = dedupe(tasks)
        if want_summary:
            summary = context.ensure_highlights(summary, segments, marked, final_tasks, "de")
        sens = [s for r in raws for s in parse_sensitive(r, participants)]
        if template_of(base).concerns_clients:
            sens += addressed_clients(segments, final_tasks)
        final_tasks = client_owners(final_tasks, sens, segments, name_of, invited)
        summary = ohne_aufgaben_beschluesse(summary, final_tasks)
        progress(1.0, "Fertig")
        return Result(summary, final_tasks, completed,
                      {t.task_id: done_keys.get(t.key, -1) for t in completed},
                      _distinct_ci(sens))

    def chunk(self, lines: list[str], budget: int) -> list[str]:
        everything = "\n".join(lines)
        if self.model.count_tokens(everything) <= budget:
            return [everything]
        chunks, cur, cur_tokens = [], [], 0
        for line in lines:
            t = self.model.count_tokens(line) + 1
            if cur_tokens + t > budget and cur:
                chunks.append("\n".join(cur).strip())
                cur, cur_tokens = [], 0
            cur.append(line)
            cur_tokens += t
        if cur:
            chunks.append("\n".join(cur).strip())
        return chunks


def _distinct_ci(items: list[str]) -> list[str]:
    seen, out = set(), []
    for s in items:
        if s.lower() not in seen:
            seen.add(s.lower())
            out.append(s)
    return out


# ------------------------------------------------------------------ Nachbearbeitung

ADDRESS = re.compile(r"\b(Frau|Herr|Herrn)\s+(?:Dr\.\s+)?([A-ZÄÖÜ](?:[^\W\d_]|-){1,30})")
GENERIC = re.compile(r"^(Person \d+|Sprecher(in)? \d+|offen|unklar|unbekannt|keine angabe|niemand|alle|alle beteiligten|alle mitarbeitenden|das team|team|ich|sie|du|wir|er|ihr|-|n/?a|)$",
                     re.IGNORECASE)


_LANGES_NOMEN = re.compile(r"(?<![^\W\d_])[A-ZÄÖÜ][a-zäöüß]{7,}")


def ohne_aufgaben_beschluesse(summary: Summary, tasks: list[TaskItem]) -> Summary:
    """Beschluss, der nur eine erfasste Aufgabe wiederholt („Herr Brandt sendet die Angebote bis morgen“ neben der
    Aufgabe „Angebote übermitteln – Herr Brandt“): steht schon bei den Aufgaben, nicht doppelt (Abstimmungen bleiben)."""
    if not summary.decisions or not tasks:
        return summary
    keep, refs = [], []
    for i, d in enumerate(summary.decisions):
        low = d.lower()
        nouns = {w.lower() for w in _LANGES_NOMEN.findall(d)}
        dup = "abstimmung" not in low and any(
            not GENERIC.match(t.owner.strip()) and len(t.owner.split()[-1]) >= 3
            and re.search(rf"(?<![^\W\d_]){re.escape(t.owner.split()[-1].lower())}(?![^\W\d_])", low)
            and nouns & {w.lower() for w in _LANGES_NOMEN.findall(t.text)}
            for t in tasks)
        if not dup:
            keep.append(d)
            refs.append(summary.decision_refs[i] if i < len(summary.decision_refs) else -1)
    if len(keep) == len(summary.decisions):
        return summary
    return replace(summary, decisions=keep, decision_refs=refs)


_ANGESPROCHEN = re.compile(r"\b(?:Frau|Herr)\s+([A-ZÄÖÜ][^\W\d_]+)\s*,|,\s*(?:Frau|Herr)\s+([A-ZÄÖÜ][^\W\d_]+)\s*[.?!]?\s*$")
_ZUSAGE = re.compile(r"\b(mache? ich|übernehme ich|erledige ich|kümmere mich|wird gemacht|verstanden)\b", re.I)


def client_owners(tasks: list[TaskItem], sensitive: list[str], segments: list[Segment], name_of,
                  invited: list[str]) -> list[TaskItem]:
    """Klientin/Bewohner als Verantwortliche (Modelle verwechseln Fall und Zuständige, „Vitalzeichen von Frau Wagner
    kontrollieren – Frau Wagner“): zusagende andere Stimme direkt danach, sonst „offen“ (wie ProtocolGenerator.kt)."""
    staff = {w for n in list(invited) + [name_of(g.speaker_id) for g in segments]
             for w in n.lower().split() if len(w) >= 3 and w not in ("frau", "herr", "person")}
    # direkt Angesprochene („Frau Sommer, …“, „…, Herr Vogt?“) gehören zur Runde
    staff |= {(m.group(1) or m.group(2)).lower() for g in segments for m in _ANGESPROCHEN.finditer(g.text)}
    clients = {w for t in sensitive for w in t.lower().split() if len(w) >= 3 and w not in staff
               and w not in ("frau", "herr", "herrn")}
    out = []
    for t in tasks:
        sur = t.owner.strip().split()[-1].lower() if t.owner.strip() else ""
        # nur wenn die Aufgabe selbst von dieser Person handelt („Vitalzeichen von Frau Wagner kontrollieren“);
        # „Frau Meier ruft beim Amt an“ → „Beim Amt anrufen – Frau Meier“ bleibt
        if GENERIC.match(t.owner.strip()) or sur not in clients or sur not in t.text.lower():
            out.append(t)
            continue
        owner = "offen"
        if 0 <= t.ref < len(segments):
            spk = segments[t.ref].speaker_id
            for g in segments[t.ref + 1:t.ref + 3]:
                if g.speaker_id != spk:
                    if _ZUSAGE.search(g.text):
                        owner = name_of(g.speaker_id)
                    break
        out.append(replace(t, owner=owner))
    return out


def addressed_clients(segments: list[Segment], tasks: list[TaskItem]) -> list[str]:
    staff = set()
    for t in tasks:
        staff.update(m.group(2).lower() for m in ADDRESS.finditer(t.owner))
        staff.update(w.lower() for w in t.owner.split(" "))
    found = [m.group(2) for s in segments for m in ADDRESS.finditer(s.text)]
    return _distinct_ci([f for f in found if f.lower() not in staff])


def ich_ersetzen(owner: str, ref: int, segments: list[Segment], name_of) -> str:
    """„Frau Fuchs, ich“: „ich“ in einer Aufzählung ist die sprechende Person des Belegs (sonst weglassen)."""
    parts = [p.strip() for p in re.split(r",|\bund\b", owner) if p.strip()]
    if len(parts) < 2 or not any(p.lower() in ("ich", "mir", "mich") for p in parts):
        return owner
    me = name_of(segments[ref].speaker_id) if 0 <= ref < len(segments) else ""
    out = []
    for p in parts:
        q = me if p.lower() in ("ich", "mir", "mich") else p
        if q and q.lower() not in (x.lower() for x in out):
            out.append(q)
    return ", ".join(out) or owner


TASK_NAME = re.compile(r"(?<!für )(?<!mit )(?<!von )(?<!bei )(?<!an )(?<!zu )(?<!über )(?<!um )(?<!gegen )"
                       r"(?<!ohne )(?<!und )\b(Frau|Herr)\s+(?:Dr\.\s+)?([A-ZÄÖÜ](?:[^\W\d_]|-){1,30})")
_LABEL = re.compile(r"^(?:Person|Sprecher(?:in)?) (\d+)$")


class _Known(dict):
    """Namentlich bekannte Sprecher (wie known in der App): name_of ohne bloße Bezeichnung "Person N"."""

    def __init__(self, name_of):
        super().__init__()
        self.name_of = name_of

    def get(self, k, default=None):
        n = self.name_of(k)
        return default if not n or _LABEL.match(n) else n


def resolve_owner(owner: str, ref: int, segments: list[Segment], name_of, task_text: str = "") -> str:
    """Wie ProtocolGenerator.resolveOwner: Zuständige aus dem passenden Belegsatz (Anrede/Zuweisung,
    Selbstverpflichtung, Bitte an das Gegenüber), nicht aus der ersten Anrede im Beitrag."""
    o = ich_ersetzen(owner.strip(), ref, segments, name_of)
    known = _Known(name_of)
    if not GENERIC.match(o.strip()):
        # Belegsatz weist ausdrücklich jemand anderem zu: der Beleg gewinnt
        explicit = TR.explicit_owner(ref, segments, known, task_text)
        if explicit and explicit.lower() != o.lower() and explicit.rsplit(" ", 1)[-1].lower() not in o.lower():
            return explicit
        return o
    # Name steht in der Aufgabe selbst ("Herr Wagner klärt die Telefonanlage"), nicht als Empfänger ("für Herrn X")
    head = task_text.split("(", 1)[0]
    m = TASK_NAME.search(head)
    if m and (m.start() == 0 or TR.assigned_name(task_text[m.start():]) is not None):
        return f"{m.group(1)} {m.group(2)}"
    lm = re.match(r"^Person (\d+)$", o)
    label_id = int(lm.group(1)) - 1 if lm else None
    if 0 <= ref < len(segments):
        found = TR.owner_from_ref(ref, segments, known, name_of, task_text)
        if found:
            return found
        if label_id is not None and TR.self_committed_near(label_id, ref, segments):
            return known.get(label_id) or o
        for i in (ref, ref - 1):
            if not 0 <= i < len(segments):
                continue
            seg = segments[i]
            a = ADDRESS.search(seg.text)
            if not a:
                continue
            name = ("Herr" if a.group(1) == "Herrn" else a.group(1)) + " " + a.group(2)
            # Wer spricht, meint mit der Anrede jemand anderen
            if name_of(seg.speaker_id).lower() == name.lower():
                continue
            return name
    if label_id is not None and known.get(label_id):
        return known.get(label_id)
    return o


_WORD = re.compile(r"[^\W_]{4,}")
_STOP = {"bitte", "sich", "sind", "wird", "werden", "noch", "dann", "auch", "eine", "einen", "einer",
         "dass", "diese", "dieser", "nicht", "habe", "haben", "kann", "können", "sollen"}


def _words(t: str) -> set[str]:
    return {w[:6] for w in _WORD.findall(t.lower()) if w[:6] not in _STOP}


def _content_words(t: str) -> set[str]:
    return _words(ADDRESS.sub(" ", t))


def is_copied_open_task(t: TaskItem, open_tasks: list, segments: list[Segment]) -> bool:
    """Fast wortgleich mit einer offenen Aufgabe (zwei gemeinsame Wörter) und ohne Grundlage im Transkript: kein
    Beleg, oder der Beleg teilt keine zwei Wörter (auch Namen, Zahlen) mit ihr. Sprachunabhängig (wie die App)."""
    if not any(len(_words(o.text) & _words(t.text)) >= 2 for o in open_tasks):
        return False
    return not (0 <= t.ref < len(segments)) or len(_content_words(t.text) & _content_words(segments[t.ref].text)) < 2


def locate_ref(task_text: str, segments: list[Segment]) -> int:
    w = _words(task_text)
    if len(w) < 2:
        return -1
    best, best_score = -1, 1
    for i, s in enumerate(segments):
        score = len(_words(s.text) & w)
        if score > best_score:
            best, best_score = i, score
    return best


# ------------------------------------------------------------ Aufgaben-Nachbearbeitung (wie ProtocolGenerator.kt)

# "Person 2: …", "Frau Kaiser: …" – Sprecherzeile aus dem Transkript übernommen
SPEAKER_PREFIX = re.compile(r"^\s*(?:Person \d+|Sprecher(?:in)? \d+|(?:Frau|Herr)\s+(?:Dr\.\s+)?"
                            r"[A-ZÄÖÜ](?:[^\W\d_]|-){1,30})\s*:\s*")
_TOPIC_SEP = re.compile(r"\s[-–+]\s")
_TOPIC_VERB = re.compile(r"(?:^|\s)[a-zäöüß][^\W\d_]+(?:en|ern|eln)\b")
_TOPIC_VERB_START = re.compile(r"^[^\W\d_]+(?:en|ern|eln)\b")
# Vergangenes ist keine Frist
PAST_DUE = re.compile(r"\b(?:vorgestern|gestern|letzte[nrs]?\s+(?:woche|monat)|vergangene[nrs]?)\b", re.I)


def topic_like(text: str) -> bool:
    """Stichpunkt statt Aufgabe ("Insulintherapie - Basalinsulin abends …"): Gliederungszeichen, kein Verb im Infinitiv"""
    return bool(_TOPIC_SEP.search(text)) and not _TOPIC_VERB.search(text) and not _TOPIC_VERB_START.search(text.strip())


def keep_task(text: str) -> bool:
    """Einzelne Wörter ("Verschiedenes"), Ablauf der Sitzung und Stichpunkte sind keine Aufgaben."""
    return " " in text.strip() and not TR.procedural(text) and not topic_like(text)


def check_ref(task_text: str, ref: int, segments: list[Segment], commitments: list | None = None) -> int:
    """Beleg einer Aufgabe prüfen: fehlt er oder passt ein anderer Beitrag deutlich besser, den besseren nehmen;
    gibt es eine passende Zusage, deren Beitrag."""
    commitments = commitments or []
    n = len(segments)
    own = len(_words(task_text) & _words(segments[ref].text)) if 0 <= ref < n else 0
    best = locate_ref(task_text, segments)
    best_score = len(_words(task_text) & _words(segments[best].text)) if best >= 0 else 0
    if not (0 <= ref < n):
        r = best
    elif own > 0 and best_score < own + 2:     # Nachbarzeile vertauscht: ein anderer Beitrag passt deutlich besser
        r = ref
    else:
        r = best if best >= 0 else ref
    w = _words(task_text)

    def shared(c) -> int:
        s = c.sentence.lower()
        return sum(1 for x in w if x in s)

    if not any(c.ref == r and shared(c) >= 1 for c in commitments):
        two = [c for c in commitments if shared(c) >= 2]
        if two:
            r = max(two, key=shared).ref
        elif not (0 <= r < n):
            # Ohne Beleg: genau eine Zusage mit einem gemeinsamen Wort
            one = list(dict.fromkeys(c.ref for c in commitments if shared(c) >= 1))
            if len(one) == 1:
                r = one[0]
        else:
            # Beleg ist die Frage davor, der Auftrag folgt direkt danach
            nxt = next((c for c in commitments if c.ref == r + 1 and shared(c) >= 1), None)
            if nxt is not None:
                r = nxt.ref
    return r


def sentence_for(task_text: str, seg_text: str) -> str:
    """Der Satz eines Beitrags, der die meisten Wörter mit der Aufgabe teilt (sonst der ganze Beitrag)."""
    sens = [s for s in TR.sentences(seg_text) if s.strip()]
    if len(sens) <= 1:
        return seg_text
    w = _words(task_text)
    best = max(sens, key=lambda s: len(_words(s) & w))
    return seg_text if not (_words(best) & w) else best


def cross_lingual_due(due: str) -> str:
    """Frist eines deutschen Protokolls aus fremdsprachigem Transkript: Vergangenes und Leeres werden „offen“."""
    d = due.strip()
    return "offen" if not d or PAST_DUE.search(d) else TR.normalize_due(d)


def check_due(t: TaskItem, segments: list[Segment], meeting) -> str:
    """Frist einer Aufgabe: Angabe des Modells, wenn sie im Beleg (oder direkt davor/danach) vorkommt, sonst eine
    eindeutige "bis …"-Angabe aus dem Beleg, sonst "offen". Zahlwörter werden zu Ziffern."""
    if PAST_DUE.search(t.due):
        return check_due(replace(t, due="offen"), segments, meeting)
    if not (0 <= t.ref < len(segments)):
        if t.due == "offen" or TR.due_supported(t.due, " ".join(s.text for s in segments)):
            return TR.normalize_due(t.due)
        return "offen"
    seg = segments[t.ref]
    ctx = " ".join(segments[i].text for i in range(t.ref - 1, t.ref + 2) if 0 <= i < len(segments))
    if t.due != "offen" and TR.due_supported(t.due, ctx):
        return TR.normalize_due(TR.expand_month(t.due, ctx))
    sentence = sentence_for(t.text, seg.text)
    # Kurze Antwort direkt danach ("Mache ich bis Mittwoch.")
    answer = None
    if t.ref + 1 < len(segments):
        a = segments[t.ref + 1]
        if a.speaker_id != seg.speaker_id and len(a.text) < 60 and TR.is_confirmation(a.text):
            answer = a
    # Zeitangaben ohne "bis" nur aus dem Teil, der die Aufgabe enthält ("…, bitte auf X achten")
    own = sentence.rsplit(" bitte ", 1)[-1]
    for f in (lambda: TR.deadline_from_ref(sentence, meeting),
              lambda: TR.deadline_from_ref(seg.text, meeting),
              lambda: TR.deadline_from_ref(answer.text, meeting) if answer else None,
              lambda: TR.soft_deadline(t.text.split("(", 1)[0]),
              lambda: TR.soft_deadline(own),
              lambda: TR.soft_deadline(answer.text) if answer else None,
              lambda: TR.event_deadline(sentence)):
        d = f()
        if d is not None:
            return d
    return "offen"


_COVER_DATE = date(2000, 1, 3)


def covers(t: TaskItem, c, segments: list[Segment]) -> bool:
    """Deckt die Aufgabe die Zusage ab? Beleg daneben und ein gemeinsames Wort, oder zwei gemeinsame Wörter."""
    sentence = c.sentence.lower()
    # Auftrag mit eigener Frist, die die Aufgabe nicht trägt: nur bei deutlicher Übereinstimmung abgedeckt
    strict = t.due == "offen" and TR.deadline_from_ref(c.sentence, _COVER_DATE) is not None
    # Ausdrücklich jemand anderem zugewiesen ("Frau Albers übernimmt …"): eigene Aufgabe
    who = TR.assignee(c.sentence)
    if t.ref != c.ref and who is not None and who.rsplit(" ", 1)[-1].lower() not in t.owner.lower():
        return False
    shared = sum(1 for x in _content_words(t.text) if x in sentence)
    return shared >= 2 or (not strict and shared >= 1 and c.ref - 1 <= t.ref <= c.ref + 1)


def pending_commitments(tasks: list[TaskItem], commitments: list, segments: list[Segment]) -> list:
    """Zusagen und Aufträge im Transkript, die keine Aufgabe abdeckt (kleine Modelle übersehen sie oft)."""
    out, seen = [], set()
    for c in commitments:
        if any(covers(t, c, segments) for t in tasks):
            continue
        # Zusage als Antwort auf eine Bitte direkt davor: gehört zu dieser Bitte
        if c.kind == TR.SELF and any(o.kind == TR.REQUEST_KIND and o.ref == c.ref - 1 and
                                     segments[o.ref].speaker_id != segments[c.ref].speaker_id for o in commitments):
            continue
        if (c.ref, c.sentence) in seen:
            continue
        seen.add((c.ref, c.sentence))
        out.append(c)
    return out


def phrased_tasks(pending: list) -> list[TaskItem]:
    """Offene Zusagen regelbasiert als Aufgabe formuliert (mindestens zwei Wörter)."""
    tasks = [TaskItem(TR.phrase_task(c.sentence), "offen", "offen", ref=c.ref) for c in pending]
    return [t for t in tasks if len(t.text.split(" ")) >= 2]


def refine_tasks(tasks: list[TaskItem], segments: list[Segment], commitments: list, meeting, cross: bool = False,
                 owner: Callable[[TaskItem], str] | None = None) -> list[TaskItem]:
    """Beleg prüfen, Frist nur aus dem Gespräch, Datum auflösen, Verantwortliche (wie refine in ProtocolGenerator.kt)."""
    out = []
    for t in tasks:
        t = replace(t, ref=check_ref(t.text, t.ref, segments, commitments))
        # Fremdsprachiges Transkript: die deutsche Frist steht so nicht darin, die Angabe des Modells gilt
        t = replace(t, due=cross_lingual_due(t.due) if cross else check_due(t, segments, meeting))
        t = replace(t, due=dates.resolve(t.due, meeting))
        if owner is not None:
            t = replace(t, owner=owner(t))
        out.append(t)
    return out


def nachbearbeiten(parsed: list[TaskItem], segments: list[Segment], meeting, cross: bool = False,
                   owner: Callable[[TaskItem], str] | None = None,
                   copied: Callable[[TaskItem], bool] = lambda t: False,
                   name_of: Callable[[int], str] | None = None) -> tuple[list[TaskItem], bool]:
    """Regelbasierte Nachbearbeitung der Aufgaben des Sprachmodells (wie ProtocolGenerator.generate): inhaltsleere
    Aufgaben verwerfen, Beleg und Frist prüfen, nur Erledigtes aussortieren, übersehene Zusagen als Aufgabe ergänzen.
    Rückgabe: (Aufgaben, ob übersehene Zusagen gefunden wurden – dann entfällt das gezielte Nachfassen)."""
    commitments = TR.commitments(segments)
    tasks = refine_tasks([t for t in parsed if keep_task(t.text)], segments, commitments, meeting, cross, owner)
    # Beleg berichtet nur Erledigtes ("habe ich organisiert") und enthält keine Zusage: keine Aufgabe
    tasks = [t for t in tasks if not (0 <= t.ref < len(segments) and not any(c.ref == t.ref for c in commitments)
                                      and TR.reported_done(t.text, segments[t.ref].text))]
    tasks = [t for t in tasks if not copied(t)]
    pending = pending_commitments(tasks, commitments, segments)
    if pending:
        extra = refine_tasks(phrased_tasks(pending), segments, commitments, meeting, cross, owner)
        # Erst nach der Zuständigen: "mir" in einer Bitte = wer bat ("Mir bitte die Angebote schicken" -> "Frau Albers
        # die Angebote schicken"), sonst hielte die Namensregel den Empfänger für zuständig
        if name_of:
            for t in extra:
                if 0 <= t.ref < len(segments):
                    t.text = TR.ich_bezug(t.text, name_of(segments[t.ref].speaker_id))
        tasks = tasks + extra
    return tasks, bool(pending)


_MARK_TAG = re.compile(r"\s*\[MARKIERT\]")
_REF = re.compile(r"\s*\[(\d{1,5})(?:\s*[,;–-]\s*\d{1,5})*]")
# Vom Muster im Prompt abgeschrieben statt ausgefüllt (wie ProtocolGenerator.PLACEHOLDER)
_PLACEHOLDER = re.compile(r"\s*\[(?:zeilennummer|zeilen-nr\.?|zeile|nr\.?|nummer|quelle)]", re.I)


def split_ref(raw: str, segment_count: int) -> tuple[str, int]:
    ref = -1
    for m in _REF.finditer(raw):
        idx = int(m.group(1))
        if ref < 0 and 0 <= idx < segment_count:
            ref = idx
    # Kennzeichnung markierter Stellen übernimmt das Modell manchmal in die Antwort: entfernen
    raw = _REF_NACH_PUNKT.sub("", raw)  # „eingeführt. [3]. [4].“ → „eingeführt.“
    text = re.sub(r"\s+([.,;:!?])", r"\1", _PLACEHOLDER.sub("", _REF.sub("", _MARK_TAG.sub("", raw)))).strip()
    # „… beschlossen. [3].“ → nach dem Entfernen der Zeilennummer kein doppelter Punkt („..“, aber „…“ bleibt)
    return _DOPPELPUNKT.sub(".", text), ref


_DOPPELPUNKT = re.compile(r"(?<!\.)\.\.(?!\.)|\.{4,}")
_REF_NACH_PUNKT = re.compile(r"(?<=\.)(?:\s*\[\d{1,5}(?:\s*[,;–-]\s*\d{1,5})*]\s*\.)+")


def shorten_evenly(text: str, factor: float) -> str:
    """Kürzt jeden Absatz (durch Leerzeile getrennt) auf factor seiner Länge, an Zeilengrenzen."""
    out = []
    for part in text.split("\n\n"):
        keep = int(len(part) * factor)
        if len(part) <= keep:
            out.append(part)
            continue
        t = part[:keep]
        nl = t.rfind("\n")
        out.append(t[:nl] if nl > keep // 2 else t)
    return "\n\n".join(out)


def repair_json(raw: str) -> str | None:
    stack: list[str] = []
    in_string = escape = False
    cut, cut_stack = -1, []
    for i, c in enumerate(raw):
        if in_string:
            if escape:
                escape = False
            elif c == "\\":
                escape = True
            elif c == '"':
                in_string = False
            continue
        if c == '"':
            in_string = True
        elif c in "{[":
            stack.append(c)
        elif c in "}]":
            if not stack:
                break
            stack.pop()
            if not stack:
                return raw[:i + 1]
            cut, cut_stack = i, list(stack)
        elif c == ",":
            if stack:
                cut, cut_stack = i - 1, list(stack)
    if cut < 0:
        return None
    s = raw[:cut + 1].rstrip().rstrip(",")
    for o in reversed(cut_stack):
        s += "}" if o == "{" else "]"
    return s


def _json_object(raw: str) -> dict:
    s, e = raw.find("{"), raw.rfind("}")
    if s >= 0 and e > s:
        try:
            v = json.loads(raw[s:e + 1])
            if isinstance(v, dict):
                return v
        except json.JSONDecodeError:
            pass
    if s >= 0:
        r = repair_json(raw[s:])
        if r:
            try:
                v = json.loads(r)
                if isinstance(v, dict):
                    return v
            except json.JSONDecodeError:
                pass
    raise LlmError("Ungültige Antwort des Sprachmodells")


def _strings(v) -> list[str]:
    if not isinstance(v, list):
        return []
    return [str(x).strip() for x in v if isinstance(x, (str, int, float)) and str(x).strip()]


def parse_summary(raw: str, segment_count: int = 10 ** 9) -> Summary:
    o = _json_object(raw)
    decisions = [split_ref(x, segment_count) for x in _strings(o.get("beschluesse"))]
    open_ = [split_ref(x, segment_count) for x in _strings(o.get("offene_punkte"))]
    topics = []
    for t in o.get("themen") or []:
        if not isinstance(t, dict):
            continue
        pts = [split_ref(p, segment_count) for p in _strings(t.get("punkte"))]
        title = split_ref(str(t.get("titel") or ""), 0)[0]
        if title:
            topics.append(Topic(title, [p[0] for p in pts], [p[1] for p in pts]))
    return Summary(
        overview=split_ref(str(o.get("zusammenfassung") or ""), 0)[0],
        topics=topics,
        decisions=[d[0] for d in decisions], open_points=[d[0] for d in open_],
        decision_refs=[d[1] for d in decisions], open_point_refs=[d[1] for d in open_],
    )


def _norm_field(v: str) -> str:
    s = split_ref(v, 0)[0] or "offen"
    if s.lower() in ("unbekannt", "n/a", "keine") or s == "-":
        return "offen"
    return s


def parse_tasks(raw: str, segment_count: int = 10 ** 9) -> list[TaskItem]:
    arr = _json_object(raw).get("aufgaben")
    if not isinstance(arr, list):
        return []
    out = []
    for t in arr:
        if not isinstance(t, dict):
            continue
        text, ref = split_ref(str(t.get("aufgabe") or ""), segment_count)
        text = SPEAKER_PREFIX.sub("", text)
        text = text[:1].upper() + text[1:]
        if not text:
            continue
        out.append(TaskItem(text, _norm_field(str(t.get("verantwortlich") or "")),
                            _norm_field(str(t.get("frist") or "")), ref=ref))
    return out


def parse_completed(raw: str, segment_count: int = 10 ** 9) -> list[tuple[str, int]]:
    try:
        items = _strings(_json_object(raw).get("erledigte_aufgaben"))
    except LlmError:
        return []
    out = []
    for s in items:
        m = re.search(r"\bA\d{1,3}\b", s)
        if m:
            out.append((m.group(0), split_ref(s.replace(m.group(0), ""), segment_count)[1]))
    return out


def parse_sensitive(raw: str, participants: list[str] | None = None) -> list[str]:
    people = {p.lower() for p in participants or []}
    try:
        items = _strings(_json_object(raw).get("sensible_daten"))
    except LlmError:
        return []
    out = []
    for s in items:
        v = split_ref(s, 0)[0].strip().strip('"„“')
        if len(v) >= 3 and v.lower() not in people and not v.lower().startswith("person "):
            out.append(v)
    return out


_FRIST_ENDE = re.compile(r",?\s+(?:spätestens\s+)?bis\s+((?:(?!bis\b)[^\s,;:]+\s*){1,5}?)[.!]?$", re.I)
_FRIST_WORT = re.compile(
    r"(?:\b(?:montag|dienstag|mittwoch|donnerstag|freitag|samstag|sonntag|januar|februar|märz|april|mai|juni|juli|"
    r"august|september|oktober|november|dezember|woche|wochenende|monats?|monatsende|jahresende|quartals?|"
    r"sitzung|besprechung|termin|treffen|morgen|übermorgen|heute|früh|mittag|abend|vormittag|nachmittag|uhr)|"
    r"\b\d{1,2}\.(?:\d{1,2}\.(?:\d{2,4})?)?|\bkw\s*\d{1,2})$", re.I)
_VON = re.compile(r"\b(?:von|vom|zwischen)\s+\S+$", re.I)


def ohne_frist_im_titel(t: TaskItem) -> TaskItem:
    """„Möbelangebote einholen bis Freitag“ mit Frist Fr., 11.12.: die Frist steht schon daneben, der Titel endet
    vor „bis …“. Nur bei erkannter Frist und einer Zeitangabe nach „bis“ („Seite 1 bis 3“ bleibt)."""
    if t.due.strip().lower() in ("", "offen"):
        return t
    m = _FRIST_ENDE.search(t.text)
    if not m or not _FRIST_WORT.search(re.sub(r"(?:(?<=[^\W\d_])\.|!)$", "", m.group(1).strip())):
        return t
    rest = t.text[:m.start()].rstrip(" ,")
    if len(rest.split()) < 2 or _VON.search(rest):
        return t
    return replace(t, text=rest)


def dedupe(tasks: list[TaskItem]) -> list[TaskItem]:
    def key(t: TaskItem) -> set[str]:
        return {w for w in re.sub(r"[^a-zäöüß0-9 ]", "", t.text.lower()).split(" ") if len(w) > 3}

    out: list[TaskItem] = []
    for t in map(ohne_frist_im_titel, tasks):
        k = key(t)
        dup = -1
        for i, o in enumerate(out):
            ok = key(o)
            j = len(k & ok) / max(1, len(k | ok))
            # gleiche Person und gleiche Frist: schon die Hälfte gleicher Wörter ist dieselbe Aufgabe („Zwei Angebote
            # … übermitteln“ / „die beiden Angebote … übermitteln“)
            same = (t.owner.lower() == o.owner.lower() and t.due == o.due and t.due != "offen"
                    and not GENERIC.match(t.owner.strip()))
            if _andere_person(t, o):
                continue
            # … oder drei gleiche Kernwörter außer dem Namen („Herr Barand klärt mit dem Springerpool die zwei
            # Nachtbereitschaften …“ / „Zwei Nachtbereitschaften mit dem Springerpool klären“)
            kern = (k & ok) - set(t.owner.lower().split())
            if (j >= 0.6 or (same and (j >= 0.4 and len(k | ok) >= 5 or len(kern) >= 3))
                    or _gleicher_beleg(t, o, k, ok)):
                dup = i
                break
        if dup < 0:
            out.append(t)
        elif out[dup].owner == "offen" and t.owner != "offen":
            out[dup] = t
        elif out[dup].due == "offen" and t.due != "offen" and out[dup].owner.lower() == t.owner.lower():
            out[dup] = t
    return out


_ANREDE_NAME = re.compile(r"\b(?:Frau|Herrn?)\s+([A-ZÄÖÜ][^\W\d_]+)")


def _andere_person(t: TaskItem, o: TaskItem) -> bool:
    """„Bericht für Herrn Alt schreiben“ / „Bericht für Herrn Berg schreiben“: verschiedene Personen, zwei Aufgaben."""
    a, b = ({m.lower() for m in _ANREDE_NAME.findall(x.text)} for x in (t, o))
    return bool(a and b and a != b)


def _gleicher_beleg(t: TaskItem, o: TaskItem, k: set[str], ok: set[str]) -> bool:
    """Zwei Aufgaben aus demselben Satz für dieselbe Person mit demselben Kern („Temperatur messen um 16 Uhr“ /
    „Temperatur messen bei über 38,5 Grad“) sind eine. Nicht bei verschiedenen Personen im Text („Bericht für
    Herrn A schreiben“ / „Bericht für Herrn B schreiben“)."""
    if t.ref < 0 or t.ref != o.ref or t.owner.strip().lower() != o.owner.strip().lower():
        return False
    if t.owner.strip().lower() in ("offen", "alle", "team", "unklar", "unbekannt", ""):
        return False
    return len((k & ok) - {"frau", "herr", "herrn"}) >= 2


# ------------------------------------------------------------------ Nachprüfung (Hausserver)

NACHPRUEF_PROMPT = """Unten stehen das Transkript einer Besprechung und die daraus bereits erfassten Aufgaben. Lies das Transkript Zeile für Zeile und gib als JSON NUR die Aufgaben aus, die im Gespräch klar vereinbart, zugesagt oder jemandem zugewiesen wurden, in der Liste aber FEHLEN (auch Zusagen in der Ich-Form wie "Die Rede übernehme ich"). Nichts erfinden und nichts wiederholen, was schon in der Liste steht, auch nicht anders formuliert. Fehlt keine Aufgabe: "aufgaben": []

%s

%s

Bereits erfasste Aufgaben:
%s

Transkript:
%s"""


def nachpruefen(gen: ProtocolGenerator, title: str, segments: list[Segment], speakers: list[Speaker],
                result: Result, date_millis: int) -> Result:
    """Zweiter Durchgang mit dem großen Sprachmodell (Hausserver): fehlende Aufgaben gegen das Transkript ergänzen.
    Neue Aufgaben brauchen einen Beleg (Zeilennummer, deren Beitrag ein Inhaltswort der Aufgabe enthält) und dürfen
    keine vorhandene doppeln; bestehende Aufgaben bleiben unverändert. Zu langes Transkript: unverändert."""
    if gen.language != "de" or not segments:
        return result
    names = {s.id: s.name for s in speakers}

    def name_of(i: int) -> str:
        return names.get(i, f"Person {i + 1}")

    lines = [f"[{i}] {name_of(s.speaker_id)}: {s.text}" for i, s in enumerate(segments)]
    liste = "\n".join([f"- {t.text} ({t.owner}, {t.due})" for t in result.tasks]
                      + [f"- {t.text} ({t.owner}, erledigt)" for t in result.completed]) or "(keine)"
    header = f"Besprechung: {title}\nTeilnehmende: {', '.join(dict.fromkeys(name_of(s.speaker_id) for s in segments))}"
    prompt = NACHPRUEF_PROMPT % (TASK_RULES + "\n" + CITE_RULE, header, liste, "\n".join(lines))
    ctx = gen.model.context_size
    tasks_max = min(1400, ctx // 4)
    if gen.model.count_tokens(SYSTEM + prompt) + tasks_max > ctx:
        return result
    try:
        raw = gen.model.complete(SYSTEM, prompt, tasks_max, 0.0, gen.tasks_grammar, None)
        neu = parse_tasks(raw, len(segments))
    except Exception:  # noqa: BLE001  Nachprüfung ist ein Zusatz: Protokoll wie bisher
        return result
    meeting_date = datetime.fromtimestamp(date_millis / 1000).date()
    accepted = []
    for t in neu:
        if not 0 <= t.ref < len(segments):
            continue
        beleg = " ".join(segments[i].text for i in (t.ref - 1, t.ref) if 0 <= i < len(segments))
        if not _content_words(t.text) & _content_words(beleg):
            continue
        t.due = dates.resolve(t.due, meeting_date)
        t.owner = resolve_owner(t.owner, t.ref, segments, name_of, t.text)
        accepted.append(t)
    if not accepted:
        return result
    # Bewohner/Klienten nie als Zuständige (wie im ersten Durchgang); schon erledigte frühere Aufgaben nicht neu
    accepted = client_owners(accepted, result.sensitive_terms, segments, name_of, [])
    erledigt = [o.text for o in result.completed]
    accepted = [t for t in accepted if not any(
        len(dedupe([TaskItem(e), TaskItem(t.text)])) == 1 for e in erledigt)]
    tasks = list(result.tasks)
    for t in accepted:   # nur wirklich neue Aufgaben (wie dedupe: 60 % gleiche Wörter = dieselbe Aufgabe)
        # gleiches Hauptwort wie eine erfasste Aufgabe („Schulungsplan … erstellen“ zweimal): keine neue Aufgabe
        if _nomen(t.text) & set().union(*(_nomen(o.text) for o in tasks)) if tasks else False:
            continue
        if not _FRIST_OK.search(t.due):   # „knapp vier Jahre“ ist keine Frist
            t.due = "offen"
        if len(dedupe(tasks + [t])) > len(tasks):
            tasks.append(t)
    return replace(result, tasks=tasks)


_NOMEN = re.compile(r"(?<![^\W\d_])[A-ZÄÖÜ][a-zäöüß]{4,}(?:-[A-ZÄÖÜ]?[a-zäöüß]+)*")
_FRIST_OK = re.compile(r"\d|offen|heute|morgen|übermorgen|woche|monat|ende|anfang|mitte|sofort|nächste|montag|dienstag|"
                       r"mittwoch|donnerstag|freitag|samstag|sonntag|januar|februar|märz|april|mai|juni|juli|august|"
                       r"september|oktober|november|dezember|uhr|abend|mittag|früh|vormittag|nachmittag|sitzung|"
                       r"besprechung|runde|quartal|jahresende", re.I)


def _nomen(text: str) -> set[str]:
    """Hauptwörter (großgeschrieben, ab 5 Buchstaben, nicht am Satzanfang üblich) als 6-Zeichen-Stämme."""
    return {w.lower()[:6] for w in _NOMEN.findall(text)
            if len(w) >= 8 and not w.lower().startswith(_ALLERWELT)}


# Allerweltswörter, die in vielen Aufgaben stehen (kein Hinweis auf dieselbe Aufgabe)
_ALLERWELT = ("erstell", "ergebn", "durchf", "mitarbeit", "unterst", "vorbereit", "termin", "informat", "abstimm",
              "januar", "februar", "septemb", "oktober", "novemb", "dezemb", "besprech", "sitzung", "leitungsr",
              "rückmeld", "klärung", "einladung", "teilnehm", "dokument", "organis", "überprüf", "kontrolle")
