"""Lokale Oberfläche: kleiner HTTP-Server nur auf 127.0.0.1, Fenster über pywebview."""
from __future__ import annotations

import json
import logging
import mimetypes
import os
import re
import secrets
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from dataclasses import replace

from . import __version__, approval, assistentserver, branchen, catalog, core, edits, fachserver, fachsystem, gaeste, hardware, online, package, recorder
from . import pcanbindung                 # Anbindungen am PC (standardmäßig aus)
from . import notiz, notizserver        # Ordner und Sprachnotizen
from .model import PROTOCOL_MODES, TEMPLATES, Meeting, clean_tags, meeting_from_json, meeting_to_json, people_of, safe_note_image
from .paths import app_data, clean_env, documents_dir, downloads_dir, resource
from .versions import LANGUAGE_NAMES, MEETING_LANGUAGES

log = logging.getLogger("pkpc")


class App:
    def __init__(self):
        root = app_data()
        self.settings = core.SettingsStore(root)
        self.lib = core.Library(root)
        self.docs = documents_dir()
        self.proc = core.Processor(self.lib, self.settings, self.docs)
        # Löschfristen: beim Start und danach stündlich
        self.retention = core.Retention(self.lib, self.settings, root, rewrite=self.proc.write_outputs,
                                        busy=lambda mid: mid in self.proc.queued or mid == self.proc.current)
        self.retention.start()
        self.rec = recorder.Recorder()
        self.online = online.OnlineRecorder()      # Online-Besprechung: Mikrofon + Systemton
        self.meeting_app: str | None = None         # erkanntes Besprechungsprogramm (nutzt gerade das Mikrofon)
        self.dl = catalog.Downloader()
        self.pending: list[dict] = []
        self.token = secrets.token_urlsafe(16)
        self.focus_requested = 0.0
        self._ids: dict[tuple[str, float], str | None] = {}
        self.last_seen = time.time()
        threading.Thread(target=self._watch_downloads, daemon=True).start()
        threading.Thread(target=self._watch_meetings, daemon=True).start()
        hardware.warm_up()

    def recording(self) -> bool:
        """Läuft eine Aufnahme (Mikrofon oder Online-Besprechung, nicht die Pegel-Vorschau)?"""
        return bool(self.rec.active or (self.online.active and not self.online.preview))

    def recorder_state(self) -> dict:
        if self.online.active and not self.online.preview:
            return self.online.state()
        return {**self.rec.state(), "online": False}

    def busy(self) -> bool:
        """Läuft gerade etwas, das nicht abgebrochen werden darf?"""
        return bool(self.recording() or self.proc.queued or self.dl.snapshot().get("running"))

    def _watch_meetings(self) -> None:
        """Besprechungsprogramm erkennen, das gerade das Mikrofon nutzt (Vorschlag „Online-Besprechung aufnehmen“)."""
        if os.environ.get("PK_NO_MEETING_DETECT") == "1":
            return
        while True:
            try:
                self.meeting_app = None if self.recording() else online.detect_meeting()
            except Exception:  # noqa: BLE001
                self.meeting_app = None
            time.sleep(5)

    def quit_when_idle(self, idle_sec: float = 300) -> None:
        """Im Browser-Betrieb (Linux): beenden, wenn kein Fenster mehr offen ist und nichts mehr läuft."""
        def loop():
            while True:
                time.sleep(15)
                if time.time() - self.last_seen > idle_sec and not self.busy():
                    logging.info("Kein Fenster mehr offen, Programm beendet sich.")
                    os._exit(0)
        threading.Thread(target=loop, daemon=True).start()

    # ------------------------------------------------------------ Download-Ordner beobachten

    def _watch_downloads(self) -> None:
        while True:
            try:
                self._scan()
            except Exception:  # noqa: BLE001
                log.exception("Download-Ordner")
            time.sleep(3)

    def _scan(self) -> None:
        d = downloads_dir()
        if not d or not self.settings.value.watch_downloads:
            self.pending = []
            return
        known = {self.lib.extra.get(m.id, {}).get("sourceFile") for m in self.lib.all()}
        seen = set(self.settings.value.seen_files)
        found = []
        limit = time.time() - 14 * 24 * 3600
        for f in d.glob(f"*{package.EXT}"):
            try:
                st = f.stat()
            except OSError:
                continue
            if st.st_mtime < limit or str(f) in known or str(f) in seen or "(fürs Handy)" in f.name:
                continue
            if time.time() - st.st_mtime < 2:      # wird evtl. noch geschrieben
                continue
            key = (str(f), st.st_mtime)
            if key not in self._ids:
                self._ids[key] = package.meeting_id(f)
            if self._ids[key] and self.lib.get(self._ids[key]):
                continue
            found.append({"path": str(f), "name": f.stem, "size": st.st_size, "time": int(st.st_mtime * 1000)})
        self.pending = sorted(found, key=lambda x: -x["time"])

    # ------------------------------------------------------------ Zustand

    def meeting_brief(self, m: Meeting) -> dict:
        f, text = self.lib.progress.get(m.id, (0.0, ""))
        return {"id": m.id, "title": m.title, "createdAt": m.created_at, "durationSec": m.duration_sec,
                "status": m.status, "progress": f, "progressText": text, "error": m.error,
                "mode": m.mode, "template": self.lib.template_id(m),
                "taskCount": len(m.tasks), "openTasks": sum(1 for t in m.tasks if not t.done),
                "speakerCount": len(m.speakers),
                "source": self.lib.extra.get(m.id, {}).get("source", ""),
                "keep": self.retention.kept(m.id), "audioDeleted": m.audio_deleted,
                "tags": list(m.tags), "people": people_of(m), "kind": m.kind, "folderId": m.folder_id}

    def state(self) -> dict:
        s = self.settings.value
        rec_set = catalog.recommended()
        active = self.proc.model_set()
        return {
            "version": __version__,
            "meetings": [self.meeting_brief(m) for m in self.lib.all()],
            "folders": [notiz.folder_to_json(f) for f in notiz.sorted_folders(self.lib.folders.all())],
            "recorder": self.recorder_state(),
            "meetingApp": self.meeting_app,
            "pending": self.pending,
            "models": {
                "ready": active is not None, "active": active.id if active else None,
                "recommended": rec_set.id, "ramGb": round(catalog.total_ram_gb(), 1),
                "hardware": hardware.summary_text(hardware.info()),
                "onGpu": hardware.gpu_fits(hardware.info(), (active or rec_set).llm.size, (active or rec_set).context),
                "sets": [{"id": x.id, "label": x.label, "description": x.description,
                          "bytes": x.download_bytes, "installed": catalog.is_installed(x)}
                         for x in catalog.SETS if x.id != "kompakt" or os.environ.get("PK_MODEL_SET") == "kompakt"],
                "download": self.dl.snapshot(),
                "extras": [{"id": x.id, "label": x.label, "description": x.description,
                            "bytes": x.download_bytes, "installed": catalog.is_installed(x)}
                           for x in catalog.EXTRAS],
            },
            # Besprechungssprachen zur Auswahl (Code, deutscher Name), Reihenfolge wie in versions.MEETING_LANGUAGES
            "meetingLanguages": [[c, LANGUAGE_NAMES.get(c, c)] for c in MEETING_LANGUAGES],
            "settings": {"language": s.language, "protocolOriginal": s.protocol_original, "guestSummary": s.guest_summary, "uiLanguage": s.ui_language, "vocabulary": s.vocabulary, "organization": s.organization,
                         "defaultTemplate": s.default_template, "trackTasks": s.track_tasks,
                         "detectTasks": s.detect_tasks,
                         "watchDownloads": s.watch_downloads, "branche": s.branche, "subareas": s.subareas,
                         "fachGenauer": s.fach_genauer, "ownName": s.own_name, "consentNote": s.consent_note,
                         "audioRetentionDays": s.audio_retention_days,
                         "meetingRetentionDays": s.meeting_retention_days,
                         "fachZiel": s.fach_ziel, "gdtFolder": s.gdt_folder, "gdtReceiver": s.gdt_receiver,
                         "gdtSender": s.gdt_sender, "gdtVersion": s.gdt_version, "gdtCharset": s.gdt_charset,
                         "gdtPdf": s.gdt_pdf, "consentSentence": s.consent_sentence,
                         "redactOnSave": s.redact_on_save, "redactDeleteAudio": s.redact_delete_audio,
                         "alwaysRedact": s.always_redact, "exportEvidence": s.export_evidence},
            "fachZiele": [{"key": z.key, "label": z.label, "hint": z.hint} for z in fachsystem.ZIELE],
            "fachZielAuto": fachsystem.default_ziel(s.branche).key,
            "branchen": [{"id": b.name, "label": b.label, "description": b.description, "template": b.template,
                          "terms": len(branchen.terms(b.name)),
                          "subareas": [{"id": u.name, "label": u.label} for u in branchen.subareas_of(b.name)]}
                         for b in branchen.BRANCHEN.values()],
            "templates": [{"id": t.name, "label": t.label, "description": t.description} for t in TEMPLATES.values()]
            + [{"id": t.id, "label": t.name, "description": t.description or ", ".join(x.title for x in t.used_sections),
                "custom": True} for t in self.lib.templates.templates],
            "modes": [{"id": k, "label": v} for k, v in PROTOCOL_MODES.items()],
            "outputDir": str(self.docs),
            "downloadsDir": str(downloads_dir() or ""),
            "focus": self.focus_requested,
            "platform": sys.platform,
            "sharingOn": pcanbindung.sharing_on(),
        }

    def meeting_full(self, mid: str) -> dict | None:
        m = self.lib.get(mid)
        if m is None:
            return None
        d = meeting_to_json(m)
        d["brief"] = self.meeting_brief(m)
        d["files"] = self.lib.extra.get(mid, {}).get("files", {})
        d["folder"] = self.lib.extra.get(mid, {}).get("folder", "")
        d["hasAudio"] = bool(m.audio_file) and Path(m.audio_file).exists()
        d["timing"] = self.lib.extra.get(mid, {}).get("timing", {})
        d["contentHash"] = approval.content_hash(m)
        d["approvalValid"] = approval.approval_valid(m)
        d["keep"] = self.retention.kept(mid)
        d["markedSegments"] = sorted(m.highlighted_segment_indices())
        # Kurzfassung für Gäste: noch fehlende Sprachen (Knopf), angefordert bzw. in Arbeit, weniger genaue Sprachen
        d["guestMissing"] = gaeste.missing_languages(m) if m.mode == "ERGEBNIS" and not m.summary.is_empty else []
        d["guestPending"] = list(self.proc.guest_requests.get(mid, []))
        ms = self.proc.model_set()
        compact = ms is not None and ms.id == gaeste.COMPACT_SET
        d["guestLessAccurate"] = [c for c in gaeste.languages(m) if not gaeste.accurate(c, compact)]
        d["guestVersionLessAccurate"] = [v.lang for v in m.versions
                                         if v.kind == gaeste.KIND and not gaeste.accurate(v.lang, gaeste.compact_model(v.model))]
        return d

    def editor_name(self) -> str:
        """Name für den Verlauf bei Änderungen am PC (eigener Name aus den Einstellungen)."""
        return (getattr(self.settings.value, "own_name", "") or "").strip() or "PC"

    def approve(self, mid: str, body: dict) -> dict:
        """Protokoll freigeben (Name, optional Unterschrift als Base64-PNG)."""
        m = self.lib.get(mid)
        if m is None:
            raise ValueError("Besprechung nicht gefunden.")
        if m.status != "DONE":
            raise ValueError("Nur fertige Protokolle können freigegeben werden.")
        by = str(body.get("by") or "").strip() or self.editor_name()
        sig = str(body.get("signature") or "")
        out = self.lib.update(mid, lambda x: approval.approve(x, by, sig))
        self.proc.write_outputs(out)
        return {"approval": meeting_to_json(out)["approval"], "approvalValid": approval.approval_valid(out)}

    # ------------------------------------------------------------ Datenschutz

    def set_keep(self, mid: str, keep: bool) -> None:
        """„Nicht automatisch löschen“: von den Löschfristen ausgenommen."""
        m = self.lib.get(mid)
        if m is not None:
            self.lib.save(m, {"keep": bool(keep)})

    def delete_meeting(self, mid: str) -> None:
        """Löschen von Hand: Aufnahme überschrieben, Eintrag im Löschprotokoll; Dateien im Ergebnisordner
        bleiben (wie bisher, die gehören dann der Nutzerin)."""
        if self.lib.get(mid) is not None:
            self.retention.delete_meeting(mid, "von Hand gelöscht", outputs=False)

    def redact_preview(self, mid: str, body: dict) -> dict:
        from . import redact
        m = self.lib.get(mid)
        if m is None:
            raise KeyError(mid)
        suggested = redact.suggested_terms(m)
        terms = body.get("terms")
        if not isinstance(terms, list):
            terms = [s["term"] for s in suggested]
        keep = [str(k) for k in body.get("keep") or []]
        found = redact.preview(m, keep=keep, terms=[str(t) for t in terms])
        return {"suggested": suggested, "terms": terms,
                "findings": [{"original": o, "replacement": r} for o, r in found]}

    def export_redacted(self, mid: str, body: dict) -> dict:
        """„Geschwärzt exportieren“: <Titel> (geschwärzt).docx/.pdf/.md in den Ergebnisordner."""
        from . import export
        from .english import CONSENT_NOTE
        m = self.lib.get(mid)
        if m is None:
            raise KeyError(mid)
        terms = body.get("terms")
        terms = [str(t) for t in terms] if isinstance(terms, list) else None
        keep = [str(k) for k in body.get("keep") or []]
        lang = self.proc.language(mid)
        mm = m.copy(language=lang if lang in ("de", "en") else "de")
        ex = self.lib.extra.get(mid, {})
        folder = Path(ex["folder"]) if ex.get("folder") else core.output_folder(m, self.docs)
        note = CONSENT_NOTE if ex.get("consent") and self.settings.value.consent_note else ""
        files = export.export_redacted(mm, folder, self.settings.value.organization, self.lib.custom_template(m),
                                       note, terms=terms, keep=keep)
        out = {k: str(v) for k, v in files.items()}
        self.lib.save(m, {"folder": str(folder), "files": {**(ex.get("files") or {}), **out}})
        return {"files": out, "folder": str(folder)}

    def export_deletion_log(self) -> str:
        p = self.docs / "Löschprotokoll.csv"
        p.write_bytes(self.retention.log.csv().encode("utf-8-sig"))
        return str(p)

    # ------------------------------------------------------------ Aktionen

    def import_path(self, path: Path, auto: bool = True) -> dict:
        m, done = core.import_file(self.lib, path, self.settings.value.default_template)
        if str(path) not in self.settings.value.seen_files:
            self.settings.update(seen_files=(self.settings.value.seen_files + [str(path)])[-200:])
        self._scan()
        if done:
            self.proc.write_outputs(m)
            # fertiges Protokoll vom Handy mit Wunsch nach weiteren Fassungen („Am PC erstellen“)
            if self.lib.extra.get(m.id, {}).get("versions") and self.proc.model_set() is not None:
                self.proc.enqueue_versions(m.id)
        return {"id": m.id, "done": done}

    def process(self, body: dict) -> None:
        mid = body["id"]

        def ch(m: Meeting) -> Meeting:
            kw = {}
            if body.get("title", "").strip():
                kw["title"] = body["title"].strip()
            if body.get("mode") in PROTOCOL_MODES:
                kw["mode"] = body["mode"]
            kw.update(self.lib.template_fields(body.get("template")) or {})
            if "expectedSpeakers" in body:
                kw["expected_speakers"] = max(0, min(20, int(body.get("expectedSpeakers") or 0)))
            if isinstance(body.get("agenda"), list):
                kw["agenda"] = [str(a).strip() for a in body["agenda"] if str(a).strip()]
            if isinstance(body.get("tags"), list):
                kw["tags"] = clean_tags([str(t) for t in body["tags"]])
            for k, attr in (("location", "location"), ("chair", "chair"), ("minuteTaker", "minute_taker")):
                if k in body:
                    kw[attr] = str(body[k]).strip()
            if body.get("language") == "auto" or body.get("language") in MEETING_LANGUAGES:  # Besprechungssprache
                kw["language"] = body["language"]
            return m.copy(**kw)
        self.lib.update(mid, ch)
        if body.get("keepEdits") is False:     # „Alles neu erstellen“: Handänderungen verwerfen
            self.lib.update(mid, edits.clear_protocol_edits)
        # neu erstellen ändert den Inhalt: Freigabe aufheben, freigegebener Stand bleibt im Verlauf
        self.lib.update(mid, lambda m: approval.demote(m, m, self.editor_name(), approval.NOTE_REGENERATED))
        self.proc.enqueue(mid, summary_only=bool(body.get("summaryOnly")))

    def update_meeting(self, mid: str, body: dict) -> None:
        def ch(orig: Meeting) -> Meeting:
            # nach einer Freigabe: Änderung am Inhalt -> Verlaufseintrag, Status zurück auf Entwurf
            return approval.after_edit(orig, change(orig), self.editor_name())

        def change(m: Meeting) -> Meeting:
            m = _apply_edits(m, body)
            kw = {}
            if "title" in body and str(body["title"]).strip():
                kw["title"] = str(body["title"]).strip()
            if isinstance(body.get("speakers"), list):
                names = {int(s["id"]): str(s["name"]).strip() for s in body["speakers"] if str(s.get("name", "")).strip()}
                old = {s.id: s.name for s in m.speakers}
                kw["speakers"] = [type(s)(s.id, names.get(s.id, s.name), s.profile_id) for s in m.speakers]
                # Namen auch in Protokolltext und Aufgaben ersetzen ("Person 2" -> "Anna")
                rep = {old[i]: n for i, n in names.items() if i in old and old[i] != n}
                if rep:
                    def r(t: str) -> str:
                        for a, b in rep.items():
                            t = re.sub(rf"\b{re.escape(a)}\b", b, t)
                        return t
                    s = m.summary
                    kw["summary"] = replace(s, overview=r(s.overview),
                                            topics=[replace(t, title=r(t.title), points=[r(p) for p in t.points])
                                                    for t in s.topics],
                                            decisions=[r(x) for x in s.decisions],
                                            open_points=[r(x) for x in s.open_points])
                    kw["tasks"] = [type(t)(**{**t.__dict__, "text": r(t.text), "owner": r(t.owner)}) for t in m.tasks]
            if isinstance(body.get("taskDone"), dict):
                td = body["taskDone"]
                base = kw.get("tasks", m.tasks)
                kw["tasks"] = [type(t)(**{**t.__dict__, "done": bool(td.get(t.id, t.done))}) for t in base]
            if isinstance(body.get("tasks"), list):
                from .model import TaskItem
                old = {t.id: t for t in m.tasks}
                out = []
                for t in body["tasks"]:
                    text = str(t.get("text", "")).strip()
                    if not text:
                        continue
                    n = TaskItem(text, str(t.get("owner") or "offen").strip() or "offen",
                                 str(t.get("due") or "offen").strip() or "offen", bool(t.get("done")),
                                 id=str(t.get("id") or "") or TaskItem("").id, ref=int(t.get("ref", -1)))
                    o = old.get(n.id)
                    # Inhalt geändert oder neu = von Hand bearbeitet (bleibt bei „Neu erstellen“)
                    n.edited = o is None or o.edited or (o.text, o.owner, o.due) != (n.text, n.owner, n.due)
                    n.done_note = o.done_note if o is not None and n.done else None
                    out.append(n)
                kw["tasks"] = out
            for k, attr in (("location", "location"), ("chair", "chair"), ("minuteTaker", "minute_taker")):
                if k in body:
                    kw[attr] = str(body[k]).strip()
            if body.get("template"):
                kw.update(self.lib.template_fields(body.get("template")) or {})
            return m.copy(**kw)
        m = self.lib.update(mid, ch)
        rp = body.get("replace")
        if isinstance(rp, dict) and rp.get("vocabulary") and len(str(rp.get("repl", "")).strip()) >= 2:
            term = str(rp["repl"]).strip()     # ins eigene Wörterbuch übernehmen
            voc = self.settings.value.vocabulary
            if all(v.lower() != term.lower() for v in voc):
                self.settings.update(vocabulary=voc + [term])
        if m and m.status == "DONE":
            self.proc.write_outputs(m)

    def start_online(self, b: dict) -> dict:
        """Online-Besprechung aufnehmen: Mikrofon (= ich) und Systemton (= die anderen) als getrennte Spuren."""
        if self.recording():
            raise RuntimeError("Es läuft bereits eine Aufnahme.")
        mic, sysd = str(b.get("mic") or ""), str(b.get("system") or "")
        kw = {"online_mic": mic, "online_system": sysd}
        if "ownName" in b:
            kw["own_name"] = str(b.get("ownName") or "").strip()
        if "consentNote" in b:
            kw["consent_note"] = bool(b.get("consentNote"))
        self.settings.update(**kw)
        title = (b.get("title") or "").strip() or time.strftime("Online-Besprechung %d.%m.%Y %H:%M")
        mt = self.lib.create(title, status="RECORDING")
        folder = self.lib.dir_for(mt.id)
        mt = self.lib.save(mt.copy(**(self.lib.template_fields(self.settings.value.default_template) or {})),
                           {"source": "pc-online", "consent": bool(b.get("consent", True)),
                            "tracks": {"mic": str(folder / "mic.wav"), "system": str(folder / "system.wav")}})
        try:
            res = self.online.start(mt.id, folder, mic or None, sysd or None)
        except Exception:
            self.lib.delete(mt.id)
            raise
        return {"id": mt.id, **res}

    def replace_count(self, mid: str, body: dict) -> dict:
        m = self.lib.get(mid)
        if m is None:
            return {"transcript": 0, "protocol": 0}
        t, p = edits.count(m, str(body.get("find", "")), str(body.get("repl", "")), body.get("wholeWord", True) is not False)
        return {"transcript": t, "protocol": p}

    def stop_recording(self) -> dict:
        if self.online.active and not self.online.preview:
            return self._stop_online()
        mid, sec = self.rec.stop()
        if not mid:
            return {}
        if sec < 1.0:
            self.lib.update(mid, lambda m: m.copy(status="ERROR", error="Die Aufnahme ist leer."))
            return {"id": mid}
        consent = self.settings.value.consent_sentence
        m = self.lib.update(mid, lambda m: m.copy(status="RECORDED", duration_sec=sec,
                                                  consent_noted=m.consent_noted or ("" if m.is_note else consent)))
        if m is not None and m.is_note:         # Sprachnotiz: sofort dokumentieren (notiz.py)
            self.proc.enqueue(mid)
        return {"id": mid, "seconds": sec, "note": bool(m and m.is_note)}

    def _stop_online(self) -> dict:
        import shutil
        mid, sec, info = self.online.stop()
        if not mid:
            return {}
        if sec < 1.0:
            self.lib.update(mid, lambda m: m.copy(status="ERROR", error="Die Aufnahme ist leer."))
            return {"id": mid}
        m = self.lib.get(mid)
        files = info.get("files", {})
        extra: dict = {"trackOffsets": info.get("offsets", {})}
        if len(files) < 2:
            # nur eine Spur kam an (z. B. Systemton nicht verfügbar): wie eine normale Aufnahme auswerten
            only = next(iter(files.values()), None)
            if only:
                shutil.copyfile(only, m.audio_file)
            extra["tracks"] = {}
            log.warning("Online-Besprechung %s: nur Spur %s aufgenommen (%s)", mid, list(files), info.get("errors"))
        self.lib.save(m.copy(status="RECORDED", duration_sec=sec), extra)
        auto = self.proc.model_set() is not None
        if auto:
            self.proc.enqueue(mid)     # gleich auswerten: bereitet die Spuren selbst vor
        else:                          # ohne KI: wenigstens die Mischung zum Anhören erzeugen
            threading.Thread(target=lambda: self._prepare_quiet(mid), daemon=True).start()
        return {"id": mid, "seconds": sec, "processing": auto}

    def _prepare_quiet(self, mid: str) -> None:
        try:
            self.proc.prepare_online(mid, progress=False)
        except Exception:  # noqa: BLE001
            log.exception("Zwei-Spur-Aufnahme vorbereiten")

    def open(self, mid: str | None, kind: str) -> None:
        if kind == "outputDir":
            _reveal(self.docs)
            return
        if kind == "downloads":
            d = downloads_dir()
            if d:
                _reveal(d)
            return
        ex = self.lib.extra.get(mid or "", {})
        if kind == "csv" and not ex.get("files", {}).get(kind):
            # Ältere Protokolle: Aufgabenliste bei Bedarf nachträglich schreiben
            m = self.lib.get(mid or "")
            if m and m.status == "DONE":
                self.proc.write_outputs(m)
                ex = self.lib.extra.get(mid or "", {})
        if kind == "folder" and ex.get("folder"):
            _reveal(Path(ex["folder"]))
        elif (kind in ("docx", "pdf", "md", "ics", "svg", "srt", "vtt", "csv", "redacted-docx", "redacted-pdf",
                       "redacted-md") and ex.get("files", {}).get(kind)):
            _open_file(Path(ex["files"][kind]))
        elif kind == "phone" and ex.get("files", {}).get("phone"):
            _reveal(Path(ex["files"]["phone"]), select=True)


