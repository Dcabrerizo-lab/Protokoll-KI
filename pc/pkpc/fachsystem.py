"""Dokumentation direkt ins Fachsystem.

Pflegebericht, Verlaufsdokumentation/Aktenvermerk, Arztbrief-/Befundentwurf, Hilfeplan-Fortschreibung und
Übergabebericht als fachlich gegliederter Text – aus der passenden Fassung (versions.py, vom lokalen
Sprachmodell) oder, solange es sie nicht gibt, regelbasiert aus dem Protokoll. Ausgabe Feld für Feld
(Zwischenablage), als GDT-Datei (Praxisverwaltung), FHIR-JSON (Bundle „document“), CSV, JSON oder PDF/A.

Wortgleich mit export/Fachsystem.kt der App (Prüfung: tests/test_fachsystem.py und
app/src/test/resources/fachsystem_paritaet.json).
"""
from __future__ import annotations

import json as _json
import re
import uuid
from dataclasses import dataclass
from datetime import datetime, tzinfo
from pathlib import Path

from .model import Meeting, MeetingVersion, TaskItem

# Ausgabeformate: key -> (Bezeichnung, Endung)
FORMATS = {
    "clipboard": ("In Zwischenablage (Feld für Feld)", ""),
    "gdt": ("GDT-Datei (Praxissoftware)", "gdt"),
    "pdfa": ("PDF/A mit Metadaten", "pdf"),
    "fhir": ("FHIR-JSON (Composition)", "json"),
    "csv": ("CSV (Excel, Import)", "csv"),
    "json": ("JSON (strukturiert)", "json"),
}


@dataclass(frozen=True)
class Ziel:
    key: str
    label: str
    hint: str
    formats: tuple[str, ...]
    kinds: tuple[str, ...]


ZIELE = [
    Ziel("praxis", "Praxisverwaltung (GDT)",
         "z. B. Medistar, CGM M1/ALBIS/TURBOMED, tomedo, T2med, x.isynet – Übernahme per GDT-Datei in die Karteikarte",
         ("clipboard", "gdt", "pdfa", "fhir", "csv"), ("arztbrief", "aktenvermerk", "protokoll")),
    Ziel("pflege", "Pflegesoftware",
         "z. B. MediFox, Vivendi, DAN, Connext, Senso – Pflegebericht Feld für Feld übernehmen oder als PDF/A ablegen",
         ("clipboard", "pdfa", "csv", "fhir"), ("pflegebericht", "uebergabe_bericht", "aktenvermerk")),
    Ziel("sozial", "Fachsoftware Soziale Arbeit",
         "z. B. Vivendi PD, OPEN/PROSOZ, Daarwin – Verlauf und Hilfeplan Feld für Feld übernehmen oder als PDF/A in die Fallakte",
         ("clipboard", "pdfa", "csv", "fhir"), ("aktenvermerk", "hilfeplan", "protokoll")),
    Ziel("fhir", "Klinik / FHIR-fähiges System",
         "Krankenhaus-, Pflege- oder Praxissysteme mit FHIR-Import (R4): Composition mit Abschnitten",
         ("fhir", "pdfa", "clipboard", "csv"), ("arztbrief", "pflegebericht", "aktenvermerk")),
    Ziel("allgemein", "Andere Software (CSV/JSON)",
         "Dokumentenmanagement, Akten- oder Gremiensoftware: CSV, JSON oder PDF/A mit Metadaten",
         ("clipboard", "csv", "json", "pdfa", "fhir"), ("aktenvermerk", "protokoll")),
]


def ziel(key: str | None) -> Ziel | None:
    return next((z for z in ZIELE if z.key == key), None)


def default_ziel(branche: str) -> Ziel:
    """Sinnvolle Voreinstellung nach Branche."""
    return ziel({"MEDIZIN": "praxis", "PFLEGE": "pflege", "SOZIAL": "sozial"}.get(branche, "allgemein"))


@dataclass(frozen=True)
class Kind:
    key: str
    label: str
    loinc: str
    loinc_display: str


KINDS = [
    Kind("pflegebericht", "Pflegebericht", "34746-8", "Nurse Note"),
    Kind("aktenvermerk", "Verlaufsdokumentation / Aktenvermerk", "11506-3", "Progress note"),
    Kind("arztbrief", "Arztbrief-/Befundentwurf", "11488-4", "Consult note"),
    Kind("hilfeplan", "Hilfeplan-Fortschreibung", "18776-5", "Plan of care note"),
    Kind("uebergabe_bericht", "Übergabebericht", "34746-8", "Nurse Note"),
    Kind("protokoll", "Protokoll", "34109-9", "Note"),
]


