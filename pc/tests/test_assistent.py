"""Assistent: Vorbereitung „Für die nächste Sitzung“, Wochenübersicht und Vorlagenpakete – wortgleich mit der App
(app/src/test/resources/assistent_paritaet.json, assistent/AssistentParityTest.kt)."""
import json
import sys
from datetime import date
from pathlib import Path
from types import SimpleNamespace

import pytest

from pkpc import assistent as A
from pkpc import assistentserver, core, templates as tpl
from pkpc.branchen import BRANCHEN
from pkpc.model import TEMPLATES, Meeting, TaskItem, meeting_from_json, meeting_to_json

ROOT = Path(__file__).resolve().parents[2]
GOLDEN = json.loads((ROOT / "app/src/test/resources/assistent_paritaet.json").read_text("utf-8"))
sys.path.insert(0, str(ROOT / "pc" / "tools"))
import assistent_paritaet as gen  # noqa: E402


def test_golden_is_current():
    """Die Datei für die App entspricht dem, was assistent.py heute rechnet."""
    assert gen.golden() == GOLDEN


def test_golden_from_json_meetings():
    ms = [meeting_from_json(o) for o in GOLDEN["meetings"]]
    today = date.fromisoformat(GOLDEN["today"])
    for s in GOLDEN["briefings"]:
        b = A.build(ms, today, GOLDEN["now"], title=s["title"], art=s["art"], event_agenda=s["agenda"])
        assert gen.brief_json(b) == s["want"], s["name"]
    for w in GOLDEN["weeks"]:
        assert gen.weekly_json(A.weekly(ms, date.fromisoformat(w["day"]), today)) == w["want"]


def test_series_rules():
    assert A.title_words("Teamsitzung Nord 03.12.2026") == {"teamsitzung", "nord"}
    assert A.title_words("Besprechung vom 3. Dezember") == set()
    assert A.similar({"teamsitzung", "nord"}, {"teamsitzung"})
    assert not A.similar({"teamsitzung", "nord", "süd"}, {"teamsitzung"})
    briefing = GOLDEN["briefings"][0]["want"]
    assert briefing["series"] == ["m2", "m1"] and briefing["agenda"][0].startswith("Eröffnung und Genehmigung")
    assert briefing["agenda"][-1] == "Verschiedenes"


def test_parse_due():
    assert A.parse_due("Fr, 05.12.2026") == date(2026, 12, 5)
    assert A.parse_due("5 Dec 2026") == date(2026, 12, 5)
    assert A.parse_due("offen") is None and A.parse_due("31.02.2026") is None and A.parse_due("01.01.1999") is None


def test_week_start_and_english_agenda():
    assert A.week_start(date(2026, 12, 6)) == date(2026, 11, 30)
    ag = A.agenda(None, ["Haushalt"], [], [], [], True, lang="en")
    assert ag == ["Haushalt", "Dates and deadlines", "Any other business"]


def test_done_at_json_and_stamp():
    m = Meeting("x", "T", 1, tasks=[TaskItem("a", id="a"), TaskItem("b", id="b", done=True)])
    j = meeting_to_json(m)
    assert all("doneAt" not in t for t in j["tasks"])            # ältere Dateien bleiben gleich
    s = A.stamp_done(m, m.copy(tasks=[TaskItem("a", id="a", done=True), m.tasks[1]]), 1000)
    assert [t.done_at for t in s.tasks] == [1000, 0]                # vorher schon erledigt: kein Zeitpunkt
    assert meeting_from_json(meeting_to_json(s)).tasks[0].done_at == 1000
    back = A.stamp_done(s, s.copy(tasks=[TaskItem("a", id="a"), s.tasks[1]]), 2000)
    assert back.tasks[0].done_at == 0


def test_library_save_stamps_done(tmp_path):
    lib = core.Library(tmp_path)
    m = lib.create("T", status="DONE")
    m = lib.save(m.copy(tasks=[TaskItem("a", id="a")]))
    lib.update(m.id, lambda x: x.copy(tasks=[TaskItem("a", id="a", done=True)]))
    assert lib.get(m.id).tasks[0].done_at > 0
    assert core.Library(tmp_path).get(m.id).tasks[0].done_at > 0


# ------------------------------------------------------------------ Vorlagenpakete