def _apply_edits(m: Meeting, body: dict) -> Meeting:
    """Handänderungen aus der Weboberfläche (gleiche Regeln wie die App, siehe edits.py)."""
    rs = body.get("restore")            # Rückgängig: früheren Inhalt wiederherstellen
    if isinstance(rs, dict):
        d = meeting_to_json(m)
        d.update({k: rs[k] for k in ("segments", "speakers", "summary", "tasks", "followUps") if k in rs})
        m = meeting_from_json(d)
    st = body.get("segmentText")
    if isinstance(st, dict):
        m = edits.edit_segment_text(m, int(st.get("index", -1)), str(st.get("text", "")))
    rp = body.get("replace")
    if isinstance(rp, dict):
        m = edits.replace_all(m, str(rp.get("find", "")), str(rp.get("repl", "")), rp.get("wholeWord", True) is not False)
    sp = body.get("split")
    if isinstance(sp, dict):
        sid = sp.get("speaker")
        m = edits.split_segment(m, int(sp.get("index", -1)), str(sp.get("text", "")), int(sp.get("pos", 0)),
                                None if sid in (None, "") else int(sid))
    if body.get("mergePrev") is not None:
        m = edits.merge_with_previous(m, int(body["mergePrev"]))
    tk = body.get("task")
    if isinstance(tk, dict):
        m = edits.set_task(m, str(tk.get("text", "")), str(tk.get("owner") or "offen"), str(tk.get("due") or "offen"),
                           bool(tk.get("done")), str(tk.get("id") or "") or None)
    if body.get("deleteTask"):
        m = edits.delete_task(m, str(body["deleteTask"]))
    return m


