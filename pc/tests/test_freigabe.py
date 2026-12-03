"""Einwilligung, Freigabe und Verlauf: JSON, Prüfsumme (gleich wie die App), Weboberfläche, Exporte, Hausserver."""
import base64
import io
import json
import threading
import urllib.request
import zipfile
from http.server import ThreadingHTTPServer
from pathlib import Path

import pytest

from pkpc import approval, core, export, package
from pkpc.model import (Approval, ApprovalSigner, HistoryEntry, Meeting, MeetingConsent, Segment, Speaker,
                        Summary, TaskItem, Topic, meeting_from_json, meeting_to_json)

ROOT = Path(__file__).resolve().parents[2]
GOLDEN = json.loads((ROOT / "app/src/test/resources/inhalt_pruefsumme.json").read_text("utf-8"))

# kleines PNG (4x2, schwarz) als Unterschrift
PNG = "iVBORw0KGgoAAAANSUhEUgAAAAQAAAACCAYAAAB/qH1jAAAAE0lEQVR4nGNkYGD4z4AEmBjQAAAeSAEDQz9/jAAAAABJRU5ErkJggg=="


def sample(**kw) -> Meeting:
    m = Meeting(id="m1", title="Teamsitzung", created_at=1796302800000, status="DONE", audio_file="",
                segments=[Segment(0, 0, 4, "Guten Morgen."), Segment(1, 4, 9, "Der Dienstplan ändert sich.")],
                speakers=[Speaker(0, "Anna"), Speaker(1, "Ben")],
                summary=Summary("Dienstplan besprochen.", [Topic("Dienstplan", ["Frühdienst neu"], [1])],
                                ["Neuer Plan ab Januar"], ["Urlaub?"], [1], [-1]),
                tasks=[TaskItem("Plan verschicken", "Anna", "15.12.2026", id="t1", ref=1)])
    return m.copy(**kw)


# ---------------------------------------------------------------- Datenmodell

def test_ohne_neue_felder_json_unveraendert():
    d = meeting_to_json(sample())
    assert not {"consent", "approval", "history"} & set(d)
    assert meeting_to_json(meeting_from_json(d)) == d


def test_json_hin_und_zurueck_alle_felder():
    m = sample(
        consent=MeetingConsent("gesprochen", 1796302800000, ["Anna", "Ben"], "Alle einverstanden?", 0.0, 12.5),
        approval=Approval("freigegeben", "Anna Schmidt", 1796306400000, "ab" * 32, PNG,
                          [ApprovalSigner("Ben Kurz", 1796306500000, PNG, {"rolle": "Leitung"})], {"zukunft": 1}),
        history=[HistoryEntry(1796306400000, "Anna Schmidt", "freigegeben", "ab" * 32, ""),
                 HistoryEntry(1796310000000, "PC", "geändert", "ab" * 32, "nach Freigabe geändert", "H4sI")])
    d = meeting_to_json(m)
    assert list(d)[-3:] == ["consent", "approval", "history"]       # neue Felder am Ende
    assert d["consent"] == {"method": "gesprochen", "at": 1796302800000, "participants": ["Anna", "Ben"],
                            "text": "Alle einverstanden?", "audioStart": 0.0, "audioEnd": 12.5}
    assert d["approval"]["signatures"] == [{"by": "Ben Kurz", "at": 1796306500000, "signature": PNG, "rolle": "Leitung"}]
    assert d["approval"]["zukunft"] == 1                            # unbekannte Felder bleiben erhalten
    assert "snapshot" not in d["history"][0] and d["history"][1]["snapshot"] == "H4sI"
    back = meeting_from_json(json.loads(json.dumps(d)))
    assert back == m and meeting_to_json(back) == d


def test_json_von_der_app_tolerant():
    d = meeting_to_json(sample())
    d["approval"] = {"status": "freigegeben", "by": "Anna", "at": 5, "contentHash": "x"}     # ohne signature
    d["history"] = [{"at": 5, "by": "Anna", "action": "freigegeben", "contentHash": "x", "note": ""}, "kaputt"]
    d["consent"] = {"method": "abgehakt", "participants": ["Cem"]}
    m = meeting_from_json(d)
    assert m.approval.signature == "" and m.approval.signatures == []
    assert len(m.history) == 1 and m.history[0].snapshot == ""
    assert m.consent.at == 0 and m.consent.participants == ["Cem"]


