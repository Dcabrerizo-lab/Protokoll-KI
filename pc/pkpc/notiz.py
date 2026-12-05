"""Sprachnotiz mit sofortiger Dokumentation und Ordner je Klient/Patient/Gremium/Projekt.

Wortgleich mit der App (engine/NoteDoc.kt, data/Folders.kt); Prüfung beider Seiten gegen
app/src/test/resources/notiz_paritaet.json (pc/tools/make_notiz_golden.py).

- Notiz: Meeting.kind == "note", ein Sprecher, Vorlage „notiz-<branche>“ mit festen Abschnitten (Pflegebericht/
  Verlaufseintrag, Verlaufsvermerk, Verlaufsnotiz, Aktennotiz). Die Vorlage ist eingebaut und wird nicht gespeichert.
- Ordner: folders.json im Datenordner, Liste von {id, name, type, parentId, createdAt, archived}.
  Meeting.folder_id ordnet zu ("" = kein Ordner).
- Verlauf: alle Einträge eines Ordners als ein Dokument (für PDF/Word über den vorhandenen Export).
"""
from __future__ import annotations

import json
import re
import threading
import time
import uuid
from dataclasses import dataclass, replace
from datetime import datetime, timezone, tzinfo
from pathlib import Path

from .model import Meeting, Summary, Topic
from .templates import CustomTemplate, Section

# ---------------------------------------------------------------- Notiz-Vorlagen (wie NoteDoc.kt)

ID_PREFIX = "notiz-"
KIND_MEETING, KIND_NOTE = "meeting", "note"
SHORT_SEC = 120.0


@dataclass(frozen=True)
class Kind:
    short: str
    document_title: str
    sections: tuple
    base: str


_KINDS = {
    "PFLEGE": Kind("Pflegebericht", "Pflegebericht – Verlaufseintrag", (
        ("Beobachtung", "Befinden, Beobachtungen und Besonderheiten bei der Person, sachlich und ohne Wertung"),
        ("Maßnahme", "Durchgeführte Pflege, Behandlungspflege und sonstige Maßnahmen"),
        ("Absprachen", "Absprachen mit der Person, Angehörigen, Arzt oder Team; Hinweise für den nächsten Einsatz"),
    ), "UEBERGABE"),
    "SOZIAL": Kind("Verlaufsvermerk", "Verlaufsvermerk", (
        ("Anlass und Kontakt", "Art des Kontakts, Beteiligte, Anlass"),
        ("Inhalt und Beobachtungen", "Was besprochen oder beobachtet wurde, sachlich und ohne Wertung"),
        ("Vereinbarungen", "Absprachen und Vereinbarungen mit den Beteiligten"),
        ("Nächste Schritte", "Weiteres Vorgehen und Wiedervorlage"),
    ), "FALLBESPRECHUNG"),
    "MEDIZIN": Kind("Verlaufsnotiz", "Verlaufsnotiz", (
        ("Anlass", "Anlass bzw. Beschwerden, wie genannt"),
        ("Befund und Verlauf", "Befunde, Werte und Verlauf nur wie genannt"),
        ("Procedere", "Maßnahmen, Verordnungen, Absprachen und Kontrolltermine wie genannt"),
    ), "UEBERGABE"),
    "ALLGEMEIN": Kind("Aktennotiz", "Aktennotiz", (
        ("Sachverhalt", "Worum es geht, sachlich"),
        ("Ergebnis und Absprachen", "Ergebnisse, Absprachen und Entscheidungen"),
        ("Nächste Schritte", "Weiteres Vorgehen und Wiedervorlage"),
    ), "ALLGEMEIN"),
}
_KEYS = {"PFLEGE": "pflege", "SOZIAL": "sozial", "MEDIZIN": "medizin"}

