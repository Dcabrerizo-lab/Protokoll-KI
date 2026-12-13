"""Englische Besprechungen: Prompts, Grammatik, Fristen, Verantwortliche und Export-Texte.

Port von engine/EnglishProtocol.kt und engine/EnglishRules.kt der App. Die Prompts sind wortgleich
(geprüft durch tests/test_parity.py). Fachwortschatz und Fachkorrektur gibt es nur für Deutsch.
"""
from __future__ import annotations

import calendar
import json
import re
from datetime import date, datetime, timedelta

from . import context
from . import generator as g
from .model import Segment, Speaker, Summary, TaskItem, highlighted_segments, template_of
from .templates import CustomTemplate, clean_title

# ---------------------------------------------------------------- Prompts (wortgleich mit EnglishProtocol.kt)

SYSTEM = 'You are an experienced, meticulous minute-taker for companies and organisations. You write in clear, precise and correct English. You stick strictly to the transcript and invent nothing. You silently correct obvious errors of the automatic speech recognition.'
NOTES_PROMPT = '%s\n\nHere is part %d of %d of the transcript. Note briefly in bullet points:\n- topics discussed with the key statements (who holds which position),\n- decisions and resolutions,\n- open questions,\n- agreed tasks (who, what, by when),\n- statements that earlier tasks are done,\n- names of clients, patients or residents as well as addresses and diagnoses.\nKeep the transcript line number in square brackets after each bullet point, e.g. [12]. No introduction.\n\nTranscript:\n%s'
CITE_RULE = 'Sources: put the number of the transcript line that supports it in square brackets at the end of EVERY point, decision, open point and task, pattern: "<statement>. [8]".'
TASK_RULES = 'Rules for "tasks" (everything someone is to do or has agreed to do):\n- "task": short and concrete, starting with the verb, pattern: "<verb> <object> [line number]".\n- "owner": name of the person taking on the task, as it is used in the conversation. If someone is addressed or mentioned as "Mr …", "Ms …" or by first name, use that name. If someone says "I\'ll do it" or "I\'ll take care of it", it is the speaker (name before the colon). Unclear: "open".\n- "due": the time EXACTLY as said in the conversation (e.g. "Friday", "end of January", "15 January", "next meeting"). Do NOT convert it into a date yourself. No time given: "open".\n- Only real tasks, invent nothing.\nRules for "sensitive_data": names of clients, patients, residents or other people being talked about (NOT the participants), as well as addresses, phone numbers, dates of birth and diagnoses, each written exactly as in the transcript. Empty list if none.'
AGENDA_RULE = 'Agenda: structure "topics" by the agenda, titles "Item 1: …", "Item 2: …". List items that were not discussed anyway with the single point "Not discussed.". Additional topics afterwards under "Other business".'
FOLLOWUP_RULE = 'Rules for "completed_tasks": identifiers (e.g. "A2 [14]") of the open tasks from earlier meetings that are said to be done in the conversation, each with the supporting line number. Only if clearly stated. Empty list if none.'
SUMMARY_PROMPT = 'Create professional minutes as JSON from the material at the end:\n- "summary": 3 to 5 sentences on what the meeting was about and what came out of it (without sources).\n- "topics": the topics discussed in chronological order. For each topic a short "title" and 2 to 6 "points" with results, arguments and figures (complete, concise sentences).\n- "decisions": decisions made by the group and every vote with its result (carried/rejected). Mere task assignments do NOT belong here but under "tasks". Empty list if none.\n- "open_points": unresolved questions and postponed topics. Empty list if none.\n- "tasks", "completed_tasks", "sensitive_data": see rules.\n\n%s\n\n%s\n\n%s'
TASKS_PROMPT = 'Extract all tasks that were agreed, promised or assigned to someone in the conversation at the end as JSON. No tasks: "tasks": []\n\n%s\n\n%s\n\nTranscript:\n%s'
CUSTOM_RULE_HEAD = 'Structure "topics" exactly into these sections, in this order and with exactly these titles:'
CUSTOM_RULE_TAIL = 'For each section all matching points from the conversation as complete, concise sentences. If nothing was said about a section: "points": []. Anything that fits no section goes afterwards as a further topic with its own title.'
FALLBACK_TOPIC = 'Meeting'
NO_ENTRY = 'No entries.'
TEMPLATE_RULES = {
    'DIENSTBESPRECHUNG': 'Template team meeting: structure "topics" by areas such as "Information", "Organisation and rota", "Dates", "Other business" (only areas that came up; suitable own titles allowed). Always state dates with the date or time.',
    'FALLBESPRECHUNG': 'Template case review: one topic per case discussed (client, patient, resident) with the title "Case: <name or initials as in the conversation>". Points, as far as discussed, in this order and with these beginnings: "Situation: …", "Assessment: …", "Agreed measures: …", "Next review: …". Professional and respectful wording, no speculation.',
    'UEBERGABE': 'Template handover: one topic per person (client, patient, resident) with the name as title. Points, as far as mentioned: "Condition: …", "Particulars: …", "Care/medication: …", "For the next shift: …". General information under the title "General". Short and unambiguous.',
    'VEREINSSITZUNG': 'Template association meeting: formal minutes. First topic "Opening and formalities" (welcome, quorum, approval of the agenda and of the last minutes), as far as mentioned. Every vote belongs in "decisions" in the format "<resolution> – Vote: X in favour, Y against, Z abstentions, carried." or "… carried unanimously." or "… rejected.". Numbers only if they were stated.',
    'GREMIENSITZUNG': 'Template works council meeting: formal minutes. First topic "Opening and formalities" (proper notice, attendance, quorum, approval of the agenda and of the last minutes), as far as mentioned. Then one topic per agenda item. Every resolution belongs in "decisions" in the format "<resolution> – Vote: X in favour, Y against, Z abstentions, carried." or "… carried unanimously." or "… rejected.". For measures requiring co-determination (e.g. hiring, transfer, dismissal, works agreement) state the body\'s decision: consent, refusal of consent with reason, or objections. Numbers and reasons only if they were stated.',
    'HILFEPLANGESPRAECH': 'Template care planning meeting (§ 36 SGB VIII): topics with these titles, as far as discussed: "Background and progress", "Views of those involved", "Goals", "Agreed support", "Responsibilities", "Next appointment". Goals concrete and verifiable, support with type and extent, responsibilities with name or office, the next appointment with date or time. Name the child or young person only by first name or initials as in the conversation. Professional and respectful wording, no speculation.',
    'TEAMSITZUNG': 'Template team meeting: one topic per item discussed, in chronological order, with a short factual title. Agreements that apply to everyone belong in "decisions". Always state dates with date or time.',
    'ELTERNGESPRAECH': 'Template parent meeting: topics with these titles, as far as discussed: "Occasion", "Staff perspective", "Parents\' perspective", "Agreements", "Next appointment". Report perspectives separately and neutrally. Every agreement also in "decisions". Respectful wording, no judgement of parents or child.',
    'TELEFONAT': 'Template phone call/call note: conversation between two people. Topics with these titles, as far as discussed: "Reason for the call", "Points discussed", "Agreements", "Call-back and next steps". For every statement and commitment state clearly which of the two people makes it. Take over phone numbers, dates and deadlines exactly as stated.',
    'SUPERVISION': 'Template supervision: one topic per case or concern with the title "Case: <initials>" or "Concern: <short title>". Points, as far as discussed: "Question: …", "Insights: …", "Next steps: …". Never full names of clients, patients or residents, only initials (e.g. "Ms M."). Personal matters within the team only in substance and without judgement.',
}
MARKED_RULE = "Marked as important by the user during the recording: lines %s. Their content must appear in the minutes, without inventing anything."

