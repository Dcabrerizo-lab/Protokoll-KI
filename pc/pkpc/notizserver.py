"""Server-Schnittstelle für Ordner und Sprachnotizen (notiz.py), eingebunden in server.py.

GET  /api/folders                         Ordner mit Anzahl und offenen Aufgaben, Papierkorb
GET  /api/folder/<id>                     Ordner, Einträge (chronologisch), offene Aufgaben
POST /api/folders/create                  {name, type}
POST /api/folder/<id>/update              {name?, type?, archived?}
POST /api/folder/<id>/delete              Einträge in den Papierkorb, Ordner weg
POST /api/folder/<id>/export              {format: "pdf"|"docx"|"protokoll"} → Dateien im Ergebnisordner
POST /api/meeting/<id>/folder             {folderId} ("" = ohne Ordner)
POST /api/note/start                      {folderId, device?} Sprachnotiz am PC-Mikrofon
POST /api/note/from-meeting               {id, folderId?} vorhandene Aufnahme (z. B. hochgeladen) als Notiz verarbeiten
POST /api/trash/restore|delete            {id}
POST /api/trash/empty
"""
from __future__ import annotations

import re
import time
from pathlib import Path

from . import export, notiz, package


def handle(h, app, method: str, p: str) -> bool:
    """True, wenn der Pfad hierher gehört (Antwort ist dann geschickt)."""
    if not (p.startswith("/api/folder") or p.startswith("/api/note/") or p.startswith("/api/trash")
            or re.fullmatch(r"/api/meeting/[\w-]+/folder", p)):
        return False
    try:
        if method == "GET":
            if p == "/api/folders":
                h._json(folders(app))
                return True
            m = re.fullmatch(r"/api/folder/([\w-]+)", p)
            if m:
                d = folder_detail(app, m.group(1))
                h._json(d if d else {"error": "not found"}, 200 if d else 404)
                return True
            h._json({"error": "not found"}, 404)
            return True
        b = h._body()
        if p == "/api/folders/create":
            if not notiz.clean_name(b.get("name")):
                raise ValueError("Bitte einen Namen eingeben.")
            f = app.lib.folders.create(str(b.get("name") or ""), str(b.get("type") or ""))
            h._json(notiz.folder_to_json(f))
            return True
        m = re.fullmatch(r"/api/folder/([\w-]+)/(update|delete|export)", p)
        if m:
            fid, action = m.groups()
            if not app.lib.folders.get(fid):
                h._json({"error": "not found"}, 404)
                return True
            if action == "update":
                kw = {k: b[k] for k in ("name", "type", "archived") if k in b}
                h._json(notiz.folder_to_json(app.lib.folders.update(fid, **kw)))
            elif action == "delete":
                h._json({"moved": app.lib.delete_folder(fid)})
            else:
                h._json(export_folder(app, fid, str(b.get("format") or "pdf")))
            return True
        m = re.fullmatch(r"/api/meeting/([\w-]+)/folder", p)
        if m:
            fid = str(b.get("folderId") or "")
            if fid and not app.lib.folders.get(fid):
                h._json({"error": "Ordner nicht gefunden."}, 400)
                return True
            app.lib.update(m.group(1), lambda x: x.copy(folder_id=fid))
            h._json({})
            return True
        if p == "/api/note/start":
            h._json(*start_note(app, b))
            return True
        if p == "/api/note/from-meeting":
            h._json(*note_from_meeting(app, b))
            return True
        if p in ("/api/trash/restore", "/api/trash/delete"):
            mid = str(b.get("id") or "")
            if p.endswith("restore"):
                ok = app.lib.restore_from_trash(mid) is not None
                h._json({"ok": ok})
            else:
                app.lib.delete_from_trash(mid)
                app.retention.log.add(mid, "Besprechung", "von Hand gelöscht")
                h._json({"ok": True})
            return True
        if p == "/api/trash/empty":
            gone = app.lib.purge_trash(int(time.time() * 1000), everything=True)
            for mid in gone:
                app.retention.log.add(mid, "Besprechung", "von Hand gelöscht")
            h._json({"deleted": len(gone)})
            return True
        h._json({"error": "not found"}, 404)
        return True
    except (ValueError, KeyError) as e:
        h._json({"error": str(e)}, 400)
        return True


def folders(app) -> dict:
    ms = app.lib.all()
    c = notiz.counts(ms)
    out = []
    for f in notiz.sorted_folders(app.lib.folders.all()):
        out.append({**notiz.folder_to_json(f), "count": c.get(f.id, 0), "typeLabel": notiz.type_label(f.type),
                    "openTasks": len(notiz.open_tasks(f.id, ms))})
    return {"folders": out, "trash": app.lib.trash(), "types": [{"id": t, "label": notiz.TYPE_LABELS[t]} for t in notiz.TYPES]}