# Bewusst kurze Ausgabe: die Antwortlänge bestimmt am Handy fast die ganze Rechenzeit.
RULE = ("Sprachnotiz: Eine Fachkraft hat die Notiz allein eingesprochen (Diktat, keine Besprechung). "
        "Schreibe einen sachlichen Dokumentationsvermerk ohne Ich-Form, ohne Wertungen und ohne Vermutungen. "
        "\"zusammenfassung\": ein bis zwei Sätze. Je Abschnitt höchstens drei knappe Punkte. "
        "Jede Bitte, jedes \"muss\" oder \"soll\" und jede Wiedervorlage im Diktat ist eine Aufgabe in \"aufgaben\" "
        "(Beispiel: \"Bitte bis Montag den Hausarzt anrufen\" ergibt \"Hausarzt anrufen\", Frist \"Montag\"). "
        "Bereits Erledigtes steht nur im Vermerk. Der Aufgabentext nennt nur die Tätigkeit, ohne Verantwortliche. "
        "\"verantwortlich\": nur ein ausdrücklich genannter Name, sonst \"offen\". "
        "\"beschluesse\" und \"offene_punkte\": leere Liste.")

RULE_EN = ("Voice note: one professional dictated this note alone (not a meeting). "
           "Write a factual documentation entry in the third person, without opinions or guesses. "
           "\"summary\": one or two sentences. At most three brief points per section. "
           "Every request, every \"must\" or \"should\" and every follow-up in the dictation is a task in \"tasks\" "
           "(example: \"Please call the GP by Monday\" gives \"Call GP\", due \"Monday\"). "
           "Things already done belong only in the entry. The task text names only the activity, without the owner. "
           "Owner: only an explicitly named person, otherwise \"open\". "
           "\"decisions\" and \"open_points\": empty lists.")

MAX_TOKENS = 1000       # Höchstlänge der Antwort einer Notiz; ein kurzer Vermerk braucht meist unter 400


def kind_for(branche: str) -> Kind:
    return _KINDS.get(branche, _KINDS["ALLGEMEIN"])


def template_id(branche: str) -> str:
    return ID_PREFIX + _KEYS.get(branche, "allgemein")


def is_builtin(tid: str | None) -> bool:
    return bool(tid) and str(tid).startswith(ID_PREFIX)


def template(branche: str) -> CustomTemplate:
    k = kind_for(branche)
    return CustomTemplate(id=template_id(branche), name=k.document_title, description="Sprachnotiz",
                          document_title=k.document_title, sections=[Section(t, h) for t, h in k.sections],
                          show_participants=False, base=k.base)


def builtin(tid: str | None) -> CustomTemplate | None:
    """Eingebaute Vorlage zur Kennung „notiz-…“, sonst None."""
    if not is_builtin(tid):
        return None
    for b, key in _KEYS.items():
        if tid == ID_PREFIX + key:
            return template(b)
    return template("ALLGEMEIN") if tid == ID_PREFIX + "allgemein" else None


def note_title(branche: str, folder_name: str, at_ms: int, tz: tzinfo | None = None) -> str:
    """„Pflegebericht Frau Meier 05.12.2026 14:30“."""
    t = datetime.fromtimestamp(at_ms / 1000, tz or _local()).strftime("%d.%m.%Y %H:%M")
    return " ".join(x for x in (kind_for(branche).short, folder_name.strip(), t) if x)


def _local() -> tzinfo:
    return datetime.now().astimezone().tzinfo or timezone.utc


# ---------------------------------------------------------------- Ordner (wie Folders.kt)

TYPE_KLIENT, TYPE_PATIENT, TYPE_GREMIUM, TYPE_PROJEKT, TYPE_SONSTIG = "klient", "patient", "gremium", "projekt", "sonstig"
TYPES = (TYPE_KLIENT, TYPE_PATIENT, TYPE_GREMIUM, TYPE_PROJEKT, TYPE_SONSTIG)
TYPE_LABELS = {TYPE_KLIENT: "Klient/in", TYPE_PATIENT: "Patient/in", TYPE_GREMIUM: "Gremium", TYPE_PROJEKT: "Projekt",
               TYPE_SONSTIG: "Sonstiges"}
TYPE_EN = {TYPE_KLIENT: "Client", TYPE_PATIENT: "Patient", TYPE_GREMIUM: "Committee", TYPE_PROJEKT: "Project",
           TYPE_SONSTIG: "Other"}
