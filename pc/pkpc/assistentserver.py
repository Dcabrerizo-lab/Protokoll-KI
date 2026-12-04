"""Schnittstellen der Weboberfläche für den Assistenten (server.py hängt sie ein): Vorbereitung „Für die nächste
Sitzung“, Wochenübersicht und Vorlagenpakete. Dateien entstehen nur auf Klick im Dokumente-Ordner.
"""
from __future__ import annotations

import time
from datetime import date, timedelta
from pathlib import Path

from . import assistent as A
from . import beschluesse as B
from .fachserver import _label


def _lang(app) -> str:
    return "en" if getattr(app.settings.value, "ui_language", "de") == "en" else "de"


def _arts(app) -> list[list[str]]:
    groups: dict[str, list] = {}
    for m in app.lib.all():
        if m.status == "DONE":
            groups.setdefault(B.art(m), []).append(m)
    label = _label(app)
    items = sorted(groups.items(), key=lambda kv: -max(m.created_at for m in kv[1]))
    return [[k, label(v[0])] for k, v in items]


def _briefing(app, q: dict) -> A.Briefing:
    art = (q.get("art") or [""])[0] or None
    title = (q.get("title") or [""])[0] or None
    agenda = [x.strip() for x in (q.get("agenda") or [""])[0].split("\n") if x.strip()]
    return A.build(app.lib.all(), date.today(), int(time.time() * 1000), title=title, art=art, event_agenda=agenda,
                   lang=_lang(app), label=_label(app))


def briefing(app, q: dict) -> dict:
    """GET /api/briefing?art=&title=&agenda= – Vorbereitung (ohne Angaben: Reihe der neuesten Besprechung)."""
    b = _briefing(app, q)
    return {**b.to_json(), "text": A.to_text(b, _lang(app)), "arts": _arts(app)}


def _export(blocks, folder: Path, name: str, fmt: str, title: str) -> Path:
    from . import export as ex
    folder.mkdir(parents=True, exist_ok=True)
    base = folder / ex.sanitize_file_name(name)
    if fmt == "docx":
        return ex.write_docx(blocks, base.with_suffix(".docx"))
    return ex.write_pdf(blocks, base.with_suffix(".pdf"), title)


def export_briefing(app, b: dict) -> dict:
    """POST /api/briefing/export {art, title, agenda, fmt: pdf|docx}"""
    q = {k: [str(b.get(k) or "")] for k in ("art", "title", "agenda")}
    br = _briefing(app, q)
    fmt = "docx" if b.get("fmt") == "docx" else "pdf"
    p = _export(A.briefing_blocks(br, app.settings.value.organization), Path(app.docs) / "Vorbereitung",
                f"Vorbereitung {br.title or ''} {date.today():%Y-%m-%d}".replace("  ", " "), fmt, "Für die nächste Sitzung")
    return {"path": str(p)}


def _weekly(app, offset) -> A.WeeklyReview:
    try:
        off = max(-104, min(0, int(offset or 0)))
    except (TypeError, ValueError):
        off = 0
    today = date.today()
    return A.weekly(app.lib.all(), today + timedelta(weeks=off), today, _label(app))


def weekly(app, q: dict) -> dict:
    """GET /api/weekly?offset=0 (0 = diese Woche, -1 = letzte Woche …)"""
    return _weekly(app, (q.get("offset") or ["0"])[0]).to_json(_label(app))


def export_weekly(app, b: dict) -> dict:
    """POST /api/weekly/export {offset, fmt: pdf|docx}"""
    r = _weekly(app, b.get("offset"))
    fmt = "docx" if b.get("fmt") == "docx" else "pdf"
    p = _export(A.weekly_blocks(r, app.settings.value.organization, _label(app)), Path(app.docs) / "Wochenübersicht",
                f"Wochenübersicht KW {r.week} {r.start.year}", fmt, "Wochenübersicht")
    return {"path": str(p)}


# ------------------------------------------------------------------ Vorlagenpakete

def packs(app) -> dict:
    """GET /api/template-packs – eingebaute Pakete (eigene Branche zuerst) und ob sie schon übernommen sind."""
    known = {t.id for t in app.lib.templates.templates}
    return {"packs": [p.to_json(known) for p in A.ordered(A.builtin_packs(), app.settings.value.branche)],
            "templates": [{"id": t.id, "name": t.name, "org": t.is_org} for t in app.lib.templates.templates]}


def _add(app, items) -> dict:
    added, known = A.merge(app.lib.templates.templates, items)
    for t in added:
        app.lib.templates.save(t)
    return {"added": [t.name for t in added], "known": len(known)}


def add_pack(app, b: dict) -> dict:
    """POST /api/template-packs/add {id}"""
    p = next((x for x in A.builtin_packs() if x.id == b.get("id")), None)
    if p is None:
        raise ValueError("Unbekanntes Vorlagenpaket")
    return _add(app, p.templates)


def import_templates(app, b: dict) -> dict:
    """POST /api/templates/import {content} – Inhalt einer Vorlagendatei (.json)."""
    content = str(b.get("content") or "")
    if len(content) > 2_000_000:
        raise ValueError("Die Datei ist zu groß.")
    return _add(app, A.templates_from_file(content))


def export_templates(app, b: dict) -> dict:
    """POST /api/templates/export – eigene Vorlagen als Paketdatei im Dokumente-Ordner."""
    own = [t for t in app.lib.templates.templates if not t.is_org]
    if not own:
        raise ValueError("Keine eigenen Vorlagen vorhanden.")
    folder = Path(app.docs) / "Vorlagen"
    folder.mkdir(parents=True, exist_ok=True)
    name = app.settings.value.organization or "Eigene Vorlagen"
    p = folder / f"Vorlagen {date.today():%Y-%m-%d}.json"
    p.write_text(A.pack_file(name, own), "utf-8")
    return {"path": str(p)}
