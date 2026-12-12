"""Tests der portierten Logik (gleiche Fälle wie die Kotlin-Tests der App) und des Austauschformats."""
import json
import zipfile
from datetime import date

import numpy as np

from pkpc import audio, dates, export, generator as g, package, vocabulary as v
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic, meeting_from_json, meeting_to_json

MONDAY = date(2026, 11, 23)


def test_dates_like_app():
    p = lambda s: dates.parse(s, MONDAY)  # noqa: E731
    assert p("bis Freitag") == date(2026, 11, 27)
    assert p("nächste Woche Mittwoch") == date(2026, 12, 2)
    assert p("Ende Januar") == date(2027, 1, 31)
    assert p("15. Januar") == date(2027, 1, 15)
    assert p("04.12.") == date(2026, 12, 4)
    assert p("in zwei Wochen") == date(2026, 12, 7)
    assert p("morgen") == date(2026, 11, 24)
    assert p("Ende der Woche") == date(2026, 11, 27)
    assert dates.resolve("nächste Sitzung", MONDAY) == "nächste Sitzung"
    assert dates.resolve("Freitag", MONDAY) == "Fr., 27.11.2026"


def test_vocabulary_like_app():
    fix = lambda t, *terms: v.correct(t, list(terms))  # noqa: E731
    assert v.cologne_phonetic("Müller-Lüdenscheidt") == "65752682"
    assert v.cologne_phonetic("Meier") == v.cologne_phonetic("Mayer")
    assert fix("Frau Schmidt übernimmt das.", "Schmitt") == "Frau Schmitt übernimmt das."
    assert fix("Herr Maier ruft an.", "Meyer") == "Herr Meyer ruft an."
    assert fix("Wir sprechen mit Frau Kowaltschik.", "Kowalczyk") == "Wir sprechen mit Frau Kowalczyk."
    assert fix("Der Antrag nach sgb xi läuft.", "SGB XI") == "Der Antrag nach SGB XI läuft."
    assert fix("Die Pflegekase zahlt.", "Pflegekasse") == "Die Pflegekasse zahlt."
    assert fix("Schmidts Antrag, Schmidt!", "Schmitt") == "Schmitts Antrag, Schmitt!"
    assert fix("Herr Becker kommt.", "Schneider") == "Herr Becker kommt."
    assert fix("Das ist gut.", "Gut") == "Das ist gut."
    assert v.levenshtein("schmidt", "schmitt") == 1


def test_parsing_and_repair():
    raw = '{"zusammenfassung":"Kurz.","themen":[{"titel":"Umzug","punkte":["Vertrag unterschrieben. [1]"]}],' \
          '"beschluesse":["Ab März geteilt. [3]"],"offene_punkte":[],"aufgaben":[{"aufgabe":"Angebote einholen [2]",' \
          '"verantwortlich":"Frau Becker","frist":"Freitag"}],"erledigte_aufgaben":["A1 [2]"],"sensible_daten":["Herr Krüger"]}'
    s = g.parse_summary(raw, 5)
    assert s.topics[0].points == ["Vertrag unterschrieben."] and s.topics[0].refs == [1]
    assert s.decision_refs == [3]
    t = g.parse_tasks(raw, 5)
    assert t[0].text == "Angebote einholen" and t[0].ref == 2 and t[0].owner == "Frau Becker"
    assert g.parse_completed(raw, 5) == [("A1", 2)]
    assert g.parse_sensitive(raw, ["Frau Becker"]) == ["Herr Krüger"]
    cut = raw[:raw.index('"beschluesse"') + 30]       # abgeschnittene Antwort
    assert g.parse_summary(cut, 5).topics[0].title == "Umzug"


class FakeModel:
    context_size = 4096

    def __init__(self):
        self.calls = []

    def count_tokens(self, text):
        return len(text) // 4 + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append(user)
        if progress:
            progress(0.5)
        if grammar == g.SUMMARY_GRAMMAR:
            return '{"zusammenfassung":"Z.","themen":[],"beschluesse":[],"offene_punkte":[],"aufgaben":[],' \
                   '"erledigte_aufgaben":[],"sensible_daten":[]}'
        if grammar == g.TASKS_GRAMMAR:
            return '{"aufgaben":[{"aufgabe":"Telefonanlage klären","verantwortlich":"Person 1","frist":"Ende Januar"}],' \
                   '"erledigte_aufgaben":[],"sensible_daten":[]}'
        return "- Notiz [0]"


def test_generator_map_reduce_and_followup_tasks():
    segs = [Segment(i % 2, i * 5.0, i * 5.0 + 4, ("Herr Wagner, bitte die Telefonanlage bis Ende Januar klären. " if i == 3 else "") + "Text " * 120)
            for i in range(60)]
    m = FakeModel()
    res = g.ProtocolGenerator(m).generate("Test", 1795392000000, segs, [Speaker(0, "Anna"), Speaker(1, "Ben")], True,
                                          template="DIENSTBESPRECHUNG")
    assert any("Teil 1 von" in c for c in m.calls), "lange Besprechung wird abschnittsweise verdichtet"
    assert res.tasks and res.tasks[0].due.endswith(".2027")        # Frist (im Gespräch genannt) umgerechnet
    assert res.tasks[0].owner == "Herr Wagner"                    # Anrede statt "Person 1"