TEMPLATE_LABELS = {
    'ALLGEMEIN': 'General',
    'DIENSTBESPRECHUNG': 'Team meeting',
    'FALLBESPRECHUNG': 'Case review',
    'UEBERGABE': 'Handover',
    'VEREINSSITZUNG': 'Association meeting',
    'GREMIENSITZUNG': 'Works council meeting',
    'HILFEPLANGESPRAECH': 'Care planning meeting',
    'TEAMSITZUNG': 'Team meeting',
    'ELTERNGESPRAECH': 'Parent meeting',
    'SUPERVISION': 'Supervision',
    'TELEFONAT': 'Phone call',
}


def extra_rules(has_agenda: bool, has_open_tasks: bool, template: str = "ALLGEMEIN") -> str:
    out = TASK_RULES
    rule = TEMPLATE_RULES.get(template)
    if rule:
        out += "\n" + rule
    if has_agenda:
        out += "\n" + AGENDA_RULE
    out += "\n" + (FOLLOWUP_RULE if has_open_tasks else '"completed_tasks": always an empty list.')
    out += "\n" + CITE_RULE
    return out


def custom_rule(t: CustomTemplate) -> str | None:
    secs = t.used_sections
    if not secs:
        return None
    out = f'Template "{clean_title(t.name)}": {CUSTOM_RULE_HEAD}'
    for i, sec in enumerate(secs):
        out += f'\n{i + 1}. "{sec.title}"'
        if sec.hint:
            out += f": {sec.hint}"
    return out + "\n" + CUSTOM_RULE_TAIL


# ---------------------------------------------------------------- Grammatik und Antwort

KEYS = [("zusammenfassung", "summary"), ("themen", "topics"), ("titel", "title"), ("punkte", "points"),
        ("beschluesse", "decisions"), ("offene_punkte", "open_points"), ("aufgaben", "tasks"), ("aufgabe", "task"),
        ("verantwortlich", "owner"), ("frist", "due"), ("erledigte_aufgaben", "completed_tasks"),
        ("sensible_daten", "sensitive_data")]


def english_keys(grammar: str) -> str:
    for de, en in KEYS:
        grammar = grammar.replace(f'\\"{de}\\"', f'\\"{en}\\"')
    return grammar


SUMMARY_GRAMMAR = english_keys(g.SUMMARY_GRAMMAR)
TASKS_GRAMMAR = english_keys(g.TASKS_GRAMMAR)

_OPEN_WORDS = {"open", "unknown", "unclear", "none", "n/a", "na", "-", "tbd", "tba", "not specified", "not stated",
               "unassigned", "nobody", "no one"}
_EN_PLACEHOLDER = re.compile(r"\s*\[(?:line number|line no\.?|line|no\.?|number|source)]", re.I)


def to_german_keys(raw: str) -> str:
    """Englische Antwort in die deutschen Schlüssel übersetzen, dann wie im Deutschen lesen."""
    o = g._json_object(_EN_PLACEHOLDER.sub("", raw))
    back = {en: de for de, en in KEYS}

    def conv(v):
        if isinstance(v, dict):
            return {back.get(k, k): conv(x) for k, x in v.items()}
        if isinstance(v, list):
            return [conv(x) for x in v]
        return v

    out = conv(o)
    for t in out.get("aufgaben") or []:
        if isinstance(t, dict):
            for k in ("verantwortlich", "frist"):
                if str(t.get(k) or "").strip().lower().rstrip(".") in _OPEN_WORDS:
                    t[k] = "offen"
    return json.dumps(out, ensure_ascii=False)


