"""Freigabe eines Protokolls: Prüfsumme des Inhalts, Freigeben, Änderungen nach der Freigabe.

Prüfsumme (contentHash, gleich wie data/ContentHash.kt der App, siehe docs/freigabe.md):
SHA-256 (Kleinbuchstaben-Hex) über die UTF-8-Bytes der kanonischen JSON-Darstellung von

    {"createdAt": <Zahl>,
     "segments": [<Text je Redebeitrag>],
     "summary": {"decisions": [..], "openPoints": [..], "overview": "..",
                 "topics": [{"points": [..], "title": ".."}]},
     "tasks": [{"due": "..", "owner": "..", "text": ".."}],
     "title": ".."}

Kanonisch heißt: Schlüssel nach Unicode-Codepunkten sortiert, keine Leerzeichen (Trenner "," und ":"),
Zeichenketten unverändert (kein Trimmen, keine Normalisierung), in JSON-Zeichenketten nur " und \\ sowie
Steuerzeichen U+0000–U+001F maskiert (\\b \\f \\n \\r \\t als Kurzform, sonst \\u00xx klein), alle anderen
Zeichen (auch Umlaute, "/") unverändert. createdAt als ganze Zahl. Nicht enthalten: Erledigt-Haken der
Aufgaben (Aufgabenverfolgung ändert kein freigegebenes Protokoll), Belege, Sprecher, Merker für Handänderungen.
"""
from __future__ import annotations

import base64
import gzip
import json
import time
from dataclasses import replace
from datetime import datetime

from .model import Approval, HistoryEntry, Meeting, _summary_json

FREIGEGEBEN = "freigegeben"
ENTWURF = "entwurf"
ZUR_FREIGABE = "zur_freigabe"            # von der App vorgelegt, noch nicht freigegeben (sperrt nichts)
ACTION_APPROVED = "freigegeben"
ACTION_CHANGED = "geändert"
NOTE_CHANGED = "nach Freigabe geändert"
NOTE_REGENERATED = "nach Freigabe neu erstellt"
MAX_SIGNATURE_BYTES = 600_000          # Base64-PNG einer Unterschrift (Zeichenfläche)


def content_dict(m: Meeting) -> dict:
    s = m.summary
    return {
        "createdAt": int(m.created_at),
        "segments": [g.text for g in m.segments],
        "summary": {"decisions": list(s.decisions), "openPoints": list(s.open_points), "overview": s.overview,
                    "topics": [{"points": list(t.points), "title": t.title} for t in s.topics]},
        "tasks": [{"due": t.due, "owner": t.owner, "text": t.text} for t in m.tasks],
        "title": m.title,
    }


