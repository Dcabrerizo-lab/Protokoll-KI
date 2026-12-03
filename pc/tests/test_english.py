"""Englische Besprechungen: Prompts wortgleich mit der App (EnglishProtocol.kt), Ablauf, Fristen, Export."""
import re
from datetime import date
from pathlib import Path

import test_parity as tp

from pkpc import english as e
from pkpc import export
from pkpc.generator import OpenTask, ProtocolGenerator
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic

KT_EN = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/engine/EnglishProtocol.kt").read_text("utf-8")


def _const(name: str) -> str:
    m = re.search(rf"val {name} =(.*?)(?=\n\s*(?:private |internal )?(?:const )?(?:val|fun) |\n\s*/\*\*|\n\s*//)", KT_EN, re.S)
    assert m, name
    return tp._expr(m.group(1))


def test_english_prompts_identical_to_app():
    for name in ["SYSTEM", "NOTES_PROMPT", "CITE_RULE", "TASK_RULES", "AGENDA_RULE", "FOLLOWUP_RULE", "SUMMARY_PROMPT",
                 "TASKS_PROMPT", "CUSTOM_RULE_HEAD", "CUSTOM_RULE_TAIL", "NO_ENTRY"]:
        assert getattr(e, name) == _const(name), name
    body = KT_EN.split("fun templateRule")[1].split("fun templateLabel")[0]
    rules = dict(re.findall(r"ProtocolTemplate\.(\w+) -> (\"\"\".*?\"\"\")", body, re.S))
    assert {k: tp._expr(v) for k, v in rules.items()} == e.TEMPLATE_RULES
    # gleiche Grammatik wie Deutsch, nur mit englischen Schlüsseln
    assert '\\"owner\\"' in e.SUMMARY_GRAMMAR and "verantwortlich" not in e.SUMMARY_GRAMMAR
    assert e.SUMMARY_GRAMMAR.count("::=") == tp._const("SUMMARY_GRAMMAR").count("::=")


class FakeModel:
    context_size = 16384

    def __init__(self, answer):
        self.answer = answer
        self.prompts, self.systems = [], []

    def count_tokens(self, text):
        return int(len(text) * 0.3) + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.prompts.append(user)
        self.systems.append(system)
        return self.answer(user, grammar)


SEGMENTS = [
    Segment(0, 0, 5, "Ms Becker, could you please get three quotes by Friday?"),
    Segment(1, 5, 8, "Yes, I'll do that. By the way, I've already finished the phone list."),
    Segment(0, 8, 12, "Good. We agreed that the move will take place in January."),
]
SPEAKERS = [Speaker(0, "Mr Walker"), Speaker(1, "Ms Becker")]
MONDAY = 1795431600000  # Montag, 23.11.2026


def test_english_generation_uses_english_prompt_and_resolves_fields():
    answer = ('{"summary": "Short.", "topics": [{"title": "Item 1: Move", "points": ["Quotes. [0]"]}], '
              '"decisions": ["Move in January. [2]"], "open_points": [], '
              '"tasks": [{"task": "Get three quotes [0]", "owner": "unknown", "due": "open"}], '
              '"completed_tasks": ["A1 [1]"], "sensitive_data": []}')
    model = FakeModel(lambda u, g: answer)
    r = ProtocolGenerator(model, language="en").generate(
        "Team", MONDAY, SEGMENTS, SPEAKERS, True, agenda=["Move"],
        open_tasks=[OpenTask("A1", "t1", "m0", "Create phone list", "Ms Becker")])
    p = model.prompts[0]
    assert "Item 1: Move" in p and "[2] Mr Walker: Good." in p and "A1: Create phone list (Ms Becker)" in p
    assert "Transkript" not in p and "Protokoll" not in model.systems[0]
    assert r.summary.overview == "Short."
    assert r.tasks[0].owner == "Ms Becker"
    assert r.tasks[0].due == "Fri, 27 Nov 2026"
    assert [t.task_id for t in r.completed] == ["t1"]