NO_ENTRY = "Keine Angaben."
_CNTRL = re.compile(r"[\x00-\x1f\x7f]")     # wie \p{Cntrl} in Java
_WS = re.compile(r"[ \t\n\x0b\f\r]+")         # wie \s in Java


@dataclass
class Folder:
    id: str
    name: str
    type: str = TYPE_SONSTIG
    parent_id: str = ""
    created_at: int = 0
    archived: bool = False


def clean_type(t) -> str:
    t = str(t or "").strip().lower()
    return t if t in TYPES else TYPE_SONSTIG


def clean_name(raw) -> str:
    return _WS.sub(" ", _CNTRL.sub(" ", str(raw or ""))).strip()[:80].strip()


def type_label(t: str) -> str:
    return TYPE_LABELS[clean_type(t)]


def folder_to_json(f: Folder) -> dict:
    return {"id": f.id, "name": f.name, "type": f.type, "parentId": f.parent_id, "createdAt": f.created_at,
            "archived": f.archived}


def folder_from_json(o) -> Folder | None:
    if not isinstance(o, dict):
        return None
    fid = str(o.get("id") or "").strip()
    name = clean_name(o.get("name"))
    if not fid or not name:
        return None
    try:
        created = max(0, int(o.get("createdAt") or 0))
    except (TypeError, ValueError):
        created = 0
    return Folder(fid, name, clean_type(o.get("type")), str(o.get("parentId") or "").strip(), created,
                  bool(o.get("archived")))


def folders_from_json(a) -> list[Folder]:
    out, seen = [], set()
    for o in a or []:
        f = folder_from_json(o)
        if f and f.id not in seen:
            seen.add(f.id)
            out.append(f)
    return out


def folder_ref(f: Folder) -> dict:
    """Ordner im Austauschpaket (protokoll.json „folder“)."""
    return {"id": f.id, "name": f.name, "type": f.type}


def entries(folder_id: str, meetings: list[Meeting]) -> list[Meeting]:
    if not folder_id:
        return []
    return sorted((m for m in meetings if m.folder_id == folder_id), key=lambda m: m.created_at)


def open_tasks(folder_id: str, meetings: list[Meeting]) -> list[tuple[Meeting, object]]:
    return [(m, t) for m in entries(folder_id, meetings) for t in m.tasks if not t.done]


def counts(meetings: list[Meeting]) -> dict[str, int]:
    out: dict[str, int] = {}
    for m in meetings:
        if m.folder_id:
            out[m.folder_id] = out.get(m.folder_id, 0) + 1
    return out


def sorted_folders(items: list[Folder]) -> list[Folder]:
    return sorted(items, key=lambda f: (f.archived, f.name.lower(), f.id))


_LABELS = {
    False: {"title": "Verlauf", "entries": "{0} Einträge vom {1} bis {2}.", "entry": "1 Eintrag vom {0}.",
            "empty": "Noch keine Einträge.", "decision": "Beschluss", "open": "Offen"},
    True: {"title": "History", "entries": "{0} entries from {1} to {2}.", "entry": "1 entry from {0}.",
           "empty": "No entries yet.", "decision": "Decision", "open": "Open"},
}


def _fmt(pattern: str, ms: int, tz: tzinfo) -> str:
    return datetime.fromtimestamp(ms / 1000, tz).strftime(pattern)


def _fill(s: str, *a: str) -> str:
    for i, v in enumerate(a):
        s = s.replace("{%d}" % i, v)
    return s