def parse_summary(raw: str, n: int = 10 ** 9) -> Summary:
    return g.parse_summary(to_german_keys(raw), n)


def parse_tasks(raw: str, n: int = 10 ** 9) -> list[TaskItem]:
    return g.parse_tasks(to_german_keys(raw), n)


# ---------------------------------------------------------------- Sprache erkennen (wie LanguageDetect)

_DE_WORDS = {"und", "der", "die", "das", "ist", "nicht", "ich", "wir", "sie", "es", "ein", "eine", "zu", "mit", "auf",
             "für", "den", "dem", "von", "auch", "noch", "dann", "bitte", "ja", "gut", "haben", "habe", "wird", "sind",
             "bis", "aber", "oder", "wie", "dass", "schon", "mal", "jetzt", "hier", "uns", "im", "zum", "zur"}
_EN_WORDS = {"and", "the", "is", "not", "we", "you", "it", "a", "to", "with", "on", "for", "of", "then",
             "please", "yes", "good", "have", "will", "are", "by", "but", "or", "how", "what", "that", "this", "just",
             "now", "here", "us", "at", "be", "can", "i'll", "we'll", "let's", "our", "thanks", "they", "should"}


def detect(text: str) -> str | None:
    """'de', 'en' oder None (zu kurz/unklar); gleiche Regeln wie LanguageDetect der App."""
    words = re.findall(r"[^\W\d_']+(?:'[^\W\d_]+)?", text.replace("’", "'").lower())
    if len(words) < 8:
        return None
    de = sum(1 for w in words if w in _DE_WORDS)
    en = sum(1 for w in words if w in _EN_WORDS)
    if de + en < 4:
        return None
    if en >= 2 * de + 2:
        return "en"
    if de >= 2 * en + 2:
        return "de"
    return None


# ---------------------------------------------------------------- Fristen (wie EnglishRules.parseDate)

_WEEKDAYS = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
_MONTHS = ["january", "february", "march", "april", "may", "june", "july", "august", "september", "october",
           "november", "december"]
_MONTH_NUM = {m: i + 1 for i, m in enumerate(_MONTHS)}
_MONTH_NUM.update({"jan": 1, "feb": 2, "mar": 3, "apr": 4, "jun": 6, "jul": 7, "aug": 8, "sep": 9, "sept": 9,
                   "oct": 10, "nov": 11, "dec": 12})
_MONTH_RX = "|".join(sorted(_MONTH_NUM, key=len, reverse=True))
_NUMBERS = {"one": 1, "two": 2, "three": 3, "four": 4, "five": 5, "six": 6, "seven": 7, "eight": 8, "nine": 9,
            "ten": 10, "a": 1, "an": 1}
_ORDINALS = {"first": 1, "second": 2, "third": 3, "fourth": 4, "fifth": 5, "sixth": 6, "seventh": 7, "eighth": 8,
             "ninth": 9, "tenth": 10, "eleventh": 11, "twelfth": 12, "thirteenth": 13, "fourteenth": 14,
             "fifteenth": 15, "sixteenth": 16, "seventeenth": 17, "eighteenth": 18, "nineteenth": 19,
             "twentieth": 20, "thirtieth": 30}


def _ordinals_to_digits(t: str) -> str:
    for w, n in sorted(_ORDINALS.items(), key=lambda x: -len(x[0])):
        t = re.sub(rf"\b{w}\b", str(n), t)
    t = re.sub(r"\btwenty[- ](\d)\b", lambda m: str(20 + int(m.group(1))), t)
    t = re.sub(r"\bthirty[- ]1\b", "31", t)
    return re.sub(r"\b(\d{1,2})(?:st|nd|rd|th)\b", r"\1", t)


def _year_for(month: int, day: int, meeting: date) -> int:
    try:
        c = date(meeting.year, month, day)
    except ValueError:
        return meeting.year
    return meeting.year + 1 if c < meeting - timedelta(days=14) else meeting.year


def _safe(y: int, m: int, d: int) -> date | None:
    try:
        return date(y, m, d)
    except ValueError:
        return None


def _last_day(d: date) -> date:
    return d.replace(day=calendar.monthrange(d.year, d.month)[1])


def _next(d: date, wd: int) -> date:
    return d + timedelta(days=(wd - d.weekday() - 1) % 7 + 1)


def _next_or_same(d: date, wd: int) -> date:
    return d + timedelta(days=(wd - d.weekday()) % 7)


