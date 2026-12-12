"""Besprechungen speichern und verarbeiten (wie MeetingRepository + ProcessingService der App)."""
from __future__ import annotations

import dataclasses
import json
import logging
import os
import queue
import shutil
import threading
import time
import traceback
import uuid
from dataclasses import asdict, dataclass, field
from datetime import date, datetime
from pathlib import Path

from . import beschluesse, branchen, catalog, edits, export, package, templates, vocabulary
from .versions import LANGUAGE_NAMES, MEETING_LANGUAGES
from .model import FollowUp, Meeting, Speaker, meeting_from_json, meeting_to_json

log = logging.getLogger("pkpc")


def _same_language(a: str | None, b: str | None) -> bool:
    """Gleiche Besprechungssprache; „automatisch“, leer und Regionsangaben wie die App ("auto" zählt als Deutsch)."""
    def norm(c):
        c = (c or "de").lower().replace("_", "-").split("-")[0]
        return "de" if c in ("", "auto") else c
    return norm(a) == norm(b)


# ------------------------------------------------------------------ Einstellungen

@dataclass
class Settings:
    language: str = "de"                                # Standard-Besprechungssprache: Sprachcode oder auto
    protocol_original: bool = False                     # andere Sprachen als de/en: Protokoll in der Originalsprache
    guest_summary: bool = True                          # mehrsprachig mit deutschem Protokoll: Kurzfassung je Sprache der Gäste
    ui_language: str = "de"                             # Sprache der Oberfläche
    vocabulary: list[str] = field(default_factory=list)
    organization: str = ""
    model_set: str = ""
    default_template: str = "ALLGEMEIN"
    branche: str = "ALLGEMEIN"                          # Arbeitsfeld: Fachwortschatz und vorgeschlagene Vorlage
    subareas: list[str] = field(default_factory=list)   # angekreuzte Unterbereiche der Branche
    track_tasks: bool = True
    detect_tasks: bool = True       # Aufgaben erkennen (aus: kein Aufgabenteil, Protokoll schneller fertig)
    watch_downloads: bool = True
    seen_files: list[str] = field(default_factory=list)   # schon angebotene Dateien im Download-Ordner
    fach_genauer: bool = True     # zweiter Fachbegriff-Durchgang, wenn das Zusatzpaket geladen ist (nur PC)
    own_name: str = ""            # eigener Name: Sprecher der Mikrofonspur bei Online-Besprechungen
    consent_note: bool = True     # Online-Besprechung: Hinweis zur Einwilligung im Protokollkopf
    online_mic: str = ""          # zuletzt gewählte Geräte für Online-Besprechungen (leer: Standard)
    online_system: str = ""
    # Löschfristen (wie audioRetentionDays der App; 0 = aus). Siehe Retention.
    audio_retention_days: int = 0     # Aufnahmen löschen nach: 0, 7, 30, 90, 365 Tagen
    meeting_retention_days: int = 0   # ganze Besprechung löschen nach: 0, 90, 365, 3650 Tagen
    # Ins Fachsystem (fachsystem.py): Zielsystem (leer = nach Branche), GDT-Ordner und -Kennungen
    fach_ziel: str = ""
    gdt_folder: str = ""
    gdt_receiver: str = "PRAX"
    gdt_sender: str = "PROTOKI"
    gdt_version: str = "03.00"
    gdt_charset: int = 3            # 9206: 2 = IBM CP 437, 3 = ISO 8859
    gdt_pdf: bool = True            # PDF/A daneben ablegen und in der GDT-Datei verweisen (6305)
    consent_sentence: bool = False  # neue Aufnahmen: „Alle Anwesenden wurden … informiert“ als Einwilligungsvermerk (wie die App)
    # Beim Speichern schwärzen (saveredact.py, wie die App): nur geschwärzt speichern, optional Aufnahme löschen
    redact_on_save: bool = False
    redact_delete_audio: bool = False
    always_redact: list[str] = field(default_factory=list)   # „Immer schwärzen“ (wie customTerms der App)
    export_evidence: bool = False   # Belege je Satz als Fußnoten in Word/PDF/Markdown (belege.py)


class SettingsStore:
    def __init__(self, root: Path):
        self.file = root / "settings.json"
        self.lock = threading.Lock()
        self.value = Settings()
        if self.file.exists():
            try:
                data = json.loads(self.file.read_text("utf-8"))
                known = Settings.__dataclass_fields__
                self.value = Settings(**{k: v for k, v in data.items() if k in known})
            except (ValueError, TypeError):
                pass

    def update(self, **kw) -> Settings:
        with self.lock:
            for k, v in kw.items():
                if hasattr(self.value, k):
                    setattr(self.value, k, v)
            tmp = self.file.with_suffix(".tmp")
            tmp.write_text(json.dumps(asdict(self.value), ensure_ascii=False, indent=1), "utf-8")
            tmp.replace(self.file)
            return self.value


# ------------------------------------------------------------------ Ablage

