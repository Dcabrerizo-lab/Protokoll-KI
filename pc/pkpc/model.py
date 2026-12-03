"""Datenmodell, identisch zur Android-App (data/Model.kt), inkl. gleichem JSON-Format.

So kann eine Besprechung ohne Umwandlung zwischen Handy und PC hin- und hergehen.
"""
from __future__ import annotations

import re
import uuid
from dataclasses import dataclass, field, replace

PROTOCOL_MODES = {"ERGEBNIS": "Ergebnisprotokoll", "WORT": "Wortprotokoll"}


@dataclass(frozen=True)
class Template:
    name: str
    label: str
    description: str
    document_title: str
    signatures: tuple[str, ...]
    # Hier wird über Klienten gesprochen: angesprochene Personen gelten als sensibel
    concerns_clients: bool = False


TEMPLATES: dict[str, Template] = {t.name: t for t in [
    Template("ALLGEMEIN", "Allgemein", "Für jede Art von Besprechung", "Ergebnisprotokoll", ()),
    Template("DIENSTBESPRECHUNG", "Dienstbesprechung", "Team, Organisation, Termine",
             "Protokoll der Dienstbesprechung", ("Protokollführung", "Leitung")),
    Template("FALLBESPRECHUNG", "Fallbesprechung", "Je Fall: Lage, Einschätzung, Maßnahmen",
             "Protokoll der Fallbesprechung", ("Protokollführung", "Fallverantwortliche Fachkraft"), True),
    Template("UEBERGABE", "Übergabe", "Schicht- oder Dienstübergabe je Person", "Übergabeprotokoll",
             ("Übergebende Fachkraft", "Übernehmende Fachkraft"), True),
    Template("VEREINSSITZUNG", "Vereinssitzung", "TOPs, Abstimmungen, Beschlussfähigkeit",
             "Sitzungsprotokoll", ("Sitzungsleitung", "Protokollführung")),
    Template("GREMIENSITZUNG", "Betriebsrats-/MAV-Sitzung", "Beschlüsse mit Abstimmung, Mitbestimmung",
             "Sitzungsniederschrift", ("Vorsitz", "Protokollführung")),
    Template("HILFEPLANGESPRAECH", "Hilfeplangespräch", "Ziele, Hilfen, Zuständigkeiten (§ 36 SGB VIII)",
             "Protokoll des Hilfeplangesprächs", ("Fallführende Fachkraft", "Protokollführung"), True),
    Template("TEAMSITZUNG", "Teamsitzung", "Themen, Absprachen, Aufgaben im Team",
             "Protokoll der Teamsitzung", ("Moderation", "Protokollführung")),
    Template("ELTERNGESPRAECH", "Elterngespräch", "Anlass, Sichtweisen, Vereinbarungen",
             "Protokoll des Elterngesprächs", ("Gesprächsführung", "Protokollführung")),
    Template("SUPERVISION", "Supervision", "Fall- oder Teamsupervision, anonymisiert",
             "Protokoll der Supervision", ("Supervisionsleitung", "Protokollführung"), True),
    Template("TELEFONAT", "Telefonat / Gesprächsnotiz", "Zwei Gesprächspartner: Anliegen, Absprachen, Rückruf",
             "Gesprächsnotiz", ()),
]}


def template_of(name: str | None) -> Template:
    return TEMPLATES.get(name or "", TEMPLATES["ALLGEMEIN"])


@dataclass
class Segment:
    speaker_id: int
    start: float
    end: float
    text: str


@dataclass
class Speaker:
    id: int
    name: str
    profile_id: str | None = None


@dataclass
class TaskItem:
    text: str
    owner: str = "offen"
    due: str = "offen"
    done: bool = False
    id: str = field(default_factory=lambda: str(uuid.uuid4()))
    ref: int = -1
    done_note: str | None = None


@dataclass
class FollowUp:
    task_id: str
    meeting_id: str
    text: str
    owner: str
    done: bool
    ref: int = -1


@dataclass
class Topic:
    title: str
    points: list[str]
    refs: list[int] = field(default_factory=list)


@dataclass
class MeetingNote:
    """Notiz oder Foto zu einer Stelle der Besprechung (wie MeetingNote in Model.kt).

    image: Dateiname im Ordner der Besprechung ("notes/<id>.jpg"), None = reine Textnotiz;
    ocr: auf dem Handy erkannter Text des Fotos.
    """
    id: str = field(default_factory=lambda: str(uuid.uuid4()))
    at_sec: float = 0.0
    text: str = ""
    image: str | None = None
    ocr: str = ""
    created_at: int = 0

    @property
    def is_photo(self) -> bool:
        return self.image is not None


_NOTE_IMAGE = re.compile(r"notes/[A-Za-z0-9._-]{1,80}\.(jpg|jpeg|png)")


def safe_note_image(name: str | None) -> bool:
    """Erlaubte Bildnamen: "notes/<name>.jpg|png" ohne Pfadanteile (wie safeNoteImage in Model.kt)."""
    return bool(name) and _NOTE_IMAGE.fullmatch(name) is not None and ".." not in name