def verlauf(folder: Folder, meetings: list[Meeting], now_ms: int, en: bool = False, tz: tzinfo | None = None) -> Meeting:
    """Verlauf eines Ordners als ein Dokument (wie Folders.verlauf in der App)."""
    tz = tz or _local()
    lab = _LABELS[en]
    items = entries(folder.id, meetings)
    typ = TYPE_EN[clean_type(folder.type)] if en else type_label(folder.type)
    if not items:
        tail = lab["empty"]
    elif len(items) == 1:
        tail = _fill(lab["entry"], _fmt("%d.%m.%Y", items[0].created_at, tz))
    else:
        tail = _fill(lab["entries"], str(len(items)), _fmt("%d.%m.%Y", items[0].created_at, tz),
                     _fmt("%d.%m.%Y", items[-1].created_at, tz))
    topics = []
    for m in items:
        points = []
        if m.summary.overview.strip():
            points.append(m.summary.overview.strip())
        for t in m.summary.topics:
            points += [f"{t.title}: {p.strip()}" for p in t.points if p.strip() and p.strip() != NO_ENTRY]
        points += [f"{lab['decision']}: {d.strip()}" for d in m.summary.decisions if d.strip()]
        points += [f"{lab['open']}: {o.strip()}" for o in m.summary.open_points if o.strip()]
        topics.append(Topic(f"{_fmt('%d.%m.%Y %H:%M', m.created_at, tz)} – {m.title}", points, [-1] * len(points)))
    tasks = [replace(t, ref=-1) for m in items for t in m.tasks if not t.done]
    seen, terms = set(), []
    for m in items:
        for term in m.sensitive_terms:
            if term.lower() not in seen:
                seen.add(term.lower())
                terms.append(term)
    return Meeting(id=f"verlauf-{folder.id}", title=f"{lab['title']} – {folder.name}", created_at=now_ms,
                   status="DONE", summary=Summary(overview=f"{typ}: {folder.name}. {tail}", topics=topics),
                   tasks=tasks, sensitive_terms=terms, language="en" if en else "de", audio_deleted=True,
                   folder_id=folder.id)


class FolderStore:
    """folders.json im Datenordner (atomar geschrieben), wie FolderStore in der App."""

    def __init__(self, root: Path):
        self.file = Path(root) / "folders.json"
        self.lock = threading.RLock()
        try:
            self.folders = folders_from_json(json.loads(self.file.read_text("utf-8")))
        except Exception:  # noqa: BLE001  fehlt oder unlesbar: leer beginnen
            self.folders = []

    def _write(self) -> None:
        tmp = self.file.with_suffix(".json.tmp")
        tmp.write_text(json.dumps([folder_to_json(f) for f in self.folders], ensure_ascii=False, indent=1), "utf-8")
        tmp.replace(self.file)

    def all(self) -> list[Folder]:
        with self.lock:
            return list(self.folders)

    def get(self, fid: str | None) -> Folder | None:
        if not fid:
            return None
        with self.lock:
            return next((f for f in self.folders if f.id == fid), None)

    def create(self, name: str, ftype: str, now_ms: int | None = None) -> Folder:
        with self.lock:
            f = Folder(str(uuid.uuid4()), clean_name(name) or "Ordner", clean_type(ftype),
                       created_at=now_ms if now_ms is not None else int(time.time() * 1000))
            self.folders.append(f)
            self._write()
            return f

    def ensure(self, ref: Folder) -> Folder:
        """Ordner aus einem Paket: vorhandene Id bleibt unverändert, sonst neu angelegt."""
        with self.lock:
            cur = self.get(ref.id)
            if cur:
                return cur
            f = replace(ref, name=clean_name(ref.name) or "Ordner", type=clean_type(ref.type),
                        created_at=ref.created_at or int(time.time() * 1000))
            self.folders.append(f)
            self._write()
            return f

    def update(self, fid: str, **kw) -> Folder | None:
        with self.lock:
            for i, f in enumerate(self.folders):
                if f.id == fid:
                    name = clean_name(kw.get("name", f.name)) or f.name
                    nf = replace(f, name=name, type=clean_type(kw.get("type", f.type)),
                                 archived=bool(kw.get("archived", f.archived)))
                    self.folders[i] = nf
                    self._write()
                    return nf
            return None

    def remove(self, fid: str) -> None:
        with self.lock:
            self.folders = [replace(f, parent_id="") if f.parent_id == fid else f
                            for f in self.folders if f.id != fid]
            self._write()

    def clear(self) -> None:
        with self.lock:
            self.folders = []
            self._write()