class Library:
    def __init__(self, root: Path):
        self.root = root / "meetings"
        self.root.mkdir(parents=True, exist_ok=True)
        self.templates = templates.TemplateStore(root)   # eigene Vorlagen (vom Handy mitgebracht)
        from . import notiz
        self.folders = notiz.FolderStore(root)            # Ordner je Klient, Patient, Gremium, Projekt
        self.trash_root = root / "papierkorb"             # Inhalte gelöschter Ordner (30 Tage)
        self.lock = threading.RLock()
        self.meetings: dict[str, Meeting] = {}
        self.extra: dict[str, dict] = {}      # je Besprechung: Herkunft, Paketdaten, Ausgabedateien
        for d in self.root.iterdir():
            f = d / "meeting.json"
            if not f.exists():
                continue
            try:
                data = json.loads(f.read_text("utf-8"))
                m = meeting_from_json(data["meeting"] if "meeting" in data else data)
                if m.status in ("QUEUED", "TRANSCRIBING", "SUMMARIZING"):
                    m = m.copy(status="RECORDED")
                if m.status == "RECORDING":
                    ex = data.get("extra", {}) if "meeting" in data else {}
                    ok = Path(m.audio_file).exists() or any(Path(f).exists() for f in (ex.get("tracks") or {}).values())
                    m = m.copy(status="RECORDED" if ok else "ERROR",
                               error=None if ok else "Aufnahme wurde unterbrochen.")
                self.meetings[m.id] = m
                self.extra[m.id] = data.get("extra", {}) if "meeting" in data else {}
            except Exception:  # noqa: BLE001
                log.exception("Besprechung %s nicht lesbar", d)
        self.progress: dict[str, tuple[float, str]] = {}

    def custom_template(self, m: Meeting):
        """Eigene Vorlage der Besprechung oder None (unbekannte ID: eingebaute Vorlage, also „Allgemein“)."""
        from . import notiz
        return self.templates.find(m.custom_template_id) or notiz.builtin(m.custom_template_id)

    def template_fields(self, tid: str | None) -> dict | None:
        """Felder für Meeting.copy: eingebaute Vorlage (Name) oder eigene (ID); None bei unbekannter Angabe."""
        from .model import TEMPLATES
        if tid in TEMPLATES:
            return {"template": tid, "custom_template_id": None}
        if self.templates.find(tid):
            return {"template": "ALLGEMEIN", "custom_template_id": tid}
        from . import notiz
        if notiz.builtin(tid):
            return {"template": "ALLGEMEIN", "custom_template_id": tid}
        return None

    def template_id(self, m: Meeting) -> str:
        """Kennung der wirksamen Vorlage für die Oberfläche (eigene ID oder Name der eingebauten)."""
        return m.custom_template_id if self.custom_template(m) else m.template

    def dir_for(self, mid: str) -> Path:
        d = self.root / mid
        d.mkdir(parents=True, exist_ok=True)
        return d

    def all(self) -> list[Meeting]:
        with self.lock:
            return sorted(self.meetings.values(), key=lambda m: -m.created_at)

    def get(self, mid: str) -> Meeting | None:
        with self.lock:
            return self.meetings.get(mid)

    def save(self, m: Meeting, extra: dict | None = None) -> Meeting:
        with self.lock:
            if extra is not None:
                self.extra[m.id] = {**self.extra.get(m.id, {}), **extra}
            try:                     # Zeitpunkt des Abhakens für die Wochenübersicht (assistent.stamp_done)
                from .assistent import stamp_done
                m = stamp_done(self.meetings.get(m.id), m, int(time.time() * 1000))
            except Exception:  # noqa: BLE001  nie das Speichern verhindern
                pass
            self.meetings[m.id] = m
            f = self.dir_for(m.id) / "meeting.json"
            tmp = f.with_suffix(".tmp")
            tmp.write_text(json.dumps({"meeting": meeting_to_json(m), "extra": self.extra.get(m.id, {})},
                                      ensure_ascii=False), "utf-8")
            tmp.replace(f)
            return m

    def update(self, mid: str, change, persist: bool = True) -> Meeting | None:
        with self.lock:
            cur = self.meetings.get(mid)
            if cur is None:
                return None
            new = change(cur)
            if persist:
                self.save(new)
            else:
                self.meetings[mid] = new
            return new

    def delete(self, mid: str) -> None:
        with self.lock:
            self.meetings.pop(mid, None)
            self.extra.pop(mid, None)
            shutil.rmtree(self.root / mid, ignore_errors=True)

    # -------------------------------------------------------------- Papierkorb (wie MeetingRepository.kt)

    TRASH_DAYS = 30

    def move_to_trash(self, mid: str, now_ms: int | None = None) -> bool:
        """Besprechung samt Ordner in den Papierkorb (Inhalte gelöschter Ordner). Laufende bleiben."""
        with self.lock:
            m = self.meetings.get(mid)
            if m is None or m.status in ACTIVE_STATES:
                return False
            self.trash_root.mkdir(parents=True, exist_ok=True)
            dst = self.trash_root / mid
            shutil.rmtree(dst, ignore_errors=True)
            try:
                shutil.move(str(self.root / mid), str(dst))
            except OSError:
                return False
            (dst / "trashed-at.txt").write_text(str(now_ms if now_ms is not None else int(time.time() * 1000)))
            self.meetings.pop(mid, None)
            self.extra.pop(mid, None)
            return True

    def trash(self) -> list[dict]:
        out = []
        if not self.trash_root.is_dir():
            return out
        for d in self.trash_root.iterdir():
            try:
                data = json.loads((d / "meeting.json").read_text("utf-8"))
                m = meeting_from_json(data["meeting"] if "meeting" in data else data)
                out.append({"id": m.id, "title": m.title, "createdAt": m.created_at,
                            "trashedAt": int((d / "trashed-at.txt").read_text().strip())})
            except Exception:  # noqa: BLE001
                continue
        return sorted(out, key=lambda t: -t["trashedAt"])

    def restore_from_trash(self, mid: str) -> Meeting | None:
        with self.lock:
            src = self.trash_root / mid
            dst = self.root / mid
            if not (src / "meeting.json").exists() or dst.exists():
                return None
            shutil.move(str(src), str(dst))
            (dst / "trashed-at.txt").unlink(missing_ok=True)
            data = json.loads((dst / "meeting.json").read_text("utf-8"))
            m = meeting_from_json(data["meeting"] if "meeting" in data else data)
            ex = data.get("extra", {}) if "meeting" in data else {}
            if m.audio_file:
                m = m.copy(audio_file=str(dst / Path(m.audio_file).name))
            if m.folder_id and not self.folders.get(m.folder_id):
                m = m.copy(folder_id="")
            self.extra[m.id] = ex
            return self.save(m)

    def delete_from_trash(self, mid: str) -> None:
        d = self.trash_root / mid
        if d.is_dir():                          # Aufnahmen vorher überschreiben (wie bei Löschfristen)
            for f in d.rglob("*"):
                if f.is_file() and f.suffix.lower() in (".wav", ".m4a", ".mp3", ".ogg", ".opus", ".flac", package.EXT):
                    wipe_file(f)
        shutil.rmtree(d, ignore_errors=True)

    def purge_trash(self, now_ms: int, everything: bool = False) -> list[str]:
        gone = [t["id"] for t in self.trash() if everything or t["trashedAt"] < now_ms - self.TRASH_DAYS * DAY_MS]
        for mid in gone:
            self.delete_from_trash(mid)
        if everything and self.trash_root.is_dir():
            shutil.rmtree(self.trash_root, ignore_errors=True)
        return gone

    def delete_folder(self, fid: str) -> int:
        """Ordner löschen: Einträge in den Papierkorb (nicht verschiebbare bleiben ohne Ordner). Rückgabe: verschoben."""
        moved = 0
        for m in [x for x in self.all() if x.folder_id == fid]:
            if self.move_to_trash(m.id):
                moved += 1
            else:
                self.update(m.id, lambda x: x.copy(folder_id=""))
        self.folders.remove(fid)
        return moved

    def create(self, title: str, status: str = "RECORDING", created_at: int | None = None) -> Meeting:
        mid = str(uuid.uuid4())
        m = Meeting(id=mid, title=title, created_at=created_at or int(time.time() * 1000),
                    audio_file=str(self.dir_for(mid) / "audio.wav"), status=status)
        return self.save(m)

    def candidates_for(self, meeting: Meeting, limit: int = 20, days: int = 90) -> list[tuple[Meeting, object]]:
        start = meeting.created_at - days * 24 * 3600 * 1000
        out = []
        for m in self.all():
            if m.id == meeting.id or not (start <= m.created_at < meeting.created_at):
                continue
            # nur Besprechungen derselben Sprache (Aufgaben einer polnischen Besprechung gehören nicht in eine türkische)
            if not _same_language(m.language, meeting.language):
                continue
            out += [(m, t) for t in m.tasks if not t.done]
        return out[:limit]

    def mark_decision_done(self, mid: str, task_id: str, note: str) -> bool:
        """Als umgesetzt erkannter Beschluss (Kennung beschluesse.task_id); andere Kennungen: False."""
        k = beschluesse.key_of_task_id(task_id)
        origin = self.get(mid) if k else None
        if not origin:
            return False
        cur = next((e for e in beschluesse.entries(origin, date.today()) if e.key == k), None)
        if not cur or cur.status != beschluesse.OPEN:
            return False
        self.update(mid, lambda x: beschluesse.with_state(x, k, beschluesse.DONE, note=note, now=int(time.time() * 1000)))
        return True

    def set_task_done(self, mid: str, task_id: str, done: bool, note: str | None = None) -> None:
        def ch(m: Meeting) -> Meeting:
            tasks = []
            for t in m.tasks:
                if t.id == task_id:
                    t = type(t)(**{**t.__dict__, "done": done, "done_note": note if done else None})
                tasks.append(t)
            return m.copy(tasks=tasks)
        self.update(mid, ch)


# ------------------------------------------------------------------ Löschfristen

DAY_MS = 24 * 60 * 60 * 1000
AUDIO_RETENTION_CHOICES = (0, 7, 30, 90, 365)
MEETING_RETENTION_CHOICES = (0, 90, 365, 3650)
ACTIVE_STATES = ("RECORDING", "QUEUED", "TRANSCRIBING", "SUMMARIZING")


def is_expired(created_at: int, now_ms: int, days: int) -> bool:
    """Wie isExpired der App (RetentionRules.kt): days <= 0 = nie; Zeitstempel in der Zukunft nie."""
    if days <= 0 or created_at <= 0 or now_ms < created_at:
        return False
    return now_ms - created_at >= days * DAY_MS


def retention_start(m) -> int:
    """Wie retentionStart der App: Beginn der Löschfrist. Importierte alte Protokolle ab dem Import (nicht ab
    dem oft Jahre alten Sitzungsdatum); ohne bekannten Importzeitpunkt 0 = nie automatisch löschen."""
    if m.imported_from is not None:
        return int(m.imported_at or 0)
    # importierte Aufnahme: created_at ist das (oft alte) Datum der Datei, die Frist zählt ab dem Import
    return max(m.created_at, int(m.imported_at or 0))


def wipe_file(p: Path) -> bool:
    """Datei einmal mit Nullen überschreiben, dann löschen (nach bestem Bemühen).

    Grenze: Auf SSDs, bei Dateisystemen mit Kopie beim Schreiben (Btrfs, APFS), Schattenkopien und
    Sicherungen kann der alte Inhalt trotzdem noch irgendwo auf dem Datenträger liegen. Wirksam dagegen
    ist nur eine verschlüsselte Festplatte (BitLocker, FileVault, LUKS). True, wenn die Datei weg ist.
    """
    try:
        size = p.stat().st_size
    except FileNotFoundError:
        return True
    except OSError:
        size = 0
    try:
        with open(p, "r+b", buffering=0) as f:
            zeros = bytes(1 << 20)
            left = size
            while left > 0:
                n = min(left, len(zeros))
                f.write(zeros[:n])
                left -= n
            os.fsync(f.fileno())
    except OSError:
        pass
    try:
        p.unlink()
        return True
    except FileNotFoundError:
        return True
    except OSError:
        log.warning("Datei konnte nicht gelöscht werden (gesperrt?)")
        return False


class DeletionLog:
    """Löschprotokoll ohne Inhalte: nur Zeitpunkt, Kennung der Besprechung, was gelöscht wurde, Grund.
    Kein Titel, keine Namen, keine Dateinamen (die enthalten den Titel)."""

    def __init__(self, root: Path):
        self.file = root / "loeschprotokoll.jsonl"
        self.lock = threading.Lock()

    def add(self, mid: str, what: str, reason: str, now_ms: int | None = None) -> None:
        e = {"time": int(now_ms if now_ms is not None else time.time() * 1000), "meeting": mid,
             "what": what, "reason": reason}
        with self.lock, open(self.file, "a", encoding="utf-8") as f:
            f.write(json.dumps(e, ensure_ascii=False) + "\n")

    def entries(self) -> list[dict]:
        out = []
        try:
            lines = self.file.read_text("utf-8").splitlines()
        except OSError:
            return out
        for line in lines:
            try:
                e = json.loads(line)
                out.append({k: e.get(k) for k in ("time", "meeting", "what", "reason")})
            except (ValueError, AttributeError):
                continue
        return out

    def csv(self) -> str:
        """CSV für Excel (Semikolon), älteste zuerst."""
        rows = ["Datum;Besprechung (Kennung);Gelöscht;Grund"]
        for e in self.entries():
            day = datetime.fromtimestamp((e["time"] or 0) / 1000).strftime("%d.%m.%Y %H:%M")
            rows.append(";".join(str(x).replace(";", ",").replace("\n", " ")
                                 for x in (day, e["meeting"], e["what"], e["reason"])))
        return "\r\n".join(rows) + "\r\n"