def kind(key: str) -> Kind:
    return next((k for k in KINDS if k.key == key), KINDS[-1])


@dataclass
class Section:
    title: str
    text: str


@dataclass
class Doc:
    kind: Kind
    title: str
    created_at: int
    author: str
    organization: str
    participants: list[str]
    sections: list[Section]
    from_version: bool


@dataclass
class Patient:
    id: str = ""
    last_name: str = ""
    first_name: str = ""
    birth_date: str = ""            # TT.MM.JJJJ

    @property
    def is_empty(self) -> bool:
        return not (self.id.strip() or self.last_name.strip() or self.first_name.strip() or self.birth_date.strip())


@dataclass
class GdtOptions:
    receiver: str = "PRAX"
    sender: str = "PROTOKI"
    version: str = "03.00"
    charset: int = 3                # 9206: 2 = 8 Bit (IBM CP 437), 3 = ISO 8859
    pdf_path: str = ""              # 6305: Pfad zur PDF/A-Datei, wie die Praxissoftware ihn sieht


# ------------------------------------------------------------------ Inhalt

def version_for(m: Meeting, k: str) -> MeetingVersion | None:
    vs = [v for v in m.versions if v.kind == k and v.text.strip()]
    return max(vs, key=lambda v: v.created_at) if vs else None


def participants(m: Meeting) -> list[str]:
    ids = list(dict.fromkeys(g.speaker_id for g in m.segments))
    names = [m.speaker_name(i) for i in ids] or [s.name for s in m.speakers]
    out = []
    for n in names + list(getattr(m, "participants", []) or []):
        n = n.strip()
        if n and n not in out:
            out.append(n)
    return out


def build(m: Meeting, k: str, organization: str = "") -> Doc:
    kd = kind(k)
    v = None if kd.key == "protokoll" else version_for(m, kd.key)
    sections = version_sections(v, kd.label) if v else fallback_sections(m, kd.key)
    return Doc(kd, m.title.strip() or "Besprechung", m.created_at, m.minute_taker.strip(), organization.strip(),
               participants(m), sections, v is not None)


_HEADING_MD = re.compile(r"^#{1,6}\s+(.+?)\s*#*$")
_HEADING_COLON = re.compile(r"^([A-ZÄÖÜ][^:.!?]{1,60}):$")
_BOLD = re.compile(r"\*\*(.+?)\*\*")


_HEAD_KEYS = ("Datum", "Betreff")      # stehen schon im Kopf des Dokuments


def version_sections(v: MeetingVersion, default_title: str) -> list[Section]:
    """Felder der Fassung wie versions.field_map (ohne leere und ohne Kopfdaten), sonst nach Überschriften."""
    from .versions import field_map
    out = [Section(t, x) for t, x in field_map(v) if x.strip() and t not in _HEAD_KEYS]
    return out or sections_from_text(v.text, default_title)


def sections_from_text(text: str, default_title: str) -> list[Section]:
    """Fassungstext in Abschnitte: Markdown-Überschriften oder Zeilen wie „Beurteilung:“."""
    out: list[Section] = []
    title = default_title
    buf: list[str] = []

    def flush():
        body = re.sub(r"\n{3,}", "\n\n", "\n".join(buf)).strip()
        if body:
            out.append(Section(title, body))
        buf.clear()

    for raw in text.replace("\r\n", "\n").split("\n"):
        line = _BOLD.sub(lambda mt: mt.group(1), raw.rstrip())
        mt = _HEADING_MD.search(line.strip()) or _HEADING_COLON.search(line.strip())
        if mt:
            flush()
            title = mt.group(1).strip()
            continue
        if not out and not buf and title == default_title and line.strip().lower() == default_title.lower():
            continue
        buf.append(line)
    flush()
    return out


def _is_open(v: str) -> bool:
    return not v.strip() or v.strip().lower() == "offen"


def _task_line(t: TaskItem) -> str:
    parts = [x for x in (None if _is_open(t.owner) else t.owner, None if _is_open(t.due) else f"bis {t.due}") if x]
    return f"- {t.text.strip()}" + (f" ({', '.join(parts)})" if parts else "")


def _bullets(items) -> str:
    return "\n".join(f"- {x.strip()}" for x in items if x.strip())


