"""Datenschutz am PC: Löschfristen, Löschprotokoll, geschwärzter Export, Logbuch des Hausservers."""
import json
import os
import time
from datetime import datetime
from pathlib import Path

import numpy as np
import pytest

from pkpc import audio, core, export, redact
from pkpc.model import Meeting, MeetingVersion, Segment, Speaker, Summary, TaskItem, Topic

DAY = 24 * 3600
NOW = datetime(2026, 12, 3, 12, 0).timestamp()          # feste „Uhr“ für die Fristen
NAMES = ["Lena Schulz", "Lena", "Schulz", "Jonas Becker", "Becker", "Kaya", "0171 1234567"]


def ms(days_ago: float) -> int:
    return int((NOW - days_ago * DAY) * 1000)


def make_lib(tmp_path):
    root = tmp_path / "data"
    root.mkdir()
    return root, core.Library(root), core.SettingsStore(root)


def add_meeting(lib: core.Library, days_ago: float, title="Fallbesprechung Lena Schulz", status="DONE",
                with_audio=True, **kw) -> Meeting:
    m = lib.create(title, status=status, created_at=ms(days_ago))
    if with_audio:
        audio.write_wav(m.audio_file, np.zeros(16000, dtype=np.float32))
    m = m.copy(segments=[Segment(0, 0, 2, "Lena Schulz ist gut angekommen.")],
               speakers=[Speaker(0, "Jonas Becker")], **kw)
    return lib.save(m)


def log_text(root: Path) -> str:
    f = root / "loeschprotokoll.jsonl"
    return f.read_text("utf-8") if f.exists() else ""


# ------------------------------------------------------------------ Regeln (wie RetentionRules.kt)

def test_is_expired_like_app():
    now = ms(0)
    assert not core.is_expired(ms(40), now, 0)               # aus
    assert core.is_expired(ms(30), now, 30)                  # genau 30 volle Tage
    assert not core.is_expired(ms(29.9), now, 30)
    assert not core.is_expired(ms(-1), now, 7)              # Zukunft (Uhr verstellt)
    assert not core.is_expired(0, now, 7)                    # ohne Zeitstempel


# ------------------------------------------------------------------ Aufnahmen löschen