class Retention:
    """Löschfristen am PC (wie privacy/Retention.kt der App, erweitert um ganze Besprechungen).

    - Aufnahmen: nach ``audio_retention_days`` werden die Tondateien fertig verarbeiteter Besprechungen
      überschrieben und gelöscht; Transkript und Protokoll bleiben, ``audio_deleted`` wird gesetzt.
    - Ganze Besprechung: nach ``meeting_retention_days`` wird die Besprechung gelöscht, dazu die Dateien
      im Ergebnisordner, die die App selbst geschrieben hat (Liste ``extra["files"]``). Andere Dateien im
      Ordner bleiben; der Ordner wird nur entfernt, wenn er danach leer ist.
    - Ausgenommen: Besprechungen mit „Nicht automatisch löschen“ (``extra["keep"]``) und alles, was gerade
      aufgenommen oder verarbeitet wird. Freigegebene Protokolle werden nie automatisch ganz gelöscht
      (sie sind die verbindliche Fassung); ihre Aufnahme fällt aber unter die Audiofrist.
    Läuft beim Start und danach stündlich (start()).
    """

    def __init__(self, lib: "Library", settings: SettingsStore, root: Path, rewrite=None, busy=None,
                 clock=time.time):
        self.lib, self.settings = lib, settings
        self.log = DeletionLog(root)
        self.rewrite = rewrite          # Ausgabedateien neu schreiben (Datei fürs Handy ohne Audio)
        self.busy = busy or (lambda mid: False)
        self.clock = clock
        self.lock = threading.Lock()

    def kept(self, mid: str) -> bool:
        return bool(self.lib.extra.get(mid, {}).get("keep"))

    def _skip(self, m: Meeting) -> bool:
        return self.kept(m.id) or m.status in ACTIVE_STATES or self.busy(m.id)

    def audio_files(self, m: Meeting) -> list[Path]:
        """Tondateien der Besprechung, nur im eigenen Ablageordner (nie die Originaldatei des Nutzers)."""
        home = (self.lib.root / m.id).resolve()
        cand: list[Path] = []
        if m.audio_file:
            cand += [Path(m.audio_file), Path(m.audio_file + ".tmp")]
        cand += [Path(f) for f in (self.lib.extra.get(m.id, {}).get("tracks") or {}).values() if f]
        if home.is_dir():
            for pat in ("*.wav", "*.wav.tmp", "*.npz"):
                cand += list(home.glob(pat))
        out: list[Path] = []
        for p in cand:
            try:
                rp = p.resolve()
            except OSError:
                continue
            if rp.parent == home and rp.is_file() and rp not in out:
                out.append(rp)
        return out

    def should_delete_audio(self, m: Meeting, now_ms: int, days: int) -> bool:
        """Wie shouldDeleteAudio der App: Frist abgelaufen, fertig verarbeitet, Transkript vorhanden."""
        return (not m.audio_deleted and m.status == "DONE" and bool(m.segments)
                and is_expired(retention_start(m), now_ms, days) and not self._skip(m))

    def should_delete_meeting(self, m: Meeting, now_ms: int, days: int) -> bool:
        approved = m.approval is not None and m.approval.status == "freigegeben"
        return is_expired(retention_start(m), now_ms, days) and not approved and not self._skip(m)

    def affected(self, audio_days: int, meeting_days: int, now: float | None = None) -> dict:
        """Wie viele Besprechungen eine neue Einstellung sofort beträfe (Rückfrage in der Oberfläche)."""
        now_ms = int((now if now is not None else self.clock()) * 1000)
        ms = self.lib.all()
        gone = {m.id for m in ms if self.should_delete_meeting(m, now_ms, meeting_days)}
        audio = [m for m in ms if m.id not in gone and self.should_delete_audio(m, now_ms, audio_days)]
        return {"meetings": len(gone), "audio": len(audio)}

    def apply(self, now: float | None = None) -> dict:
        """Fristen anwenden. Rückgabe: Anzahl gelöschter Besprechungen und Aufnahmen."""
        with self.lock:
            now_ms = int((now if now is not None else self.clock()) * 1000)
            s = self.settings.value
            res = {"meetings": 0, "audio": 0}
            for m in self.lib.all():
                try:
                    if self.should_delete_meeting(m, now_ms, s.meeting_retention_days):
                        self.delete_meeting(m.id, f"Frist {s.meeting_retention_days} Tage", now_ms)
                        res["meetings"] += 1
                    elif self.should_delete_audio(m, now_ms, s.audio_retention_days):
                        if self.delete_audio(m.id, f"Frist {s.audio_retention_days} Tage", now_ms):
                            res["audio"] += 1
                except Exception:  # noqa: BLE001  eine Besprechung darf die anderen nicht aufhalten
                    log.exception("Löschfrist für %s", m.id)
            try:                                # Papierkorb (Inhalte gelöschter Ordner): nach 30 Tagen endgültig
                for mid in self.lib.purge_trash(now_ms):
                    self.log.add(mid, "Besprechung", f"Papierkorb {self.lib.TRASH_DAYS} Tage", now_ms)
            except Exception:  # noqa: BLE001
                log.exception("Papierkorb leeren")
            if res["meetings"] or res["audio"]:
                log.info("Löschfristen: %(meetings)d Besprechungen, %(audio)d Aufnahmen gelöscht", res)
            return res

    def delete_audio(self, mid: str, reason: str, now_ms: int | None = None) -> bool:
        m = self.lib.get(mid)
        if m is None:
            return False
        if not all([wipe_file(p) for p in self.audio_files(m)]):
            return False
        m = self.lib.update(mid, lambda x: x.copy(audio_deleted=True))
        self.log.add(mid, "Aufnahme", reason, now_ms)
        # Die Datei fürs Handy enthält die Aufnahme: überschreiben und ohne Audio neu schreiben
        phone = (self.lib.extra.get(mid, {}).get("files") or {}).get("phone")
        if phone and Path(phone).exists():
            wipe_file(Path(phone))
            if self.rewrite and m.status == "DONE":
                try:
                    self.rewrite(m)
                except Exception:  # noqa: BLE001
                    log.exception("Ausgabedateien nach Löschen der Aufnahme")
        return True

    def delete_meeting(self, mid: str, reason: str, now_ms: int | None = None, outputs: bool = True) -> int:
        """Besprechung löschen (Aufnahme überschrieben). outputs: auch die von der App geschriebenen Dateien
        im Ergebnisordner. Rückgabe: Anzahl gelöschter Ausgabedateien."""
        m = self.lib.get(mid)
        if m is None:
            return 0
        ex = self.lib.extra.get(mid, {})
        for p in self.audio_files(m):
            wipe_file(p)
        n = 0
        if outputs:
            for f in (ex.get("files") or {}).values():
                p = Path(f)
                if not p.is_file():
                    continue
                if p.suffix.lower() == package.EXT:       # enthält die Aufnahme
                    ok = wipe_file(p)
                else:
                    try:
                        p.unlink()
                        ok = True
                    except OSError:
                        ok = False
                n += ok
            folder = ex.get("folder")
            if folder:
                try:
                    Path(folder).rmdir()        # nur, wenn leer: fremde Dateien bleiben
                except OSError:
                    pass
        self.lib.delete(mid)
        what = "Besprechung" + (f" und {n} Ausgabedateien" if n else "")
        self.log.add(mid, what, reason, now_ms)
        return n

    def start(self, interval: float = 3600) -> None:
        def loop():
            while True:
                try:
                    self.apply()
                except Exception:  # noqa: BLE001
                    log.exception("Löschfristen")
                time.sleep(interval)
        threading.Thread(target=loop, daemon=True, name="retention").start()


# ------------------------------------------------------------------ Verarbeitung

def output_folder(m: Meeting, docs: Path) -> Path:
    day = datetime.fromtimestamp(m.created_at / 1000).strftime("%Y-%m-%d %H-%M")
    return docs / f"{day} {export.sanitize_file_name(m.title)}"


# Warteschlangen-Eintrag „nur weitere Fassungen“ (statt summary_only True/False)
VERSIONS_ONLY = "versions"