def _topic_lines(m: Meeting) -> str:
    out = []
    for t in m.summary.topics:
        pts = [p.strip() for p in t.points if p.strip()]
        if pts:
            out.append(f"{t.title.strip()}: {' '.join(pts)}")
    return "\n".join(out)


SIS = [
    ("Themenfeld 1: Kognitive und kommunikative Fähigkeiten", ["orientier", "demenz", "verwirrt", "gedächtnis",
     "kommunik", "sprache", "spricht", "versteh", "hörgerät", "brille", "kognitiv", "erinner", "unruh"]),
    ("Themenfeld 2: Mobilität und Beweglichkeit", ["mobil", "sturz", "gestürzt", "rollator", "rollstuhl", "transfer",
     "lagerung", "gehen", "läuft", "laufen", "gangbild", "bettlägerig", "aufsteh", "beweg", "kontraktur"]),
    ("Themenfeld 3: Krankheitsbezogene Anforderungen und Belastungen", ["medikament", "schmerz", "wunde", "verband",
     "blutzucker", "insulin", "diabet", "blutdruck", "arzt", "ärzt", "therapie", "dekubitus", "infusion", "vital",
     "temperatur", "fieber", "katheter", "injektion", "diagnose", "krankenhaus", "klinik", "atmung"]),
    ("Themenfeld 4: Selbstversorgung", ["essen", "trinken", "ernährung", "flüssigkeit", "körperpflege", "wasch",
     "dusch", "ankleid", "inkontinen", "toilette", "ausscheid", "mahlzeit", "gewicht", "appetit", "zahn"]),
    ("Themenfeld 5: Leben in sozialen Beziehungen", ["angehörig", "familie", "tochter", "sohn", "ehefrau", "ehemann",
     "besuch", "kontakt", "freund", "gruppe", "beschäftigung", "tagesstruktur", "stimmung", "einsam", "aktivität"]),
    ("Themenfeld 6: Haushaltsführung / Wohnen und Häuslichkeit", ["wohnung", "haushalt", "einkauf", "hilfsmittel",
     "pflegebett", "umbau", "hausnotruf", "reinigung", "wäsche", "zimmer"]),
]


def sis_field(text: str) -> int:
    """Themenfeld (0–5) eines Satzes, -1 = keins."""
    t = text.lower()
    return next((i for i, (_, words) in enumerate(SIS) if any(w in t for w in words)), -1)


def fallback_sections(m: Meeting, k: str) -> list[Section]:
    """Regelbasierte Gliederung aus dem Protokoll (ohne Sprachmodell), je Dokumentart."""
    s = m.summary
    tasks = "\n".join(_task_line(t) for t in m.tasks if not t.done)
    out: list[Section] = []

    def add(title: str, text: str):
        if text.strip():
            out.append(Section(title, text.strip()))

    if k == "pflegebericht":
        add("Situation", s.overview)
        by_field: dict[int, list[str]] = {}
        for t in s.topics:
            for p in (x.strip() for x in t.points):
                if not p:
                    continue
                item = p if not t.title.strip() or t.title.strip().lower() == "allgemein" else f"{t.title.strip()}: {p}"
                by_field.setdefault(sis_field(item), []).append(item)
        for f in sorted(by_field):
            if f >= 0:
                add(SIS[f][0], _bullets(by_field[f]))
        if -1 in by_field:
            add("Weitere Beobachtungen", _bullets(by_field[-1]))
        add("Vereinbarte Maßnahmen", (_bullets(s.decisions) + "\n" + tasks).strip())
        add("Offene Punkte", _bullets(s.open_points))
    elif k == "uebergabe_bericht":
        for t in s.topics:
            add(t.title.strip() or "Allgemein", _bullets(t.points))
        add("Für den nächsten Dienst", (tasks + "\n" + _bullets(s.open_points)).strip())
    elif k == "aktenvermerk":
        add("Anlass", s.overview if s.overview.strip() else m.title)
        add("Verlauf", _topic_lines(m))
        add("Vereinbarungen", _bullets(s.decisions))
        add("Offene Punkte", _bullets(s.open_points))
        add("Nächste Schritte", tasks)
    elif k == "arztbrief":
        add("Anlass", s.overview)
        add("Befunde und Verlauf", _topic_lines(m))
        add("Vereinbartes Vorgehen", _bullets(s.decisions))
        add("Weiteres Vorgehen", tasks)
        add("Offene Fragen", _bullets(s.open_points))
    elif k == "hilfeplan":
        add("Anlass der Fortschreibung", s.overview)
        add("Verlauf und aktueller Stand", _topic_lines(m))
        add("Vereinbarte Ziele und Maßnahmen", _bullets(s.decisions))
        add("Zuständigkeiten und Fristen", tasks)
        add("Offene Punkte", _bullets(s.open_points))
    else:
        add("Zusammenfassung", s.overview)
        for t in s.topics:
            add(t.title.strip() or "Thema", _bullets(t.points))
        add("Beschlüsse", "\n".join(f"{i + 1}. {d}" for i, d in enumerate(x.strip() for x in s.decisions if x.strip())))
        add("Offene Punkte", _bullets(s.open_points))
        add("Aufgaben", tasks)
    return out