def test_meeting_json_roundtrip():
    m = Meeting(id="x1", title="Ä", created_at=1, segments=[Segment(0, 0.0, 1.5, "Hallo")],
                speakers=[Speaker(0, "Anna")], summary=Summary("ü", [Topic("T", ["p"], [0])]),
                tasks=[TaskItem("a", id="t1")], template="UEBERGABE")
    assert meeting_to_json(meeting_from_json(json.loads(json.dumps(meeting_to_json(m))))) == meeting_to_json(m)


def test_package_roundtrip(tmp_path):
    wav = tmp_path / "a.wav"
    audio.write_wav(wav, np.zeros(16000, dtype=np.float32))
    m = Meeting(id="m1", title="Besprechung", created_at=1, audio_file=str(wav))
    f = package.write(tmp_path / "x.protokoll", package.Package(m, vocabulary=["SGB XI"]), wav)
    assert package.is_package(f) and package.meeting_id(f) == "m1"
    with zipfile.ZipFile(f) as z:
        assert set(z.namelist()) == {"protokoll.json", "audio.wav"}
    back = package.read(f, tmp_path / "out" / "audio.wav")
    assert back.meeting.title == "Besprechung" and back.vocabulary == ["SGB XI"]
    assert len(audio.read_mono16k(back.meeting.audio_file)) == 16000


def test_exports(tmp_path):
    m = Meeting(id="m1", title="Dienstbesprechung Dezember", created_at=1795392000000, duration_sec=1800,
                segments=[Segment(0, 0, 3, "Hallo"), Segment(1, 3, 6, "Guten Tag")],
                speakers=[Speaker(0, "Anna"), Speaker(1, "Ben")],
                summary=Summary("Es ging um den Dienstplan.", [Topic("Dienstplan", ["Zwei Nachtdienste fehlen."], [0])],
                                ["Frau B. übernimmt."], ["Urlaub offen"]),
                tasks=[TaskItem("Dienstplan anpassen", "Anna", "Fr., 27.11.2026", done=True)],
                template="VEREINSSITZUNG", chair="Anna", minute_taker="Ben")
    files = export.export_all(m, tmp_path)
    assert files["docx"].stat().st_size > 5000 and files["pdf"].stat().st_size > 5000
    md = files["md"].read_text("utf-8")
    assert "Sitzungsprotokoll" in md and "Sitzungsleitung" in md and "Dienstplan anpassen" in md


def test_addressed_names_like_app():
    own = ["Schmidt", "Yilmaz", "Krüger", "Pflegekasse", "Becker"]
    assert v.correct("Und Herr Jemats organisiert den Rollator.", own) == "Und Herr Yilmaz organisiert den Rollator."
    assert v.correct("Frau Böcker, können Sie das?", own) == "Frau Becker, können Sie das?"
    assert v.correct("Herr Matz kommt morgen.", own) == "Herr Matz kommt morgen."
    assert v.correct("Frau Jansen ruft an.", own) == "Frau Jansen ruft an."
    assert v.correct("Herr Wart, ne?", ["Wagner"]) == "Herr Wart, ne?"
    assert v.correct("Die Jemats kommen.", own) == "Die Jemats kommen."
    assert v.correct("Herr Jemats", ["Yilmaz", "Jilmatz"]) == "Herr Jemats"
    assert v.sound("Yilmaz") == "jilmats"


def test_garbled_address_like_app():
    own = ["Hoffmann", "Wolf", "Neumann", "Schmidt", "Becker"]
    assert v.correct("Dann beschließen wir, Rau Wolf fordert beim Hausarzt an.", own) == \
        "Dann beschließen wir, Frau Wolf fordert beim Hausarzt an."
    assert v.correct("Dann vereinbaren wir Rausch mit beantragt bis zum 20. Dezember.", own) == \
        "Dann vereinbaren wir Frau Schmidt beantragt bis zum 20. Dezember."
    assert v.correct("Herbert und Her Becker.", own) == "Herbert und Herr Becker."
    assert v.correct("Der Raum ist rau. Rau Jansen ruft an.", own) == "Der Raum ist rau. Rau Jansen ruft an."
    assert v.correct("Hermann Wolf kommt.", own) == "Hermann Wolf kommt."
    assert v.correct("Rauch steigt auf.", own) == "Rauch steigt auf."
    assert v.correct("Frau Wolf kommt.", own) == "Frau Wolf kommt."


def test_placeholder_from_prompt_pattern_is_dropped():
    assert g.split_ref("Angebote bis Freitag einholen [Zeilennummer]", 10) == ("Angebote bis Freitag einholen", -1)
    assert g.split_ref("Angebote einholen [Nr.] [3]", 10) == ("Angebote einholen", 3)
    assert g.split_ref("Zitat [sic]", 10) == ("Zitat [sic]", -1)
    # mehrere Zeilennummern nach dem Satzpunkt: keine Punktketten („eingeführt.....“)
    assert g.split_ref("Prämie eingeführt. [3]. [4]. [5].", 10) == ("Prämie eingeführt.", 3)
    assert g.split_ref("Prüfen... [3]", 10) == ("Prüfen...", 3)