def test_zur_freigabe_und_neue_app_felder():
    import base64, gzip
    snap = base64.b64encode(gzip.compress(json.dumps(
        {"title": "T", "mode": "wort", "location": "Raum 2", "chair": "Anna", "minuteTaker": "Ben",
         "agenda": ["TOP 1"], "segments": [{"text": "Hallo"}], "speakers": []}).encode())).decode()
    d = meeting_to_json(sample())
    d["approval"] = {"status": "zur_freigabe", "by": "Anna", "at": 5, "contentHash": "",
                     "signatures": [{"by": "Ben", "at": 6, "signature": "", "place": "Puckenhof"}]}
    d["history"] = [{"at": 5, "by": "Anna", "action": "vorgelegt", "contentHash": "", "note": "",
                     "snapshot": snap}]
    m = meeting_from_json(d)
    assert m.approval.status == "zur_freigabe"
    assert not approval.is_approved(m) and not approval.was_approved(m)
    assert approval.approval_note(m) == "Zur Freigabe vorgelegt"
    assert approval.after_edit(m, m.copy(title="Neu"), "Ben").approval.status == "zur_freigabe"
    back = meeting_to_json(m)
    assert back["approval"]["status"] == "zur_freigabe"
    assert back["approval"]["signatures"][0]["place"] == "Puckenhof"
    assert approval.read_snapshot(m.history[0].snapshot)["minuteTaker"] == "Ben"
    assert meeting_from_json({**d, "approval": {"status": "irgendwas"}}).approval.status == "entwurf"


# ---------------------------------------------------------------- Prüfsumme

def test_pruefsumme_gleich_wie_app():
    for c in GOLDEN["cases"]:
        m = meeting_from_json(c["meeting"])
        assert approval.canonical_json(m) == c["canonical"], c["name"]
        assert approval.content_hash(m) == c["contentHash"], c["name"]


def test_pruefsumme_umfang():
    m = sample()
    h = approval.content_hash(m)
    assert approval.content_hash(m.copy(tasks=[TaskItem("Plan verschicken", "Anna", "15.12.2026", True, id="t1")])) == h
    assert approval.content_hash(m.copy(speakers=[Speaker(0, "Anna"), Speaker(1, "Bernd")])) == h
    assert approval.content_hash(m.copy(title="Teamsitzung!")) != h
    assert approval.content_hash(m.copy(segments=m.segments[:1])) != h


def test_freigeben_und_aendern():
    m = approval.approve(sample(), "Anna Schmidt", "data:image/png;base64," + PNG, now=1796306400000)
    assert approval.approval_valid(m) and m.approval.signature == PNG
    assert [(h.action, h.by) for h in m.history] == [("freigegeben", "Anna Schmidt")]
    edited = approval.after_edit(m, m.copy(title="Neu"), "Ben", now=1796310000000)
    assert edited.approval.status == "entwurf" and edited.approval.by == "Anna Schmidt"
    last = edited.history[-1]
    assert (last.action, last.by, last.note, last.content_hash) == ("geändert", "Ben", "nach Freigabe geändert",
                                                                    m.approval.content_hash)
    assert approval.read_snapshot(last.snapshot)["title"] == "Teamsitzung"
    # nur abgehakt: Freigabe bleibt
    ticked = approval.after_edit(m, m.copy(tasks=[TaskItem("Plan verschicken", "Anna", "15.12.2026", True, id="t1")]), "Ben")
    assert approval.approval_valid(ticked) and len(ticked.history) == 1
    with pytest.raises(ValueError):
        approval.approve(sample(), "  ")
    with pytest.raises(ValueError):
        approval.approve(sample(), "Anna", base64.b64encode(b"GIF89a").decode())