# ------------------------------------------------------------------ Text und Felder

def _zoned(ms: int, tz: tzinfo | None) -> datetime:
    d = datetime.fromtimestamp(ms / 1000, tz) if tz else datetime.fromtimestamp(ms / 1000).astimezone()
    return d.replace(microsecond=0)


def date_text(ms: int, tz: tzinfo | None = None) -> str:
    return _zoned(ms, tz).strftime("%d.%m.%Y")


def time_text(ms: int, tz: tzinfo | None = None) -> str:
    return _zoned(ms, tz).strftime("%H:%M")


def iso_date_time(ms: int, tz: tzinfo | None = None) -> str:
    return _zoned(ms, tz).isoformat()


def plain_text(doc: Doc) -> str:
    return "\n\n".join(f"{s.title}\n{s.text}" for s in doc.sections)


def fields(doc: Doc, tz: tzinfo | None = None) -> list[tuple[str, str]]:
    """Felder zum einzelnen Kopieren: Kopfdaten, je Abschnitt ein Feld, zuletzt der Gesamttext."""
    out = [("Dokumentart", doc.kind.label), ("Datum", date_text(doc.created_at, tz)),
           ("Uhrzeit", time_text(doc.created_at, tz)), ("Betreff", doc.title)]
    if doc.participants:
        out.append(("Teilnehmende", ", ".join(doc.participants)))
    if doc.author:
        out.append(("Verfasst von", doc.author))
    out += [(s.title, s.text) for s in doc.sections]
    out.append(("Gesamttext", plain_text(doc)))
    return out


# ------------------------------------------------------------------ GDT

_REPL = {0x201E: '"', 0x201C: '"', 0x201D: '"', 0xAB: '"', 0xBB: '"', 0x201A: "'", 0x2018: "'", 0x2019: "'",
         0x2039: "'", 0x203A: "'", 0x2013: "-", 0x2014: "-", 0x2212: "-", 0x2026: "...", 0x2022: "-", 0xB7: "-",
         0xA0: " ", 0x2009: " ", 0x202F: " ", 0x2007: " ", 0x20AC: "EUR", 0x09: " "}


def normalize(s: str) -> str:
    """Typografische Zeichen, die Praxissoftware im 8-Bit-Zeichensatz nicht kennt, durch einfache ersetzen."""
    return "".join(_REPL.get(ord(c), c) for c in s)


def _codec(code: int) -> str:
    return "cp437" if code == 2 else "latin-1"


def _encodable(s: str, code: int) -> str:
    out = []
    for c in s:
        try:
            ok = ord(c) >= 0x20 and len(c.encode(_codec(code))) == 1
        except UnicodeEncodeError:
            ok = False
        out.append(c if ok else "?")
    return "".join(out)


def wrap(text: str, width: int = 60) -> list[str]:
    """Zeilen höchstens [width] Zeichen, an Leerzeichen umbrochen (lange Wörter hart)."""
    out = []
    for para in text.split("\n"):
        words = [w for w in para.strip().split(" ") if w]
        cur = ""
        for w in words:
            while len(w) > width:
                if cur:
                    out.append(cur)
                    cur = ""
                out.append(w[:width])
                w = w[width:]
            if not cur:
                cur = w
            elif len(cur) + 1 + len(w) <= width:
                cur = f"{cur} {w}"
            else:
                out.append(cur)
                cur = w
        if cur:
            out.append(cur)
    return out


def gdt_id(s: str, fallback: str) -> str:
    return (re.sub(r"[^A-Za-z0-9_]", "", s)[:8] or fallback).upper()


def gdt_file_name(o: GdtOptions) -> str:
    """Dateiname nach GDT-Konvention: Kürzel Empfänger + Kürzel Sender (je 4 Zeichen), Endung .gdt."""
    return gdt_id(o.receiver, "PRAX")[:4] + gdt_id(o.sender, "PROTOKI")[:4] + ".gdt"