def canonical_json(m: Meeting) -> str:
    return json.dumps(content_dict(m), ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def content_hash(m: Meeting) -> str:
    import hashlib
    return hashlib.sha256(canonical_json(m).encode("utf-8")).hexdigest()


def is_approved(m: Meeting) -> bool:
    return m.approval is not None and m.approval.status == FREIGEGEBEN


def approval_valid(m: Meeting) -> bool:
    """Freigegeben und seither inhaltlich unverändert."""
    return is_approved(m) and m.approval.content_hash == content_hash(m)


def was_approved(m: Meeting) -> bool:
    """Irgendwann freigegeben (auch wenn inzwischen wieder Entwurf)."""
    if any(h.action == ACTION_APPROVED for h in m.history):
        return True
    a = m.approval
    return a is not None and a.status != ZUR_FREIGABE and bool(a.at or a.content_hash)


def snapshot(m: Meeting) -> str:
    """Stand von Titel, Protokoll und Aufgaben, gzip-komprimiert und Base64-kodiert (für den Verlauf)."""
    d = {"title": m.title, "summary": _summary_json(m.summary),
         "tasks": [{"text": t.text, "owner": t.owner, "due": t.due, "done": t.done, "id": t.id} for t in m.tasks]}
    raw = json.dumps(d, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    return base64.b64encode(gzip.compress(raw, mtime=0)).decode("ascii")


def read_snapshot(s: str) -> dict | None:
    """Liest einen Verlaufsstand. Die App legt weitere Felder ab (mode, location, chair, minuteTaker,
    agenda, im Wortprotokoll segments/speakers); sie werden hier nicht geprüft."""
    try:
        d = json.loads(gzip.decompress(base64.b64decode(s)).decode("utf-8"))
    except Exception:  # noqa: BLE001
        return None
    return d if isinstance(d, dict) else None


def clean_signature(sig: str | None) -> str:
    """Unterschrift als reines Base64-PNG (ohne „data:“-Vorsatz); ungültig -> ValueError."""
    s = (sig or "").strip()
    if not s:
        return ""
    if s.startswith("data:"):
        if not s.startswith("data:image/png;base64,"):
            raise ValueError("Die Unterschrift muss ein PNG-Bild sein.")
        s = s.split(",", 1)[1]
    if len(s) > MAX_SIGNATURE_BYTES:
        raise ValueError("Die Unterschrift ist zu groß.")
    try:
        png = base64.b64decode(s, validate=True)
    except ValueError:
        raise ValueError("Die Unterschrift ist kein gültiges Bild.") from None
    if not png.startswith(b"\x89PNG\r\n\x1a\n"):
        raise ValueError("Die Unterschrift muss ein PNG-Bild sein.")
    return s


def approve(m: Meeting, by: str, signature: str = "", now: int | None = None) -> Meeting:
    by = (by or "").strip()
    if not by:
        raise ValueError("Bitte den Namen angeben, unter dem freigegeben wird.")
    at = int(now if now is not None else time.time() * 1000)
    h = content_hash(m)
    sig = clean_signature(signature)
    keep = m.approval.signatures if m.approval and m.approval.content_hash == h else []
    a = Approval(FREIGEGEBEN, by, at, h, sig, list(keep), dict(m.approval.extra) if m.approval else {})
    return m.copy(approval=a, history=m.history + [HistoryEntry(at, by, ACTION_APPROVED, h, "")])


def demote(old: Meeting, new: Meeting, by: str, note: str = NOTE_CHANGED, now: int | None = None) -> Meeting:
    """Freigabe aufheben: Status zurück auf Entwurf, die bisherige Freigabe samt Inhalt bleibt im Verlauf."""
    if not is_approved(old):
        return new
    a = old.approval
    at = int(now if now is not None else time.time() * 1000)
    entry = HistoryEntry(at, (by or "").strip() or "PC", ACTION_CHANGED, a.content_hash, note, snapshot(old))
    return new.copy(approval=replace(a, status=ENTWURF), history=list(new.history) + [entry])


def after_edit(old: Meeting, new: Meeting, by: str, now: int | None = None) -> Meeting:
    """Nach einer Handänderung: war das Protokoll freigegeben und hat sich der Inhalt geändert -> Entwurf."""
    if is_approved(old) and content_hash(new) != content_hash(old):
        return demote(old, new, by, NOTE_CHANGED, now)
    return new


# ---------------------------------------------------------------- Vermerke im Export

def format_at(ms: int) -> str:
    return f"{datetime.fromtimestamp(ms / 1000):%d.%m.%Y %H:%M}"


def _mmss(sec: float) -> str:
    t = 0 if sec != sec or sec < 0 else int(sec)
    return f"{t // 60}:{t % 60:02d}"


def consent_note(m: Meeting) -> str:
    """„Einwilligung der Anwesenden eingeholt am … (gesprochen, 0:00–0:12)“ bzw. „(abgehakt: Namen)“."""
    c = m.consent
    if c is None:
        return ""
    head = "Einwilligung der Anwesenden eingeholt" + (f" am {format_at(c.at)}" if c.at > 0 else "")
    if c.method == "gesprochen":
        return f"{head} (gesprochen, {_mmss(c.audio_start)}–{_mmss(c.audio_end)})"
    names = ", ".join(p.strip() for p in c.participants if p.strip())
    return f"{head} (abgehakt: {names})" if names else f"{head} (abgehakt)"


def approval_note(m: Meeting) -> str:
    """Freigabevermerk für den Export; leer, wenn nie freigegeben."""
    if approval_valid(m):
        a = m.approval
        return f"Freigegeben von {a.by} am {format_at(a.at)} · Prüfsumme {a.content_hash[:12]}"
    if was_approved(m):
        return "Entwurf (geändert nach Freigabe)"
    if m.approval is not None and m.approval.status == ZUR_FREIGABE:
        return "Zur Freigabe vorgelegt"
    return ""


def signature_images(m: Meeting) -> list[tuple[str, bytes]]:
    """(Name, PNG) aller Unterschriften einer gültigen Freigabe: Freigebende Person und weitere Unterzeichnende."""
    if not approval_valid(m):
        return []
    a = m.approval
    out = []
    for name, sig in [(a.by, a.signature)] + [(x.by, x.signature) for x in a.signatures]:
        if not sig:
            continue
        try:
            png = base64.b64decode(sig)
        except ValueError:
            continue
        if png.startswith(b"\x89PNG"):
            out.append((name, png))
    return out


def signer_names(m: Meeting) -> list[str]:
    """Weitere Unterzeichnende (approval.signatures), nur bei gültiger Freigabe."""
    if not approval_valid(m):
        return []
    return [f"{x.by} am {format_at(x.at)}" if x.at else x.by for x in m.approval.signatures if x.by.strip()]
