"""„Beim Speichern schwärzen“ (saveredact.py): Parität mit der App (schwaerzen_speichern.json) und Ablauf am PC."""
import json
from pathlib import Path

from pkpc import belege, saveredact as S
from pkpc.core import Library, Processor, SettingsStore
from pkpc.model import Approval, HistoryEntry, meeting_from_json

GOLDEN = json.loads((Path(__file__).resolve().parents[2] / "app/src/test/resources/schwaerzen_speichern.json")
                    .read_text("utf-8"))


def _flat(m):
    out = [m.title, *[s.name for s in m.speakers], m.summary.overview]
    for t in m.summary.topics:
        out += [t.title, *t.points]
    out += m.summary.decisions
    for t in m.tasks:
        out += [t.text, t.owner]
    out += [g.text for g in m.segments]
    out += m.participants
    return out


def test_zwei_sitzungen_wie_golden():
    table = S.PseudonymTable(GOLDEN["salt"])
    for c in GOLDEN["cases"]:
        out = S.apply(meeting_from_json(c["meeting"]), GOLDEN["always"], table)
        assert _flat(out) == c["expect"]
        assert table.next == c["next"]
        assert out.redacted and not out.sensitive_terms
    for name, label in GOLDEN["lookup"].items():
        assert table.lookup(name) == label


def test_tabelle_ohne_namen_und_wieder_lesbar(tmp_path):
    table = S.PseudonymTable()
    label = table.session()
    assert label("anna becker") == "Person A"
    assert label("müller") == "Person B"
    table.save(tmp_path)
    raw = (tmp_path / S.TABLE_FILE).read_text("utf-8")
    assert "becker" not in raw.lower() and "müller" not in raw.lower()
    again = S.PseudonymTable.load(tmp_path)
    assert again.lookup("Frau Becker") == "Person A"
    assert again.session()("hans meier") == "Person C"


def test_gleicher_nachname_zwei_personen_einer_sitzung():
    table = S.PseudonymTable("x")
    table.session()("anna müller")
    label = table.session()
    assert label("anna müller") == "Person A"
    assert label("hans müller") == "Person B"


def test_freigegebenes_bleibt_und_verlauf_ohne_klartext():
    m = meeting_from_json(GOLDEN["cases"][0]["meeting"])
    locked = m.copy(approval=Approval(status="freigegeben"))
    assert S.apply(locked, [], S.PseudonymTable("x")) is locked
    with_hist = m.copy(history=[HistoryEntry(at=1, action="freigegeben", snapshot="H4sI…")])
    assert S.apply(with_hist, [], S.PseudonymTable("x")).history[0].snapshot == ""


def test_verarbeitung_am_pc_schwaerzt_und_belegt(tmp_path):
    lib = Library(tmp_path)
    settings = SettingsStore(tmp_path)
    settings.update(redact_on_save=True, redact_delete_audio=True)
    m = meeting_from_json(GOLDEN["cases"][0]["meeting"])
    audio = lib.dir_for(m.id) / "audio.wav"
    audio.write_bytes(b"RIFF" + b"\0" * 100)
    m = m.copy(audio_file=str(audio), status="DONE")
    lib.save(m)
    proc = Processor.__new__(Processor)          # ohne Arbeitsfaden
    proc.lib, proc.settings = lib, settings
    out = proc.after_processing(m.id)
    assert out.redacted
    assert "Krüger" not in json.dumps(json.loads((tmp_path / "meetings" / m.id / "meeting.json").read_text("utf-8")),
                                      ensure_ascii=False)
    assert out.evidence and out.evidence["items"]["o"]["s"][0]
    assert not audio.exists() and out.audio_deleted
    # zweite Sitzung: dieselbe Person behält ihren Platzhalter (Tabelle liegt im Datenordner)
    m2 = meeting_from_json(GOLDEN["cases"][1]["meeting"])
    lib.save(m2)
    out2 = proc.after_processing(m2.id)
    assert out2.tasks[0].owner == GOLDEN["cases"][1]["expect"][5]
    # ohne Einstellung: nur Belege, nichts geschwärzt
    settings.update(redact_on_save=False)
    m3 = meeting_from_json(GOLDEN["cases"][0]["meeting"]).copy(id="s3")
    lib.save(m3)
    out3 = proc.after_processing("s3")
    assert not out3.redacted and "Krüger" in out3.summary.overview
    assert belege.resolve(out3)["o"][0]