def test_social_templates():
    from pkpc.model import TEMPLATES, template_of
    for name, label in [("HILFEPLANGESPRAECH", "Hilfeplangespräch"), ("TEAMSITZUNG", "Teamsitzung"),
                        ("ELTERNGESPRAECH", "Elterngespräch"), ("SUPERVISION", "Supervision")]:
        assert template_of(name).label == label
        assert f"Vorlage {label}" in g.extra_rules(False, False, name), name
        m = FakeModel()
        g.ProtocolGenerator(m).generate("Runde", 1795392000000, [Segment(0, 0, 3, "Hallo")], [Speaker(0, "Anna")], True,
                                        template=name)
        assert f"Art: {label}" in m.calls[-1]
    assert {n for n, t in TEMPLATES.items() if t.concerns_clients} == {
        "FALLBESPRECHUNG", "UEBERGABE", "HILFEPLANGESPRAECH", "SUPERVISION"}
    assert "nur mit Kürzel" in g.TEMPLATE_RULES["SUPERVISION"]
    assert export.chair_role("SUPERVISION") == "Supervisionsleitung"


def test_client_templates_mark_addressed_persons_sensitive():
    segs = [Segment(0, 0, 4, "Bei Herrn Kühn gab es seit dem Umzug Schlafprobleme."),
            Segment(1, 4, 8, "Das sehe ich auch so.")]
    speakers = [Speaker(0, "Anna"), Speaker(1, "Ben")]
    for name, expected in [("SUPERVISION", True), ("HILFEPLANGESPRAECH", True), ("TEAMSITZUNG", False)]:
        res = g.ProtocolGenerator(FakeModel()).generate("Runde", 1795392000000, segs, speakers, True, template=name)
        assert any("Kühn" in s for s in res.sensitive_terms) == expected, name


def test_social_template_export(tmp_path):
    m = Meeting(id="m2", title="HPG Lena", created_at=1795392000000, duration_sec=1800,
                segments=[Segment(0, 0, 3, "Hallo")], speakers=[Speaker(0, "Anna")],
                summary=Summary("Fortschreibung des Hilfeplans.",
                                [Topic("Ziele", ["Lena besucht regelmäßig die Schule."], [0])]),
                template="HILFEPLANGESPRAECH", chair="Anna", minute_taker="Ben")
    md = export.export_all(m, tmp_path)["md"].read_text("utf-8")
    assert "Protokoll des Hilfeplangesprächs" in md and "Fallführende Fachkraft" in md


def test_markdown_mindmap(tmp_path):
    long = "Die Fahrzeugflotte wird bis zum Sommer schrittweise auf Elektroantrieb umgestellt und geprüft"
    m = Meeting(id="m2", title="Teamsitzung (Dezember)", created_at=1795392000000,
                summary=Summary("Kurz.", [Topic("Budget", ["Freigabe erteilt", " ", "Q3 prüfen"]),
                                          Topic("Fuhrpark", [long]), Topic("", [])],
                                ["Budget steht [final]"], ["Raumfrage"]),
                tasks=[TaskItem("Bericht schreiben", "Anna"), TaskItem("Termin finden", "offen"), TaskItem(" ")])
    mm = export.mindmap_mermaid(m)
    lines = mm.rstrip().split("\n")
    assert lines[:4] == ["mindmap", "  root((Teamsitzung Dezember))", "    Budget", "      Freigabe erteilt"]
    assert "      Budget steht final" in lines and "      Anna: Bericht schreiben" in lines
    assert "      Termin finden" in lines and "    Offene Punkte" in lines and "      Raumfrage" in lines
    assert [l.strip() for l in lines if l.startswith("    ") and not l.startswith("      ")] == \
        ["Budget", "Fuhrpark", "Beschlüsse", "Aufgaben", "Offene Punkte"]
    leaf = next(l.strip() for l in lines if l.strip().startswith("Die Fahrzeugflotte"))
    assert len(leaf) <= 60 and leaf.endswith("…") and long.startswith(leaf[:-1])
    for l in lines[2:]:
        assert not any(c in l for c in "()[]{}\"`")

    # Markdown: Abschnitt vor dem Fußhinweis, andere Formate unverändert
    files = export.export_all(m, tmp_path)
    md = files["md"].read_text("utf-8")
    start = md.index("## Mindmap\n\n```mermaid\nmindmap\n")
    assert start < md.index(export.FOOTER_NOTE)
    assert "mermaid" not in export.render_markdown(export.build_blocks(m))
    assert export.mindmap_mermaid(m.copy(mode="WORT")) is None
    assert export.mindmap_mermaid(m.copy(summary=Summary("nur Text"), tasks=[])) is None
    assert export.shorten("x" * 50, 10) == "x" * 9 + "…"