# ---------------------------------------------------------------- Nachbereinigung der Aufgaben (wie NoteDoc.kt)

_LETTERS = "A-Za-zÄÖÜäöüß"
_RESP = re.compile(r"\s*\((?:mit\s+)?(?:verantwortlich|zuständig|responsible|owner)\s*:[^)]*(?:\)|$)", re.I)
_RESP_TAIL = re.compile(r"\s*[,;]\s*(?:verantwortlich|zuständig|responsible|owner)\s*:.*$", re.I)
_FILLER = re.compile(r"^(?:es\s+(?:wurde|ist)\s+(?:vereinbart|abgesprochen|besprochen|festgelegt)|"
                     r"(?:abgesprochen|vereinbart|festgelegt)\s+(?:werden|wurde|wird|ist)|it\s+was\s+agreed)\s*,?\s*(?:dass|that)\s+",
                     re.I)
_FILLER_LABEL = re.compile(r"^(?:absprache|vereinbarung|vereinbart|abgesprochen)\s*:\s*", re.I)
_BITTE = re.compile(r"(?:^|(?<=\s))bitte\s+", re.I)
_PASSIVE_END = re.compile(r"\s+(?:wird|werden)$", re.I)
_ARTICLE = re.compile(r"^(?:der|die|das|den|dem)\s+(?=[A-ZÄÖÜ])")
_GENERIC_OWNER = re.compile(r"^(?:person|sprecher|sprecherin|speaker)\s*\d+$", re.I)
_NON_LETTERS = re.compile(f"[^{_LETTERS}]+")
_DONE_WORDS = {"erledigt", "durchgeführt", "gegeben", "verabreicht", "gemacht", "erfolgt", "gewechselt", "kontrolliert",
               "gemessen", "aufgetragen", "gekühlt", "umgelagert", "eingecremt", "informiert", "angerufen", "done",
               "completed"}
_PAST_AUX = {"wurde", "wurden", "ist", "sind", "habe", "hat", "haben", "bereits", "schon", "was", "were", "has", "have",
             "already"}
_OPEN_WORDS = {"wird", "werden", "soll", "sollen", "muss", "müssen", "bitte", "bis", "will", "should", "must"}
_SEPARABLE = ["zurück", "weiter", "nach", "fest", "auf", "aus", "bei", "ein", "mit", "vor", "her", "hin", "ab", "an",
              "um", "zu"]


def _words(s: str) -> list[str]:
    return [w for w in _NON_LETTERS.split(s.lower()) if w]


def reports_done(text: str) -> bool:
    """Berichtet der Text Erledigtes („Blutdruck wurde gemessen“, „… (erledigt)“)?"""
    if "(erledigt)" in text.lower():
        return True
    w = _words(text)
    if any(x in _OPEN_WORDS for x in w):
        return False
    return any(x in _PAST_AUX for x in w) and any(x in _DONE_WORDS for x in w)


def infinitive(word: str) -> str:
    """Partizip am Satzende in den Infinitiv („repariert“ → „reparieren“, „nachbestellt“ → „nachbestellen“)."""
    if len(word) < 4:
        return word
    if word.endswith("iert"):
        return word[:-1] + "en"

    def drop_ge(b: str) -> str:
        if b.startswith("ge") and len(b) > 5:
            return b[2:]
        pre = next((x for x in _SEPARABLE if b.startswith(x + "ge") and len(b) > len(x) + 4), None)
        return b if pre is None else pre + b[len(pre) + 2:]
    if word.endswith("en"):
        return drop_ge(word)
    if word.endswith("et"):
        base = word[:-2]
    elif word.endswith("t"):
        base = word[:-1]
    else:
        return word
    base = drop_ge(base)
    return base + "n" if base.endswith("er") or base.endswith("el") else base + "en"