class Processor:
    """Arbeitet Besprechungen nacheinander ab. Alles lokal."""

    nachpruefung = False   # zweiter Aufgaben-Durchgang mit dem Sprachmodell (Hausserver: an)

    def __init__(self, lib: Library, settings: SettingsStore, docs: Path):
        self.lib = lib
        self.settings = settings
        self.docs = docs
        self.q: "queue.Queue[tuple[str, bool]]" = queue.Queue()
        self.queued: set[str] = set()
        self.cancelled = threading.Event()
        self.current: str | None = None
        self.requeue: dict[str, bool | str] = {}
        self._llm = None
        self.guest_requests: dict[str, list[str]] = {}   # Knopf „Kurzfassung in … erstellen“ (auch bei ausgeschalteter Einstellung)
        threading.Thread(target=self._worker, daemon=True).start()

    def model_set(self) -> catalog.ModelSet | None:
        s = catalog.by_id(self.settings.value.model_set)
        if s and catalog.is_installed(s):
            return s
        inst = catalog.installed_sets()
        return inst[0] if inst else None

    def enqueue_versions(self, mid: str) -> None:
        """Nur die erbetenen weiteren Fassungen erzeugen (fertiges Protokoll vom Handy mit Fassungswunsch)."""
        self.enqueue(mid, summary_only=VERSIONS_ONLY)

    def enqueue(self, mid: str, summary_only: bool | str = False) -> None:
        if mid in self.queued:
            if mid == self.current:
                # läuft gerade noch (z. B. abgebrochener Vorgänger derselben Besprechung): danach neu einreihen,
                # sonst bliebe die erneut geschickte Besprechung für immer unverarbeitet
                self.requeue[mid] = summary_only
            return
        self.queued.add(mid)
        self.lib.update(mid, lambda m: m.copy(status="QUEUED", error=None))
        self.lib.progress[mid] = (0.0, "Wartet auf Verarbeitung …")
        self.q.put((mid, summary_only))

    def cancel(self) -> None:
        self.cancelled.set()
        if self._llm is not None:
            self._llm.cancel()

    def _worker(self) -> None:
        while True:
            mid, summary_only = self.q.get()
            self.cancelled.clear()
            self.current = mid
            try:
                self._run(mid, summary_only)
            finally:
                self.current = None
                self.queued.discard(mid)
                self.lib.progress.pop(mid, None)
                if mid in self.requeue:
                    again = self.requeue.pop(mid)
                    if self.lib.get(mid) is not None:
                        self.enqueue(mid, again)

    def _prog(self, mid: str, status: str, f: float, text: str) -> None:
        self.lib.progress[mid] = (max(0.0, min(1.0, f)), text)
        m = self.lib.get(mid)
        if m and m.status != status:
            self.lib.update(mid, lambda x: x.copy(status=status), persist=False)

    def _run(self, mid: str, summary_only: bool) -> None:
        from .generator import LlmError
        m = self.lib.get(mid)
        if m is None:
            return
        s = self.model_set()
        if s is None:
            self._fail(mid, "Die KI ist noch nicht eingerichtet. Bitte zuerst die KI-Modelle laden.")
            return
        if summary_only == VERSIONS_ONLY and m.segments:
            return self._run_versions(mid, s)
        try:
            retranscribe = not summary_only or not m.segments
            if retranscribe:
                self._transcribe(mid, s)
            if self.cancelled.is_set():
                return self._abort(mid)
            # Nur beim Neuerstellen bleiben von Hand geänderte Teile (Belege passen dann noch)
            self._summarize(mid, s, keep_edits=not retranscribe)
            if self.cancelled.is_set():
                return self._abort(mid)
            self.lib.update(mid, lambda x: x.copy(status="DONE", error=None))
            m = self.after_processing(mid)
            try:
                self.write_outputs(m)
            except Exception:  # noqa: BLE001  Protokoll ist fertig, nur die Dateien fehlen
                log.error("Export fehlgeschlagen\n%s", traceback.format_exc())
        except LlmError as e:
            if self.cancelled.is_set():
                self._abort(mid)
            else:
                self._fail(mid, str(e))
        except MemoryError:
            self._fail(mid, "Zu wenig Arbeitsspeicher. Bitte andere Programme schließen.")
        except Exception as e:  # noqa: BLE001
            log.error("Verarbeitung fehlgeschlagen\n%s", traceback.format_exc())
            self._fail(mid, f"Verarbeitung fehlgeschlagen: {e}")

    def fach_aktiv(self, s: catalog.ModelSet, mid: str | None = None) -> bool:
        """Zweiter Fachbegriff-Durchgang: Einstellung an, Paket geladen und ein Arbeitsfeld gewählt. Bei Whisper als
        Spracherkennung (große Server-Pakete) prüft Whisper mit Fachbegriff-Hinweis die Beiträge ein zweites Mal."""
        return (self.settings.value.fach_genauer and catalog.is_installed(catalog.FACH) and bool(self.domain(mid)))

    def _timing(self, mid: str, **kw) -> None:
        """Laufzeiten je Schritt in den Zusatzdaten der Besprechung (Anzeige im Transkript, Protokolldatei)."""
        t = {**self.lib.extra.get(mid, {}).get("timing", {}), **kw}
        m = self.lib.get(mid)
        if m:
            self.lib.save(m, {"timing": t})
        log.info("Laufzeit %s: %s", mid, t)

    def _transcribe(self, mid: str, s: catalog.ModelSet) -> None:
        from . import audio, transcribe as tr
        t_start = time.time()
        fach = self.fach_aktiv(s, mid)
        share = 0.65 if fach else 0.8      # Anteil des Mitschreibens am Fortschrittsbalken
        self._prog(mid, "TRANSCRIBING", 0.0, "Lade Aufnahme …")
        m = self.lib.get(mid)
        online = self.prepare_online(mid)       # Zwei-Spur-Aufnahme: Mischung erzeugen (einmalig)
        if not m.audio_file or not Path(m.audio_file).exists():
            raise RuntimeError("Die Aufnahme fehlt.")
        samples = audio.read_mono16k(m.audio_file)
        if len(samples) < 16000:
            raise RuntimeError("Die Aufnahme ist zu kurz.")
        self.lib.update(mid, lambda x: x.copy(duration_sec=len(samples) / 16000))
        self._prog(mid, "TRANSCRIBING", 0.01, "Erkenne Sprecher …")
        lang = self.language(mid)
        base = s
        s = self.asr_set(lang, s)
        words: list = []
        mixed = False
        self.lib.update(mid, lambda x: x.copy(spoken_languages=[]))
        if online is not None:
            res = self._online_transcribe(mid, m, s, online, lang, share, words)
            if res is None:
                return
            raw, speakers = res
        else:
            if m.is_note:
                # Sprachnotiz: ein Sprecher, keine Sprechererkennung (wie ProcessingService.kt)
                turns = []
            else:
                def dprog(f: float) -> bool:
                    self._prog(mid, "TRANSCRIBING", 0.2 * f, "Erkenne Sprecher …")
                    return not self.cancelled.is_set()
                turns = tr.diarize(samples, m.expected_speakers, dprog)
                # Teilnehmerliste als Obergrenze: mehr Stimmen als Teilnehmende sind meist im Lärm/Hall getrennte
                # Stimmen (wie ProcessingService.kt / Pipeline.swift)
                n_list = len([p for p in m.participants if p.strip()])
                if m.expected_speakers <= 0 and n_list >= 2 and len({t.speaker for t in turns}) > n_list \
                        and not self.cancelled.is_set():
                    log.info("Mehr Stimmen als Teilnehmende %s: neu mit %d", mid, n_list)
                    turns = tr.diarize(samples, n_list, dprog)
            if self.cancelled.is_set():
                return
            chunks = tr.plan_chunks(turns, samples)
            if not m.is_note:   # Hall: aufgeteilte Stimmen zusammenlegen (sprecher.py)
                chunks, merge_info = tr.consolidate(samples, chunks, m.expected_speakers)
                if merge_info:
                    log.info("Sprecher zusammenlegen %s: %s", mid, merge_info)
            chunk_langs = None
            if lang == "auto" and catalog.is_installed(catalog.FACH):
                # „Automatisch“ mit Sprachpaket: Sprache je Sprecher (auch Sprachen, die nur das Sprachpaket kennt,
                # und Sprachwechsel innerhalb der Besprechung, wie LanguageMix.kt)
                self._prog(mid, "TRANSCRIBING", 0.2, "Erkenne Sprache …")
                plan = tr.language_plan(samples, chunks, set(MEETING_LANGUAGES), "turbo")
                if plan and plan[0]:
                    langs, chunk_langs = plan
                    lang = langs[0]
                    every = langs if len(langs) > 1 else []
                    self.lib.update(mid, lambda x: x.copy(language=langs[0], spoken_languages=every))
                    s = self.asr_set(lang, base)
            count = max((c.speaker for c in chunks), default=0) + 1
            speakers = [Speaker(i, f"Person {i + 1}") for i in range(count)]
            if m.is_note:
                speakers = [Speaker(0, self.settings.value.own_name.strip() or "Person 1")]
            self.lib.update(mid, lambda x: x.copy(speakers=speakers, segments=[]))

            def on_prog(done: int, total: int, partial) -> bool:
                self.lib.update(mid, lambda x: x.copy(segments=list(partial)), persist=False)
                self._prog(mid, "TRANSCRIBING", 0.2 + share * done / total,
                           f"Schreibe mit … {int(100 * done / total)} %")
                return not self.cancelled.is_set()

            # Lärm: Spracherkennung auf entrauschter Fassung (nur bei Bedarf, wie die App)
            from . import enhance
            if enhance.needed(samples) and enhance.available():
                self._prog(mid, "TRANSCRIBING", 0.2, "Verbessere Sprache bei Lärm …")
            asr_samples, _ = enhance.prepare(samples)
            from .versions import ASR_PARAKEET
            mixed = bool(chunk_langs) and len(set(chunk_langs)) > 1 and any(c not in ASR_PARAKEET for c in chunk_langs)
            if mixed:
                raw = self._transcribe_mixed(asr_samples, chunks, chunk_langs, base, m, mid, on_prog)
            else:
                raw = tr.transcribe(asr_samples, chunks, s.whisper, "" if lang == "auto" else lang, on_prog,
                                    m.expected_speakers, self.vocab(mid) + self.learned_names(mid), words_out=words)
        if self.cancelled.is_set():
            return
        if lang == "auto":
            # Sprache am erkannten Text bestimmen (Deutsch, wenn unklar)
            from . import english
            lang = english.detect(" ".join(g.text for g in raw[:60])) or "de"
            self.lib.update(mid, lambda x: x.copy(language=lang))
        # Fachwortschatz und Fachkorrektur nur für deutsche Besprechungen
        vocab, domain = (self.vocab(mid), self.domain(mid)) if lang == "de" and not mixed else ([], [])
        # gemerkte Hörfehler aus dem eigenen Wörterbuch zuerst („Digitalzeichen → Vitalzeichen“)
        fx = self.fixes(mid)
        if fx:
            raw = [type(g)(g.speaker_id, g.start, g.end, vocabulary.apply_fixes(g.text, fx)) for g in raw]
        segs = [type(g)(g.speaker_id, g.start, g.end, vocabulary.correct(g.text, vocab, domain)) for g in raw] \
            if vocab or domain else raw
        if lang == "en":   # buchstabierte Anrede, verhörte Namen nach Anrede (Teilnehmer/Wörterbuch)
            from . import english
            names = self.vocab(mid)
            segs = [type(g)(g.speaker_id, g.start, g.end, english.snap_names(english.normalize_titles(g.text), names))
                    for g in segs]
        t_asr = time.time() - t_start
        timing = {"erkennung": round(t_asr, 1), "audio": round(len(samples) / 16000, 1)}
        if fach and segs and lang == "de" and not mixed:
            self.lib.update(mid, lambda x: x.copy(segments=list(segs)), persist=False)
            # gelernte Namen als zusätzliche Kandidaten mit akustischer Gegenprobe (namen.py)
            extra = [n for n in self.learned_names(mid) if len(n) >= 5 and n not in domain]
            if not words:   # Whisper liefert keine Wortzeiten: Satzzeiten nach Textlänge geschätzt
                from .fach_zweitdurchgang import satz_woerter
                words = satz_woerter(raw)
            segs, info = self._fach_pass(mid, samples, words, segs, vocab, domain + extra, 0.2 + share)
            timing["fachbegriffe"] = info.get("sekunden", 0.0)
            timing["fach"] = info
            if self.cancelled.is_set():
                return
            if fx:   # die Fach-Prüfung arbeitet mit den Wörtern der Erkennung: gemerkte Hörfehler danach erneut
                segs = [type(g)(g.speaker_id, g.start, g.end, vocabulary.apply_fixes(g.text, fx)) for g in segs]
        if lang == "de" and not mixed and segs:
            # Namen einheitlich schreiben, auch ohne Teilnehmerliste (namen.py)
            from . import namen
            known = namen.learned(list(m.participants) + vocab) + self.learned_names(mid)
            texts, mapping = namen.unify([g.text for g in segs], known)
            if mapping:
                log.info("Namen vereinheitlicht %s: %d Schreibweisen", mid, len(mapping))   # nie Inhalte ins Logbuch
                segs = [type(g)(g.speaker_id, g.start, g.end, t) for g, t in zip(segs, texts)]
        self._timing(mid, **timing)
        used = {g.speaker_id for g in segs}
        # unbenannte Sprecher mit Namen aus dem Gespräch („Mein Name ist …“, „Frau Schmidt, …?“), wie die App
        from . import sprechernamen
        speakers = sprechernamen.name_speakers(segs, speakers, list(m.participants), lang, m.is_note)
        self.lib.update(mid, lambda x: x.copy(segments=segs, speakers=[p for p in speakers if p.id in used]))
        if not segs:
            raise RuntimeError("In der Aufnahme wurde keine Sprache erkannt.")

    # -------------------------------------------------------------- Online-Besprechung (Zwei-Spur)

    def prepare_online(self, mid: str, progress: bool = True) -> dict | None:
        """Zwei-Spur-Aufnahme auswerten (Echo entfernen, ausrichten, mischen) – einmalig, danach aus dem Ordner.
        None, wenn die Besprechung keine Zwei-Spur-Aufnahme ist (oder eine Spur fehlt)."""
        from . import zweispur
        m = self.lib.get(mid)
        ex = self.lib.extra.get(mid, {})
        tracks = ex.get("tracks") or {}
        if not m or not tracks.get("mic") or not tracks.get("system"):
            return None
        if not all(Path(f).exists() for f in (tracks["mic"], tracks["system"])):
            return None
        folder = Path(tracks["mic"]).parent
        if progress and (not (folder / "zweispur.npz").exists() or not Path(m.audio_file).exists()):
            self._prog(mid, "TRANSCRIBING", 0.0, "Bereite Zwei-Spur-Aufnahme vor …")
        info = zweispur.prepare(folder, Path(m.audio_file), ex.get("trackOffsets") or {})
        if ex.get("online") != info:
            self.lib.save(self.lib.get(mid), {"online": info})
        ana = zweispur.load_analysis(folder)
        return {"info": info, "analysis": ana, "system": tracks["system"], "mic": tracks["mic"]} if ana else None

    def own_name(self) -> str:
        return self.settings.value.own_name.strip() or "Ich"

    def _online_transcribe(self, mid: str, m: Meeting, s: catalog.ModelSet, online: dict, lang: str,
                           share: float, words_out: list):
        """Online-Besprechung: beide Spuren getrennt erkennen. Mikrofon nur, wo eigene Sprache ist (= eigener
        Name, ohne Sprechererkennung), Systemton mit Sprechererkennung (= die anderen). Auch gleichzeitiges
        Sprechen bleibt so vollständig. Rückgabe (Segmente, Sprecher) oder None bei Abbruch."""
        from . import audio, transcribe as tr, zweispur
        ana, fs = online["analysis"], online["analysis"]["frame_sec"]
        n_remote = max(0, m.expected_speakers - 1) if m.expected_speakers > 0 else 0
        sys_samples = audio.read_mono16k(online["system"])
        sys_turns: list = []
        sys_sec = float(ana["sys"].sum()) * fs
        if sys_sec >= 1.0 and len(sys_samples) >= 16000:
            raw_turns = tr.diarize(sys_samples, n_remote,
                                   lambda f: (self._prog(mid, "TRANSCRIBING", 0.2 * f, "Erkenne Sprecher …"),
                                              not self.cancelled.is_set())[1])
            if self.cancelled.is_set():
                return None
            sys_turns = [tr.Turn(t.start, t.end, t.speaker + 1) for t in tr.plan_chunks(raw_turns, sys_samples)]
            if not sys_turns:          # Sprechererkennung fand nichts: alles Systemton = eine Person
                sys_turns = [c for t in zweispur.mask_turns(ana["sys"], fs, 1) for c in tr._split_long(t, sys_samples)]
        mic = zweispur.gate(audio.read_mono16k(online["mic"]), ana["near"], fs)
        g_mic = zweispur.speech_gain(mic, ana["near"], fs)    # Pegel nur über die eigenen Beiträge
        me_turns = [c for t in zweispur.mask_turns(ana["near"], fs, 0) for c in tr._split_long(t, mic)]
        me_sec = sum(t.end - t.start for t in me_turns)
        tot = max(1e-6, me_sec + sum(t.end - t.start for t in sys_turns))
        count = max((t.speaker for t in sys_turns), default=0) + 1
        speakers = [Speaker(0, self.own_name())] + [Speaker(i, f"Person {i}") for i in range(1, count)]
        self.lib.update(mid, lambda x: x.copy(speakers=speakers, segments=[]))
        log.info("Online-Besprechung %s: eigene Sprache %.0f s, Systemton %.0f s, %d andere Sprecher",
                 mid, me_sec, sys_sec, count - 1)
        lg = "" if lang == "auto" else lang
        done_segs: list = []

        def prog(base: float, weight: float):
            def on_prog(done: int, total: int, partial) -> bool:
                cur = zweispur.merge_segments(done_segs, partial)
                self.lib.update(mid, lambda x: x.copy(segments=cur), persist=False)
                f = base + weight * done / max(1, total)
                self._prog(mid, "TRANSCRIBING", 0.2 + share * f, f"Schreibe mit … {int(100 * f)} %")
                return not self.cancelled.is_set()
            return on_prog

        w_sys: list = []
        if sys_turns:
            done_segs = tr.transcribe(sys_samples, sys_turns, s.whisper, lg, prog(0.0, 1 - me_sec / tot),
                                      n_remote, self.vocab(mid), words_out=w_sys)
        del sys_samples
        if self.cancelled.is_set():
            return None
        w_me: list = []
        me_segs: list = []
        if me_turns:
            me_segs = tr.transcribe(mic, me_turns, s.whisper, lg, prog(1 - me_sec / tot, me_sec / tot),
                                    0, self.vocab(mid), words_out=w_me, gain=g_mic)
            me_segs = [type(g)(0, g.start, g.end, g.text) for g in me_segs]
        del mic
        words_out.extend(sorted(w_sys + w_me, key=lambda w: w.start))
        raw, remap = zweispur.renumber_remote(zweispur.merge_segments(done_segs, me_segs))
        speakers = [Speaker(0, self.own_name())] + [Speaker(n, f"Person {n}") for o, n in remap.items() if n > 0]
        return raw, speakers

    def _transcribe_mixed(self, samples, chunks, chunk_langs: list[str], base: catalog.ModelSet, m: Meeting, mid: str,
                          on_prog) -> list:
        """Sprachwechsel: Abschnitte der Grundausstattung gemeinsam, die übrigen je Sprache mit dem Sprachpaket;
        Ergebnis zeitlich sortiert (wie transcribeMixed in der App)."""
        from . import transcribe as tr
        from .versions import ASR_PARAKEET
        groups: dict[str, list[int]] = {}
        for i, code in enumerate(chunk_langs):
            groups.setdefault("" if code in ASR_PARAKEET else code, []).append(i)
        out: list = []
        before = 0
        for code in sorted(groups):
            sub = [chunks[i] for i in groups[code]]
            done0 = list(out)

            def prog(done: int, total: int, partial, _n=len(sub), _b=before, _d=done0) -> bool:
                return on_prog(_b + _n * done / max(1, total), len(chunks), sorted(_d + list(partial), key=lambda g: g.start))

            whisper = base.whisper if not code else "turbo"
            out += tr.transcribe(samples, sub, whisper, code, prog, m.expected_speakers, self.vocab(mid))
            before += len(sub)
            if self.cancelled.is_set():
                break
        return sorted(out, key=lambda g: g.start)

    @staticmethod
    def asr_set(lang: str, s: catalog.ModelSet) -> catalog.ModelSet:
        """Spracherkennung für [lang]: die Grundausstattung kennt 25 europäische Sprachen; andere (Türkisch,
        Arabisch …) erkennt das große Modell aus dem Paket „Fachbegriffe genauer“. Fehlt es, eine verständliche
        Meldung."""
        from .versions import ASR_PARAKEET, ASR_TURBO_BETTER, language_name
        if lang in ("auto", "") or s.whisper != "parakeet":
            return s
        if lang in ASR_PARAKEET:
            # einige europäische Sprachen erkennt das große Modell deutlich besser (Messung), falls installiert
            if lang in ASR_TURBO_BETTER and catalog.is_installed(catalog.FACH):
                return dataclasses.replace(s, whisper="turbo")
            return s
        if not catalog.is_installed(catalog.FACH):
            raise RuntimeError(f"Für {language_name(lang)} wird das Paket „Fachbegriffe genauer“ (Whisper-Spracherkennung) "
                               "benötigt. Bitte unter Einstellungen > Modelle laden.")
        return dataclasses.replace(s, whisper="turbo")

    def language(self, mid: str) -> str:
        """Besprechungssprache: an der Besprechung, sonst aus dem Handy-Paket, sonst Einstellung ("de", "en", "auto")."""
        m = self.lib.get(mid)
        lang = (m.language if m else "") or self.lib.extra.get(mid, {}).get("language") or self.settings.value.language
        from .versions import LANGUAGE_NAMES       # weitere Sprachen: Erkennung und Protokoll in dieser Sprache
        return lang if lang == "auto" or lang in LANGUAGE_NAMES else "de"

    def _fach_pass(self, mid: str, samples, words, segs, vocab, domain, base: float):
        """Zweiter Erkennungsdurchgang für Fachbegriffe (fach_zweitdurchgang.py). Fehler: Transkript wie bisher."""
        from . import fach_zweitdurchgang as fz
        from .hardware import asr_threads, info as hw_info
        from .whisper_prompt import WhisperPrompt
        self._prog(mid, "TRANSCRIBING", base, "Fachbegriffe prüfen …")
        model: list = []

        class Lazy:   # Whisper (~1 GB) erst laden, wenn ein Satz wirklich geprüft wird
            def transcribe(self, x, prompt=""):
                if not model:
                    p = "turbo"
                    model.append(WhisperPrompt(catalog.path(f"{p}-encoder.int8.onnx"),
                                               catalog.path(f"{p}-decoder.int8.onnx"),
                                               catalog.path(f"{p}-tokens.txt"), asr_threads(hw_info())))
                return model[0].transcribe(x, prompt)

        vad = None
        try:
            vad = fz.Vad(str(catalog.path(catalog.SILERO_VAD)))
        except Exception as e:  # noqa: BLE001  ohne VAD nur Energieprüfung
            log.warning("VAD nicht verfügbar: %s", e)

        def prog(done: int, total: int) -> bool:
            if total:
                self._prog(mid, "TRANSCRIBING", base + (0.995 - base) * done / total,
                           f"Fachbegriffe prüfen … {done} von {total} Sätzen")
            return not self.cancelled.is_set()

        try:
            res = fz.pruefe(samples, words, segs, domain, vocab, Lazy(), vad, prog)
        except Exception:  # noqa: BLE001
            log.error("Fachbegriff-Durchgang fehlgeschlagen\n%s", traceback.format_exc())
            return segs, {"fehler": True}
        finally:
            model.clear()
        for a, b in res.beispiele:      # Inhalte nur in der Fehlersuche, nie im normalen Logbuch
            log.debug("Fachbegriffe: „%s“ → „%s“", a, b)
        return res.segments, res.info()

    def fixes(self, mid: str) -> list[tuple[str, str]]:
        ex = self.lib.extra.get(mid, {})
        return vocabulary.fixes(list(ex.get("vocabulary") or []) + self.settings.value.vocabulary)

    def vocab(self, mid: str) -> list[str]:
        ex = self.lib.extra.get(mid, {})
        m = self.lib.get(mid)
        # Teilnehmerliste zuerst (wie die App): Hotwords, Fachbegriff-Prüfung und Schreibweise im Prompt
        names = vocabulary.participant_terms(list(m.participants)) if m else []
        return vocabulary.clean_terms(names + list(ex.get("vocabulary") or []) + self.settings.value.vocabulary)

    def learned_names(self, mid: str) -> list[str]:
        """Gelernte Nachnamen (namen.py): Ordner für Klienten/Patienten, frühere Besprechungen (Teilnehmende,
        benannte Sprecher, Zuständige), neueste zuerst. Einmal je Besprechung berechnet."""
        cache = getattr(self, "_learned", None)
        if cache and cache[0] == mid:
            return cache[1]
        from . import namen, notiz
        entries = [f.name for f in self.lib.folders.all() if f.type in (notiz.TYPE_KLIENT, notiz.TYPE_PATIENT)]
        for om in sorted(self.lib.all(), key=lambda x: -x.created_at)[:300]:
            if om.id == mid:
                continue
            entries += list(om.participants) + [sp.name for sp in om.speakers if sp.profile_id or
                                                not sp.name.startswith(("Person ", "Sprecher "))]
            entries += [t.owner for t in om.tasks if t.owner not in ("", "offen")]
        out = namen.learned(entries)
        self._learned = (mid, out)
        return out

    def tasks_on(self, mid: str | None = None) -> bool:
        """„Aufgaben erkennen“: vom Handy mitgeschickt (Hausserver) hat Vorrang vor der Einstellung hier."""
        ex = self.lib.extra.get(mid, {}) if mid else {}
        if isinstance(ex.get("detectTasks"), bool):
            return ex["detectTasks"]
        return self.settings.value.detect_tasks

    def domain(self, mid: str | None = None) -> list[str]:
        """Fachwortschatz der gewählten Branche samt Unterbereichen; vom Handy mitgeschickt (Hausserver) hat das
        Arbeitsfeld der Besprechung Vorrang."""
        ex = self.lib.extra.get(mid, {}) if mid else {}
        if ex.get("branche") in branchen.BRANCHEN:
            return branchen.terms(ex["branche"], list(ex.get("subareas") or []))
        return branchen.terms(self.settings.value.branche, self.settings.value.subareas)

    def _summarize(self, mid: str, s: catalog.ModelSet, keep_edits: bool = False) -> None:
        from . import notiz
        from .generator import OpenTask, ProtocolGenerator
        from .llm import LocalLlm
        m = self.lib.get(mid)
        if not m.segments:
            return
        self._prog(mid, "SUMMARIZING", 0.0, "Lade Sprachmodell …")
        ex = self.lib.extra.get(mid, {})
        if ex.get("openTasks"):          # vom Handy mitgeschickte offene Aufgaben
            open_tasks = [OpenTask(f"A{i + 1}", str(t.get("taskId")), str(t.get("meetingId")),
                                   str(t.get("text")), str(t.get("owner") or "offen"))
                          for i, t in enumerate(ex["openTasks"])]
        elif self.settings.value.track_tasks and self.tasks_on(mid):
            open_tasks = [OpenTask(f"A{i + 1}", t.id, om.id, t.text, t.owner)
                          for i, (om, t) in enumerate(self.lib.candidates_for(m))]
            # offene Beschlüsse früherer Sitzungen derselben Art wie offene Aufgaben (beschluesse.py)
            en = (m.language or "") == "en"
            open_tasks += [OpenTask(f"A{len(open_tasks) + i + 1}", beschluesse.task_id(e), e.meeting_id,
                                    beschluesse.prompt_text(e, en), beschluesse.prompt_owner(e, en))
                           for i, e in enumerate(beschluesse.open_for(m, self.lib.all(), date.today()))]
        else:
            open_tasks = []
        t_start = time.time()
        llm = LocalLlm(catalog.path(s.llm.name), s.context, s.no_think)
        self._llm = llm
        try:
            lang = self.language(mid)
            if lang == "auto":
                from . import english
                lang = english.detect(" ".join(g.text for g in m.segments[:60])) or "de"
            # andere Sprachen: Protokoll auf Deutsch (Standard) oder in der Originalsprache (Einstellung)
            spoken = lang
            if lang not in ("de", "en") and not self.settings.value.protocol_original:
                lang = "de"
            gen = ProtocolGenerator(llm, compact_json=s.id == "kompakt", language=lang, spoken=spoken,
                                    tasks_on=self.tasks_on(mid))
            res = gen.generate(
                title=m.title, date_millis=m.created_at, segments=m.segments, speakers=m.speakers,
                want_summary=m.mode == "ERGEBNIS", agenda=m.agenda, open_tasks=open_tasks,
                template=m.template, custom=self.lib.custom_template(m),
                # eigene Begriffe plus nur die Branchenbegriffe, die im Transkript vorkommen
                vocabulary=vocabulary.for_prompt("\n".join(g.text for g in m.segments), self.vocab(mid), self.domain(mid))
                if spoken == "de" else self.vocab(mid),
                highlights=m.highlights, notes=m.notes,
                progress=lambda f, t: (self._prog(mid, "SUMMARIZING", f, t), not self.cancelled.is_set())[1],
                note_rule=notiz.RULE if m.is_note else None,
                participants=list(m.participants),
            )
            if self.nachpruefung and gen.tasks_on and lang == "de" and not m.is_note and not self.cancelled.is_set():
                # Hausserver: das große Modell liest das Transkript ein zweites Mal und ergänzt fehlende Aufgaben
                from .generator import nachpruefen
                self._prog(mid, "SUMMARIZING", 0.98, "Prüfe Aufgaben ein zweites Mal …")
                n0 = len(res.tasks)
                res = nachpruefen(gen, m.title, m.segments, m.speakers, res, m.created_at)
                if len(res.tasks) > n0:
                    log.info("Nachprüfung %s: %d Aufgabe(n) ergänzt", mid, len(res.tasks) - n0)
        finally:
            self._llm = None
            llm.close()
        if lang == "de":
            # Namen im Protokoll gegen das Transkript prüfen (verschrieben oder erfunden, namen.py)
            from . import namen
            summ, tks, sens, n_fix = namen.fix_protocol(
                res.summary, res.tasks, [g.text for g in m.segments], list(m.participants),
                [sp.name for sp in m.speakers], res.sensitive_terms)
            if n_fix:
                log.info("Namen im Protokoll korrigiert %s: %d", mid, n_fix)
                res = dataclasses.replace(res, summary=summ, tasks=tks, sensitive_terms=sens)
        if lang == "de" and not m.is_note:   # nächster Termin aus dem Gespräch, falls im Protokoll vergessen
            from . import termin
            res = dataclasses.replace(res, summary=termin.ergaenze(res.summary, [g.text for g in m.segments]))
        date_text = datetime.fromtimestamp(m.created_at / 1000).strftime("%d.%m.%Y")
        done_ids = {t.task_id for t in res.completed}
        for t in res.completed:
            if self.lib.get(t.meeting_id):
                note = (f"Done according to meeting “{m.title}” on {date_text}" if lang == "en"
                        else f"Erledigt laut Besprechung „{m.title}“ vom {date_text}")
                if not self.lib.mark_decision_done(t.meeting_id, t.task_id, note):
                    self.lib.set_task_done(t.meeting_id, t.task_id, True, note)
        follow = [FollowUp(t.task_id, t.meeting_id, t.text, t.owner, t.task_id in done_ids,
                           res.completed_refs.get(t.task_id, -1)) for t in open_tasks]

        def apply(x: Meeting) -> Meeting:
            done_texts = {t.text for t in x.tasks if t.done}
            # Sprachnotiz: Aufgaben fest nachbereinigen (notiz.clean_tasks, wortgleich mit der App)
            # und Aufgaben, die ausdrücklich im Diktat stehen („Bitte … anrufen“, „… muss … werden“), fest übernehmen
            raw = notiz.clean_tasks(notiz.with_dictated(res.tasks, notiz.dictated_tasks(
                [g.text for g in m.segments], datetime.fromtimestamp(m.created_at / 1000).date()))) if m.is_note else res.tasks
            tasks = [type(t)(**{**t.__dict__, "done": True}) if t.text in done_texts else t for t in raw]
            seen, terms = set(), []
            for term in x.sensitive_terms + res.sensitive_terms:
                if term.lower() not in seen:
                    seen.add(term.lower())
                    terms.append(term)
            summary = res.summary if x.mode == "ERGEBNIS" else x.summary
            if keep_edits:
                summary, tasks = edits.keep_edited(x, summary, tasks)
            return x.copy(summary=summary, tasks=tasks, follow_ups=follow, sensitive_terms=terms)
        self.lib.update(mid, apply)
        self._timing(mid, protokoll=round(time.time() - t_start, 1))
        if self.versions_after_summary:
            self.make_versions(mid, s)

    def _run_versions(self, mid: str, s: catalog.ModelSet) -> None:
        """Nur weitere Fassungen: Transkript und Protokoll bleiben, wie sie sind."""
        try:
            self.make_versions(mid, s)
        except Exception:  # noqa: BLE001  Protokoll ist fertig, nur die Fassungen fehlen
            log.error("Weitere Fassungen fehlgeschlagen\n%s", traceback.format_exc())
        if self.cancelled.is_set():
            return self._abort(mid)
        self.lib.update(mid, lambda x: x.copy(status="DONE", error=None))
        m = self.after_processing(mid)
        try:
            self.write_outputs(m)
        except Exception:  # noqa: BLE001
            log.error("Export fehlgeschlagen\n%s", traceback.format_exc())

    def after_processing(self, mid: str) -> Meeting | None:
        """Nach der Verarbeitung: auf Wunsch geschwärzt speichern (saveredact.py), dann Belege je Satz berechnen
        (belege.py). Fehler hier dürfen das fertige Protokoll nicht verderben."""
        from . import belege, saveredact
        st = self.settings.value
        root = self.lib.root.parent
        redacted = False

        def change(x: Meeting) -> Meeting:
            nonlocal redacted
            if st.redact_on_save:
                table = saveredact.PseudonymTable.load(root)
                y = saveredact.apply(x, list(st.always_redact), table)
                if y is not x:
                    table.save(root)
                    redacted = True
                    x = y
            return belege.attach(x)
        try:
            m = self.lib.update(mid, change)
        except Exception:  # noqa: BLE001
            log.error("Schwärzen/Belege fehlgeschlagen\n%s", traceback.format_exc())
            return self.lib.get(mid)
        if redacted and st.redact_delete_audio and m is not None and not m.audio_deleted:
            try:
                Retention(self.lib, self.settings, root).delete_audio(mid, "Beim Speichern geschwärzt")
            except Exception:  # noqa: BLE001
                log.error("Aufnahme nicht gelöscht\n%s", traceback.format_exc())
            m = self.lib.get(mid)
        return m

    versions_after_summary = True      # Hausserver: erst nach der Gegenprüfung (siehe HausProcessor)

    def version_requests(self, mid: str) -> list:
        """Erbetene weitere Fassungen (Paket vom Handy, Knopf am PC) und, wenn eingestellt, fehlende Kurzfassungen
        für Gäste in ihrer Sprache (mehrsprachige Besprechung mit deutschem Protokoll)."""
        from . import gaeste, versions
        m = self.lib.get(mid)
        reqs = versions.requests_from_json(self.lib.extra.get(mid, {}).get("versions"), self.language(mid))
        if m is None or m.mode != "ERGEBNIS" or m.summary.is_empty:
            return reqs
        langs = list(self.guest_requests.get(mid, []))
        ms = self.model_set()      # mit „kompakt“ nur auf Knopfdruck (Messung: Sinn oft falsch)
        if self.settings.value.guest_summary and ms is not None and gaeste.auto_allowed(ms.id):
            langs += gaeste.missing_languages(m)
        have = {r.lang for r in reqs if r.kind == gaeste.KIND}
        for lang in langs:
            if gaeste.offered(lang) and lang not in have:
                have.add(lang)
                reqs.append(versions.VersionRequest(gaeste.KIND, "", lang))
        return reqs

    def request_guest_summary(self, mid: str, lang: str) -> None:
        """Kurzfassung für Gäste in [lang] erzeugen (Knopf am fertigen Protokoll)."""
        from . import gaeste
        if not gaeste.offered(lang):
            raise ValueError("Für diese Sprache gibt es keine Kurzfassung.")
        m = self.lib.get(mid)
        if m is None or m.status != "DONE" or not m.segments:
            raise ValueError("Nur fertige Protokolle.")
        self.guest_requests.setdefault(mid, [])
        if lang not in self.guest_requests[mid]:
            self.guest_requests[mid].append(lang)
        self.enqueue_versions(mid)

    def make_versions(self, mid: str, s: catalog.ModelSet, llm=None) -> None:
        """Weitere Fassungen, die das Handy im Paket erbeten hat (settings.versions), und Kurzfassungen für Gäste.
        Ohne Anfrage: nichts."""
        from . import versions
        from .generator import Cancelled
        m = self.lib.get(mid)
        reqs = self.version_requests(mid)
        if not reqs or m is None or not m.segments or self.cancelled.is_set():
            return
        t_start = time.time()
        own = llm is None
        if own:
            from .llm import LocalLlm
            self._prog(mid, "SUMMARIZING", 0.0, "Lade Sprachmodell …")
            llm = LocalLlm(catalog.path(s.llm.name), s.context, s.no_think)
            self._llm = llm
        try:
            new, stats = versions.generate_all(
                m, reqs, llm, s.llm.name,
                progress=lambda f, t: (self._prog(mid, "SUMMARIZING", f, t), not self.cancelled.is_set())[1])
        except Cancelled:
            return
        finally:
            if own:
                self._llm = None
                llm.close()
        self.guest_requests.pop(mid, None)
        self.lib.update(mid, lambda x: x.copy(versions=versions.merge(x.versions, new)))
        log.info("Weitere Fassungen: %(erbeten)d erbeten, %(erstellt)d erstellt, %(verworfen)d verworfen", stats)
        self._timing(mid, fassungen=round(time.time() - t_start, 1))

    def write_outputs(self, m: Meeting) -> dict[str, str]:
        """Word, PDF, Markdown und die Datei fürs Handy in den Ergebnisordner schreiben."""
        lang = self.language(m.id)
        stored = m
        m = m.copy(language=lang if lang in ("de", "en") else "de")   # Überschriften in der Besprechungssprache
        old = self.lib.extra.get(m.id, {}).get("folder")
        folder = output_folder(m, self.docs)
        if old and Path(old).exists() and Path(old) != folder:
            try:
                Path(old).rename(folder)
            except OSError:
                pass
        custom = self.lib.custom_template(m)
        ex = self.lib.extra.get(m.id, {})
        from .english import CONSENT_NOTE
        note = CONSENT_NOTE if ex.get("consent") and self.settings.value.consent_note else ""
        files = export.export_all(m, folder, self.settings.value.organization, custom, note,
                                  evidence=self.settings.value.export_evidence)
        # weitere Sprachen (fr, pl …) bleiben an der Besprechung stehen, nur die Überschriften sind Deutsch
        keep = m if lang in ("de", "en", "auto") else stored
        from . import notiz
        fo = self.lib.folders.get(m.folder_id)
        pkg = package.Package(keep, ex.get("language") or self.settings.value.language,
                              self.vocab(m.id), self.settings.value.organization, created_by="pc",
                              templates=[custom] if custom and not notiz.is_builtin(custom.id) else [],
                              folder=notiz.folder_ref(fo) if fo else None)
        audio_path = Path(m.audio_file) if m.audio_file and Path(m.audio_file).exists() else None
        phone = package.write(folder / f"{export.sanitize_file_name(m.title)} (fürs Handy){package.EXT}",
                              pkg, audio_path, self.lib.dir_for(m.id))
        out = {k: str(v) for k, v in files.items()} | {"phone": str(phone)}
        # geschwärzte Ausgaben (export_redacted) bleiben in der Liste, damit Löschfristen sie mitnehmen
        for k, v in (ex.get("files") or {}).items():
            if k.startswith("redacted-") and k not in out:
                p = Path(v)
                if old and Path(old) != folder and p.parent == Path(old):
                    p = folder / p.name        # Ordner wurde umbenannt
                out[k] = str(p)
        self.lib.save(keep, {"folder": str(folder), "files": out})
        return out

    def _fail(self, mid: str, msg: str) -> None:
        self.lib.update(mid, lambda m: m.copy(status="ERROR", error=msg))

    def _abort(self, mid: str) -> None:
        def ch(m: Meeting) -> Meeting:
            back = "DONE" if m.segments and m.speakers and not m.summary.is_empty else "RECORDED"
            return m.copy(status=back)
        self.lib.update(mid, ch)


