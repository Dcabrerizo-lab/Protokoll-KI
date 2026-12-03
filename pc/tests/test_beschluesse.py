"""Beschlussregister (beschluesse.py): Abstimmung, Fristen, Status, Suche, offene Beschlüsse, Export – wie die App."""
import importlib.util
import json
from datetime import date
from pathlib import Path

from pkpc import beschluesse as B
from pkpc.model import DecisionState, Meeting, meeting_from_json, meeting_to_json

ROOT = Path(__file__).resolve().parents[2]
GOLDEN_FILE = ROOT / "app/src/test/resources/beschluesse_paritaet.json"


def _tool():
    import sys
    sys.path.insert(0, str(ROOT / "pc/tools"))
    spec = importlib.util.spec_from_file_location("make_fachsystem_golden", ROOT / "pc/tools/make_fachsystem_golden.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


TOOL = _tool()
TODAY = date(2026, 11, 23)


def test_golden_is_current():
    # dieselbe Datei prüft der App-Unit-Test DecisionRegisterTest
    assert json.loads(GOLDEN_FILE.read_text("utf-8")) == json.loads(json.dumps(TOOL.beschluesse_golden(), ensure_ascii=False))


def test_votes_and_dues():
    assert B.parse_vote("Mit 5 Ja-Stimmen, 2 Nein-Stimmen und 1 Enthaltung angenommen.") == \
        ("5 Ja, 2 Nein, 1 Enthaltung", "angenommen")
    assert B.parse_vote("Einstimmig angenommen.") == ("einstimmig", "angenommen")
    assert B.parse_vote("3 dafür, 2 dagegen") == ("3 Ja, 2 Nein", "angenommen")
    assert B.parse_vote("Frau Ja kommt morgen.") == ("", "")
    assert B.parse_due("Bis 31.01. umsetzen", TODAY) == "2027-01-31"          # ohne Jahr: nächstes Vorkommen
    assert B.parse_due("Spätestens Ende März 2027", TODAY) == "2027-03-31"
    assert B.parse_due("am 31.02. prüfen", TODAY) == ""


def test_register_status_search_and_states():
    ms = TOOL.decision_meetings()
    all_ = B.register(ms, TODAY)
    assert [e.meeting_id for e in all_][:3] == ["c1", "t1", "g2"]           # neueste zuerst
    assert all(e.text for e in all_)                                         # leere Beschlüsse fallen weg
    rejected = next(e for e in all_ if "Sonderurlaub" in e.text)
    assert rejected.status == B.DROPPED and rejected.vote == "2 Ja, 5 Nein, 0 Enthaltungen" and rejected.source == "1:02:05"
    over = B.register(ms, TODAY, status=B.OVERDUE)
    assert [e.text for e in over] == ["Ja: 4, Nein: 3, Enthaltungen: 1 – Pausenraum wird renoviert."]
    hand = next(e for e in all_ if "Pausenraum" in e.text)
    assert hand.due == "2026-11-01" and hand.overdue                       # Frist von Hand gesetzt
    assert [e.text for e in B.register(ms, TODAY, query="homeoffice")] == [
        "Die Dienstvereinbarung Homeoffice wird bis 30.11. überarbeitet."]
    m = B.with_state(ms[0], B.key(ms[0].summary.decisions[1]), B.DONE, note="ok", now=5)
    e = [x for x in B.entries(m, TODAY) if "Homeoffice" in x.text][0]
    assert e.status == B.DONE and e.note == "ok" and not e.overdue


def test_open_for_next_meeting_same_kind_only():
    ms = TOOL.decision_meetings()
    new = Meeting(id="neu", title="BR", created_at=TOOL.NOON, template="GREMIENSITZUNG")
    op = B.open_for(new, ms, TODAY)
    assert op and all(e.art == "GREMIENSITZUNG" and e.status == B.OPEN for e in op)
    assert op[0].overdue and not any(e.meeting_id == "g0" for e in op)      # älter als ein Jahr: nicht mehr
    team = Meeting(id="neu2", title="Team", created_at=TOOL.NOON, template="TEAMSITZUNG")
    assert B.open_for(team, ms, TODAY) == []                                 # „gilt ab …“: nichts mehr zu tun


def test_json_roundtrip_and_backward_compatible():
    m = TOOL.decision_meetings()[0]
    j = meeting_to_json(m)
    assert "decisionStates" not in j
    m2 = B.with_state(m, "k", B.DONE, "2027-01-31", "n", 7)
    j2 = json.loads(json.dumps(meeting_to_json(m2)))
    assert j2["decisionStates"] == [{"key": "k", "status": "umgesetzt", "due": "2027-01-31", "note": "n", "changedAt": 7}]
    assert meeting_from_json(j2).decision_states == [DecisionState("k", "umgesetzt", "2027-01-31", "n", 7)]
    assert B.merge_states([DecisionState("k", "offen", changed_at=1)], [DecisionState("k", "umgesetzt", changed_at=2)]) == \
        [DecisionState("k", "umgesetzt", changed_at=2)]


def test_export_formats(tmp_path):
    es = B.register(TOOL.decision_meetings(), TODAY)
    c = B.export(es, tmp_path, "csv")
    assert c.read_bytes().startswith(b"\xef\xbb\xbfDatum;Besprechung;Art;") and b"\r\n" in c.read_bytes()
    d = B.export(es, tmp_path, "docx", "Betriebsrat")
    assert d.suffix == ".docx" and d.stat().st_size > 1000
    p = B.export(es, tmp_path, "pdf")
    assert p.read_bytes().startswith(b"%PDF")