def parse_date(raw: str, d: date) -> date | None:
    t = re.sub(r"\s+", " ", re.sub(r"[,;]", " ", _ordinals_to_digits(raw.lower()))).strip()
    if not t or t in ("offen", "open"):
        return None
    m = re.search(r"(\d{4})-(\d{1,2})-(\d{1,2})", t)
    if m:
        return _safe(int(m.group(1)), int(m.group(2)), int(m.group(3)))
    m = re.search(rf"\b(\d{{1,2}})\s+(?:of\s+)?({_MONTH_RX})\b(?:\s+(\d{{4}}))?", t)
    if m:
        day, mon = int(m.group(1)), _MONTH_NUM[m.group(2)]
        return _safe(int(m.group(3)) if m.group(3) else _year_for(mon, day, d), mon, day)
    m = re.search(rf"\b({_MONTH_RX})\s+(?:the\s+)?(\d{{1,2}})\b(?:\s+(\d{{4}}))?", t)
    if m:
        day, mon = int(m.group(2)), _MONTH_NUM[m.group(1)]
        return _safe(int(m.group(3)) if m.group(3) else _year_for(mon, day, d), mon, day)
    m = re.search(rf"\b(end|beginning|start|middle|mid|early|late)(?:\s+of)?\s+({_MONTH_RX})\b", t)
    if m:
        mon = _MONTH_NUM[m.group(2)]
        first = date(_year_for(mon, 28, d), mon, 1)
        if m.group(1) in ("end", "late"):
            return _last_day(first)
        return first.replace(day=15) if m.group(1) in ("middle", "mid") else first
    if re.search(r"\b(today|tonight)\b", t):
        return d
    if "day after tomorrow" in t:
        return d + timedelta(days=2)
    if re.search(r"\btomorrow\b", t):
        return d + timedelta(days=1)
    if re.search(r"end of (?:the |this )?month", t):
        return _last_day(d)
    if "end of next month" in t:
        return _last_day((d.replace(day=1) + timedelta(days=32)).replace(day=1))
    if "end of next week" in t:
        return _next_or_same(d, 4) + timedelta(weeks=1)
    if re.search(r"end of (?:the |this )?week|\bthis week\b", t):
        return _next_or_same(d, 4)
    if re.search(r"end of (?:the |this )?year", t):
        return date(d.year, 12, 31)
    m = re.search(r"\bin (\w+) (day|days|week|weeks|month|months)\b", t)
    if m:
        n = int(m.group(1)) if m.group(1).isdigit() else _NUMBERS.get(m.group(1))
        if n is not None:
            if m.group(2).startswith("day"):
                return d + timedelta(days=n)
            if m.group(2).startswith("week"):
                return d + timedelta(weeks=n)
            mon = d.month - 1 + n
            y, mon = d.year + mon // 12, mon % 12 + 1
            return d.replace(year=y, month=mon, day=min(d.day, calendar.monthrange(y, mon)[1]))
    for wd, name in enumerate(_WEEKDAYS):
        if re.search(rf"\b{name}\b", t):
            r = _next(d, wd)
            if re.search(r"next week|week after next", t) and r < _next(d, 0):
                r += timedelta(weeks=1)
            return r
    if re.search(r"^(by )?next week$", t):
        return _next(d, 0)
    return None


def fmt(d: date) -> str:
    """„Fri, 27 Nov 2026“ wie in der App."""
    return f"{_WEEKDAYS[d.weekday()][:3].capitalize()}, {d.day} {_MONTHS[d.month - 1][:3].capitalize()} {d.year}"


def resolve_date(raw: str, meeting: date) -> str:
    d = parse_date(raw, meeting)
    return fmt(d) if d else (raw.strip() or "offen")


_DAYS_RX = "|".join(_WEEKDAYS)
_MONTHS_RX = "|".join(_MONTHS)
DEADLINE = re.compile(
    rf"\b(?:by|until|till|no later than|before)\s+((?:the\s+)?(?:end of (?:the |this |next )?(?:week|month|year|{_MONTHS_RX})"
    rf"|next (?:week|meeting|session|month)|(?:the\s+)?(?:next|following) (?:meeting|session)|our next meeting|tomorrow"
    rf"|today|tonight|(?:next |this )?(?:{_DAYS_RX})|(?:the\s+)?\d{{1,2}}(?:st|nd|rd|th)?(?:\s+of)?\s+(?:{_MONTHS_RX})"
    rf"|(?:{_MONTHS_RX})\s+(?:the\s+)?\d{{1,2}}(?:st|nd|rd|th)?|(?:early|mid|late|the middle of|the beginning of)\s+(?:{_MONTHS_RX})"
    rf"|(?:{_MONTHS_RX})))\b", re.I)


def deadline_from(text: str) -> str | None:
    found = list(dict.fromkeys(m.group(1).strip().lower() for m in DEADLINE.finditer(text)))
    return found[0] if len(found) == 1 else None


# ---------------------------------------------------------------- Verantwortliche (wie EnglishRules, vereinfacht)

_TITLE = r"(?:Mr|Mrs|Ms|Miss|Dr|Mister)\.?"
_NAME = r"[A-Z][^\W\d_]{1,30}(?:['-][A-Za-z]+)?"
_ADDRESS = re.compile(rf"\b({_TITLE})\s+(?:Dr\.?\s+)?({_NAME})")
_SECOND = re.compile(r"^\s*,?\s*(?:could|can|would|will|please|do|are|have|what|how)\b", re.I)
_FIRST_VOC = re.compile(rf"^\W*(?:(?:okay|ok|so|right|then|and|good|great|thanks|well),?\s+)*({_NAME}),\s+(?:could|can|would|will|please|you)\b", re.I)
_NOT_NAME = {"Okay", "Ok", "Yes", "No", "Thanks", "Thank", "Right", "Good", "Great", "So", "Well", "Then", "And", "But",
             "Also", "Now", "Please", "Hello", "Hi", "Morning", "Sure", "Fine", "Perfect", "Agreed", "Everyone", "All", "Team",
             "Next", "First", "Finally", "Item", "Point", "Sorry", "Excellent", "Alright", "I", "We"}
_SELF = re.compile(r"\b(?:i'll|i will|i'm going to|i am going to|i can do|i'll take|leave it with me|i'll handle)\b", re.I)
_REQUEST = re.compile(r"\b(?:can|could|would|will) you\b|(?:^|,\s*)please\b", re.I)
GENERIC = re.compile(r"^(Person \d+|Speaker \d+|offen|open|unclear|unknown|nobody|no one|everyone|all|the team|team|i|you|we|he|she|they|-|n/?a|)$", re.I)