# ---------------------------------------------------------------- Exporte

def _texts(m, tmp_path):
    files = export.export_all(m, tmp_path / "out")
    md = files["md"].read_text("utf-8")
    from docx import Document
    doc = Document(str(files["docx"]))
    docx = "\n".join(p.text for p in doc.paragraphs)
    pics = len(doc.inline_shapes)
    pdf = files["pdf"].read_bytes()
    return md, docx, pics, pdf


def test_export_vermerke(tmp_path):
    m = approval.approve(sample(consent=MeetingConsent("gesprochen", 1796302800000, audio_start=0, audio_end=12.4)),
                         "Anna Schmidt", PNG, now=1796306400000)
    md, docx, pics, pdf = _texts(m, tmp_path)
    when = approval.format_at(1796306400000)
    line = f"Freigegeben von Anna Schmidt am {when} · Prüfsumme {m.approval.content_hash[:12]}"
    consent = f"Einwilligung der Anwesenden eingeholt am {approval.format_at(1796302800000)} (gesprochen, 0:00–0:12)"
    for text in (md, docx):
        assert line in text and consent in text
        assert text.index(consent) < text.index(line) < text.index("Erstellt mit Protokoll KI")
    assert pics == 1                                        # Unterschrift als Bild in Word
    assert b"/Subtype /Image" in pdf                         # und im PDF
    # weitere Unterzeichnende (von der App)
    m2 = m.copy(approval=Approval(**{**m.approval.__dict__, "signatures": [ApprovalSigner("Ben Kurz", 0, PNG)]}))
    md2, _, pics2, _ = _texts(m2, tmp_path)
    assert "Unterschrieben von Ben Kurz" in md2 and pics2 == 2


def test_export_entwurf_nach_aenderung(tmp_path):
    m = approval.approve(sample(), "Anna", PNG)
    changed = m.copy(summary=Summary("Anders."))              # Prüfsumme passt nicht mehr
    md, docx, pics, _ = _texts(changed, tmp_path)
    assert "Entwurf (geändert nach Freigabe)" in md and "Entwurf (geändert nach Freigabe)" in docx
    assert "Freigegeben von" not in md and pics == 0
    md, _, _, _ = _texts(sample(consent=MeetingConsent("abgehakt", 0, ["Anna", "Ben"])), tmp_path)
    assert "Einwilligung der Anwesenden eingeholt (abgehakt: Anna, Ben)" in md and "Freigegeben" not in md
    assert "Einwilligung" not in _texts(sample(), tmp_path)[0]


# ---------------------------------------------------------------- Weboberfläche (HTTP)

@pytest.fixture()
def web(tmp_path, monkeypatch):
    from pkpc import server
    app = server.App.__new__(server.App)
    app.settings = core.SettingsStore(tmp_path)
    app.settings.update(own_name="Anna Schmidt")
    app.lib = core.Library(tmp_path)
    app.docs = tmp_path / "docs"
    app.proc = core.Processor(app.lib, app.settings, app.docs)
    app.retention = core.Retention(app.lib, app.settings, tmp_path)
    app.token = "tok"
    app.lib.save(sample())
    srv = ThreadingHTTPServer(("127.0.0.1", 0), server.make_handler(app))
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    base = f"http://127.0.0.1:{srv.server_address[1]}"

    def call(path, body=None):
        req = urllib.request.Request(base + path, data=None if body is None else json.dumps(body).encode(),
                                     headers={"X-Token": "tok", "Content-Type": "application/json"})
        try:
            with urllib.request.urlopen(req) as r:
                return r.status, json.loads(r.read())
        except urllib.error.HTTPError as e:
            return e.code, json.loads(e.read())
    yield app, call
    srv.shutdown()