def _birth_digits(s: str) -> str:
    m = re.search(r"(\d{1,2})\.(\d{1,2})\.(\d{4})", s.strip())
    return m.group(1).zfill(2) + m.group(2).zfill(2) + m.group(3) if m else ""


def gdt_lines(doc: Doc, p: Patient, o: GdtOptions, tz: tzinfo | None = None) -> list[str]:
    """GDT-Satz 6310: Zeile = Länge (3 Ziffern, Bytes inkl. CR LF) + Feldkennung (4) + Inhalt; 8100 = Satzlänge."""
    fl: list[tuple[str, str]] = []

    def f(fid: str, v: str):
        fl.append((fid, _encodable(normalize(v), o.charset)))

    f("8000", "6310")
    f("8100", "00000")
    f("8315", gdt_id(o.receiver, "PRAX"))
    f("8316", gdt_id(o.sender, "PROTOKI"))
    f("9206", "2" if o.charset == 2 else "3")
    f("9218", o.version)
    if p.id.strip():
        f("3000", p.id.strip())
    if p.last_name.strip():
        f("3101", p.last_name.strip())
    if p.first_name.strip():
        f("3102", p.first_name.strip())
    if _birth_digits(p.birth_date):
        f("3103", _birth_digits(p.birth_date))
    z = _zoned(doc.created_at, tz)
    f("6200", z.strftime("%d%m%Y"))
    f("6201", z.strftime("%H%M%S"))
    f("8402", "ALLG00")
    for ln in wrap(f"{doc.kind.label}: {doc.title}" + ("" if doc.from_version else " (aus dem Protokoll)")):
        f("6227", ln)
    for s in doc.sections:
        for ln in wrap(s.title + ":"):
            f("6220", ln)
        for ln in wrap(s.text):
            f("6220", ln)
    f("6227", "Entwurf aus Protokoll KI - vor Freigabe bitte prüfen")
    if o.pdf_path.strip():
        f("6303", "PDF")
        f("6304", f"{doc.kind.label} {date_text(doc.created_at, tz)}")
        f("6305", o.pdf_path.strip())

    def line(fid: str, v: str) -> str:
        return str(3 + 4 + len(v) + 2).zfill(3) + fid + v
    total = sum(len(line(fid, v)) + 2 for fid, v in fl)
    return [line(fid, str(total).zfill(5) if fid == "8100" else v) for fid, v in fl]


def gdt_bytes(doc: Doc, p: Patient, o: GdtOptions, tz: tzinfo | None = None) -> bytes:
    return "".join(ln + "\r\n" for ln in gdt_lines(doc, p, o, tz)).encode(_codec(o.charset))


# ------------------------------------------------------------------ FHIR

def _xhtml(text: str) -> str:
    def esc(s: str) -> str:
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")
    out = ['<div xmlns="http://www.w3.org/1999/xhtml">']
    in_list = False
    for raw in text.split("\n"):
        line = raw.strip()
        if not line:
            continue
        if line.startswith("- "):
            if not in_list:
                out.append("<ul>")
                in_list = True
            out.append(f"<li>{esc(line[2:].strip())}</li>")
        else:
            if in_list:
                out.append("</ul>")
                in_list = False
            out.append(f"<p>{esc(line)}</p>")
    if in_list:
        out.append("</ul>")
    out.append("</div>")
    return "".join(out)


def _iso_birth(s: str) -> str:
    d = _birth_digits(s)
    return f"{d[4:]}-{d[2:4]}-{d[:2]}" if d else ""