def formal(title: str, name: str) -> str:
    t = {"mister": "Mr", "mr": "Mr", "mrs": "Mrs", "miss": "Miss", "dr": "Dr"}.get(title.rstrip(".").lower(), "Ms")
    return f"{t} {name}"


def vocative(sentence: str) -> str | None:
    for m in _ADDRESS.finditer(sentence):
        after = sentence[m.end():]
        if not after or after[0] in ",?!" or _SECOND.search(after):
            return formal(m.group(1), m.group(2))
    m = _FIRST_VOC.search(sentence)
    if m and m.group(1) not in _NOT_NAME:
        return m.group(1)
    return None


_THANKS = re.compile(rf"^\W*(?i:thanks|thank you|cheers|great|perfect)\s*,?\s+((?:{_TITLE}\s+)?{_NAME})\s*[.!,]")


def speaker_names(segments: list[Segment]) -> dict[int, str]:
    """Sprecher aus der Anrede benennen (wie EnglishRules.speakerNames): „Mr Wagner, could you …?“ → die nächste
    andere Stimme, „Thank you, Mr Shaw.“ am Anfang → die vorige. Wer den Namen selbst ausspricht, ist es nicht;
    doppelt vergebene Namen fallen weg."""
    votes: dict[int, dict[str, int]] = {}

    def vote(spk: int, name: str) -> None:
        d = votes.setdefault(spk, {})
        d[name] = d.get(name, 0) + 1

    for i, s in enumerate(segments):
        m = _THANKS.search(s.text)
        if m:
            a = _ADDRESS.search(m.group(1))
            name = formal(a.group(1), a.group(2)) if a else m.group(1)
            prev = next((g for g in reversed(segments[:i]) if g.speaker_id != s.speaker_id), None)
            if prev is not None and name.split(" ")[-1] not in _NOT_NAME:
                vote(prev.speaker_id, name)
        for sen in sentences(s.text):
            name = vocative(sen)
            if name is None:
                continue
            nxt = next((g for g in segments[i + 1:] if g.speaker_id != s.speaker_id), None)
            if nxt is not None:
                vote(nxt.speaker_id, name)
    best = {spk: max(d.items(), key=lambda kv: kv[1])[0] for spk, d in votes.items()}
    out = {}
    for spk, name in best.items():
        if list(best.values()).count(name) != 1:
            continue
        if any(g.speaker_id == spk and (vocative(g.text) or "").lower() == name.lower() for g in segments):
            continue
        out[spk] = name
    return out


def resolve_owner(owner: str, ref: int, segments: list[Segment], name_of) -> str:
    if not GENERIC.match(owner.strip()):
        return owner
    if not (0 <= ref < len(segments)):
        return owner
    seg = segments[ref]
    text = seg.text.replace("’", "'")
    v = vocative(text)
    if v and v.lower() != name_of(seg.speaker_id).lower():
        return v
    s, r = _SELF.search(text), _REQUEST.search(text)
    if s and (not r or s.start() < r.start()):
        return name_of(seg.speaker_id)
    if r:
        for i in (ref + 1, ref - 1):
            if 0 <= i < len(segments) and segments[i].speaker_id != seg.speaker_id:
                return name_of(segments[i].speaker_id)
    return owner


# ---------------------------------------------------------------- Ablauf (wie EnglishProtocol.generate, ohne Fachregeln)

# ---------------------------------------------------------------- verhörte Namen, sensible Daten (wie EnglishRules)

_TITLED = re.compile(rf"\b({_TITLE})\s+({_NAME})(?:\s+({_NAME}))?")
_TITLE_WORDS = {"mr", "mrs", "ms", "miss", "dr", "mister"}


def _lev(a: str, b: str) -> int:
    d = list(range(len(b) + 1))
    for i in range(1, len(a) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(b) + 1):
            cur = d[j]
            d[j] = min(d[j] + 1, d[j - 1] + 1, prev + (a[i - 1] != b[j - 1]))
            prev = cur
    return d[len(b)]


def sound(w: str) -> str:
    """Grobe englische Lautform: "Shore" und "Shaw", "Smyth" und "Smith" klingen gleich."""
    w = re.sub(r"(?<=.)e$", "", w.lower())
    w = re.sub(r"(?<=.)er$", "a", w)
    w = re.sub(r"aw|ore|or|our|au|oor|oa", "o", w)
    w = w.replace("ck", "k").replace("ph", "f").replace("y", "i")
    return re.sub(r"(.)\1", r"\1", w)


def same_name(heard: str, name: str) -> bool:
    a, b = heard.lower(), name.lower()
    if a == b:
        return True
    if a[0] != b[0]:   # Anlaut verhört ("Ms Becker" als "Ms Specker"): Rest gleich
        return len(b) >= 5 and 0 <= len(a) - len(b) <= 1 and a.endswith(b[1:])
    if sound(a) == sound(b):
        return True
    d, m = _lev(a, b), min(len(a), len(b))
    return (d == 1 and m >= 4) or (d == 2 and m >= 5 and a[-1] == b[-1])