def notes_to_json(notes: list[MeetingNote]) -> list[dict]:
    return [{"id": n.id, "at": float(n.at_sec), "text": n.text, "image": n.image, "ocr": n.ocr,
             "createdAt": n.created_at} for n in notes]


def notes_from_json(a) -> list[MeetingNote]:
    out = []
    for i, n in enumerate(a or []):
        if not isinstance(n, dict):
            continue
        try:
            at = float(n.get("at") or 0.0)
        except (TypeError, ValueError):
            at = 0.0
        if at != at or at < 0:
            at = 0.0
        img = n.get("image")
        img = str(img) if img is not None and safe_note_image(str(img)) else None
        try:
            created = int(n.get("createdAt") or 0)
        except (TypeError, ValueError):
            created = 0
        out.append(MeetingNote(str(n.get("id") or "") or f"note-{i}", at, str(n.get("text") or ""), img,
                               str(n.get("ocr") or ""), created))
    return out


@dataclass
class Summary:
    overview: str = ""
    topics: list[Topic] = field(default_factory=list)
    decisions: list[str] = field(default_factory=list)
    open_points: list[str] = field(default_factory=list)
    decision_refs: list[int] = field(default_factory=list)
    open_point_refs: list[int] = field(default_factory=list)

    @property
    def is_empty(self) -> bool:
        return not self.overview.strip() and not self.topics


@dataclass
class Meeting:
    id: str
    title: str
    created_at: int                 # Epoch-Millis
    duration_sec: float = 0.0
    audio_file: str = ""
    status: str = "RECORDED"
    mode: str = "ERGEBNIS"
    expected_speakers: int = 0
    segments: list[Segment] = field(default_factory=list)
    speakers: list[Speaker] = field(default_factory=list)
    summary: Summary = field(default_factory=Summary)
    tasks: list[TaskItem] = field(default_factory=list)
    error: str | None = None
    agenda: list[str] = field(default_factory=list)
    follow_ups: list[FollowUp] = field(default_factory=list)
    sensitive_terms: list[str] = field(default_factory=list)
    audio_deleted: bool = False
    template: str = "ALLGEMEIN"
    location: str = ""
    chair: str = ""
    minute_taker: str = ""
    imported_from: str | None = None
    custom_template_id: str | None = None     # eigene Vorlage (templates.py); unbekannt = template
    template_chosen: bool = False             # Vorlage ausdrücklich gewählt (keine automatische Wahl)
    template_auto: bool = False               # Vorlage nach der Texterkennung automatisch gewählt
    language: str = ""                        # Besprechungssprache "de"/"en"/"auto"; leer = aus Paket/Einstellungen
    highlights: list[float] = field(default_factory=list)   # markierte Stellen (Sekunden ab Beginn)
    notes: list[MeetingNote] = field(default_factory=list)  # Notizen und Fotos (Kontext fürs Protokoll)
    phone_call: bool = False                                 # Telefonat (Lautsprecher/Anrufaufnahme)

    def speaker_name(self, sid: int) -> str:
        for s in self.speakers:
            if s.id == sid:
                return s.name
        return f"Person {sid + 1}"

    def copy(self, **kw) -> "Meeting":
        return replace(self, **kw)

    def highlighted_segment_indices(self) -> set[int]:
        return highlighted_segments(self.segments, self.highlights)


def highlighted_segments(segments: list[Segment], highlights: list[float]) -> set[int]:
    """Redebeiträge, in die eine während der Aufnahme markierte Stelle fällt (wie Model.kt).

    In einer Sprechpause zählt der Beitrag direkt davor (bis 10 s zurück), sonst der direkt
    danach (bis 3 s).
    """
    out: set[int] = set()
    if not highlights or not segments:
        return out
    idx = range(len(segments))
    for h in highlights:
        inside = [i for i in idx if segments[i].start <= h <= segments[i].end]
        if inside:
            out.update(inside)
            continue
        before = [i for i in idx if segments[i].end <= h]
        if before:
            b = max(before, key=lambda i: segments[i].end)
            if h - segments[b].end <= 10.0:
                out.add(b)
                continue
        after = [i for i in idx if segments[i].start >= h]
        if after:
            a = min(after, key=lambda i: segments[i].start)
            if segments[a].start - h <= 3.0:
                out.add(a)
    return out


# ---------------------------------------------------------------- JSON (wie Model.kt)

def meeting_to_json(m: Meeting) -> dict:
    out = _meeting_json(m)
    if m.language:                      # fehlt = Deutsch (wie Model.kt), leer = aus Paket/Einstellungen
        out["language"] = m.language
    return out


