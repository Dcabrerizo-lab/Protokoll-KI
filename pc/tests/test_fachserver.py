"""Schnittstellen der Weboberfläche: Beschlussregister und „Ins Fachsystem“ (fachserver.py) samt Abhaken in der Ablage."""
import importlib.util
from datetime import date
from pathlib import Path
from types import SimpleNamespace

import pytest

from pkpc import beschluesse as B, core, fachserver as S

ROOT = Path(__file__).resolve().parents[2]


def _tool():
    spec = importlib.util.spec_from_file_location("make_fachsystem_golden", ROOT / "pc/tools/make_fachsystem_golden.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


TOOL = _tool()


@pytest.fixture
def app(tmp_path):
    lib = core.Library(tmp_path / "lib")
    for m in TOOL.decision_meetings() + [TOOL.meeting()]:
        lib.save(m)
    return SimpleNamespace(lib=lib, settings=core.SettingsStore(tmp_path / "lib"), docs=tmp_path / "docs")


def test_register_filter_state_and_export(app):
    r = S.decisions(app, {})
    assert r["entries"] and B.OVERDUE in r["statuses"] and r["arts"]
    e = next(x for x in r["entries"] if "Homeoffice" in x["text"])
    S.set_decision(app, {"meetingId": e["meetingId"], "key": e["key"], "status": B.DONE, "due": "", "note": "fertig"})
    e2 = next(x for x in S.decisions(app, {"q": ["homeoffice"]})["entries"])
    assert e2["status"] == B.DONE and e2["note"] == "fertig"
    with pytest.raises(ValueError):
        S.set_decision(app, {"meetingId": e["meetingId"], "key": e["key"], "status": "quatsch"})
    with pytest.raises(ValueError):
        S.set_decision(app, {"meetingId": e["meetingId"], "key": e["key"], "status": B.OPEN, "due": "31.12."})
    p = Path(S.export_decisions(app, {"fmt": "csv"})["path"])
    assert p.exists() and p.parent.name == "Beschlussregister" and p.read_bytes().startswith(b"\xef\xbb\xbf")


def test_mark_decision_done_only_for_open_decisions(app):
    k = B.key("Ja: 4, Nein: 3, Enthaltungen: 1 – Pausenraum wird renoviert.")
    assert app.lib.mark_decision_done("g2", B.TASK_PREFIX + k, "erledigt")
    assert next(e for e in B.entries(app.lib.get("g2"), date.today()) if e.key == k).status == B.DONE
    assert not app.lib.mark_decision_done("g2", B.TASK_PREFIX + k, "nochmal")      # schon umgesetzt
    assert not app.lib.mark_decision_done("g2", "T1", "keine Beschlusskennung")


def test_fach_info_and_write(app):
    mid = TOOL.meeting().id
    info = S.fach_info(app, mid, {})
    assert info["ziel"]["key"] and info["kinds"] and info["fields"] and info["formats"]
    pat = {"id": "4711", "lastName": "Kaiser", "firstName": "Erna", "birthDate": "03.02.1941"}
    app.settings.update(gdt_pdf=False)
    g = Path(S.fach_write(app, mid, {"kind": "pflegebericht", "format": "gdt", "patient": pat})["path"])
    assert g.name == "PRAXPROT.gdt" and g.parent.name == "GDT"
    assert g.read_bytes()[3:13] == b"80006310\r\n"
    c = Path(S.fach_write(app, mid, {"kind": "aktenvermerk", "format": "csv", "patient": pat})["path"])
    assert c.parent.name == "Fachsystem" and c.suffix == ".csv"
    with pytest.raises(ValueError):
        S.fach_write(app, mid, {"kind": "aktenvermerk", "format": "exe"})
    with pytest.raises(KeyError):
        S.fach_info(app, "gibtsnicht", {})
