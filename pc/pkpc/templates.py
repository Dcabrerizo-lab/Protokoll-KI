"""Eigene Protokollvorlagen (wie data/CustomTemplates.kt der App, gleiches JSON-Format).

Am Handy angelegte Vorlagen kommen mit der .protokoll-Datei auf den PC und werden hier gespeichert,
damit Protokoll, Export und Rückgabe ans Handy dieselbe Gliederung verwenden.
"""
from __future__ import annotations

import json
import re
import threading
import uuid
from dataclasses import dataclass, field, replace
from pathlib import Path

from .model import TEMPLATES, template_of

ID_PREFIX = "eigen-"
ORG_ID_PREFIX = "org-"          # Vorlagen der Einrichtung (vom Hausserver verteilt)
ORIGIN_USER, ORIGIN_ORG = "user", "org"
_CNTRL = re.compile(r"[\x00-\x1f\x7f]")
_WS = re.compile(r"[ \t\n\x0b\f\r]+")


def clean_title(raw: str) -> str:
    """Überschrift ohne Anführungszeichen, Backslash und Steuerzeichen (steht wörtlich in der Grammatik)."""
    s = _CNTRL.sub(" ", str(raw).replace('"', "'").replace("\\", "/"))
    return _WS.sub(" ", s).strip()[:80].strip().rstrip(":").strip()


def clean_hint(raw: str) -> str:
    return _WS.sub(" ", _CNTRL.sub(" ", str(raw))).strip()[:300]


@dataclass
class Section:
    title: str
    hint: str = ""


@dataclass
class CustomTemplate:
    id: str
    name: str
    description: str = ""
    document_title: str = ""
    sections: list[Section] = field(default_factory=list)
    signatures: list[str] = field(default_factory=list)
    show_participants: bool = True
    branche: str | None = None
    keywords: list[str] = field(default_factory=list)
    base: str = "ALLGEMEIN"
    # Vorlagen der Einrichtung (Hausserver): Herkunft, auf Geräten gesperrt, Stand für den Abgleich.
    # Standardwerte werden beim Schreiben weggelassen (altes JSON bleibt byte-gleich).
    origin: str = ORIGIN_USER
    locked: bool = False
    updated_at: int = 0
    org_name: str = ""

    @property
    def is_org(self) -> bool:
        return self.origin == ORIGIN_ORG

    @property
    def used_sections(self) -> list[Section]:
        out = [Section(clean_title(s.title), clean_hint(s.hint)) for s in self.sections]
        return [s for s in out if s.title]

    @property
    def label(self) -> str:
        return self.name

    @property
    def doc_title(self) -> str:
        return self.document_title.strip() or self.name

    @property
    def clean_signatures(self) -> tuple[str, ...]:
        return tuple(s.strip() for s in self.signatures if s.strip())

    def copy(self, **kw) -> "CustomTemplate":
        return replace(self, **kw)


def new_id() -> str:
    return ID_PREFIX + str(uuid.uuid4())


def to_json(t: CustomTemplate) -> dict:
    return {"id": t.id, "name": t.name, "description": t.description, "documentTitle": t.document_title,
            "sections": [{"title": s.title, "hint": s.hint} for s in t.sections],
            "signatures": list(t.signatures), "showParticipants": t.show_participants,
            "branche": t.branche, "keywords": list(t.keywords), "base": t.base, **_org_fields(t)}


def _org_fields(t: CustomTemplate) -> dict:
    """Neue Felder nur, wenn sie vom Standard abweichen (gleiches Verhalten wie toJson der App)."""
    out = {}
    if t.origin != ORIGIN_USER:
        out["origin"] = t.origin
    if t.locked:
        out["locked"] = True
    if t.updated_at:
        out["updatedAt"] = t.updated_at
    if t.org_name:
        out["orgName"] = t.org_name
    return out


def _int(v) -> int:
    try:
        return max(0, int(v))
    except (TypeError, ValueError):
        return 0


def _texts(v) -> list[str]:
    return [str(x).strip() for x in (v or []) if str(x).strip()]


_TEMPLATE_ID = re.compile(r"[A-Za-z0-9_.:-]{1,80}")


