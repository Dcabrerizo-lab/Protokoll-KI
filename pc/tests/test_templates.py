"""Eigene Vorlagen am PC: Speichern/Laden, Paket, Prompt und Grammatik (wortgleich mit der App), Export."""
import json
import re
from pathlib import Path

from pkpc import export, generator as g, package, templates as T
from pkpc.model import Meeting, Segment, Speaker, Summary, Topic, meeting_from_json, meeting_to_json

ROOT = Path(__file__).resolve().parents[2]
GOLDEN = json.loads((ROOT / "app/src/test/resources/vorlagen_paritaet.json").read_text("utf-8"))
KT = (ROOT / "app/src/main/java/de/protokollki/engine/ProtocolGenerator.kt").read_text("utf-8")


def _tpl() -> T.CustomTemplate:
    return T.from_json(GOLDEN["template"])


def test_regeltexte_wie_app():
    for name in ("CUSTOM_RULE_HEAD", "CUSTOM_RULE_TAIL"):
        m = re.search(rf'private const val {name} = """(.*?)"""', KT, re.S)
        assert m, name
        assert getattr(g, name) == m.group(1), name
    assert re.search(r'const val NO_ENTRY = "Keine Angaben\."', KT)
    assert g.NO_ENTRY == "Keine Angaben."


def test_regel_und_grammatik_wie_golden():
    # dieselbe Datei prüft der App-Unit-Test (ProtocolGeneratorTest): beide Seiten bleiben wortgleich
    t = _tpl()
    assert g.custom_rule(t) == GOLDEN["rule"]
    assert g.template_head(g.custom_rule(t), GOLDEN["header"]) == GOLDEN["head"]
    assert g.sections_grammar(t.used_sections) == GOLDEN["grammar"]
    assert g.compact(g.sections_grammar(t.used_sections)) == GOLDEN["grammarCompact"]
    assert [s.title for s in t.used_sections] == ["Bewohner", "Termine/Fristen", "Für den 'nächsten' Dienst"]


def test_ohne_abschnitte_keine_regel():
    t = T.CustomTemplate(id="eigen-x", name="Leer", sections=[T.Section("  ")])
    assert g.custom_rule(t) is None
    assert g.template_head(None, "Kopf") == "Kopf"


def test_speichern_und_laden(tmp_path):
    st = T.TemplateStore(tmp_path)
    t = _tpl()
    st.save(t)
    st.save(t.copy(name="Neu"))          # gleiche ID ersetzt
    st.add_missing([t.copy(name="Alt"), T.CustomTemplate(id="eigen-2", name="Zwei")])
    again = T.TemplateStore(tmp_path)
    assert [x.name for x in again.templates] == ["Neu", "Zwei"]
    assert again.find("eigen-test-1").base == "UEBERGABE"
    assert again.find("eigen-test-1").branche == "PFLEGE"
    assert again.find("unbekannt") is None
    again.delete("eigen-2")
    assert [x.id for x in T.TemplateStore(tmp_path).templates] == ["eigen-test-1"]
    assert not (tmp_path / "templates.json.tmp").exists()


def test_meeting_json_mit_vorlagen_id():
    m = Meeting(id="m1", title="T", created_at=0, custom_template_id="eigen-test-1", template_chosen=True)
    o = meeting_to_json(m)
    assert o["customTemplateId"] == "eigen-test-1" and o["templateChosen"] is True
    back = meeting_from_json(o)
    assert back.custom_template_id == "eigen-test-1" and back.template_chosen and not back.template_auto
    # alte Dateien ohne die Felder
    old = meeting_from_json({"id": "m2", "template": "FALLBESPRECHUNG"})
    assert old.custom_template_id is None and old.template == "FALLBESPRECHUNG"


