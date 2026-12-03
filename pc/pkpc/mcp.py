"""Lokaler MCP-Server (Model Context Protocol) für die Protokoll-Bibliothek – nur lesend.

Start:  python -m pkpc.mcp      (oder: python run.py --mcp / ProtokollKI --mcp)

Spricht JSON-RPC 2.0 über stdin/stdout (eine Nachricht je Zeile), ohne Netzwerk und ohne
zusätzliche Pakete. Werkzeuge: list_meetings, get_protocol, search, open_tasks.

Datenschutz: Was ein Werkzeug zurückgibt, sieht das aufrufende KI-Programm. Ist das ein
Cloud-Assistent, verlässt dieser Text den PC. Besprechungen mit sensiblen Begriffen und
Klienten-Vorlagen werden deshalb standardmäßig geschwärzt ausgegeben (wie der anonymisierte
Export der App). Mit der Umgebungsvariable PK_MCP_FULL=1 kommt der Volltext.
"""
from __future__ import annotations

import json
import logging
import os
import sys
from datetime import date, datetime
from pathlib import Path

from . import __version__, kalender, redact
from .export import build_blocks, mindmap_mermaid, render_markdown
from .model import PROTOCOL_MODES, Meeting, meeting_from_json, template_of

log = logging.getLogger("pkpc.mcp")

SERVER_NAME = "protokoll-ki"
PROTOCOL_VERSIONS = ("2025-06-18", "2025-03-26", "2024-11-05")
INSTRUCTIONS = (
    "Lokale Bibliothek von Besprechungsprotokollen (Protokoll KI). Nur lesend. "
    "Mit list_meetings oder search eine Besprechung finden, dann get_protocol mit ihrer id. "
    "open_tasks listet alle offenen Aufgaben. Texte können geschwärzt sein "
    "(„Person A“, „[geschwärzt]“) – das ist Absicht (Datenschutz) und soll nicht erraten werden."
)

TOOLS = [
    {
        "name": "list_meetings",
        "title": "Besprechungen auflisten",
        "description": "Listet die Besprechungen der lokalen Bibliothek, neueste zuerst "
                       "(id, Titel, Datum, Vorlage, Status, Zahl offener Aufgaben).",
        "inputSchema": {"type": "object", "properties": {
            "limit": {"type": "integer", "minimum": 1, "maximum": 500, "description": "Höchstzahl (Standard 50)"},
        }, "additionalProperties": False},
        "annotations": {"readOnlyHint": True, "openWorldHint": False},
    },
    {
        "name": "get_protocol",
        "title": "Protokoll lesen",
        "description": "Gibt das Protokoll einer Besprechung zurück: Zusammenfassung, Themen, Beschlüsse, "
                       "offene Punkte, Aufgaben und das ganze Protokoll als Markdown.",
        "inputSchema": {"type": "object", "properties": {
            "id": {"type": "string", "description": "id aus list_meetings oder search"},
            "include_transcript": {"type": "boolean", "description": "Auch das Transkript mitgeben (Standard nein)"},
        }, "required": ["id"], "additionalProperties": False},
        "annotations": {"readOnlyHint": True, "openWorldHint": False},
    },
    {
        "name": "search",
        "title": "Protokolle durchsuchen",
        "description": "Volltextsuche (ohne Groß-/Kleinschreibung) in Titeln, Protokollen, Aufgaben und "
                       "Transkripten. Liefert Fundstellen mit Besprechungs-id und Textausschnitt.",
        "inputSchema": {"type": "object", "properties": {
            "query": {"type": "string", "minLength": 1, "description": "Suchbegriff(e); alle Wörter müssen vorkommen"},
            "limit": {"type": "integer", "minimum": 1, "maximum": 200, "description": "Höchstzahl Treffer (Standard 30)"},
        }, "required": ["query"], "additionalProperties": False},
        "annotations": {"readOnlyHint": True, "openWorldHint": False},
    },
    {
        "name": "open_tasks",
        "title": "Offene Aufgaben",
        "description": "Alle noch nicht erledigten Aufgaben aus allen Besprechungen, mit Verantwortlichen und "
                       "Frist (fällige zuerst). Optional nach verantwortlicher Person gefiltert.",
        "inputSchema": {"type": "object", "properties": {
            "owner": {"type": "string", "description": "Nur Aufgaben dieser Person (Teil des Namens genügt)"},
        }, "additionalProperties": False},
        "annotations": {"readOnlyHint": True, "openWorldHint": False},
    },
]


class ToolError(Exception):
    pass


# ------------------------------------------------------------------ Bibliothek (nur lesen)

def library_dir() -> Path:
    from .paths import app_data            # beachtet PK_DATA_DIR wie die Oberfläche
    return app_data() / "meetings"


def full_text() -> bool:
    return os.environ.get("PK_MCP_FULL", "").strip().lower() in ("1", "true", "ja", "yes")


def needs_redaction(m: Meeting) -> bool:
    return bool(m.sensitive_terms) or template_of(m.template).concerns_clients