def snap_names(text: str, terms: list[str]) -> str:
    """Verhörte Namen nach Anrede ("Mr Wacker") an Teilnehmerliste/Wörterbuch angleichen ("Mr Walker")."""
    names = list(dict.fromkeys(w.strip(",.;") for t in terms for w in t.split()))
    names = [w for w in names if len(w) >= 3 and w[0].isupper() and w.lower() not in _TITLE_WORDS]
    if not names:
        return text
    exact = {w.lower() for w in names}

    def best(heard: str) -> str | None:
        hits = [w for w in names if same_name(heard, w)]
        return hits[0] if len(hits) == 1 else None

    def repl(m: re.Match) -> str:
        title, first, second = m.group(1), m.group(2), m.group(3) or ""
        if first.lower() in exact:
            return m.group(0)
        joined = best(first + second.lower()) if second and second.lower() not in exact else None
        if joined:
            return f"{title} {joined}"
        b = best(first)
        return f"{title} {b}" + (f" {second}" if second else "") if b else m.group(0)
    return _TITLED.sub(repl, text)


_SPELLED_MS = re.compile(r"\b(?:M\.?\s?S\.?|MS|Miz)(?=\s+[A-Z][^\W\d_])")
_SPELLED_MR = re.compile(r"\bM\.?\s?R\.?(?=\s+[A-Z][^\W\d_])")


def normalize_titles(text: str) -> str:
    """Die Spracherkennung buchstabiert die Anrede mitunter ("M S Carter"): als "Ms"/"Mr" schreiben."""
    return _SPELLED_MR.sub("Mr", _SPELLED_MS.sub("Ms", text))


_NUM_WORDS = ("one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|"
              "seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred")
_STREET_TYPES = "Road|Street|Lane|Avenue|Close|Way|Drive|Place|Court|Crescent|Gardens|Terrace|Square|Grove|Row|Walk|Rd|St|Ave"
_STREET = re.compile(rf"\b((?:\d{{1,4}}[a-z]?|(?i:{_NUM_WORDS})(?:[ -](?i:one|two|three|four|five|six|seven|eight|nine))?)"
                     rf"\s+(?:[A-Z][^\W\d_'-]*(?:['-][A-Za-z]+)?\s+){{1,2}}(?:{_STREET_TYPES}|(?i:road|street|avenue|lane|crescent|terrace)))\b")
_DIGIT = r"(?:zero|oh|nought|one|two|three|four|five|six|seven|eight|nine|double|triple|\d)"
_PHONE = re.compile(rf"\b(?:number|phone|telephone|mobile|landline|reach (?:her|him|them|me) on|reachable (?:on|at))"
                    rf"\s+(?:is\s+)?((?:{_DIGIT}\b[\s,/-]*){{6,}})", re.I)
_CARE = re.compile(rf"\broom\s+(?:\d+|{_NUM_WORDS})\b|\b(?:fever|temperature|fall|fell|care level|GP|doctor|medication|"
                   r"diagnos\w*|hospital|blood pressure|fluids|wound|dementia|diabetes|unsteady|walking frame|client|patient|resident)\b", re.I)
_ASSIGN = re.compile(rf"(?:^|[,:;]\s*|\b(?i:and|so|then)\s+)((?:{_TITLE}\s+)?{_NAME})\s+(?i:will|is going to|takes care of|agreed to|is to)\s")
_THANKS = re.compile(rf"^\W*(?i:thanks|thank you|cheers|great|perfect)\s*,?\s+((?:{_TITLE}\s+)?{_NAME})\s*[.!,]")


def sentences(text: str) -> list[str]:
    return re.split(r"(?<=[.?!])\s+", text.replace("’", "'"))


def addresses_and_phones(segments: list[Segment]) -> list[str]:
    out = []
    for seg in segments:
        out += [m.group(0).strip() for m in _STREET.finditer(seg.text)]
        out += [m.group(1).strip().rstrip(", ") for m in _PHONE.finditer(seg.text)]
    return g._distinct_ci(out)


def staff_names(segments: list[Segment]) -> set[str]:
    found = []
    for seg in segments:
        for s in sentences(seg.text):
            found += [m.group(1) for m in _ASSIGN.finditer(s)] + [m.group(1) for m in _THANKS.finditer(s)]
            v = vocative(s)
            if v:
                found.append(v)
    return {w for n in found for w in n.lower().split() if len(w) >= 3 and w not in _TITLE_WORDS}


def clients(segments: list[Segment], staff: set[str], all_titled: bool) -> list[str]:
    """Personen, über die gesprochen wird (Anrede in Satz mit Adresse/Pflegebezug; Fall/Übergabe: jede Anrede)."""
    out = []
    for seg in segments:
        for s in sentences(seg.text):
            if all_titled or _STREET.search(s) or _CARE.search(s):
                out += [formal(m.group(1), m.group(2)) for m in _ADDRESS.finditer(s)]
    return g._distinct_ci([c for c in out if c.split(" ", 1)[-1].lower() not in staff])