def _open_file(p: Path) -> None:
    if sys.platform == "win32":
        os.startfile(str(p))  # noqa: S606
    elif sys.platform == "darwin":
        subprocess.Popen(["open", str(p)])
    else:
        subprocess.Popen(["xdg-open", str(p)], env=clean_env(), stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def _reveal(p: Path, select: bool = False) -> None:
    if sys.platform == "win32":
        if select:
            subprocess.Popen(["explorer", "/select,", str(p)])
        else:
            os.startfile(str(p))  # noqa: S606
    else:
        _open_file(p if not select else p.parent)


# ------------------------------------------------------------------ Rechtstexte

def legal_text(name: str) -> str:
    """Datenschutz, Lizenzen, Impressum – dieselben Dateien wie in der Android-App.

    Zeilen mit dem Platzhalter „[BITTE AUSFÜLLEN …]“ werden nicht angezeigt.
    """
    for base in (resource("legal"),
                 Path(__file__).resolve().parents[2] / "app/src/main/assets/legal"):
        f = base / f"{name}.md"
        if f.exists():
            lines = f.read_text("utf-8").splitlines()
            return "\n".join(line for line in lines if "[BITTE AUSFÜLLEN" not in line)
    return ""


# ------------------------------------------------------------------ HTTP

def make_handler(app: App):
    ui = resource("pkpc/ui")
    if not ui.exists():
        ui = Path(__file__).resolve().parent / "ui"

    class H(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt, *args):  # noqa: D401
            log.debug(fmt, *args)

        def _send(self, code: int, body: bytes, ctype: str = "application/json", extra: dict | None = None):
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(body)

        def _json(self, obj, code: int = 200):
            self._send(code, json.dumps(obj, ensure_ascii=False).encode("utf-8"))

        def _authorized(self) -> bool:
            q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            tok = self.headers.get("X-Token") or (q.get("t") or [""])[0]
            return secrets.compare_digest(tok, app.token)

        def _body(self, limit: int = 1 << 20) -> dict:
            # Negative Länge hieße „bis Verbindungsende lesen“ (Anfrage hinge), riesige Länge füllt den Speicher
            # (P2026-12-43). Nur JSON-Objekte; Liste/Zahl → 400 statt Absturz im Handler.
            try:
                n = int(self.headers.get("Content-Length") or 0)
            except ValueError:
                raise ValueError("Länge fehlt") from None
            if n < 0 or n > limit:
                raise ValueError("Ungültige Länge")
            if not n:
                return {}
            v = json.loads(self.rfile.read(n).decode("utf-8"))
            if not isinstance(v, dict):
                raise ValueError("kein Objekt")
            return v

        def do_GET(self):  # noqa: N802
            url = urllib.parse.urlparse(self.path)
            p = url.path
            if p in ("/", "/index.html"):
                if not self._authorized():
                    return self._send(403, b"Nicht erlaubt", "text/plain")
                html = (ui / "index.html").read_text("utf-8").replace("__TOKEN__", app.token)
                return self._send(200, html.encode("utf-8"), "text/html; charset=utf-8")
            if p == "/health":
                return self._json({"ok": True, "app": "protokoll-ki"})
            if not self._authorized():
                return self._json({"error": "forbidden"}, 403)
            if pcanbindung.handle(self, app, "GET", p):     # Anbindungen (Outlook, Planner …), standardmäßig aus
                return
            if notizserver.handle(self, app, "GET", p):     # Ordner und Sprachnotizen
                return
            if p == "/api/state":
                app.last_seen = time.time()
                return self._json(app.state())
            m = re.fullmatch(r"/api/meeting/([\w-]+)", p)
            if m:
                d = app.meeting_full(m.group(1))
                return self._json(d) if d else self._json({"error": "not found"}, 404)
            m = re.fullmatch(r"/api/audio/([\w-]+)", p)
            if m:
                return self._audio(m.group(1))
            m = re.fullmatch(r"/api/photo/([\w-]+)/(notes/[A-Za-z0-9._-]{1,80})", p)
            if m:
                return self._photo(m.group(1), m.group(2))
            q = urllib.parse.parse_qs(url.query)
            if p == "/api/search":      # M6 (Laienprüfung 13.12.): Volltextsuche über alle Besprechungen
                from . import suche
                hits, total = suche.search_all(app.lib.all(), (q.get("q") or [""])[0][:200])
                return self._json({"hits": hits, "total": total})
            if p == "/api/decisions":
                return self._json(fachserver.decisions(app, q))
            if p == "/api/briefing":
                return self._json(assistentserver.briefing(app, q))
            if p == "/api/weekly":
                return self._json(assistentserver.weekly(app, q))
            if p == "/api/template-packs":
                return self._json(assistentserver.packs(app))
            if p == "/api/decisions/open":
                return self._json(fachserver.open_decisions(app, (q.get("id") or [""])[0], (q.get("template") or [""])[0]))
            m = re.fullmatch(r"/api/meeting/([\w-]+)/fachsystem", p)
            if m:
                try:
                    return self._json(fachserver.fach_info(app, m.group(1), q))
                except KeyError:
                    return self._json({"error": "not found"}, 404)
            if p == "/api/devices":
                return self._json(recorder.devices())
            if p == "/api/online/devices":
                d = online.devices()
                s = app.settings.value
                ids = {"mic": [x["id"] for x in d.get("mics", [])], "system": [x["id"] for x in d.get("systems", [])]}
                # zuletzt gewähltes Gerät, wenn es noch da ist; sonst der Standard
                d["mic"] = s.online_mic if s.online_mic in ids["mic"] else d.get("defaultMic", "")
                d["system"] = s.online_system if s.online_system in ids["system"] else d.get("defaultSystem", "")
                d["ownName"], d["consentNote"] = s.own_name, s.consent_note
                return self._json(d)
            if p == "/api/online/levels":
                return self._json(app.online.state() if app.online.active else {"active": False})
            if p == "/api/deletion-log":
                return self._json({"entries": app.retention.log.entries()})
            m = re.fullmatch(r"/api/legal/(datenschutz|lizenzen|impressum)", p)
            if m:
                return self._json({"text": legal_text(m.group(1))})
            return self._json({"error": "not found"}, 404)

        def _photo(self, mid: str, name: str):
            """Foto einer Notiz aus dem Ordner der Besprechung (nur notes/<name>.jpg|png)."""
            mt = app.lib.get(mid)
            if not mt or not safe_note_image(name) or not any(n.image == name for n in mt.notes):
                return self._json({"error": "not found"}, 404)
            f = app.lib.root / mid / name
            if not f.is_file():
                return self._json({"error": "not found"}, 404)
            self._send(200, f.read_bytes(), "image/png" if name.endswith(".png") else "image/jpeg")

        def _audio(self, mid: str):
            mt = app.lib.get(mid)
            if not mt or not mt.audio_file or not Path(mt.audio_file).exists():
                return self._json({"error": "no audio"}, 404)
            f = Path(mt.audio_file)
            size = f.stat().st_size
            rng = self.headers.get("Range")
            start, end = 0, size - 1
            code = 200
            if rng:
                mm = re.match(r"bytes=(\d*)-(\d*)", rng)
                if mm:
                    if mm.group(1):
                        start = int(mm.group(1))
                    if mm.group(2):
                        end = min(int(mm.group(2)), size - 1)
                    code = 206
            end = min(end, start + 8 * 1024 * 1024 - 1)
            with open(f, "rb") as fh:
                fh.seek(start)
                data = fh.read(end - start + 1)
            extra = {"Accept-Ranges": "bytes"}
            if code == 206:
                extra["Content-Range"] = f"bytes {start}-{start + len(data) - 1}/{size}"
            self._send(code, data, "audio/wav", extra)

        def do_POST(self):  # noqa: N802
            if not self._authorized():
                return self._json({"error": "forbidden"}, 403)
            p = urllib.parse.urlparse(self.path).path
            if pcanbindung.handle(self, app, "POST", p):
                return
            if notizserver.handle(self, app, "POST", p):
                return
            try:
                if p == "/api/upload":
                    return self._upload()
                b = self._body()
                if p == "/api/import-path":
                    return self._json(app.import_path(Path(b["path"])))
                if p == "/api/dismiss":
                    app.settings.update(seen_files=(app.settings.value.seen_files + [b["path"]])[-200:])
                    app._scan()
                    return self._json({})
                if p == "/api/process":
                    app.process(b)
                    return self._json({})
                if p == "/api/focus":
                    app.focus_requested = time.time()
                    w = getattr(app, "window", None)
                    if w is not None:
                        try:
                            w.restore()
                            w.show()
                        except Exception:  # noqa: BLE001
                            pass
                    return self._json({})
                if p == "/api/quit":
                    if app.recording():
                        app.stop_recording()
                    app.proc.cancel()
                    threading.Timer(0.5, lambda: os._exit(0)).start()
                    return self._json({})
                if p == "/api/cancel":
                    app.proc.cancel()
                    return self._json({})
                if p == "/api/record/start":
                    if app.recording():
                        return self._json({"error": "Es läuft bereits eine Aufnahme."}, 400)
                    app.online.stop_preview()
                    title = (b.get("title") or "").strip() or time.strftime("Besprechung %d.%m.%Y %H:%M")
                    mt = app.lib.create(title, status="RECORDING")
                    mt = app.lib.save(mt.copy(**(app.lib.template_fields(app.settings.value.default_template) or {})),
                                      {"source": "pc-mic"})
                    try:
                        dev = b.get("device")
                        app.rec.start(mt.id, Path(mt.audio_file), int(dev) if dev not in (None, "") else None)
                    except Exception as e:  # noqa: BLE001
                        app.lib.delete(mt.id)
                        return self._json({"error": "Das Mikrofon konnte nicht gestartet werden. "
                                                    f"Ist ein Mikrofon angeschlossen und freigegeben? ({e})"}, 400)
                    return self._json({"id": mt.id})
                if p == "/api/record/pause":
                    (app.online if app.online.active and not app.online.preview else app.rec).pause(bool(b.get("paused")))
                    return self._json({})
                if p == "/api/online/preview":
                    if app.recording():
                        return self._json({"error": "Es läuft bereits eine Aufnahme."}, 400)
                    try:
                        return self._json(app.online.start(None, None, b.get("mic") or None, b.get("system") or None))
                    except Exception as e:  # noqa: BLE001
                        return self._json({"error": str(e)}, 400)
                if p == "/api/online/preview/stop":
                    app.online.stop_preview()
                    return self._json({})
                if p == "/api/online/start":
                    try:
                        return self._json(app.start_online(b))
                    except Exception as e:  # noqa: BLE001
                        log.exception("Online-Besprechung starten")
                        return self._json({"error": f"Die Aufnahme konnte nicht gestartet werden. {e}"}, 400)
                if p == "/api/record/stop":
                    return self._json(app.stop_recording())
                m = re.fullmatch(r"/api/meeting/([\w-]+)/replace-count", p)
                if m:
                    return self._json(app.replace_count(m.group(1), b))
                m = re.fullmatch(r"/api/meeting/([\w-]+)/approve", p)
                if m:
                    return self._json(app.approve(m.group(1), b))
                m = re.fullmatch(r"/api/meeting/([\w-]+)/guest-summary", p)
                if m:
                    app.proc.request_guest_summary(m.group(1), str(b.get("lang") or ""))
                    return self._json({})
                m = re.fullmatch(r"/api/meeting/([\w-]+)/(keep|redact-preview|export-redacted)", p)
                if m:
                    if m.group(2) == "keep":
                        app.set_keep(m.group(1), bool(b.get("keep")))
                        return self._json({})
                    if m.group(2) == "redact-preview":
                        return self._json(app.redact_preview(m.group(1), b))
                    return self._json(app.export_redacted(m.group(1), b))
                if p == "/api/retention/preview":
                    return self._json(app.retention.affected(int(b.get("audioRetentionDays") or 0),
                                                             int(b.get("meetingRetentionDays") or 0)))
                if p == "/api/deletion-log/export":
                    path = app.export_deletion_log()
                    _reveal(Path(path), select=True)
                    return self._json({"path": path})
                m = re.fullmatch(r"/api/meeting/([\w-]+)/(update|delete)", p)
                if m:
                    if m.group(2) == "delete":
                        app.delete_meeting(m.group(1))
                    else:
                        app.update_meeting(m.group(1), b)
                    return self._json({})
                if p == "/api/open":
                    app.open(b.get("id"), b.get("kind", "folder"))
                    return self._json({})
                if p in ("/api/briefing/export", "/api/weekly/export", "/api/templates/export"):
                    fn = {"/api/briefing/export": assistentserver.export_briefing,
                          "/api/weekly/export": assistentserver.export_weekly,
                          "/api/templates/export": assistentserver.export_templates}[p]
                    r = fn(app, b)
                    _reveal(Path(r["path"]), select=True)
                    return self._json(r)
                if p == "/api/template-packs/add":
                    return self._json(assistentserver.add_pack(app, b))
                if p == "/api/templates/import":
                    return self._json(assistentserver.import_templates(app, b))
                if p == "/api/decisions/state":
                    return self._json(fachserver.set_decision(app, b))
                if p == "/api/decisions/export":
                    r = fachserver.export_decisions(app, b)
                    _reveal(Path(r["path"]), select=True)
                    return self._json(r)
                m = re.fullmatch(r"/api/meeting/([\w-]+)/fachsystem", p)
                if m:
                    r = fachserver.fach_write(app, m.group(1), b)
                    _reveal(Path(r["path"]), select=True)
                    return self._json(r)
                if p == "/api/models/download":
                    s = catalog.by_id(b.get("set")) or catalog.recommended()
                    app.settings.update(model_set=s.id)
                    app.dl.start(s)
                    return self._json({})
                if p == "/api/extras/download":
                    x = catalog.extra_by_id(b.get("id"))
                    if x is None:
                        return self._json({"error": "unbekanntes Paket"}, 404)
                    if x.id == "fach":     # nach dem Laden gleich einschalten
                        app.dl.start(x, on_done=lambda: app.settings.update(fach_genauer=True))
                    else:
                        app.dl.start(x)
                    return self._json({})
                if p == "/api/models/cancel":
                    app.dl.cancel = True
                    return self._json({})
                if p == "/api/models/use":
                    s = catalog.by_id(b.get("set"))
                    if s and catalog.is_installed(s):
                        app.settings.update(model_set=s.id)
                    return self._json({})
                if p == "/api/settings":
                    kw = {}
                    if "vocabulary" in b:
                        kw["vocabulary"] = [v.strip() for v in b["vocabulary"] if str(v).strip()]
                    if "branche" in b:
                        new = branchen.branche_of(b["branche"]).name
                        subs = b.get("subareas", app.settings.value.subareas)
                        kw["branche"] = new
                        kw["subareas"] = [u for u in subs if u in branchen.UNTERBEREICHE
                                          and branchen.UNTERBEREICHE[u].branche == new]
                        if "defaultTemplate" not in b:   # Vorlage folgt der Branche, solange nicht selbst gewählt
                            kw["default_template"] = branchen.next_template(
                                app.settings.value.default_template, app.settings.value.branche, new)
                    for k, attr in (("organization", "organization"), ("defaultTemplate", "default_template"),
                                    ("trackTasks", "track_tasks"), ("detectTasks", "detect_tasks"),
                                    ("watchDownloads", "watch_downloads"),
                                    ("language", "language"), ("uiLanguage", "ui_language"),
                                    ("protocolOriginal", "protocol_original"), ("guestSummary", "guest_summary"),
                                    ("fachGenauer", "fach_genauer"), ("ownName", "own_name"),
                                    ("consentNote", "consent_note"), ("fachZiel", "fach_ziel"),
                                    ("gdtFolder", "gdt_folder"), ("gdtReceiver", "gdt_receiver"),
                                    ("gdtSender", "gdt_sender"), ("gdtVersion", "gdt_version"),
                                    ("gdtCharset", "gdt_charset"), ("gdtPdf", "gdt_pdf"),
                                    ("consentSentence", "consent_sentence")):
                        if k in b:
                            kw[attr] = b[k]
                    for k, attr in (("redactOnSave", "redact_on_save"), ("redactDeleteAudio", "redact_delete_audio"),
                                    ("exportEvidence", "export_evidence")):
                        if k in b:
                            kw[attr] = bool(b[k])
                    if isinstance(b.get("alwaysRedact"), list):
                        kw["always_redact"] = [str(t).strip() for t in b["alwaysRedact"] if str(t).strip()][:200]
                    retention = False
                    for k, attr, allowed in (("audioRetentionDays", "audio_retention_days", core.AUDIO_RETENTION_CHOICES),
                                             ("meetingRetentionDays", "meeting_retention_days",
                                              core.MEETING_RETENTION_CHOICES)):
                        if k in b and int(b[k] or 0) in allowed:
                            kw[attr] = int(b[k] or 0)
                            retention = True
                    app.settings.update(**kw)
                    if retention:          # neue Frist gleich anwenden (nach Rückfrage in der Oberfläche)
                        threading.Thread(target=app.retention.apply, daemon=True).start()
                    return self._json({})
                return self._json({"error": "not found"}, 404)
            except Exception as e:  # noqa: BLE001
                log.exception("Fehler bei %s", p)
                return self._json({"error": str(e)}, 400)

        def _upload(self):
            q = urllib.parse.parse_qs(urllib.parse.urlparse(self.path).query)
            name = Path((q.get("name") or ["Aufnahme.wav"])[0]).name
            n = int(self.headers.get("Content-Length") or 0)
            tmpdir = Path(tempfile.mkdtemp(prefix="pk-upload-", dir=app_data()))
            target = tmpdir / name
            with open(target, "wb") as out:
                left = n
                while left > 0:
                    chunk = self.rfile.read(min(left, 1 << 20))
                    if not chunk:
                        break
                    out.write(chunk)
                    left -= len(chunk)
            try:
                mt = int((q.get("mtime") or ["0"])[0] or 0) / 1000
                if mt > 0:
                    os.utime(target, (mt, mt))
            except (ValueError, OSError):
                pass
            try:
                res = app.import_path(target)
            finally:
                try:
                    target.unlink()
                    tmpdir.rmdir()
                except OSError:
                    pass
            return self._json(res)

    return H


def serve(app: App, port: int = 0) -> ThreadingHTTPServer:
    srv = ThreadingHTTPServer(("127.0.0.1", port), make_handler(app))
    srv.daemon_threads = True
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    inst = app_data() / "instance.json"
    # enthält das Zugangs-Token der Oberfläche: nur für den eigenen Benutzer lesbar anlegen
    fd = os.open(inst, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        f.write(json.dumps({"port": srv.server_address[1], "token": app.token, "pid": os.getpid()}))
    try:
        os.chmod(inst, 0o600)
    except OSError:
        pass
    return srv