def load_meetings() -> list[tuple[Meeting, bool]]:
    """Alle Besprechungen (neueste zuerst) mit Kennzeichen „geschwärzt“. Liest bei jedem Aufruf neu."""
    root = library_dir()
    out: list[tuple[Meeting, bool]] = []
    if not root.is_dir():
        return out
    full = full_text()
    for f in root.glob("*/meeting.json"):
        try:
            data = json.loads(f.read_text("utf-8"))
            m = meeting_from_json(data["meeting"] if "meeting" in data else data)
        except Exception:  # noqa: BLE001
            log.warning("Besprechung %s nicht lesbar", f.parent.name)
            continue
        anon = needs_redaction(m) and not full
        out.append((redact.redact(m) if anon else m, anon))
    out.sort(key=lambda x: -x[0].created_at)
    return out


def _date(m: Meeting) -> str:
    return datetime.fromtimestamp(m.created_at / 1000).isoformat(timespec="minutes")


def _meta(m: Meeting, anon: bool) -> dict:
    return {"id": m.id, "title": m.title or "Besprechung", "date": _date(m),
            "template": template_of(m.template).label, "mode": PROTOCOL_MODES.get(m.mode, m.mode),
            "status": m.status, "anonymized": anon}


def _task(t, m: Meeting) -> dict:
    d = kalender.due_date(t, m)
    return {"id": t.id, "text": t.text, "owner": t.owner, "due": t.due,
            "due_date": d.isoformat() if d else None, "done": t.done}


def _find(mid: str) -> tuple[Meeting, bool]:
    for m, anon in load_meetings():
        if m.id == mid:
            return m, anon
    raise ToolError(f"Keine Besprechung mit der id „{mid}“. Ids liefert list_meetings.")


# ------------------------------------------------------------------ Werkzeuge

def tool_list_meetings(args: dict) -> dict:
    limit = int(args.get("limit") or 50)
    items = []
    for m, anon in load_meetings()[:max(1, min(500, limit))]:
        items.append(_meta(m, anon) | {"open_tasks": sum(1 for t in m.tasks if not t.done and t.text.strip())})
    return {"meetings": items, "count": len(items)}


def tool_get_protocol(args: dict) -> dict:
    mid = str(args.get("id") or "").strip()
    if not mid:
        raise ToolError("Parameter „id“ fehlt.")
    m, anon = _find(mid)
    s = m.summary
    out = _meta(m, anon) | {
        "participants": list(dict.fromkeys(m.speaker_name(g.speaker_id) for g in m.segments))
        or [p.name for p in m.speakers],
        "agenda": list(m.agenda),
        "overview": s.overview,
        "topics": [{"title": t.title, "points": list(t.points)} for t in s.topics],
        "decisions": list(s.decisions),
        "open_points": list(s.open_points),
        "tasks": [_task(t, m) for t in m.tasks],
        "markdown": render_markdown(build_blocks(m), mindmap_mermaid(m)),
    }
    if args.get("include_transcript"):
        out["transcript"] = [{"speaker": m.speaker_name(g.speaker_id), "start_sec": round(g.start, 1),
                              "text": g.text} for g in m.segments if g.text.strip()]
    return out