def test_paket_traegt_vorlage(tmp_path):
    t = _tpl()
    m = Meeting(id="m1", title="Übergabe", created_at=0, custom_template_id=t.id)
    path = package.write(tmp_path / "x.protokoll", package.Package(m, templates=[t]), None)
    pkg = package.read(path, None)
    assert pkg.meeting.custom_template_id == t.id
    assert [x.id for x in pkg.templates] == [t.id]
    assert pkg.templates[0].used_sections == t.used_sections


def test_export_mit_eigener_vorlage():
    t = _tpl()
    m = Meeting(id="m1", title="Frühdienst", created_at=0, custom_template_id=t.id,
                segments=[Segment(0, 0, 1, "Hallo")], speakers=[Speaker(0, "Anna")],
                summary=Summary("Kurz.", [Topic("Bewohner", ["Gut geschlafen."])]), minute_taker="Max")
    blocks = export.build_blocks(m, "Haus A", t)
    assert blocks[0].label == "Übergabeprotokoll Wohngruppe"
    metas = {b.label: b.text for b in blocks if b.kind == "meta"}
    assert metas["Einrichtung"] == "Haus A"
    assert "Teilnehmende" not in metas          # Teilnehmerliste abgeschaltet
    sign = [b for b in blocks if b.kind == "sign"][0]
    assert [r for r, _ in sign.lines] == ["Übergebende Fachkraft", "Übernehmende Fachkraft"]
    # unbekannte Vorlage: wie bisher „Allgemein“
    plain = export.build_blocks(m, "Haus A", None)
    assert plain[0].label == "Ergebnisprotokoll"


def test_abschnitte_ausrichten():
    secs = [T.Section("Bewohner"), T.Section("Termine")]
    s = Summary("x", [Topic("Sonstiges", ["A"], [1]), Topic("bewohner:", ["B"], [2]), Topic("Bewohner", ["C"], [3])])
    out = g.align_sections(s, secs)
    assert [t.title for t in out.topics] == ["Bewohner", "Termine", "Sonstiges"]
    assert out.topics[0].points == ["B", "C"] and out.topics[0].refs == [2, 3]
    assert out.topics[1].points == [g.NO_ENTRY] and out.topics[1].refs == [-1]


class _Fake:
    context_size = 8192

    def __init__(self):
        self.calls = []

    def count_tokens(self, text):
        return len(text) // 4

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append((user, grammar))
        return json.dumps({"zusammenfassung": "Kurz.", "themen": [{"titel": "Bewohner", "punkte": ["Gut. [0]"]}],
                           "beschluesse": [], "offene_punkte": [], "aufgaben": [],
                           "erledigte_aufgaben": [], "sensible_daten": []})


def test_generator_mit_eigener_vorlage():
    t = _tpl()
    segs = [Segment(0, 0, 2, "Frau Kaiser hat gut geschlafen.")]
    fake = _Fake()
    res = g.ProtocolGenerator(fake).generate("Frühdienst", 0, segs, [Speaker(0, "Anna")], True, custom=t)
    user, grammar = fake.calls[0]
    # gleichbleibender Anfang wie bei „Allgemein“ (Prompt-Cache), Vorlagen-Regel danach
    assert user.startswith(g.SUMMARY_PROMPT.split("%s")[0] + g.extra_rules(False, False, "ALLGEMEIN") + "\n\n" + GOLDEN["rule"])
    assert "Art: Übergabe 'Wohngruppe' Nord" in user
    assert grammar == GOLDEN["grammar"]
    assert [x.title for x in res.summary.topics] == ["Bewohner", "Termine/Fristen", "Für den 'nächsten' Dienst"]
    # eingebaute Vorlage: unveränderter Prompt und Grammatik
    fake2 = _Fake()
    g.ProtocolGenerator(fake2).generate("Frühdienst", 0, segs, [Speaker(0, "Anna")], True, template="UEBERGABE")
    user2, grammar2 = fake2.calls[0]
    assert grammar2 == g.SUMMARY_GRAMMAR
    assert user2.startswith(g.SUMMARY_PROMPT.split("%s")[0] + g.extra_rules(False, False, "UEBERGABE") + "\n\nBesprechung:")