def import_file(lib: Library, path: Path, default_template: str) -> tuple[Meeting, bool]:
    """Datei übernehmen: .protokoll (vom Handy) oder Audio/Video. Rückgabe: (Besprechung, schon fertig)."""
    if package.is_package(path):
        tmp_id = str(uuid.uuid4())
        target = lib.dir_for(tmp_id) / "audio.wav"
        try:
            pkg = package.read(path, target)
        except BaseException:
            shutil.rmtree(lib.root / tmp_id, ignore_errors=True)   # keine Reste einer abgelehnten Datei
            raise
        lib.templates.add_missing(pkg.templates)
        if pkg.folder:                  # Ordner aus der Datei: fehlenden anlegen (vorhandener bleibt)
            from . import notiz
            ref = notiz.folder_from_json(pkg.folder)
            if ref:
                lib.folders.ensure(ref)
        m = pkg.meeting
        existing = lib.get(m.id)
        if existing is not None:
            # dieselbe Besprechung erneut vom Handy: Audio übernehmen, Inhalt aktualisieren
            shutil.rmtree(lib.root / tmp_id, ignore_errors=True)
            pkg2 = package.read(path, lib.dir_for(m.id) / "audio.wav")
            m = pkg2.meeting
        else:
            os.replace(lib.root / tmp_id, lib.root / m.id)
            m.audio_file = str(lib.dir_for(m.id) / "audio.wav") if Path(lib.root / m.id / "audio.wav").exists() else ""
        m = m.copy(status="DONE" if m.status == "DONE" and m.segments else "RECORDED", error=None)
        extra = {"source": "phone", "sourceFile": str(path), "language": pkg.language,
                 "vocabulary": pkg.vocabulary, "openTasks": pkg.open_tasks}
        # gewünschte weitere Fassungen (versions.py); leer = keine (auch eine frühere Anfrage gilt nicht mehr)
        extra["versions"] = pkg.versions
        if pkg.branche:                 # Arbeitsfeld des Handys: Fachwortschatz dieser Besprechung
            extra["branche"], extra["subareas"] = pkg.branche, list(pkg.subareas)
        if pkg.keep:                    # „Nicht automatisch löschen“ vom Handy gilt auch hier
            extra["keep"] = True
        if not pkg.detect_tasks:        # „Aufgaben erkennen“ am Handy aus: hier auch
            extra["detectTasks"] = False
        lib.save(m, extra)
        return m, m.status == "DONE"
    from .audio import AUDIO_EXT
    if path.suffix.lower() not in AUDIO_EXT:
        raise ValueError("Dieses Dateiformat wird nicht unterstützt. Bitte eine Audio- oder Videodatei "
                         "oder eine .protokoll-Datei vom Handy verwenden.")
    created = int(path.stat().st_mtime * 1000)
    m = lib.create(path.stem.replace("_", " ").strip() or "Besprechung", status="RECORDED", created_at=created)
    # Löschfrist ab heute, nicht ab dem Dateidatum (sonst löscht die Frist eine alte Aufnahme gleich wieder)
    m = lib.update(m.id, lambda x: x.copy(imported_at=int(time.time() * 1000))) or m
    from . import audio
    samples = audio.read_mono16k(path)
    if len(samples) < 16000:
        lib.delete(m.id)
        raise ValueError("Die Aufnahme ist zu kurz oder enthält keinen Ton.")
    audio.write_wav(m.audio_file, samples)
    m = lib.save(m.copy(duration_sec=len(samples) / 16000, **(lib.template_fields(default_template) or {})),
                 {"source": "file", "sourceFile": str(path)})
    return m, False
