"""Schnittstellen der Weboberfläche für „Ins Fachsystem“ und das Beschlussregister (server.py hängt sie ein).

Alles bleibt auf dem PC: Dateien entstehen nur auf Klick im Dokumente-Ordner bzw. im eingestellten GDT-Ordner.
"""
from __future__ import annotations

import time
from datetime import date
from pathlib import Path

from . import beschluesse as B
from . import fachsystem as F
from .model import Meeting, template_of


def _label(app):
    def label(m: Meeting) -> str:
        t = app.lib.custom_template(m)
        return t.name if t else template_of(m.template).label
    return label


def _entries_json(es) -> list[dict]:
    out = []
    for e in es:
        d = e.to_json()
        d["dueText"] = B.display_date(e.due)
        out.append(d)
    return out


# ------------------------------------------------------------------ Beschlussregister

def decisions(app, q: dict) -> dict:
    """GET /api/decisions?art=&q=&status="""
    art = (q.get("art") or [""])[0] or None
    status = (q.get("status") or [""])[0] or None
    text = (q.get("q") or [""])[0]
    es = B.register(app.lib.all(), date.today(), art, text, status, _label(app))
    return {"entries": _entries_json(es), "arts": [list(a) for a in B.arts(app.lib.all(), _label(app))],
            "statuses": list(B.STATUSES) + [B.OVERDUE]}


def open_decisions(app, mid: str, template: str | None) -> dict:
    """GET /api/decisions/open?id=&template= – offene Beschlüsse früherer Sitzungen derselben Art."""
    m = app.lib.get(mid)
    if m is None:
        return {"entries": []}
    fields = app.lib.template_fields(template) if template else None
    if fields:
        m = m.copy(**fields)
    return {"entries": _entries_json(B.open_for(m, app.lib.all(), date.today(), label=_label(app)))}


def set_decision(app, b: dict) -> dict:
    """POST /api/decisions/state {meetingId, key, status, due?, note?}"""
    status = b.get("status")
    if status not in B.STATUSES:
        raise ValueError("Unbekannter Status")
    due = b.get("due")
    if due is not None:
        due = str(due).strip()
        if due:
            date.fromisoformat(due)          # nur gültige Daten
    note = b.get("note")
    app.lib.update(str(b["meetingId"]), lambda m: B.with_state(m, str(b["key"]), status, due,
                                                               None if note is None else str(note)[:500],
                                                               int(time.time() * 1000)))
    return {}


def export_decisions(app, b: dict) -> dict:
    """POST /api/decisions/export {fmt: csv|docx|pdf, art, q, status} – Datei im Dokumente-Ordner."""
    es = B.register(app.lib.all(), date.today(), b.get("art") or None, b.get("q") or "", b.get("status") or None,
                    _label(app))
    fmt = b.get("fmt") if b.get("fmt") in ("csv", "docx", "pdf") else "pdf"
    p = B.export(es, Path(app.docs) / "Beschlussregister", fmt, app.settings.value.organization)
    return {"path": str(p)}


# ------------------------------------------------------------------ Ins Fachsystem

def ziel_of(app) -> F.Ziel:
    s = app.settings.value
    return F.ziel(s.fach_ziel) or F.default_ziel(s.branche)


def fach_info(app, mid: str, q: dict) -> dict:
    """GET /api/meeting/<id>/fachsystem?kind= – Felder zum Kopieren und Auswahl."""
    m = app.lib.get(mid)
    if m is None:
        raise KeyError(mid)
    z = ziel_of(app)
    kind = (q.get("kind") or [""])[0] or z.kinds[0]
    d = F.build(m, kind, app.settings.value.organization)
    return {
        "ziel": {"key": z.key, "label": z.label, "hint": z.hint},
        "ziele": [{"key": x.key, "label": x.label, "hint": x.hint} for x in F.ZIELE],
        "kinds": [{"key": k.key, "label": k.label, "recommended": k.key in z.kinds,
                   "fromVersion": F.version_for(m, k.key) is not None} for k in F.KINDS],
        "kind": d.kind.key, "fromVersion": d.from_version,
        "formats": [{"key": f, "label": F.FORMATS[f][0]} for f in z.formats],
        "fields": [list(x) for x in F.fields(d)],
        "gdt": {"folder": app.settings.value.gdt_folder, "file": F.gdt_file_name(_gdt(app))},
    }


def _gdt(app, pdf_path: str = "") -> F.GdtOptions:
    s = app.settings.value
    return F.GdtOptions(s.gdt_receiver, s.gdt_sender, s.gdt_version, int(s.gdt_charset or 3), pdf_path)


def fach_write(app, mid: str, b: dict) -> dict:
    """POST /api/meeting/<id>/fachsystem {kind, format, patient{id,lastName,firstName,birthDate}} – Datei schreiben."""
    m = app.lib.get(mid)
    if m is None:
        raise KeyError(mid)
    fmt = b.get("format")
    if fmt not in ("gdt", "pdfa", "fhir", "csv", "json"):
        raise ValueError("Unbekanntes Format")
    pj = b.get("patient") or {}
    p = F.Patient(str(pj.get("id") or "")[:40], str(pj.get("lastName") or "")[:80], str(pj.get("firstName") or "")[:80],
                  str(pj.get("birthDate") or "")[:12])
    d = F.build(m, str(b.get("kind") or "protokoll"), app.settings.value.organization)
    s = app.settings.value
    if fmt == "gdt":
        folder = Path(s.gdt_folder) if s.gdt_folder else Path(app.docs) / "GDT"
        pdf = ""
        if s.gdt_pdf:
            try:
                pdf = str(F.write(d, "pdfa", folder, p))
            except RuntimeError:
                pdf = ""                 # ohne Schrift kein PDF/A: nur Text
        out = F.write(d, "gdt", folder, p, _gdt(app, pdf))
    else:
        out = F.write(d, fmt, Path(app.docs) / "Fachsystem", p)
    return {"path": str(out)}