def folder_detail(app, fid: str) -> dict | None:
    f = app.lib.folders.get(fid)
    if not f:
        return None
    ms = app.lib.all()
    items = notiz.entries(fid, ms)
    return {"folder": {**notiz.folder_to_json(f), "typeLabel": notiz.type_label(f.type)},
            "entries": [{**app.meeting_brief(m), "overview": m.summary.overview,
                         "templateLabel": (app.lib.custom_template(m).doc_title if app.lib.custom_template(m) else "")}
                        for m in reversed(items)],
            "openTasks": [{"meetingId": m.id, "meetingTitle": m.title, "taskId": t.id, "text": t.text, "owner": t.owner,
                           "due": t.due} for m, t in notiz.open_tasks(fid, ms)]}


def export_folder(app, fid: str, fmt: str) -> dict:
    """Verlauf als PDF/Word (ein Dokument) oder alle Einträge als .protokoll in docs/Ordner/<Name>."""
    f = app.lib.folders.get(fid)
    target = Path(app.docs) / "Ordner" / export.sanitize_file_name(f.name)
    target.mkdir(parents=True, exist_ok=True)
    ms = app.lib.all()
    if fmt == "protokoll":
        paths = []
        for m in notiz.entries(fid, ms):
            ex = app.lib.extra.get(m.id, {})
            custom = app.lib.custom_template(m)
            pkg = package.Package(m, ex.get("language") or app.settings.value.language, app.proc.vocab(m.id),
                                  app.settings.value.organization, created_by="pc",
                                  templates=[custom] if custom and not notiz.is_builtin(custom.id) else [],
                                  folder=notiz.folder_ref(f))
            audio = Path(m.audio_file) if m.audio_file and Path(m.audio_file).exists() else None
            day = time.strftime("%Y-%m-%d %H-%M", time.localtime(m.created_at / 1000))
            paths.append(str(package.write(target / f"{day} {export.sanitize_file_name(m.title)}{package.EXT}", pkg,
                                           audio, app.lib.dir_for(m.id))))
        return {"files": paths, "folder": str(target)}
    en = (app.settings.value.ui_language or "") == "en"
    v = notiz.verlauf(f, ms, int(time.time() * 1000), en=en)
    files = export.export_all(v, target, app.settings.value.organization)
    keep = {"pdf": "pdf", "docx": "docx"}.get(fmt)
    out = {k: str(p) for k, p in files.items() if keep is None or k == keep}
    return {"files": list(out.values()), "folder": str(target)}


def start_note(app, b: dict) -> tuple[dict, int]:
    """Sprachnotiz am PC-Mikrofon: wie eine Aufnahme, aber kind=note und Vorlage der Branche; nach dem Stopp
    verarbeitet server.stop_recording sie sofort."""
    if app.recording():
        return {"error": "Es läuft bereits eine Aufnahme."}, 400
    fid = str(b.get("folderId") or "")
    folder = app.lib.folders.get(fid)
    if fid and not folder:
        return {"error": "Ordner nicht gefunden."}, 400
    branche = app.settings.value.branche
    now = int(time.time() * 1000)
    mt = app.lib.create(notiz.note_title(branche, folder.name if folder else "", now), status="RECORDING", created_at=now)
    mt = app.lib.save(mt.copy(kind=notiz.KIND_NOTE, folder_id=fid, expected_speakers=1, mode="ERGEBNIS",
                              template="ALLGEMEIN", custom_template_id=notiz.template_id(branche), template_chosen=True),
                      {"source": "pc-mic"})
    try:
        app.online.stop_preview()
        dev = b.get("device")
        app.rec.start(mt.id, Path(mt.audio_file), int(dev) if dev not in (None, "") else None)
    except Exception as e:  # noqa: BLE001
        app.lib.delete(mt.id)
        return {"error": f"Das Mikrofon konnte nicht gestartet werden. ({e})"}, 400
    return {"id": mt.id}, 200


def note_from_meeting(app, b: dict) -> tuple[dict, int]:
    """Vorhandene Aufnahme (hochgeladen, importiert) als Sprachnotiz verarbeiten."""
    mid = str(b.get("id") or "")
    m = app.lib.get(mid)
    if m is None:
        return {"error": "Besprechung nicht gefunden."}, 404
    if m.status in ("RECORDING", "QUEUED", "TRANSCRIBING", "SUMMARIZING"):
        return {"error": "Die Aufnahme wird gerade verarbeitet."}, 400
    fid = str(b.get("folderId") if "folderId" in b else m.folder_id)
    if fid and not app.lib.folders.get(fid):
        return {"error": "Ordner nicht gefunden."}, 400
    branche = app.settings.value.branche
    app.lib.update(mid, lambda x: x.copy(kind=notiz.KIND_NOTE, folder_id=fid, expected_speakers=1, mode="ERGEBNIS",
                                         template="ALLGEMEIN", custom_template_id=notiz.template_id(branche),
                                         template_chosen=True))
    app.proc.enqueue(mid)
    return {"id": mid}, 200