def generate(gen, title: str, date_millis: int, segments: list[Segment], speakers: list[Speaker],
             want_summary: bool, agenda: list[str], open_tasks: list, template: str, vocabulary: list[str],
             custom: CustomTemplate | None, progress, highlights: list[float] | None = None,
             notes: list | None = None, note_rule: str | None = None) -> "g.Result":
    names = {s.id: s.name for s in speakers}
    segments = [Segment(s.speaker_id, s.start, s.end, snap_names(normalize_titles(s.text), vocabulary)) for s in segments]

    def name_of(i: int) -> str:
        return names.get(i, f"Person {i + 1}")

    lines = [f"[{i}] {name_of(s.speaker_id)}: {s.text}" for i, s in enumerate(segments)]
    marked = highlighted_segments(segments, highlights or [])
    participants = list(dict.fromkeys(name_of(s.speaker_id) for s in segments))
    dt = datetime.fromtimestamp(date_millis / 1000)
    date_text = f"{_WEEKDAYS[dt.weekday()].capitalize()}, {dt.day} {_MONTHS[dt.month - 1].capitalize()} {dt.year}"
    tpl = template_of(template)
    sections = custom.used_sections if custom is not None else []
    header = f"Meeting: {title}\nDate: {date_text}\nParticipants: {', '.join(participants)}"
    if custom is not None:
        header += f"\nType: {clean_title(custom.name)}"
    elif tpl.name != "ALLGEMEIN":
        header += f"\nType: {TEMPLATE_LABELS.get(tpl.name, tpl.label)}"
    if vocabulary:
        header += "\nCorrect spelling of names and terms: " + ", ".join(vocabulary[:60])
    if agenda:
        header += "\nAgenda:\n" + "".join(f"Item {i + 1}: {t}\n" for i, t in enumerate(agenda))
    if open_tasks:
        header += "\nOpen tasks from earlier meetings:\n" + "".join(f"{t.key}: {t.text} ({t.owner})\n" for t in open_tasks)
    # Während der Aufnahme markierte Stellen und Notizen/Fotos (hinter dem vorberechneten Anfang)
    if marked:
        header += "\n" + MARKED_RULE % ", ".join(f"[{i}]" for i in sorted(marked))
    block = context.prompt_block(notes or [], segments, "en")
    if block:
        header += "\n" + block
    header = header.rstrip()
    rules = [r for r in (custom_rule(custom) if custom is not None else None, note_rule) if r]
    head = g.template_head("\n\n".join(rules) or None, header)

    model = gen.model
    ctx = model.context_size
    from .notiz import MAX_TOKENS as NOTE_MAX
    summary_max, notes_max, tasks_max = min(NOTE_MAX if note_rule else 2600, ctx // 3), min(1000, ctx // 5), min(1400, ctx // 4)
    budget = max(1500, ctx - (summary_max + 900 + model.count_tokens(head)))
    chunks = gen.chunk(lines, budget)
    steps = (len(chunks) if len(chunks) > 1 and want_summary else 0) + (1 if want_summary else len(chunks))
    state = {"step": 0}

    def prog(text: str, inner: float = 0.0) -> bool:
        return progress(min(1.0, max(0.0, (state["step"] + inner) / steps)), text)

    def inner(label: str):
        return lambda f: prog(label, f)

    if custom is None:
        extras = extra_rules(bool(agenda), bool(open_tasks), tpl.name)
    else:
        extras = extra_rules(bool(agenda) and not sections, bool(open_tasks), "ALLGEMEIN")
    if sections and note_rule:
        from .notiz import limit_grammar
        s_grammar = english_keys(limit_grammar(g.sections_grammar(sections)))
    else:
        s_grammar = english_keys(g.sections_grammar(sections)) if sections else SUMMARY_GRAMMAR
    t_grammar = TASKS_GRAMMAR
    if gen.compact_json:
        s_grammar, t_grammar = g.compact(s_grammar), g.compact(t_grammar)
    if not gen.tasks_on:
        s_grammar = g.without_tasks(s_grammar)
    raws: list[str] = []
    if want_summary:
        if len(chunks) == 1:
            material = "Transcript:\n" + chunks[0]
        else:
            notes = []
            for i, c in enumerate(chunks):
                label = f"Fasse Abschnitt {i + 1} von {len(chunks)} zusammen …"
                if not prog(label):
                    raise g.Cancelled()
                n = model.complete(SYSTEM, NOTES_PROMPT % (header, i + 1, len(chunks), c), notes_max, 0.2, None, inner(label))
                state["step"] += 1
                notes.append(f"Notes on part {i + 1}:\n{n}")
            material = "\n\n".join(notes)
        label = "Schreibe Protokoll und Aufgaben …"
        if not prog(label):
            raise g.Cancelled()
        fitted = material
        for _ in range(12):
            if model.count_tokens(SYSTEM) + model.count_tokens(SUMMARY_PROMPT % (extras, head, fitted)) + summary_max + 64 <= ctx:
                break
            fitted = g.shorten_evenly(fitted, 0.8)
        raws.append(model.complete(SYSTEM, SUMMARY_PROMPT % (extras, head, fitted), summary_max, 0.2, s_grammar, inner(label)))
        state["step"] += 1
    else:
        for i, c in enumerate(chunks):
            label = f"Ermittle Aufgaben ({i + 1}/{len(chunks)}) …" if len(chunks) > 1 else "Ermittle Aufgaben …"
            if not prog(label):
                raise g.Cancelled()
            raws.append(model.complete(SYSTEM, TASKS_PROMPT % (extras, header, c), tasks_max, 0.0, t_grammar, inner(label)))
            state["step"] += 1

    def safe_tasks(r: str) -> list[TaskItem]:
        try:
            return parse_tasks(r, len(segments))
        except Exception:  # noqa: BLE001
            return []

    if want_summary and gen.tasks_on and not any(safe_tasks(r) for r in raws):
        for c in chunks:
            if not progress(0.97, "Prüfe Aufgaben …"):
                raise g.Cancelled()
            raws.append(model.complete(SYSTEM, TASKS_PROMPT % (extras, header, c), tasks_max, 0.0, t_grammar, None))

    meeting_date = dt.date()
    n = len(segments)
    summary = Summary()
    if want_summary:
        try:
            summary = parse_summary(raws[0], n)
        except Exception:  # noqa: BLE001
            summary = Summary()
        if sections:
            summary = g.align_sections(summary, sections, NO_ENTRY)
    tasks = []
    for r in (raws if gen.tasks_on else []):
        for t in safe_tasks(r):
            if t.ref < 0:
                t.ref = g.locate_ref(t.text, segments)
            ctx_text = segments[t.ref].text if 0 <= t.ref < n else ""
            if t.due == "offen" and ctx_text:
                t.due = deadline_from(ctx_text) or "offen"
            t.due = resolve_date(t.due, meeting_date)
            t.owner = resolve_owner(t.owner, t.ref, segments, name_of)
            tasks.append(t)
    done_keys: dict[str, int] = {}
    for r in raws:
        try:
            for k, ref in g.parse_completed(to_german_keys(r), n):
                done_keys.setdefault(k, ref)
        except Exception:  # noqa: BLE001
            pass
    completed = [t for t in open_tasks if t.key in done_keys]
    sens = []
    for r in raws:
        try:
            sens += g.parse_sensitive(to_german_keys(r), participants)
        except Exception:  # noqa: BLE001
            pass
    staff = staff_names(segments) | {w for p in participants for w in p.lower().split() if len(w) >= 3}
    sens += addresses_and_phones(segments) + clients(segments, staff, tpl.name in ("FALLBESPRECHUNG", "UEBERGABE"))
    def staff_only(x: str) -> bool:
        ws = [w for w in x.lower().split() if len(w) >= 3]
        return bool(ws) and all(w in staff or w in _TITLE_WORDS for w in ws)
    sens = [x for x in sens if not staff_only(x)]
    if vocabulary:
        sens = [snap_names(x, vocabulary) for x in sens]
    sens = g._distinct_ci(sens)
    # "Kruger" neben "Mr Kruger": nur die längere Angabe
    sens = [x for x in sens if not any(u != x and len(u) > len(x) and re.search(rf"(?<![^\W\d_]){re.escape(x.lower())}(?![^\W\d_])", u.lower()) for u in sens)]
    final_tasks = g.dedupe(tasks)
    if want_summary:
        summary = context.ensure_highlights(summary, segments, marked, final_tasks, "en")
    progress(1.0, "Fertig")
    return g.Result(summary, final_tasks, completed, {t.task_id: done_keys.get(t.key, -1) for t in completed},
                    g._distinct_ci(sens))


# ---------------------------------------------------------------- Export- und Oberflächentexte

# Protokollkopf bei Online-Besprechungen (export.build_blocks, Einstellung „Hinweis zur Einwilligung“)
CONSENT_NOTE = "Online-Besprechung, mit Einwilligung aller Teilnehmenden aufgezeichnet."

TEXTS = {
    "Besprechung": "Meeting", "Datum": "Date", "Dauer": "Duration", "Teilnehmende": "Participants",
    "Tagesordnung": "Agenda", "Aufgaben": "Tasks", "Keine Aufgaben erfasst.": "No tasks recorded.",
    "Nr.": "No.", "Aufgabe": "Task", "Verantwortlich": "Owner", "Frist": "Due", "Erledigt": "Done",
    "erledigt": "done", "offen": "open", "Stand": "Status",
    "Stand offener Aufgaben aus früheren Besprechungen": "Status of open tasks from earlier meetings",
    "Zusammenfassung": "Summary", "Noch keine Zusammenfassung vorhanden.": "No summary yet.",
    "Besprochene Themen": "Topics discussed", "Keine": "None", "Thema": "Topic", "Beschlüsse": "Decisions",
    "Offene Punkte": "Open points", "Notizen und Fotos": "Notes and photos", "Wortlaut": "Verbatim", "Kein Transkript vorhanden.": "No transcript available.",
    "Ort, Datum": "Place, date", "Einrichtung": "Organisation", "Uhrzeit": "Time", "Ort": "Place",
    "Ergebnisprotokoll": "Summary minutes", "Wortprotokoll": "Verbatim minutes",
    "Protokoll der Dienstbesprechung": "Minutes of the team meeting",
    "Protokoll der Fallbesprechung": "Minutes of the case review", "Übergabeprotokoll": "Handover minutes",
    "Sitzungsprotokoll": "Minutes of the meeting", "Sitzungsniederschrift": "Minutes of the session",
    "Protokollführung": "Minute-taker", "Leitung": "Chair", "Fallverantwortliche Fachkraft": "Responsible case worker",
    "Übergebende Fachkraft": "Handing-over staff member", "Übernehmende Fachkraft": "Receiving staff member",
    "Hinweis": "Note", CONSENT_NOTE: "Online meeting recorded with the consent of all participants.",
    "Alle Anwesenden wurden über die Aufnahme informiert.": "All attendees were informed about the recording.",
    "Die Teilnehmenden wurden per Hinweis im Chat der Online-Besprechung über die Mitschrift informiert.":
        "Participants were informed about the recording by a notice in the online meeting chat.",
    "Der Hinweis auf die Mitschrift konnte im Chat der Online-Besprechung nicht gesendet werden. Die Teilnehmenden "
    "wurden dadurch nicht automatisch informiert.":
        "The notice about the recording could not be posted in the online meeting chat. Participants were therefore "
        "not informed automatically.",
    "Sitzungsleitung": "Chair of the meeting", "Vorsitz": "Chair", "Protokoll": "Minutes", "Seite {0} von {1}": "Page {0} of {1}",
    "Erstellt mit Protokoll KI (KI-gestützt, vor Weitergabe bitte prüfen).":
        "Created with Protokoll KI (AI-assisted, please check before passing on).",
}


def t(lang: str, de: str) -> str:
    """Text in der Besprechungssprache (Deutsch unverändert)."""
    return TEXTS.get(de, de) if lang == "en" else de
