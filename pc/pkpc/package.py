"""Austauschdatei zwischen Handy und PC: <Titel>.protokoll

Ein ZIP-Archiv mit
- protokoll.json: {"format": "protokoll-ki", "version": 1, "createdBy": "android"|"pc",
                   "settings": {"language", "vocabulary", "organization", "branche", "subareas" (optional),
                                "versions": [{"kind", "role", "lang"}] (optional: gewünschte weitere Fassungen)},
                   "openTasks": [{"taskId", "meetingId", "text", "owner"}],
                   "meeting": <Besprechung im JSON-Format der App>,
                   "templates": [<eigene Vorlage der Besprechung>]  (optional)}
- audio.wav (16 kHz mono), entfällt bei gelöschtem Audio.
  Statt audio.wav darf audio.m4a (AAC) oder audio.opus stehen: so schickt das Handy die Aufnahme
  an den Hausserver (rund 15 statt 115 MB je Stunde, wichtig über 4G/5G). Beim Lesen wird sie
  wieder zu audio.wav (16 kHz mono); ältere Leser übergehen den unbekannten Eintrag.
- "folder": {"id", "name", "type"} (optional): Ordner der Besprechung (Klient, Patient …); der Empfänger legt
  ihn an, falls er fehlt (notiz.py, data/Folders.kt).
- notes/<id>.jpg: Fotos der Notizen (Meeting.notes[].image), vor der Tonspur; nur einfache Namen
  unter notes/ werden gelesen (kein Pfad außerhalb des Besprechungsordners).
"""
from __future__ import annotations

import json
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

from . import templates as tpl
from .model import Meeting, meeting_from_json, meeting_to_json, safe_note_image

EXT = ".protokoll"
FORMAT = "protokoll-ki"
# komprimierte Tonspur (vom Handy an den Hausserver); audio.wav hat Vorrang
COMPRESSED_AUDIO = ("audio.m4a", "audio.opus", "audio.ogg")


@dataclass
class Package:
    meeting: Meeting
    language: str = "de"
    vocabulary: list[str] = field(default_factory=list)
    organization: str = ""
    open_tasks: list[dict] = field(default_factory=list)
    created_by: str = "pc"
    templates: list[tpl.CustomTemplate] = field(default_factory=list)
    versions: list[dict] = field(default_factory=list)     # gewünschte weitere Fassungen (versions.py)
    keep: bool = False      # „Nicht automatisch löschen“ (App: Feld keep im Besprechungs-JSON, PC: extra["keep"])
    folder: dict | None = None   # Ordner {"id", "name", "type"} (notiz.py), nur wenn gesetzt
    branche: str = ""            # Arbeitsfeld des Handys (Fachwortschatz auf dem Hausserver), "" = keins
    subareas: list[str] = field(default_factory=list)
    detect_tasks: bool = True    # „Aufgaben erkennen“ (settings.detectTasks, nur wenn aus mitgeschickt)


# Obergrenzen beim Entpacken (Abschlussprüfung 12.12., P2026-12-24): ein präpariertes Paket konnte am Hausserver
# beliebig viel entpacken (Platte voll für alle). 10 Stunden Aufnahme als WAV sind gut 1 GB; Python prüft die
# angegebenen Größen beim Entpacken selbst, daher genügt die Summe der Angaben.
MAX_UNPACKED = 4 * 1024 ** 3
MAX_JSON = 64 * 1024 ** 2
TOO_BIG = "Die Datei ist zu groß oder beschädigt und wurde nicht übernommen."


def check_sizes(z: zipfile.ZipFile) -> None:
    infos = z.infolist()
    if sum(i.file_size for i in infos) > MAX_UNPACKED or any(
            i.filename == "protokoll.json" and i.file_size > MAX_JSON for i in infos):
        raise ValueError(TOO_BIG)


def is_package(path: str | Path) -> bool:
    try:
        with zipfile.ZipFile(path) as z:
            return "protokoll.json" in z.namelist()
    except (zipfile.BadZipFile, OSError):
        return False


def meeting_id(path: str | Path) -> str | None:
    try:
        with zipfile.ZipFile(path) as z:
            check_sizes(z)
            return str(json.loads(z.read("protokoll.json").decode("utf-8"))["meeting"]["id"])
    except Exception:  # noqa: BLE001
        return None


def templates_of(path: str | Path) -> list[tpl.CustomTemplate]:
    """Nur die mitgeschickten Vorlagen (ohne Audio zu entpacken), z. B. für den Hausserver."""
    try:
        with zipfile.ZipFile(path) as z:
            check_sizes(z)
            return tpl.list_from_json(json.loads(z.read("protokoll.json").decode("utf-8")).get("templates") or [])
    except Exception:  # noqa: BLE001
        return []


DAMAGED = "Die Datei ist beschädigt und wurde nicht übernommen."


