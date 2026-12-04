"""„Beim Speichern schwärzen“ (wie privacy/SaveRedaction.kt der App).

Nach der Verarbeitung werden Transkript, Protokoll, Aufgaben und Fassungen nur noch geschwärzt gespeichert:
Namen der Teilnehmenden und erkannte sensible Begriffe (wie beim geschwärzten Export, redact.suggested_terms)
plus die Liste „Immer schwärzen“. Damit dieselbe Person über Sitzungen gleich heißt („Person A“ bleibt
„Person A“ – wichtig für die Aufgabenverfolgung), merkt sich eine lokale Zuordnungstabelle je Person einen
Buchstaben. Die Tabelle enthält keine Namen, nur gesalzene SHA-256-Prüfsummen der Namen.

Ein Original wird nicht aufbewahrt (die Datei gibt es nur geschwärzt); auf Wunsch wird auch die Aufnahme gelöscht.
Freigegebene Protokolle bleiben unangetastet (ihre Prüfsumme gälte sonst nicht mehr).
"""
from __future__ import annotations

import hashlib
import json
import re
import secrets
from pathlib import Path

from . import redact
from .model import Meeting

TABLE_FILE = "pseudonyme.json"
_PLACEHOLDER = re.compile(r"^Person [A-Z]{1,3}$")


def is_placeholder(term: str) -> bool:
    """„Person A“ usw. (schon geschwärzt) nicht noch einmal schwärzen."""
    return bool(_PLACEHOLDER.match(re.sub(r"\s+", " ", term or "").strip()))


class PseudonymTable:
    """Name → Buchstabe, über Sitzungen stabil. Gespeichert sind nur gesalzene Prüfsummen (keine Namen)."""

    def __init__(self, salt: str = "", entries: dict[str, int] | None = None, next_index: int = 0):
        self.salt = salt or secrets.token_hex(16)
        self.entries: dict[str, int] = dict(entries or {})
        self.next = next_index

    def _h(self, key: str) -> str:
        return hashlib.sha256(f"{self.salt}\n{key}".encode("utf-8")).hexdigest()[:16]

    @staticmethod
    def _keys(name: str) -> list[str]:
        n = redact.normalize(name)
        words = n.split(" ")
        return [n] + ([words[-1]] if len(words) > 1 else [])

    def lookup(self, name: str) -> str | None:
        """Platzhalter einer schon bekannten Person (z. B. für die Suche nach „Becker“), sonst None."""
        for k in self._keys(name):
            i = self.entries.get(self._h(k))
            if i is not None:
                return "Person " + redact.letters(i)
        return None

    def session(self):
        """Platzhalter-Vergabe für eine Besprechung: bekannte Personen behalten ihren Buchstaben, zwei Personen
        derselben Besprechung bekommen nie denselben."""
        used: set[int] = set()

        def label(name: str) -> str:
            keys = self._keys(name)
            idx = next((self.entries[self._h(k)] for k in keys if self._h(k) in self.entries), None)
            if idx is None or idx in used:
                idx = self.next
                self.next += 1
            self.entries[self._h(keys[0])] = idx
            for k in keys[1:]:
                self.entries.setdefault(self._h(k), idx)
            used.add(idx)
            return "Person " + redact.letters(idx)
        return label

    def to_json(self) -> dict:
        return {"salt": self.salt, "next": self.next, "entries": self.entries}

    @staticmethod
    def from_json(o: dict | None) -> "PseudonymTable":
        o = o if isinstance(o, dict) else {}
        entries = {str(k): int(v) for k, v in (o.get("entries") or {}).items() if isinstance(v, int)}
        nxt = max([int(o.get("next") or 0)] + [v + 1 for v in entries.values()])
        return PseudonymTable(str(o.get("salt") or ""), entries, nxt)

    @staticmethod
    def load(root: Path) -> "PseudonymTable":
        try:
            return PseudonymTable.from_json(json.loads((root / TABLE_FILE).read_text("utf-8")))
        except (OSError, ValueError):
            return PseudonymTable()

    def save(self, root: Path) -> None:
        f = root / TABLE_FILE
        tmp = f.with_suffix(".tmp")
        tmp.write_text(json.dumps(self.to_json()), "utf-8")
        tmp.replace(f)


def terms_for(m: Meeting) -> list[str]:
    """Erkannte Begriffe, Sprecher, Leitung, Protokollführung (redact.suggested_terms) und vorab eingegebene
    Teilnehmende; schon vergebene Platzhalter („Person A“) nicht."""
    out = [t["term"] for t in redact.suggested_terms(m)] + list(m.participants)
    return [t for t in out if t.strip() and not is_placeholder(t)]


def apply(m: Meeting, always: list[str], table: PseudonymTable) -> Meeting:
    """Geschwärzte Kopie zum Speichern (wie SaveRedaction.apply der App). Freigegebene bleiben, wie sie sind."""
    if m.approval is not None and m.approval.status == "freigegeben":
        return m
    extra = [t for t in always if t.strip() and not is_placeholder(t)]
    out = redact.redact(m, extra_terms=extra, terms=terms_for(m), labeler=table.session())
    # alte Stände im Verlauf enthielten die Namen im Klartext
    history = [type(h)(**{**h.__dict__, "snapshot": ""}) for h in out.history]
    return out.copy(redacted=True, history=history, evidence=None)