def _meeting_json(m: Meeting) -> dict:
    s = m.summary
    return {
        "id": m.id, "title": m.title, "createdAt": m.created_at,
        "durationSec": float(m.duration_sec), "audioFile": m.audio_file,
        "status": m.status, "mode": m.mode, "expectedSpeakers": m.expected_speakers,
        "error": m.error, "agenda": list(m.agenda), "sensitiveTerms": list(m.sensitive_terms),
        "audioDeleted": m.audio_deleted, "template": m.template,
        "location": m.location, "chair": m.chair, "minuteTaker": m.minute_taker,
        "importedFrom": m.imported_from,
        "customTemplateId": m.custom_template_id,
        "templateChosen": m.template_chosen,
        "templateAuto": m.template_auto,
        "highlights": [float(h) for h in m.highlights],
        "notes": notes_to_json(m.notes),
        "phoneCall": m.phone_call,
        "followUps": [{"taskId": f.task_id, "meetingId": f.meeting_id, "text": f.text,
                       "owner": f.owner, "done": f.done, "ref": f.ref} for f in m.follow_ups],
        "segments": [{"s": g.speaker_id, "a": float(g.start), "b": float(g.end), "t": g.text}
                     for g in m.segments],
        "speakers": [{"id": p.id, "name": p.name, "profileId": p.profile_id} for p in m.speakers],
        "summary": {
            "overview": s.overview,
            "topics": [{"title": t.title, "points": list(t.points), "refs": list(t.refs)}
                       for t in s.topics],
            "decisions": list(s.decisions), "openPoints": list(s.open_points),
            "decisionRefs": list(s.decision_refs), "openPointRefs": list(s.open_point_refs),
        },
        "tasks": [{"text": t.text, "owner": t.owner, "due": t.due, "done": t.done, "id": t.id,
                   "ref": t.ref, "doneNote": t.done_note} for t in m.tasks],
    }


def _strs(v) -> list[str]:
    return [str(x) for x in (v or [])]


def _ints(v) -> list[int]:
    out = []
    for x in v or []:
        try:
            out.append(int(x))
        except (TypeError, ValueError):
            out.append(-1)
    return out


def _floats(v) -> list[float]:
    out = []
    for x in v or []:
        try:
            out.append(float(x))
        except (TypeError, ValueError):
            pass
    return out


def meeting_from_json(o: dict) -> Meeting:
    sm = o.get("summary") or {}
    mid = str(o["id"])
    return Meeting(
        id=mid,
        title=str(o.get("title") or ""),
        created_at=int(o.get("createdAt") or 0),
        duration_sec=float(o.get("durationSec") or 0.0),
        audio_file=str(o.get("audioFile") or ""),
        status=str(o.get("status") or "RECORDED"),
        mode=o.get("mode") if o.get("mode") in PROTOCOL_MODES else "ERGEBNIS",
        expected_speakers=int(o.get("expectedSpeakers") or 0),
        error=o.get("error"),
        segments=[Segment(int(g.get("s", 0)), float(g.get("a", 0)), float(g.get("b", 0)),
                          str(g.get("t", ""))) for g in o.get("segments") or []],
        speakers=[Speaker(int(p.get("id", 0)), str(p.get("name", "")), p.get("profileId"))
                  for p in o.get("speakers") or []],
        summary=Summary(
            overview=str(sm.get("overview") or ""),
            topics=[Topic(str(t.get("title") or ""), _strs(t.get("points")), _ints(t.get("refs")))
                    for t in sm.get("topics") or []],
            decisions=_strs(sm.get("decisions")),
            open_points=_strs(sm.get("openPoints")),
            decision_refs=_ints(sm.get("decisionRefs")),
            open_point_refs=_ints(sm.get("openPointRefs")),
        ),
        tasks=[TaskItem(str(t.get("text") or ""), str(t.get("owner") or "offen"),
                        str(t.get("due") or "offen"), bool(t.get("done")),
                        id=str(t.get("id") or f"{mid}-{i}"), ref=int(t.get("ref", -1)),
                        done_note=t.get("doneNote"))
               for i, t in enumerate(o.get("tasks") or [])],
        agenda=_strs(o.get("agenda")),
        sensitive_terms=_strs(o.get("sensitiveTerms")),
        audio_deleted=bool(o.get("audioDeleted")),
        template=template_of(o.get("template")).name,
        location=str(o.get("location") or ""),
        chair=str(o.get("chair") or ""),
        minute_taker=str(o.get("minuteTaker") or ""),
        imported_from=o.get("importedFrom"),
        custom_template_id=(str(o.get("customTemplateId")).strip() or None) if o.get("customTemplateId") else None,
        template_chosen=bool(o.get("templateChosen")),
        template_auto=bool(o.get("templateAuto")),
        language=str(o.get("language") or ""),
        highlights=_floats(o.get("highlights")),
        notes=notes_from_json(o.get("notes")),
        phone_call=bool(o.get("phoneCall")),
        follow_ups=[FollowUp(str(f.get("taskId", "")), str(f.get("meetingId", "")),
                             str(f.get("text", "")), str(f.get("owner", "")),
                             bool(f.get("done")), int(f.get("ref", -1)))
                    for f in o.get("followUps") or []],
    )