def test_packs_identical_to_app_and_complete():
    app_file = ROOT / "app/src/main/assets/vorlagenpakete.json"
    assert app_file.read_bytes() == A.PACKS_FILE.read_bytes()
    packs = A.builtin_packs()
    assert {p.branche for p in packs} == set(BRANCHEN)               # jede Branche hat ein Paket
    raw = json.loads(A.PACKS_FILE.read_text("utf-8"))
    ids = [t["id"] for t in raw["templates"]]
    assert len(ids) == len(set(ids)) >= 13 and all(i.startswith("paket-") for i in ids)
    names = {t.name for p in packs for t in p.templates}
    for want in ("Pflegevisite", "Fallkonferenz § 8a SGB VIII", "Mandantengespräch", "Mitarbeitergespräch", "Elternabend",
                 "Vorstandssitzung", "Mitgliederversammlung", "Teambesprechung Praxis", "Qualitätszirkel", "Krisengespräch",
                 "Entlassmanagement", "BEM-Gespräch", "Personalgespräch mit MAV"):
        assert want in names, want
    builtin_labels = {t.label for t in TEMPLATES.values()}
    for p in packs:
        for t in p.templates:
            assert len(t.used_sections) >= 5 and t.base in TEMPLATES and t.name not in builtin_labels
            assert all(s.title == tpl.clean_title(s.title) for s in t.sections)
            assert t.branche in BRANCHEN


def test_ordered_and_file_import(tmp_path):
    packs = A.ordered(A.builtin_packs(), "PFLEGE")
    assert packs[0].branche == "PFLEGE" and packs[1].branche == "ALLGEMEIN"
    org = tpl.CustomTemplate("paket-pflegevisite", "Org-Kopie", sections=[tpl.Section("A")], origin="org", locked=True)
    text = json.dumps({"version": 1, "templates": [{**tpl.to_json(packs[0].templates[0]), "origin": "org", "locked": True,
                                                     "orgName": "X"},
                                                    {"id": "leer", "name": "Ohne Abschnitte", "sections": []}]})
    items = A.templates_from_file("﻿" + text)
    assert len(items) == 1 and items[0].origin == "user" and not items[0].locked and items[0].org_name == ""
    added, known = A.merge([org], items)
    assert len(added) == 1 and added[0].id != org.id and added[0].id.startswith("eigen-") and not known
    added, known = A.merge([items[0]], items)
    assert not added and len(known) == 1
    with pytest.raises(ValueError):
        A.templates_from_file("kein json")
    with pytest.raises(ValueError):
        A.templates_from_file('{"templates": []}')
    again = A.templates_from_file(A.pack_file("Caritas", items))
    assert [t.name for t in again] == [items[0].name]
    assert json.loads(A.pack_file("Caritas", items))["pack"]["name"] == "Caritas"


def _app(tmp_path):
    root = tmp_path / "data"
    root.mkdir()
    return SimpleNamespace(lib=core.Library(root), settings=core.SettingsStore(root), docs=tmp_path / "docs")


def test_server_endpoints(tmp_path):
    app = _app(tmp_path)
    for o in GOLDEN["meetings"]:
        app.lib.save(meeting_from_json(o))
    d = assistentserver.packs(app)
    assert d["packs"] and not any(p["added"] for p in d["packs"])
    r = assistentserver.add_pack(app, {"id": "verein"})
    assert r["added"] == ["Vorstandssitzung", "Mitgliederversammlung"]
    assert assistentserver.add_pack(app, {"id": "verein"})["added"] == []
    assert any(p["added"] for p in assistentserver.packs(app)["packs"])
    p = Path(assistentserver.export_templates(app, {})["path"])
    assert p.exists() and len(A.templates_from_file(p.read_text("utf-8"))) == 2
    with pytest.raises(ValueError):
        assistentserver.add_pack(app, {"id": "gibtsnicht"})
    b = assistentserver.briefing(app, {"art": ["VEREINSSITZUNG"]})
    assert b["text"].startswith("Für die nächste Sitzung") and b["arts"] and isinstance(b["series"], list)
    w = assistentserver.weekly(app, {"offset": ["-1"]})
    assert w["week"] > 0 and "overdueTasks" in w
    out = Path(assistentserver.export_weekly(app, {"offset": 0, "fmt": "pdf"})["path"])
    assert out.exists() and out.stat().st_size > 1000
    out = Path(assistentserver.export_briefing(app, {"fmt": "docx"})["path"])
    assert out.exists() and out.suffix == ".docx"


def test_hausserver_imports_pack_as_org_templates(tmp_path, monkeypatch):
    from pkpc import catalog, hausserver
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    monkeypatch.setenv("PK_WORK_IN_RAM", "0")

    class Proc:
        def __init__(self, *a, **kw):
            pass

    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), Proc)
    n = haus.cfg.import_org_pack({"content": A.PACKS_FILE.read_text("utf-8")})
    org = haus.cfg.org_templates()
    assert n == len(org) >= 13 and all(t.locked and t.origin == "org" and t.id.startswith("org-") for t in org)
    first = org[0]
    # erneuter Import ersetzt gleichnamige statt zu verdoppeln
    haus.cfg.import_org_pack({"content": A.PACKS_FILE.read_text("utf-8")})
    again = haus.cfg.org_templates()
    assert len(again) == len(org) and again[0].id == first.id
    with pytest.raises(ValueError):
        haus.cfg.import_org_pack({"content": '{"templates": []}'})