def test_audio_deleted_after_period_protocol_kept(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    settings.update(audio_retention_days=30)
    old = add_meeting(lib, 31)
    young = add_meeting(lib, 5)
    pending = add_meeting(lib, 60, status="RECORDED")        # noch nicht ausgewertet: nie anrühren
    user_file = tmp_path / "Downloads" / "aufnahme.m4a"      # Originaldatei der Nutzerin
    user_file.parent.mkdir()
    user_file.write_bytes(b"original")
    lib.save(old, {"source": "file", "sourceFile": str(user_file)})
    rewritten = []
    ret = core.Retention(lib, settings, root, rewrite=lambda m: rewritten.append(m.id), clock=lambda: NOW)

    assert ret.affected(30, 0) == {"meetings": 0, "audio": 1}
    assert ret.apply() == {"meetings": 0, "audio": 1}
    m = lib.get(old.id)
    assert m.audio_deleted and not Path(old.audio_file).exists()
    assert m.segments and m.segments[0].text.startswith("Lena")          # Transkript bleibt
    assert Path(young.audio_file).exists() and Path(pending.audio_file).exists()
    assert user_file.read_bytes() == b"original"
    # zweiter Lauf: nichts mehr zu tun
    assert ret.apply() == {"meetings": 0, "audio": 0}
    # im gespeicherten Stand vermerkt
    data = json.loads((lib.root / old.id / "meeting.json").read_text("utf-8"))
    assert data["meeting"]["audioDeleted"] is True
    entries = ret.log.entries()
    assert entries == [{"time": int(NOW * 1000), "meeting": old.id, "what": "Aufnahme", "reason": "Frist 30 Tage"}]


def test_audio_deletion_also_removes_tracks_and_rewrites_phone_file(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    settings.update(audio_retention_days=7)
    m = add_meeting(lib, 8)
    d = lib.root / m.id
    for name in ("mic.wav", "system.wav", "zweispur.npz"):
        (d / name).write_bytes(b"x" * 100)
    out = tmp_path / "Dokumente" / "2026 Fall"
    out.mkdir(parents=True)
    phone = out / "Fall (fürs Handy).protokoll"
    phone.write_bytes(b"zip mit audio")
    lib.save(m, {"tracks": {"mic": str(d / "mic.wav"), "system": str(d / "system.wav")},
                 "folder": str(out), "files": {"phone": str(phone)}})
    rewritten = []
    core.Retention(lib, settings, root, rewrite=lambda x: rewritten.append(x.id), clock=lambda: NOW).apply()
    assert not any((d / n).exists() for n in ("audio.wav", "mic.wav", "system.wav", "zweispur.npz"))
    assert (d / "meeting.json").exists()
    assert rewritten == [m.id] and not phone.exists()        # alte Datei überschrieben, neu ohne Audio


def test_wipe_overwrites_before_unlink(tmp_path):
    f = tmp_path / "audio.wav"
    f.write_bytes(b"geheime Aufnahme" * 1000)
    twin = tmp_path / "zweiter-name.wav"
    os.link(f, twin)                       # zweiter Verzeichniseintrag auf denselben Inhalt
    assert core.wipe_file(f)
    assert not f.exists()
    data = twin.read_bytes()
    assert len(data) == 16000 and set(data) == {0}
    assert core.wipe_file(tmp_path / "gibt-es-nicht.wav")


# ------------------------------------------------------------------ ganze Besprechung löschen

def test_whole_meeting_deletes_only_app_files(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    settings.update(meeting_retention_days=90, audio_retention_days=7)
    m = add_meeting(lib, 100)
    out = tmp_path / "Dokumente" / "2026-08-25 Fallbesprechung"
    out.mkdir(parents=True)
    app_files = {k: out / f"Fallbesprechung.{k}" for k in ("docx", "pdf", "md")}
    app_files["phone"] = out / "Fallbesprechung (fürs Handy).protokoll"
    app_files["redacted-docx"] = out / "Fallbesprechung (geschwärzt).docx"
    for p in app_files.values():
        p.write_bytes(b"inhalt")
    mine = out / "Meine Notizen.docx"                        # Datei der Nutzerin im selben Ordner
    mine.write_bytes(b"privat")
    elsewhere = tmp_path / "anderswo.docx"
    elsewhere.write_bytes(b"x")
    lib.save(m, {"folder": str(out), "files": {k: str(v) for k, v in app_files.items()}})
    ret = core.Retention(lib, settings, root, clock=lambda: NOW)

    assert ret.affected(7, 90) == {"meetings": 1, "audio": 0}
    assert ret.apply() == {"meetings": 1, "audio": 0}
    assert lib.get(m.id) is None and not (lib.root / m.id).exists()
    assert not any(p.exists() for p in app_files.values())
    assert mine.read_bytes() == b"privat" and out.is_dir()   # fremde Datei und Ordner bleiben
    assert elsewhere.exists()
    # neu geladen: weg
    assert core.Library(root).get(m.id) is None
    e = ret.log.entries()[0]
    assert e["meeting"] == m.id and e["what"] == "Besprechung und 5 Ausgabedateien" and e["reason"] == "Frist 90 Tage"


def test_empty_output_folder_is_removed(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    settings.update(meeting_retention_days=365)
    m = add_meeting(lib, 400)
    out = tmp_path / "out" / "Fall"
    out.mkdir(parents=True)
    (out / "Fall.md").write_text("x")
    lib.save(m, {"folder": str(out), "files": {"md": str(out / "Fall.md")}})
    core.Retention(lib, settings, root, clock=lambda: NOW).apply()
    assert not out.exists()


def test_keep_flag_and_active_meetings_are_exempt(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    settings.update(meeting_retention_days=90, audio_retention_days=7)
    kept = add_meeting(lib, 500)
    lib.save(kept, {"keep": True})
    running = add_meeting(lib, 500, status="TRANSCRIBING")
    queued = add_meeting(lib, 500)
    ret = core.Retention(lib, settings, root, busy=lambda mid: mid == queued.id, clock=lambda: NOW)
    assert ret.apply() == {"meetings": 0, "audio": 0}
    assert all(lib.get(x.id) for x in (kept, running, queued))
    assert Path(kept.audio_file).exists()
    assert log_text(root) == ""
    lib.save(lib.get(kept.id), {"keep": False})
    assert ret.apply()["meetings"] == 1                       # nur die nicht mehr ausgenommene
    assert lib.get(kept.id) is None and lib.get(running.id) and lib.get(queued.id)


def test_approved_protocol_is_never_deleted_but_audio_is(tmp_path):
    from pkpc.model import Approval
    root, lib, settings = make_lib(tmp_path)
    settings.update(meeting_retention_days=90, audio_retention_days=30)
    m = add_meeting(lib, 500, approval=Approval(status="freigegeben", by="Leitung", at=ms(400)))
    draft = add_meeting(lib, 500, approval=Approval(status="entwurf", by="Leitung", at=ms(400)))
    ret = core.Retention(lib, settings, root, clock=lambda: NOW)
    assert ret.apply() == {"meetings": 1, "audio": 1}
    assert lib.get(draft.id) is None
    kept = lib.get(m.id)
    assert kept and kept.audio_deleted and not Path(m.audio_file).exists()


def test_settings_off_deletes_nothing(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    add_meeting(lib, 5000)
    assert core.Retention(lib, settings, root, clock=lambda: NOW).apply() == {"meetings": 0, "audio": 0}


def test_deletion_log_has_no_content_and_exports_csv(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    settings.update(meeting_retention_days=90, audio_retention_days=30)
    a = add_meeting(lib, 100, title="Hilfeplan Lena Schulz, Tel. 0171 1234567")
    b = add_meeting(lib, 40, title="Übergabe Herr Becker")
    ret = core.Retention(lib, settings, root, clock=lambda: NOW)
    ret.apply()
    raw = log_text(root)
    for name in NAMES + ["Hilfeplan", "Übergabe", "Herr"]:
        assert name not in raw
    assert a.id in raw and b.id in raw
    csv = ret.log.csv()
    lines = csv.split("\r\n")
    assert lines[0] == "Datum;Besprechung (Kennung);Gelöscht;Grund"
    assert len([x for x in lines if x]) == 3
    assert "03.12.2026 12:00" in csv and "Frist 90 Tage" in csv and "Frist 30 Tage" in csv
    for name in NAMES:
        assert name not in csv


def test_manual_delete_via_app_logs_and_keeps_outputs(tmp_path, monkeypatch):
    from pkpc import server
    root, lib, settings = make_lib(tmp_path)
    m = add_meeting(lib, 1)
    out = tmp_path / "out"
    out.mkdir()
    (out / "Fall.docx").write_bytes(b"x")
    lib.save(m, {"folder": str(out), "files": {"docx": str(out / "Fall.docx")}})
    app = server.App.__new__(server.App)
    app.lib, app.settings = lib, settings
    app.retention = core.Retention(lib, settings, root)
    app.set_keep(m.id, True)
    assert app.retention.kept(m.id) and core.Library(root).extra[m.id]["keep"] is True
    app.delete_meeting(m.id)
    assert lib.get(m.id) is None and (out / "Fall.docx").exists()
    assert app.retention.log.entries()[0]["reason"] == "von Hand gelöscht"


# ------------------------------------------------------------------ geschwärzter Export

def sensitive_meeting() -> Meeting:
    return Meeting(
        id="r-1", title="Hilfeplangespräch Lena Schulz", created_at=ms(1), status="DONE",
        template="HILFEPLANGESPRAECH", mode="ERGEBNIS", chair="Frau Kaya", minute_taker="Jonas Becker",
        location="Hauptstraße 5, 10115 Berlin",
        speakers=[Speaker(0, "Jonas Becker"), Speaker(1, "Frau Kaya")],
        segments=[Segment(0, 0, 4, "Lena Schulz hat sich gut eingelebt, Telefon der Mutter 0171 1234567."),
                  Segment(1, 4, 9, "Herr Becker ruft die Mutter an, Mail an lena.mutter@example.de.")],
        summary=Summary("Lena Schulz hat sich gut eingelebt.",
                        [Topic("Eingewöhnung von Lena", ["Frau Kaya berichtet: Lena geht gern hin."])],
                        ["Becker übernimmt den Antrag"], ["Rückmeldung von Schulz offen"]),
        tasks=[TaskItem("Antrag für Lena Schulz stellen", "Jonas Becker", "Fr., 05.12.2026", id="t-1")],
        versions=[MeetingVersion("v1", "kurzfassung", text="## Kurz\n- Lena Schulz: gut eingelebt (Becker)"),
                  MeetingVersion("v2", "meine_aufgaben", role="Jonas Becker", text="- Antrag für Lena stellen",
                                 summary=Summary("Lena Schulz", [], [], []),
                                 tasks=[TaskItem("Lena anrufen", "Jonas Becker", "offen", id="vt")])],
        sensitive_terms=["Lena Schulz"],
    )


def all_text(m: Meeting) -> str:
    parts = [m.title, m.location, m.chair, m.minute_taker, m.summary.overview]
    parts += [s.name for s in m.speakers] + [g.text for g in m.segments] + m.summary.decisions + m.summary.open_points
    parts += [t.title for t in m.summary.topics] + [p for t in m.summary.topics for p in t.points]
    parts += [x for t in m.tasks for x in (t.text, t.owner)]
    for v in m.versions:
        parts += [v.text, v.role] + ([v.summary.overview] if v.summary else []) + [t.text for t in v.tasks]
        parts += [t.owner for t in v.tasks]
    return "\n".join(parts)


def test_redact_covers_everything_with_consistent_labels():
    m = sensitive_meeting()
    terms = [s["term"] for s in redact.suggested_terms(m)]
    assert terms == ["Lena Schulz", "Jonas Becker", "Frau Kaya"]          # erkannt + Teilnehmende
    r = redact.redact(m, terms=terms)
    text = all_text(r)
    for name in NAMES + ["Mutter@", "example.de", "Hauptstraße"]:
        assert name not in text, name
    assert r.title == "Hilfeplangespräch Person A"
    assert r.speakers[0].name == "Person B" and r.speakers[1].name == "Person C"
    assert r.minute_taker == "Person B" and r.chair == "Person C"
    assert r.tasks[0].owner == "Person B" and r.tasks[0].text == "Antrag für Person A stellen"
    assert r.versions[1].role == "Person B" and r.versions[1].tasks[0].text == "Person A anrufen"
    assert r.location == "[Adresse]" and "[E-Mail]" in r.segments[1].text and "[Telefon]" in r.segments[0].text
    assert r.sensitive_terms == []
    # Teilnehmende ohne ausdrückliche Auswahl bleiben (wie die App)
    assert redact.redact(m).speakers[0].name == "Jonas Becker"


def test_preview_like_app_and_keep_and_add():
    m = sensitive_meeting()
    p = redact.preview(m, ["Becker"])
    found = dict(p)
    assert p[0] == ("Lena Schulz", "Person A")                            # Titel zuerst
    assert found["0171 1234567"] == "[Telefon]" and found["Jonas Becker"] == "Person B"
    assert len(p) == len({o.lower() for o, _ in p})                       # jede Fundstelle einmal
    # abgewählte Fundstelle bleibt stehen, andere werden weiter geschwärzt
    r = redact.redact(m, keep=["0171 1234567"])
    assert "0171 1234567" in r.segments[0].text and "Person A" in r.segments[0].text
    assert "0171 1234567" not in dict(redact.preview(m, keep=["0171 1234567"]))
    # Begriff abgewählt (nicht in terms): bleibt stehen
    assert "Lena Schulz" in redact.redact(m, terms=[]).summary.overview
    # eigener Begriff hinzugefügt
    assert "[geschwärzt]" in redact.redact(m, extra_terms=["antrag"]).tasks[0].text


def test_export_redacted_files_contain_no_names(tmp_path):
    import docx
    m = sensitive_meeting()
    terms = [s["term"] for s in redact.suggested_terms(m)]
    files = export.export_redacted(m, tmp_path / "out", "Kita Sonnenschein", terms=terms)
    assert set(files) >= {"redacted-docx", "redacted-pdf", "redacted-md", "redacted-version1-md",
                          "redacted-version2-md"}
    assert files["redacted-docx"].name == "Hilfeplangespräch Person A (geschwärzt).docx"
    assert files["redacted-pdf"].name.endswith("(geschwärzt).pdf") and files["redacted-pdf"].stat().st_size > 500
    texts = [files["redacted-md"].read_text("utf-8"), files["redacted-version1-md"].read_text("utf-8"),
             files["redacted-version2-md"].read_text("utf-8")]
    d = docx.Document(str(files["redacted-docx"]))
    texts.append("\n".join(p.text for p in d.paragraphs))
    texts.append("\n".join(c.text for t in d.tables for row in t.rows for c in row.cells))
    blob = "\n".join(texts)
    assert "Person A" in blob and "Person B" in blob
    for name in NAMES:
        assert name not in blob, name
    for f in files.values():
        assert "Lena" not in f.name and "Schulz" not in f.name


def test_write_outputs_keeps_redacted_files_listed(tmp_path):
    root, lib, settings = make_lib(tmp_path)
    m = lib.save(sensitive_meeting().copy(versions=[]))
    proc = core.Processor(lib, settings, tmp_path / "docs")
    files = proc.write_outputs(m)
    folder = Path(lib.extra[m.id]["folder"])
    red = export.export_redacted(m, folder, terms=["Lena Schulz"])
    lib.save(m, {"files": {**lib.extra[m.id]["files"], **{k: str(v) for k, v in red.items()}}})
    proc.write_outputs(lib.get(m.id).copy(title="Hilfeplangespräch neu"))     # Ordner wird umbenannt
    listed = lib.extra[m.id]["files"]
    assert "redacted-docx" in listed and Path(listed["redacted-docx"]).exists()
    assert "docx" in files


# ------------------------------------------------------------------ Hausserver

def test_haus_log_pruning(tmp_path):
    from pkpc import hausserver
    log = tmp_path / "hausserver.log"
    now = time.mktime(time.strptime("2026-12-03 12:00:00", "%Y-%m-%d %H:%M:%S"))
    log.write_text(
        "2026-10-01 08:00:00,123 INFO Auftrag a1 angenommen\n"
        "2026-10-20 08:00:00,000 ERROR Anfrage fehlgeschlagen\n"
        "Traceback (most recent call last):\n  File x\n"
        "2026-11-20 09:00:00,000 INFO Auftrag b2 angenommen\n"
        "  Fortsetzung\n"
        "2026-12-03 11:00:00,000 INFO Gerät c3 gekoppelt\n", "utf-8")
    assert hausserver.prune_log(log, 30, now) == 2
    assert log.read_text("utf-8") == ("2026-11-20 09:00:00,000 INFO Auftrag b2 angenommen\n  Fortsetzung\n"
                                      "2026-12-03 11:00:00,000 INFO Gerät c3 gekoppelt\n")
    assert hausserver.prune_log(log, 30, now) == 0
    assert hausserver.prune_log(log, 1, now) == 1
    assert hausserver.prune_log(tmp_path / "fehlt.log", 30, now) == 0


def test_haus_admin_log_retention_and_sweep(tmp_path, monkeypatch):
    import threading
    from pkpc import catalog, hausclient, hausserver, templates as tpl

    class Proc:
        def __init__(self, lib, settings):
            self.lib, self.queued, self.current = lib, set(), None
            self.cancelled = threading.Event()

        def enqueue(self, mid, summary_only=False):
            pass

        def cancel(self):
            pass

    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), Proc)
    try:
        assert haus.cfg.log_retention_days == 30                     # Standard
        srv = hausserver.serve(haus, "127.0.0.1", 0)
        c = hausclient.HausClient(f"https://127.0.0.1:{srv.server_address[1]}", haus.fingerprint)
        key = haus.cfg.data["adminKey"]
        st, raw = c._req("POST", f"/admin/settings?t={key}", json.dumps({"logRetentionDays": 7}).encode())
        assert st == 200 and json.loads(raw)["logRetentionDays"] == 7
        assert json.loads((tmp_path / "haus" / "hausserver.json").read_text())["logRetentionDays"] == 7
        st, raw = c._req("GET", "/admin", headers={"X-Admin-Key": key})
        assert b'id="logret"' in raw and b'value="7"' in raw
        srv.shutdown()
        # Reste ohne Auftrag: Besprechung, Vorlage aus einem Paket, temporäre Datei
        lib = haus.jobs.lib
        orphan = lib.create("Rest", status="DONE")
        lib.templates.save(tpl.CustomTemplate(id="u-1", name="Vom Handy"))
        stale = haus.work / "tmpabc.protokoll"
        stale.write_bytes(b"x")
        os.utime(stale, (time.time() - 3 * DAY, time.time() - 3 * DAY))
        assert haus.jobs.sweep() == 3
        assert lib.get(orphan.id) is None and not lib.templates.templates and not stale.exists()
        assert not (haus.work / "meetings" / orphan.id).exists()
    finally:
        import shutil
        shutil.rmtree(haus.work, ignore_errors=True)