def _snippet(text: str, pos: int, width: int = 160) -> str:
    a = max(0, pos - width // 2)
    b = min(len(text), a + width)
    return ("…" if a else "") + " ".join(text[a:b].split()) + ("…" if b < len(text) else "")


def tool_search(args: dict) -> dict:
    query = str(args.get("query") or "").strip()
    if not query:
        raise ToolError("Parameter „query“ fehlt.")
    words = [w.lower() for w in query.split()]
    limit = max(1, min(200, int(args.get("limit") or 30)))
    hits = []
    for m, anon in load_meetings():
        s = m.summary
        fields: list[tuple[str, str]] = [("Titel", m.title), ("Zusammenfassung", s.overview)]
        fields += [("Thema", t.title + ": " + " ".join(t.points)) for t in s.topics]
        fields += [("Beschluss", d) for d in s.decisions] + [("Offener Punkt", p) for p in s.open_points]
        fields += [("Aufgabe", f"{t.text} (verantwortlich: {t.owner}, Frist: {t.due})") for t in m.tasks]
        fields += [(f"Transkript {m.speaker_name(g.speaker_id)} @{int(g.start)}s", g.text) for g in m.segments]
        for field, text in fields:
            low = text.lower()
            if text and all(w in low for w in words):
                hits.append({"meeting_id": m.id, "title": m.title, "date": _date(m), "field": field,
                             "snippet": _snippet(text, low.find(words[0])), "anonymized": anon})
                if len(hits) >= limit:
                    return {"query": query, "hits": hits, "truncated": True}
    return {"query": query, "hits": hits, "truncated": False}


def tool_open_tasks(args: dict) -> dict:
    owner = str(args.get("owner") or "").strip().lower()
    today = date.today()
    items = []
    for m, anon in load_meetings():
        for t in m.tasks:
            if t.done or not t.text.strip() or (owner and owner not in t.owner.lower()):
                continue
            d = kalender.due_date(t, m)
            items.append(_task(t, m) | {"overdue": bool(d and d < today), "meeting_id": m.id,
                                        "meeting_title": m.title, "meeting_date": _date(m), "anonymized": anon})
    items.sort(key=lambda x: (x["due_date"] is None, x["due_date"] or "", x["meeting_date"]))
    return {"tasks": items, "count": len(items)}


HANDLERS = {"list_meetings": tool_list_meetings, "get_protocol": tool_get_protocol,
            "search": tool_search, "open_tasks": tool_open_tasks}


# ------------------------------------------------------------------ JSON-RPC

def _error(mid, code: int, message: str) -> dict:
    return {"jsonrpc": "2.0", "id": mid, "error": {"code": code, "message": message}}


def handle(msg) -> dict | None:
    """Eine JSON-RPC-Nachricht beantworten; None bei Benachrichtigungen."""
    if not isinstance(msg, dict) or msg.get("jsonrpc") != "2.0" or not isinstance(msg.get("method"), str):
        return _error(msg.get("id") if isinstance(msg, dict) else None, -32600, "Invalid Request")
    method, params = msg["method"], msg.get("params") or {}
    is_note = "id" not in msg
    mid = msg.get("id")
    if is_note:
        return None                    # notifications/initialized, notifications/cancelled …
    if method == "initialize":
        wanted = params.get("protocolVersion") if isinstance(params, dict) else None
        version = wanted if wanted in PROTOCOL_VERSIONS else PROTOCOL_VERSIONS[0]
        return {"jsonrpc": "2.0", "id": mid, "result": {
            "protocolVersion": version,
            "capabilities": {"tools": {"listChanged": False}},
            "serverInfo": {"name": SERVER_NAME, "title": "Protokoll KI", "version": __version__},
            "instructions": INSTRUCTIONS}}
    if method == "ping":
        return {"jsonrpc": "2.0", "id": mid, "result": {}}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": mid, "result": {"tools": TOOLS}}
    if method == "tools/call":
        name = params.get("name") if isinstance(params, dict) else None
        if name not in HANDLERS:
            return _error(mid, -32602, f"Unknown tool: {name}")
        args = params.get("arguments") or {}
        if not isinstance(args, dict):
            return _error(mid, -32602, "arguments must be an object")
        try:
            data = HANDLERS[name](args)
            res = {"content": [{"type": "text", "text": json.dumps(data, ensure_ascii=False, indent=1)}],
                   "structuredContent": data, "isError": False}
        except (ToolError, ValueError, TypeError) as e:
            res = {"content": [{"type": "text", "text": str(e)}], "isError": True}
        except Exception as e:  # noqa: BLE001
            log.exception("Werkzeug %s", name)
            res = {"content": [{"type": "text", "text": f"Interner Fehler: {type(e).__name__}"}], "isError": True}
        return {"jsonrpc": "2.0", "id": mid, "result": res}
    if method in ("resources/list", "prompts/list"):
        return {"jsonrpc": "2.0", "id": mid, "result": {method.split("/")[0]: []}}
    return _error(mid, -32601, f"Method not found: {method}")


def serve(stdin=None, stdout=None) -> int:
    inp = stdin or sys.stdin.buffer
    out = stdout or sys.stdout.buffer

    def send(obj) -> None:
        out.write(json.dumps(obj, ensure_ascii=False, separators=(",", ":")).encode("utf-8") + b"\n")
        out.flush()

    for raw in inp:
        line = raw.decode("utf-8", "replace").strip() if isinstance(raw, bytes) else raw.strip()
        if not line:
            continue
        try:
            msg = json.loads(line)
        except ValueError:
            send(_error(None, -32700, "Parse error"))
            continue
        if isinstance(msg, list):                      # Stapel (Protokollversion 2025-03-26)
            replies = [r for r in (handle(x) for x in msg) if r is not None]
            if replies:
                send(replies)
            elif not msg:
                send(_error(None, -32600, "Invalid Request"))
            continue
        reply = handle(msg)
        if reply is not None:
            send(reply)
    return 0


def main(argv: list[str] | None = None) -> int:
    # stdout gehört allein dem Protokoll; Meldungen nur nach stderr
    logging.basicConfig(level=logging.WARNING, stream=sys.stderr, format="%(levelname)s %(message)s")
    log.info("Protokoll-KI-MCP-Server, Bibliothek: %s, Volltext: %s", library_dir(), full_text())
    if sys.stdin is None or sys.stdout is None:      # Programm ohne Konsole und ohne umgeleitete Ein-/Ausgabe
        log.error("Keine Ein-/Ausgabe verfügbar – bitte „python -m pkpc.mcp“ verwenden.")
        return 2
    try:
        return serve()
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    sys.exit(main())