def fhir(doc: Doc, p: Patient, ids: list[str] | None = None, tz: tzinfo | None = None) -> dict:
    """FHIR R4 Bundle „document“: Composition (preliminary = Entwurf, LOINC-Art, Abschnitte) und ggf. Patient."""
    bundle_id, comp_id, pat_id = ids or [str(uuid.uuid4()) for _ in range(3)]
    when = iso_date_time(doc.created_at, tz)
    comp = {
        "resourceType": "Composition", "id": comp_id, "status": "preliminary",
        "type": {"coding": [{"system": "http://loinc.org", "code": doc.kind.loinc, "display": doc.kind.loinc_display}],
                 "text": doc.kind.label},
        "date": when,
        "author": [{"display": doc.author or doc.organization or "Protokoll KI"}],
        "title": f"{doc.kind.label}: {doc.title}",
        "section": [{"title": s.title, "text": {"status": "generated", "div": _xhtml(s.text)}} for s in doc.sections],
    }
    if doc.organization:
        comp["custodian"] = {"display": doc.organization}
    entries = [{"fullUrl": f"urn:uuid:{comp_id}", "resource": comp}]
    if not p.is_empty:
        comp["subject"] = {"reference": f"urn:uuid:{pat_id}"}
        pat: dict = {"resourceType": "Patient", "id": pat_id}
        if p.id.strip():
            pat["identifier"] = [{"value": p.id.strip()}]
        if p.last_name.strip() or p.first_name.strip():
            n: dict = {}
            if p.last_name.strip():
                n["family"] = p.last_name.strip()
            if p.first_name.strip():
                n["given"] = [p.first_name.strip()]
            pat["name"] = [n]
        if _iso_birth(p.birth_date):
            pat["birthDate"] = _iso_birth(p.birth_date)
        entries.append({"fullUrl": f"urn:uuid:{pat_id}", "resource": pat})
    return {"resourceType": "Bundle", "id": bundle_id,
            "identifier": {"system": "urn:ietf:rfc:3986", "value": f"urn:uuid:{bundle_id}"},
            "type": "document", "timestamp": when, "entry": entries}


# ------------------------------------------------------------------ CSV und JSON

CSV_HEADER = ["Datum", "Uhrzeit", "Patient/Klient", "Dokumentart", "Betreff", "Verfasst von", "Abschnitt", "Text"]


def _person_text(p: Patient) -> str:
    name = ", ".join(x for x in (p.last_name.strip(), p.first_name.strip()) if x)
    return " ".join(x for x in (p.id.strip(), name) if x)


def csv(doc: Doc, p: Patient, tz: tzinfo | None = None) -> str:
    """Eine Zeile je Abschnitt (Semikolon, UTF-8 mit BOM, CRLF)."""
    from .beschluesse import csv_table
    return csv_table([CSV_HEADER] + [[date_text(doc.created_at, tz), time_text(doc.created_at, tz), _person_text(p),
                                      doc.kind.label, doc.title, doc.author, s.title, s.text] for s in doc.sections])


def json(doc: Doc, p: Patient, tz: tzinfo | None = None) -> dict:
    return {
        "dokumentart": doc.kind.label, "art": doc.kind.key, "loinc": doc.kind.loinc, "betreff": doc.title,
        "zeitpunkt": iso_date_time(doc.created_at, tz), "verfasst_von": doc.author, "einrichtung": doc.organization,
        "teilnehmende": list(doc.participants),
        "patient": None if p.is_empty else {"id": p.id.strip(), "name": p.last_name.strip(),
                                            "vorname": p.first_name.strip(), "geburtsdatum": _iso_birth(p.birth_date)},
        "abschnitte": [{"titel": s.title, "text": s.text} for s in doc.sections],
        "text": plain_text(doc), "entwurf": True, "ausformuliert": doc.from_version, "quelle": "Protokoll KI",
    }


def file_base(doc: Doc) -> str:
    from .export import sanitize_file_name
    short = doc.kind.label.split(" /")[0].split("-/")[0]
    return sanitize_file_name(f"{sanitize_file_name(doc.title)} ({short})")


def write(doc: Doc, fmt: str, folder: Path, patient: Patient | None = None, gdt: GdtOptions | None = None,
          font: str | None = None) -> Path:
    """Datei im gewählten Format schreiben (gdt, pdfa, fhir, csv, json). GDT: Dateiname nach Konvention."""
    p = patient or Patient()
    folder.mkdir(parents=True, exist_ok=True)
    if fmt == "gdt":
        out = folder / gdt_file_name(gdt or GdtOptions())
        out.write_bytes(gdt_bytes(doc, p, gdt or GdtOptions()))
        return out
    base = folder / file_base(doc)
    if fmt == "pdfa":
        from . import pdfa
        out = base.with_suffix(".pdf")
        out.write_bytes(pdfa.document(doc, p, font))
        return out
    if fmt == "fhir":
        out = folder / (file_base(doc) + ".fhir.json")
        out.write_text(_json.dumps(fhir(doc, p), ensure_ascii=False, indent=2), "utf-8")
        return out
    if fmt == "csv":
        out = base.with_suffix(".csv")
        out.write_text(csv(doc, p), "utf-8", newline="")
        return out
    out = base.with_suffix(".json")
    out.write_text(_json.dumps(json(doc, p), ensure_ascii=False, indent=2), "utf-8")
    return out