def clean_task(t):
    """Eine Aufgabe bereinigen; None = keine Aufgabe (Erledigtes, zu kurz)."""
    s = _RESP.sub("", t.text.strip())
    s = _RESP_TAIL.sub("", s).strip().rstrip(".").strip()
    clause = False
    f = _FILLER.match(s)
    if f:
        s, clause = s[f.end():], True
    else:
        s = _FILLER_LABEL.sub("", s)
    if not clause and reports_done(s):
        return None
    s = _BITTE.sub("", s)
    if clause:
        s = _ARTICLE.sub("", _PASSIVE_END.sub("", s.strip()))
        i = s.rfind(" ")
        last = s[i + 1:]
        if i > 0 and last and all(c.islower() for c in last):
            s = s[:i + 1] + infinitive(last)
    s = s.strip()
    if len([w for w in s.split(" ") if w]) < 2:
        return None
    s = s[0].upper() + s[1:]
    owner = t.owner.strip()
    if not owner or _GENERIC_OWNER.match(owner):
        owner = "offen"
    return replace(t, text=s, owner=owner)


def clean_tasks(tasks: list) -> list:
    """Aufgaben einer Notiz nach dem Sprachmodell bereinigen (wortgleich mit NoteDoc.cleanTasks): Zusätze wie
    „(verantwortlich: Person 1)“ und Füllphrasen entfernen, Erledigtes verwerfen, „Person 1“ → „offen“, Fristen bleiben."""
    out, seen = [], set()
    for t in tasks:
        c = clean_task(t)
        if c is not None and c.text.lower() not in seen:
            seen.add(c.text.lower())
            out.append(c)
    return out


# ---------------------------------------------------------------- Ausgabeform der Notiz (wie NoteDoc.limitGrammar)

def limit_grammar(grammar: str) -> str:
    """Grammatik einer Notiz begrenzen: nur die Vorlagenabschnitte, je Abschnitt höchstens drei Punkte, höchstens
    sechs Aufgaben, Beschlüsse und offene Punkte leer (kleine Modelle wiederholen sonst Punkte bis zur Längengrenze)."""
    def line(s: str) -> str:
        if s.startswith("themen ::="):
            return s.replace(r' (",\n    " thema)*', "")
        if s.startswith("punktliste ::="):
            return s.replace(")* ", "){0,2} ")
        if s.startswith("tasks ::="):
            return s.replace(")* ", "){0,5} ")
        if s.startswith("strlist ::="):
            return s.replace(")* ", "){0,3} ")
        if s.startswith("root ::="):
            return (s.replace(r'\"beschluesse\": " strlist', r'\"beschluesse\": " "[]"')
                    .replace(r'\"offene_punkte\": " strlist', r'\"offene_punkte\": " "[]"'))
        return s
    return "\n".join(line(s) for s in grammar.split("\n"))


# ---------------------------------------------------------------- Aufgaben aus dem Diktat (wie NoteDoc.dictatedTasks)

_SENTENCE_END = re.compile(r"(?<=[.!?])\s+")
_MODALS = {"muss", "müssen", "soll", "sollen", "sollte", "sollten"}
_LEAD = {"ich", "wir", "man", "sie", "er", "es", "noch", "auch", "unbedingt", "dringend", "außerdem", "bitte", "dann",
         "und"}
_NEGATION = {"nicht", "kein", "keine", "keinen", "nichts"}
_AUX = {"sind", "ist", "war", "waren", "wird", "werden", "hat", "haben"}
_DUE_WORDS = {"montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag", "sonntag", "morgen", "übermorgen"}
_DUE_LEAD = {"bis", "spätestens", "am", "zum", "kommenden", "nächsten"}
_ARTICLES = {"der", "die", "das", "den", "dem"}
_FILLER_WORDS = {"außerdem", "dann", "und", "noch", "auch", "also", "heute"}
_SELF = {"ich", "wir", "man"}
_COMMON = {"bitte", "werden", "sollen", "müssen", "wiedervorlage"}


def _verb_like(w: str) -> bool:
    return bool(w) and all(c.isalpha() and c.islower() for c in w) and w.endswith(("en", "ern", "eln"))


def _strip_article(ws: list[str]) -> list[str]:
    return ws[1:] if len(ws) >= 2 and ws[0].lower() in _ARTICLES and ws[1][0].isupper() else ws