def from_json(o: dict) -> CustomTemplate | None:
    if not isinstance(o, dict):
        return None
    tid, name = str(o.get("id") or "").strip(), str(o.get("name") or "").strip()
    if not tid or not name:
        return None
    if not _TEMPLATE_ID.fullmatch(tid):     # steht in Adressen und in der Oberfläche: keine Sonderzeichen
        return None
    name = clean_title(name)
    if not name:
        return None
    return CustomTemplate(
        id=tid, name=name, description=clean_hint(o.get("description") or ""),
        document_title=str(o.get("documentTitle") or ""),
        sections=[Section(str(s.get("title") or ""), str(s.get("hint") or ""))
                  for s in o.get("sections") or [] if isinstance(s, dict)],
        signatures=_texts(o.get("signatures")),
        show_participants=bool(o.get("showParticipants", True)),
        branche=o.get("branche") or None,
        keywords=_texts(o.get("keywords")),
        base=template_of(o.get("base")).name,
        origin=ORIGIN_ORG if o.get("origin") == ORIGIN_ORG else ORIGIN_USER,
        locked=o.get("locked") is True,
        updated_at=_int(o.get("updatedAt")),
        org_name=str(o.get("orgName") or "")[:60],
    )


def list_from_json(o) -> list[CustomTemplate]:
    out, seen = [], set()
    for x in (o or {}).get("templates", []) if isinstance(o, dict) else (o or []):
        t = from_json(x)
        if t and t.id not in seen:
            seen.add(t.id)
            out.append(t)
    return out


class TemplateStore:
    """templates.json im Datenordner, atomar geschrieben."""

    def __init__(self, root: Path):
        self.file = Path(root) / "templates.json"
        self.lock = threading.Lock()
        self.templates: list[CustomTemplate] = []
        for f in (self.file, self.file.with_suffix(".json.tmp")):
            try:
                self.templates = list_from_json(json.loads(f.read_text("utf-8")))
                break
            except (OSError, ValueError):
                continue

    def find(self, tid: str | None) -> CustomTemplate | None:
        return next((t for t in self.templates if t.id == tid), None) if tid else None

    def save(self, t: CustomTemplate) -> None:
        with self.lock:
            i = next((i for i, x in enumerate(self.templates) if x.id == t.id), -1)
            if i >= 0:
                self.templates[i] = t
            else:
                self.templates.append(t)
            self._write()

    def add_missing(self, items: list[CustomTemplate]) -> None:
        with self.lock:
            known = {t.id for t in self.templates}
            # eingebaute Notiz-Vorlagen („notiz-…“, notiz.py) nie als eigene Vorlage übernehmen
            add = [t for t in items if t.id not in known and not str(t.id).startswith("notiz-")]
            if add:
                self.templates.extend(add)
                self._write()

    def delete(self, tid: str) -> None:
        with self.lock:
            self.templates = [t for t in self.templates if t.id != tid]
            self._write()

    def _write(self) -> None:
        tmp = self.file.with_suffix(".json.tmp")
        tmp.write_text(json.dumps({"version": 1, "templates": [to_json(t) for t in self.templates]},
                                  ensure_ascii=False, indent=1), "utf-8")
        tmp.replace(self.file)


@dataclass(frozen=True)
class Look:
    """Was Export und Oberfläche von einer Vorlage brauchen – eingebaut oder eigen."""
    label: str
    document_title: str
    signatures: tuple[str, ...]
    formal: bool
    show_participants: bool
    base: str


def look(template: str, custom: CustomTemplate | None) -> Look:
    if custom is not None:
        return Look(custom.name, custom.doc_title, custom.clean_signatures, True, custom.show_participants, custom.base)
    t = template_of(template)
    return Look(t.label, t.document_title, t.signatures, t.name != "ALLGEMEIN", True, t.name)


__all__ = ["CustomTemplate", "Section", "TemplateStore", "Look", "look", "clean_title", "clean_hint",
           "to_json", "from_json", "list_from_json", "new_id", "TEMPLATES", "ORIGIN_USER", "ORIGIN_ORG",
           "ORG_ID_PREFIX"]
