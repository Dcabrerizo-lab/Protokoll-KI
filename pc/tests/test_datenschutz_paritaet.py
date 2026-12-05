"""Parität App/PC: Löschfristen und Schwärzen mit derselben Golden-Datei wie die App.

app/src/test/resources/datenschutz_paritaet.json wird auch von
app/src/test/java/de/protokollki/privacy/DatenschutzParitaetTest.kt geprüft (RetentionRules.kt, Redactor.kt).
"""
import json
from pathlib import Path

import pytest

from pkpc import core, redact
from pkpc.model import meeting_from_json

GOLDEN = json.loads((Path(__file__).resolve().parents[2] / "app/src/test/resources/datenschutz_paritaet.json")
                    .read_text("utf-8"))


class _Lib:
    """Nur was Retention für die Entscheidung braucht: Zusatzangaben je Besprechung (``keep``)."""

    def __init__(self):
        self.extra: dict = {}


def _flat(m):
    out = [m.title] + list(m.agenda) + [s.name for s in m.speakers] + [m.summary.overview]
    for t in m.summary.topics:
        out += [t.title] + list(t.points)
    out += list(m.summary.decisions) + list(m.summary.open_points)
    for t in m.tasks:
        out += [t.text, t.owner, t.due]
    out += [g.text for g in m.segments] + [m.location, m.chair, m.minute_taker]
    out += list(m.consent.participants) if m.consent else []
    return out


@pytest.mark.parametrize("case", GOLDEN["retention"], ids=lambda c: c["name"])
def test_loeschfristen_wie_app(case, tmp_path):
    lib = _Lib()
    m = meeting_from_json(case["meeting"])
    # In der App steht „Nicht automatisch löschen“ als Feld keep im Besprechungs-JSON, am PC in extra["keep"]
    if case["meeting"].get("keep"):
        lib.extra[m.id] = {"keep": True}
    ret = core.Retention(lib, None, tmp_path)
    now = GOLDEN["now"]
    if ret.should_delete_meeting(m, now, case["meetingDays"]):
        got = "meeting"
    elif ret.should_delete_audio(m, now, case["audioDays"]):
        got = "audio"
    else:
        got = "none"
    assert got == case["expect"]


@pytest.mark.parametrize("case", GOLDEN["redaction"], ids=lambda c: c["name"])
def test_schwaerzen_wie_app(case):
    m = meeting_from_json(GOLDEN["meeting"])
    r = redact.redact(m, case["extra"], case["keep"], case["terms"])
    assert _flat(r) == case["expect"]
    assert [list(p) for p in redact.preview(m, case["extra"], case["keep"], case["terms"])] == case["preview"]


def test_vorschlaege_wie_app():
    m = meeting_from_json(GOLDEN["meeting"])
    assert [[d["term"], d["source"]] for d in redact.suggested_terms(m)] == GOLDEN["suggested"]


def test_keep_aus_dem_handy_paket(tmp_path):
    """„Nicht automatisch löschen“ vom Handy (Feld keep) gilt nach dem Import auch am PC."""
    from pkpc import package
    m = meeting_from_json({**GOLDEN["retention"][0]["meeting"], "id": "k1", "keep": True})
    p = package.write(tmp_path / "x.protokoll", package.Package(m, keep=True), None)
    assert package.read(p, None).keep is True
    (tmp_path / "data").mkdir()
    lib = core.Library(tmp_path / "data")
    got, _ = core.import_file(lib, p, "ALLGEMEIN")
    assert lib.extra.get(got.id, {}).get("keep") is True


def test_importzeitpunkt_rundreise_und_fristbeginn(tmp_path):
    """importedAt (Beginn der Löschfrist bei importierten Protokollen) bleibt beim Austausch mit dem Handy erhalten."""
    from pkpc import package
    from pkpc.model import meeting_to_json
    o = {"id": "i9", "title": "t", "createdAt": 1612137600000, "audioFile": "", "importedFrom": "a.pdf",
         "importedAt": 1799913600000}
    m = meeting_from_json(o)
    assert m.imported_at == 1799913600000
    assert meeting_to_json(m)["importedAt"] == 1799913600000
    assert core.retention_start(m) == 1799913600000
    p = package.write(tmp_path / "i.protokoll", package.Package(m), None)
    assert package.read(p, None).meeting.imported_at == 1799913600000
    # ohne Import: kein Feld, Frist ab Sitzungsdatum
    plain = meeting_from_json({"id": "p", "title": "t", "createdAt": 5, "audioFile": ""})
    assert "importedAt" not in meeting_to_json(plain) and core.retention_start(plain) == 5
    # Import ohne Zeitpunkt: 0 = nie automatisch löschen
    assert core.retention_start(meeting_from_json({**o, "importedAt": None})) == 0