def test_german_generation_unchanged():
    model = FakeModel(lambda u, g: '{"aufgaben": [], "erledigte_aufgaben": [], "sensible_daten": []}')
    ProtocolGenerator(model).generate("T", MONDAY, SEGMENTS, SPEAKERS, False)
    model2 = FakeModel(lambda u, g: '{"aufgaben": [], "erledigte_aufgaben": [], "sensible_daten": []}')
    ProtocolGenerator(model2, language="de").generate("T", MONDAY, SEGMENTS, SPEAKERS, False)
    assert model.prompts == model2.prompts and "Transkript" in model.prompts[0]


def test_dates_and_detection():
    d = date(2026, 11, 23)
    assert e.resolve_date("by Friday", d) == "Fri, 27 Nov 2026"
    assert e.parse_date("15 January", d) == date(2027, 1, 15)
    assert e.parse_date("end of the month", d) == date(2026, 11, 30)
    assert e.parse_date("soon", d) is None
    assert e.detect("Good morning everyone, thanks for coming. Let's start with the first item and then we will look at the budget.") == "en"
    assert e.detect("Guten Morgen zusammen, wir fangen mit dem ersten Punkt an und dann schauen wir uns den Haushalt an.") == "de"
    assert e.detect("Okay.") is None


def _meeting(lang):
    return Meeting("m1", "Team meeting", MONDAY, duration_sec=725, segments=SEGMENTS, speakers=SPEAKERS,
                   summary=Summary("Short.", [Topic("Item 1: Move", ["Quotes"])], ["Move in January."], []),
                   tasks=[TaskItem("Get three quotes", "Ms Becker", "Fri, 27 Nov 2026"), TaskItem("Book room", "offen", "offen")],
                   language=lang)


def test_english_export_headings():
    md = export.render_markdown(export.build_blocks(_meeting("en")))
    for h in ["## Summary", "## Decisions", "## Tasks", "| No. | Task | Owner | Due | Done |", "| open |", "12 min"]:
        assert h in md, h
    for de in ["Zusammenfassung", "Verantwortlich", "Uhr", "Erstellt mit"]:
        assert de not in md, de
    md_de = export.render_markdown(export.build_blocks(_meeting("")))
    assert "## Zusammenfassung" in md_de and "| offen |" in md_de


def test_meeting_json_language_roundtrip():
    from pkpc.model import meeting_from_json, meeting_to_json
    assert meeting_from_json(meeting_to_json(_meeting("en"))).language == "en"
    assert "language" not in meeting_to_json(_meeting(""))


def test_misheard_names_and_sensitive_rules():
    from pkpc.model import Segment
    t = ["Mr Walker", "Ms Becker", "Mr Shaw", "Mr Patel", "Ms Smith", "Kruger"]
    assert e.snap_names("Thank you, Mr Wacker.", t) == "Thank you, Mr Walker."
    assert e.snap_names("Thank you, Mr Shore. Next", t) == "Thank you, Mr Shaw. Next"
    assert e.snap_names("And Mr Pat Hell will", t) == "And Mr Patel will"
    assert e.snap_names("discussing Mr Kruga from", t) == "discussing Mr Kruger from"
    assert e.snap_names("Mr Walker Jones and Walter", t) == "Mr Walker Jones and Walter"
    segs = [Segment(0, 0, 1, "Today we are discussing Mr Kruger from twelve Linden Road. Since his fall he has been unsteady."),
            Segment(1, 1, 2, "Her number is oh seven seven zero zero, nine zero zero one two three. She would like a visit."),
            Segment(0, 2, 3, "So we agree: Ms Smith will apply for the higher care level by the twentieth of December."),
            Segment(1, 3, 4, "And Mr Patel will organise the walking frame, ideally this week.")]
    found = e.addresses_and_phones(segs)
    assert "twelve Linden Road" in found
    assert any(x.startswith("oh seven seven") and x.endswith("three") for x in found)
    staff = e.staff_names(segs)
    assert {"smith", "patel"} <= staff
    assert e.clients(segs, staff, True) == ["Mr Kruger"]
    assert e.snap_names(e.normalize_titles("Hello M S Carter, M R Shaw and M S Specker"), ["Ms Becker"]) == \
        "Hello Ms Carter, Mr Shaw and Ms Becker"
    assert e.normalize_titles("John M Smith") == "John M Smith"