def _parse(info) -> Package:
    """Inhalt von protokoll.json; fremde oder kaputte Felder → ValueError mit verständlicher Meldung (Zufallstest
    test_fuzz.py: Listen statt Zahlen, null statt Objekt … führten zu TypeError/AttributeError und Resten)."""
    if not isinstance(info, dict) or not isinstance(info.get("meeting"), dict):
        raise ValueError(DAMAGED)
    if info.get("format") != FORMAT:
        raise ValueError("Keine Datei von Protokoll KI.")
    try:
        if int(info.get("version", 1)) > 1:
            raise ValueError("Diese Datei stammt aus einer neueren Version. Bitte Protokoll KI aktualisieren.")
        m = meeting_from_json(info["meeting"])
        s = info.get("settings") if isinstance(info.get("settings"), dict) else {}

        def strs(v) -> list[str]:
            return [str(x) for x in v if isinstance(x, (str, int, float))] if isinstance(v, list) else []
        return Package(m, str(s.get("language") or "de"), strs(s.get("vocabulary")),
                       str(s.get("organization") or ""),
                       [t for t in info.get("openTasks") or [] if isinstance(t, dict)]
                       if isinstance(info.get("openTasks"), list) else [],
                       str(info.get("createdBy") or ""),
                       tpl.list_from_json(info["templates"]) if isinstance(info.get("templates"), list) else [],
                       [v for v in s.get("versions") or [] if isinstance(v, dict)]
                       if isinstance(s.get("versions"), list) else [],
                       bool(info["meeting"].get("keep")),
                       info["folder"] if isinstance(info.get("folder"), dict) else None,
                       str(s.get("branche") or ""), strs(s.get("subareas")),
                       s.get("detectTasks") is not False)
    except ValueError as e:
        if str(e) in (DAMAGED, "Diese Datei stammt aus einer neueren Version. Bitte Protokoll KI aktualisieren.",
                      "Ungültige Kennung der Besprechung"):
            raise
        raise ValueError(DAMAGED) from e
    except (TypeError, AttributeError, KeyError, OverflowError) as e:
        raise ValueError(DAMAGED) from e


def read(path: str | Path, audio_target: Path | None, photo_dir: Path | None = None) -> Package:
    """Liest das Paket; audio.wav wird (falls vorhanden) nach audio_target entpackt.

    Fotos der Notizen landen in photo_dir (Standard: Ordner von audio_target) unter notes/.
    Der Inhalt wird vollständig geprüft, bevor etwas entpackt wird (keine Reste bei kaputter Datei).
    """
    with zipfile.ZipFile(path) as z:
        check_sizes(z)
        try:
            info = json.loads(z.read("protokoll.json").decode("utf-8"))
        except (KeyError, UnicodeDecodeError, json.JSONDecodeError) as e:
            raise ValueError(DAMAGED) from e
        pkg = _parse(info)
        m = pkg.meeting
        names = z.namelist()
        photos = photo_dir if photo_dir is not None else (audio_target.parent if audio_target is not None else None)
        if photos is not None:
            for n in names:
                if safe_note_image(n):
                    (photos / "notes").mkdir(parents=True, exist_ok=True)
                    with z.open(n) as src, open(photos / n, "wb") as out:
                        _copy(src, out)
        if audio_target is not None and "audio.wav" in names:
            audio_target.parent.mkdir(parents=True, exist_ok=True)
            with z.open("audio.wav") as src, open(audio_target, "wb") as out:
                _copy(src, out)
            m.audio_file = str(audio_target)
        elif audio_target is not None and (packed := next((n for n in COMPRESSED_AUDIO if n in names), None)):
            audio_target.parent.mkdir(parents=True, exist_ok=True)
            tmp = audio_target.with_name(audio_target.stem + ".packed" + Path(packed).suffix)
            try:
                with z.open(packed) as src, open(tmp, "wb") as out:
                    _copy(src, out)
                from .audio import convert_to_wav16k
                convert_to_wav16k(tmp, audio_target)
            finally:
                tmp.unlink(missing_ok=True)
            m.audio_file = str(audio_target)
        return pkg


def _copy(src, out) -> None:
    while True:
        b = src.read(1 << 20)
        if not b:
            break
        out.write(b)


def write(path: str | Path, pkg: Package, audio: Path | None, photo_dir: Path | None = None) -> Path:
    """Schreibt das Paket; Fotos der Notizen aus photo_dir (Ordner der Besprechung), falls vorhanden."""
    path = Path(path)
    tmp = path.with_suffix(path.suffix + ".tmp")
    info = {
        "format": FORMAT, "version": 1, "createdBy": pkg.created_by,
        "settings": {"language": pkg.language, "vocabulary": pkg.vocabulary,
                     "organization": pkg.organization},
        "openTasks": pkg.open_tasks,
        "meeting": meeting_to_json(pkg.meeting.copy(audio_file="audio.wav")),
    }
    if pkg.versions:
        info["settings"]["versions"] = list(pkg.versions)
    if pkg.branche:
        info["settings"]["branche"] = pkg.branche
        info["settings"]["subareas"] = list(pkg.subareas)
    if not pkg.detect_tasks:
        info["settings"]["detectTasks"] = False
    if pkg.keep:                        # nur wenn gesetzt (wie Model.kt)
        info["meeting"]["keep"] = True
    if pkg.templates:
        info["templates"] = [tpl.to_json(t) for t in pkg.templates]
    if pkg.folder and pkg.folder.get("id") == pkg.meeting.folder_id:   # Ordner nur, wenn gesetzt (wie PcPackage.kt)
        info["folder"] = {"id": str(pkg.folder["id"]), "name": str(pkg.folder.get("name") or ""),
                          "type": str(pkg.folder.get("type") or "sonstig")}
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as z:
        z.writestr("protokoll.json", json.dumps(info, ensure_ascii=False, indent=1))
        if photo_dir is not None:
            for n in pkg.meeting.notes:
                f = Path(photo_dir) / n.image if n.image and safe_note_image(n.image) else None
                if f is not None and f.is_file():
                    z.write(f, n.image, compress_type=zipfile.ZIP_STORED)   # JPEG ist schon gepackt
        if audio is not None and Path(audio).exists():
            z.write(audio, "audio.wav")
    tmp.replace(path)
    return path