def test_freigabe_ueber_weboberflaeche(web):
    app, call = web
    st, d = call("/api/meeting/m1")
    assert st == 200 and d["approvalValid"] is False and "approval" not in d
    st, r = call("/api/meeting/m1/approve", {"by": "", "signature": "data:image/png;base64," + PNG})
    assert st == 200 and r["approvalValid"] and r["approval"]["by"] == "Anna Schmidt"   # Name aus den Einstellungen
    d = call("/api/meeting/m1")[1]
    assert d["approval"]["status"] == "freigegeben" and d["approval"]["contentHash"] == d["contentHash"]
    assert d["history"][0]["action"] == "freigegeben"
    md = Path(d["files"]["md"]).read_text("utf-8")
    assert f"Prüfsumme {d['contentHash'][:12]}" in md
    # Abhaken ändert nichts an der Freigabe
    call("/api/meeting/m1/update", {"taskDone": {"t1": True}})
    assert call("/api/meeting/m1")[1]["approvalValid"]
    # ungültige Unterschrift
    st, r = call("/api/meeting/m1/approve", {"by": "X", "signature": "data:image/jpeg;base64,AAAA"})
    assert st == 400 and "PNG" in r["error"]


def test_aenderung_nach_freigabe_ueber_weboberflaeche(web):
    app, call = web
    call("/api/meeting/m1/approve", {"by": "Anna Schmidt"})
    approved_hash = call("/api/meeting/m1")[1]["contentHash"]
    for body in ({"title": "Teamsitzung (korrigiert)"},
                 {"task": {"id": "t1", "text": "Plan verschicken bis Freitag", "owner": "Anna", "due": "15.12.2026"}},
                 {"speakers": [{"id": 0, "name": "Anna Schmidt"}]},
                 {"segmentText": {"index": 0, "text": "Guten Morgen zusammen."}}):
        call("/api/meeting/m1/approve", {"by": "Anna Schmidt"})
        st, _ = call("/api/meeting/m1/update", body)
        d = call("/api/meeting/m1")[1]
        assert st == 200 and d["approval"]["status"] == "entwurf" and not d["approvalValid"], body
        assert d["history"][-1]["action"] == "geändert" and d["history"][-1]["note"] == "nach Freigabe geändert"
        assert d["history"][-1]["by"] == "Anna Schmidt"
        assert approval.read_snapshot(d["history"][-1]["snapshot"]) is not None
    d = call("/api/meeting/m1")[1]
    assert [h["action"] for h in d["history"]] == ["freigegeben", "freigegeben", "geändert"] + ["freigegeben", "geändert"] * 3
    assert d["history"][2]["contentHash"] == approved_hash
    md = Path(d["files"]["md"]).read_text("utf-8")
    assert "Entwurf (geändert nach Freigabe)" in md
    # Neu erstellen hebt die Freigabe ebenfalls auf
    call("/api/meeting/m1/approve", {"by": "Anna Schmidt"})
    app.proc.enqueue = lambda mid, summary_only=False: None
    assert call("/api/process", {"id": "m1", "summaryOnly": True})[0] == 200
    m = app.lib.get("m1")
    assert m.approval.status == "entwurf" and m.history[-1].note == "nach Freigabe neu erstellt"


def test_freigabe_nur_fuer_fertige_protokolle(web):
    app, call = web
    app.lib.update("m1", lambda m: m.copy(status="RECORDED"))
    st, r = call("/api/meeting/m1/approve", {"by": "Anna"})
    assert st == 400 and "fertige" in r["error"]


# ---------------------------------------------------------------- Paket fürs Handy

def test_paket_hin_und_zurueck(tmp_path):
    m = approval.approve(sample(consent=MeetingConsent("abgehakt", 5, ["Anna"])), "Anna", PNG)
    m = approval.after_edit(m, m.copy(title="Neu"), "Ben")
    m = m.copy(approval=Approval(**{**m.approval.__dict__, "signatures": [ApprovalSigner("Ben", 7, PNG)]}))
    p = package.write(tmp_path / "x.protokoll", package.Package(m), None)
    got = package.read(p, None).meeting
    assert got.consent == m.consent and got.approval == m.approval and got.history == m.history
    with zipfile.ZipFile(p) as z:
        raw = json.loads(z.read("protokoll.json"))["meeting"]
    assert raw["approval"]["signatures"][0]["by"] == "Ben"