def dictated_task(sentence: str):
    """Eine Aufgabe aus einem Satz des Diktats („Bitte bis Montag den Hausarzt anrufen.“) als (Text, Frist), sonst None."""
    clauses = [[w for w in c.split(" ") if w] for c in sentence.strip().rstrip(".!?").split(",")]
    for ci, ws in enumerate(clauses):
        if not ws:
            continue
        if ws[0].lower() == "wiedervorlage":
            if len(ws) < 2:
                return None
            text = " ".join(ws)
            return text[0].upper() + text[1:], " ".join(ws[1:])
        k = next((i for i, w in enumerate(ws) if w.lower() == "bitte" or w.lower() in _MODALS), -1)
        if k < 0:
            continue
        body = ws[k + 1:]
        if not body or not _verb_like(body[-1]) or any(w.lower() in _NEGATION for w in body):
            return None
        # „muss/soll“: nur Passiv oder eigene Aufgabe („ich muss …“), nicht über die Klientin („Sie muss viel trinken“)
        subject = [w for w in ws[:k] if w.lower() not in _FILLER_WORDS and w.lower() not in _DUE_WORDS
                   and w.lower() not in _DUE_LEAD]
        if ws[k].lower() != "bitte" and body[-1] != "werden" and any(w.lower() not in _SELF for w in subject):
            return None
        # Passiv mit Gegenstand vor dem Modalverb („Das Rezept muss … abgeholt werden“): Gegenstand voranstellen
        if ws[k].lower() != "bitte" and body[-1] == "werden":
            body = _strip_article(subject) + body
        while body and body[0].lower() in _LEAD:
            body = body[1:]
        if len(body) >= 2 and body[-1] == "werden":
            body = body[:-1]
            if all(c.islower() for c in body[-1]):
                body = body[:-1] + [infinitive(body[-1])]
        due = next((w for w in ws[:k] if w.lower() in _DUE_WORDS), "offen")
        d = next((i for i, w in enumerate(body) if w.lower() in _DUE_WORDS), -1)
        if d >= 0:
            due = body[d]
            start = d
            while start > 0 and body[start - 1].lower() in _DUE_LEAD:
                start -= 1
            body = body[:start] + body[d + 1:]
        body = _strip_article(body)
        if len(body) < 2 and ci > 0:
            prev = clauses[ci - 1]
            j = next((i for i, w in enumerate(prev) if w.lower() in _AUX), -1)
            if j > 0:
                body = _strip_article(prev[:j]) + body
        if len(body) < 2:
            return None
        text = " ".join(body)
        return text[0].upper() + text[1:], due
    return None


def dictated_tasks(texts: list[str], meeting_date) -> list:
    """Aufgaben, die im Diktat ausdrücklich stehen (Sätze mit „bitte“, „muss“, „soll“, „Wiedervorlage“); Frist
    aufgelöst wie im Protokoll, verantwortlich „offen“ (wortgleich mit NoteDoc.dictatedTasks)."""
    from .dates import resolve
    from .model import TaskItem
    out = []
    for ref, text in enumerate(texts):
        for s in _SENTENCE_END.split(text):
            r = dictated_task(s)
            if r is not None:
                out.append(TaskItem(r[0], "offen", resolve(r[1], meeting_date), ref=ref))
    return out


def with_dictated(tasks: list, dictated: list) -> list:
    """Aufgaben aus dem Diktat zuerst; eine Aufgabe des Modells fällt weg, wenn eine Diktat-Aufgabe sie abdeckt (alle
    ihre Stichwörter oder mindestens zwei davon gleich)."""
    def keys(s: str) -> set[str]:
        return {w for w in _words(s) if len(w) >= 5 and w not in _DUE_WORDS and w not in _COMMON}
    dk = [keys(t.text) for t in dictated]

    def covered(k: set[str]) -> bool:
        return bool(k) and any(k <= d or len(d & k) >= 2 for d in dk)
    return dictated + [t for t in tasks if not covered(keys(t.text))]
