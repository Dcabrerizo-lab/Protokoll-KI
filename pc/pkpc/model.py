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
    edited: bool = False            # Text von Hand geändert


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
    edited: bool = False            # von Hand angelegt oder geändert
    done_at: int = 0                # Zeitpunkt des Abhakens (Epoch-Millis), 0 = unbekannt bzw. offen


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
    edited: bool = False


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
    overview_edited: bool = False   # von Hand geänderte Teile (edits.keep_edited)
    decisions_edited: bool = False
    open_points_edited: bool = False

    @property
    def is_empty(self) -> bool:
        return not self.overview.strip() and not self.topics


@dataclass
class MeetingVersion:
    """Weitere Fassung derselben Besprechung (versions.py), z. B. für eine Zielgruppe oder übersetzt.

    kind: rolle, kurzfassung, email, aktenvermerk, leichte_sprache, meine_aufgaben, uebersetzung,
    dazu die Fachsystem-Entwürfe pflegebericht, hilfeplan, arztbrief, uebergabe_bericht.
    role: Zielgruppe (rolle) bzw. Name der Person (meine_aufgaben); lang: ISO-Code der Fassung.
    Nur bei uebersetzung: summary und tasks übersetzt, mit denselben Quellenbelegen und Kennungen.
    """
    id: str
    kind: str
    role: str = ""
    lang: str = "de"
    text: str = ""
    created_at: int = 0
    model: str = ""
    summary: Summary | None = None
    tasks: list[TaskItem] = field(default_factory=list)


@dataclass
class DecisionState:
    """Stand eines Beschlusses (beschluesse.py, wie DecisionState in Model.kt/DecisionRegister.kt)."""
    key: str
    status: str = "offen"
    due: str = ""                   # ISO „2027-01-31“, leer = Frist aus dem Text
    note: str = ""
    changed_at: int = 0


# Meeting-Bot: wurde der Hinweis auf die Mitschrift im Chat der Online-Besprechung gesendet? (M3, wie Model.kt)
BOT_NOTICE_SENT = "gesendet"
BOT_NOTICE_MISSING = "fehlt"
BOT_NOTICE_VALUES = (BOT_NOTICE_SENT, BOT_NOTICE_MISSING)


@dataclass
class MeetingConsent:
    """Einwilligung der Anwesenden in die Aufnahme (wie MeetingConsent in Model.kt).

    method: "gesprochen" (zu Beginn der Aufnahme ausgesprochen, audio_start/audio_end markieren die
    Stelle) oder "abgehakt" (Namen in participants von Hand bestätigt).
    """
    method: str = "abgehakt"
    at: int = 0                                  # Epoch-Millis
    participants: list[str] = field(default_factory=list)
    text: str = ""
    audio_start: float = 0.0
    audio_end: float = 0.0
    extra: dict = field(default_factory=dict)    # unbekannte Felder neuerer Versionen bleiben erhalten


@dataclass
class ApprovalSigner:
    """Weitere Unterschrift einer Freigabe (von der App geschrieben, hier nur gelesen und erhalten)."""
    by: str = ""
    at: int = 0
    signature: str = ""                          # Base64-PNG, leer = keine
    extra: dict = field(default_factory=dict)


@dataclass
class Approval:
    """Freigabe des Protokolls (approval.py). status: "entwurf", "zur_freigabe" oder "freigegeben".

    Unbekannte Werte gelten als Entwurf. Nur "freigegeben" sperrt Protokoll und Aufgaben.
    """
    status: str = "entwurf"
    by: str = ""
    at: int = 0
    content_hash: str = ""                       # Prüfsumme des freigegebenen Inhalts (approval.content_hash)
    signature: str = ""                          # Base64-PNG der Unterschrift, leer = keine
    signatures: list[ApprovalSigner] = field(default_factory=list)
    extra: dict = field(default_factory=dict)


@dataclass
class HistoryEntry:
    """Eintrag im Änderungsverlauf (Freigabe, Änderung nach Freigabe …)."""
    at: int = 0
    by: str = ""
    action: str = ""
    content_hash: str = ""
    note: str = ""
    snapshot: str = ""                           # gzip+Base64 von {title, summary, tasks}, leer = keiner
    extra: dict = field(default_factory=dict)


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
    imported_at: int = 0                      # Zeitpunkt des Imports (ms, nur bei Importen): Beginn der Löschfrist
    custom_template_id: str | None = None     # eigene Vorlage (templates.py); unbekannt = template
    template_chosen: bool = False             # Vorlage ausdrücklich gewählt (keine automatische Wahl)
    template_auto: bool = False               # Vorlage nach der Texterkennung automatisch gewählt
    language: str = ""                        # Besprechungssprache ("de", "en", "tr" …, "auto"); leer = aus Paket/Einstellungen
    protocol_language: str = ""               # Protokollsprache weiterer Sprachen ("de" oder Originalsprache; "" = wie language)
    spoken_languages: list[str] = field(default_factory=list)   # Sprachwechsel: alle erkannten Sprachen, sonst leer
    highlights: list[float] = field(default_factory=list)   # markierte Stellen (Sekunden ab Beginn)
    notes: list[MeetingNote] = field(default_factory=list)  # Notizen und Fotos (Kontext fürs Protokoll)
    phone_call: bool = False                                 # Telefonat (Lautsprecher/Anrufaufnahme)
    versions: list["MeetingVersion"] = field(default_factory=list)   # weitere Fassungen (versions.py)
    consent: MeetingConsent | None = None    # Einwilligung der Anwesenden, None = keine erfasst
    approval: Approval | None = None         # Freigabe (approval.py), None = nie freigegeben
    history: list[HistoryEntry] = field(default_factory=list)   # Verlauf (Freigaben, Änderungen danach)
    decision_states: list["DecisionState"] = field(default_factory=list)   # Stand der Beschlüsse (beschluesse.py)
    participants: list[str] = field(default_factory=list)  # Namen der Teilnehmenden (vorab/aus dem Kalender, wie Model.kt)
    tags: list[str] = field(default_factory=list)          # Schlagworte/Ordner für die Liste (wie Model.kt)
    consent_noted: bool = False                            # Aufnahme-Hinweis bestätigt: Einwilligungsvermerk
    bot_notice: str = ""                                   # Meeting-Bot: Chat-Hinweis "gesendet"/"fehlt", "" = kein Bot (M3)
    redacted: bool = False                                 # beim Speichern geschwärzt (saveredact.py, wie Model.kt)
    evidence: dict | None = None                           # Belege je Satz (belege.py), None = nicht berechnet
    kind: str = "meeting"                                  # "meeting" oder "note" (Sprachnotiz, notiz.py)
    folder_id: str = ""                                    # Ordner (notiz.py), "" = keiner

    @property
    def is_note(self) -> bool:
        return self.kind == "note"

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


# ---------------------------------------------------------------- Ordnung der Liste (wie MeetingFilter.kt)

_DEFAULT_NAME = re.compile(r"^(Person|Sprecher(in)?|Speaker)\s*\d+$", re.I)
PERIOD_DAYS = {"ALL": 0, "WEEK": 7, "MONTH": 30, "QUARTER": 91, "YEAR": 365}


def people_of(m: Meeting) -> list[str]:
    """Teilnehmende, umbenannte Sprecher („Person 2“ zählt nicht) und Verantwortliche von Aufgaben."""
    out: dict[str, str] = {}
    for n in [*m.participants, *(s.name for s in m.speakers), *(t.owner for t in m.tasks)]:
        n = (n or "").strip()
        if not n or n.lower() == "offen" or _DEFAULT_NAME.match(n):
            continue
        out.setdefault(n.lower(), n)
    return list(out.values())


def clean_tags(raw: list[str]) -> list[str]:
    """Schlagworte säubern: getrennt an Komma/Semikolon/Zeilenumbruch, ohne „#“, ohne Doppelte, höchstens 40 Zeichen."""
    out: dict[str, str] = {}
    for part in re.split(r"[,;\n]", ",".join(raw)):
        t = re.sub(r"\s+", " ", part.strip().lstrip("#").strip())[:40]
        if t:
            out.setdefault(t.lower(), t)
    return list(out.values())


def template_key(m: Meeting) -> str:
    return f"custom:{m.custom_template_id}" if m.custom_template_id else m.template


def matches_filter(m: Meeting, tag: str | None = None, template: str | None = None, person: str | None = None,
                   period: str = "ALL", open_tasks: bool = False, now_ms: int | None = None,
                   folder: str | None = None) -> bool:
    """Filter der Besprechungsliste (alle gesetzten Bedingungen müssen zutreffen)."""
    import time
    if tag and not any(t.lower() == tag.lower() for t in m.tags):
        return False
    if template and template_key(m) != template:
        return False
    if person and not any(p.lower() == person.strip().lower() for p in people_of(m)):
        return False
    days = PERIOD_DAYS.get(period, 0)
    now = now_ms if now_ms is not None else int(time.time() * 1000)
    if days and m.created_at < now - days * 86_400_000:
        return False
    if open_tasks and not any(not t.done for t in m.tasks):
        return False
    if folder is not None and m.folder_id != folder:     # Ordner ("" = ohne Ordner), wie MeetingFilter.kt
        return False
    return True


# ---------------------------------------------------------------- JSON (wie Model.kt)

def meeting_to_json(m: Meeting) -> dict:
    out = _meeting_json(m)
    if m.language:                      # fehlt = Deutsch (wie Model.kt), leer = aus Paket/Einstellungen
        out["language"] = m.language
    if m.protocol_language:             # wie Model.kt: nur, wenn gesetzt
        out["protocolLanguage"] = m.protocol_language
    if m.spoken_languages:
        out["spokenLanguages"] = list(m.spoken_languages)
    if m.versions:                      # fehlt = keine weiteren Fassungen (ältere Dateien bleiben gleich)
        out["versions"] = [version_to_json(v) for v in m.versions]
    # neue Felder nur, wenn gesetzt: ältere Dateien bleiben Byte für Byte gleich
    if m.consent is not None:
        out["consent"] = consent_to_json(m.consent)
    if m.approval is not None:
        out["approval"] = approval_to_json(m.approval)
    if m.history:
        out["history"] = [history_to_json(h) for h in m.history]
    if m.decision_states:               # fehlt = Beschlüsse ohne gesetzten Stand (wie Model.kt)
        out["decisionStates"] = [{"key": d.key, "status": d.status, "due": d.due, "note": d.note,
                                  "changedAt": d.changed_at} for d in m.decision_states]
    if m.participants:
        out["participants"] = list(m.participants)
    if m.tags:
        out["tags"] = list(m.tags)
    if m.consent_noted:
        out["consentNoted"] = True
    if m.bot_notice:
        out["botNotice"] = m.bot_notice
    if m.redacted:
        out["redacted"] = True
    if m.evidence:                      # Belege je Satz (belege.py): neues Feld am Ende, nur wenn vorhanden
        out["belege"] = m.evidence
    if m.kind != "meeting":             # Sprachnotiz und Ordner nur, wenn nicht Standard (wie Model.kt)
        out["kind"] = m.kind
    if m.folder_id:
        out["folderId"] = m.folder_id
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
        **({"importedAt": m.imported_at} if m.imported_at > 0 else {}),
        "customTemplateId": m.custom_template_id,
        "templateChosen": m.template_chosen,
        "templateAuto": m.template_auto,
        "highlights": [float(h) for h in m.highlights],
        "notes": notes_to_json(m.notes),
        "phoneCall": m.phone_call,
        "followUps": [{"taskId": f.task_id, "meetingId": f.meeting_id, "text": f.text,
                       "owner": f.owner, "done": f.done, "ref": f.ref} for f in m.follow_ups],
        "segments": [{"s": g.speaker_id, "a": float(g.start), "b": float(g.end), "t": g.text,
                      **({"e": True} if g.edited else {})} for g in m.segments],
        "speakers": [{"id": p.id, "name": p.name, "profileId": p.profile_id} for p in m.speakers],
        "summary": {
            "overview": s.overview,
            "topics": [{"title": t.title, "points": list(t.points), "refs": list(t.refs),
                        **({"edited": True} if t.edited else {})} for t in s.topics],
            "decisions": list(s.decisions), "openPoints": list(s.open_points),
            "decisionRefs": list(s.decision_refs), "openPointRefs": list(s.open_point_refs),
            # Merker für Handänderungen nur, wenn gesetzt (wie Model.kt)
            **({"overviewEdited": True} if s.overview_edited else {}),
            **({"decisionsEdited": True} if s.decisions_edited else {}),
            **({"openPointsEdited": True} if s.open_points_edited else {}),
        },
        "tasks": [{"text": t.text, "owner": t.owner, "due": t.due, "done": t.done, "id": t.id,
                   "ref": t.ref, "doneNote": t.done_note, **({"edited": True} if t.edited else {}),
                   **({"doneAt": t.done_at} if t.done_at > 0 else {})}
                  for t in m.tasks],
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


_MEETING_ID = re.compile(r"[A-Za-z0-9_-]{1,64}")


def valid_meeting_id(mid) -> bool:
    """Kennung taugt als Ordnername (Buchstaben, Ziffern, - und _; keine Pfadanteile)."""
    return isinstance(mid, str) and _MEETING_ID.fullmatch(mid) is not None


def meeting_from_json(o: dict) -> Meeting:
    sm = o.get("summary") or {}
    mid = str(o["id"])
    if not valid_meeting_id(mid):
        # die Kennung ist der Ordnername: "../.." aus einer fremden Datei schriebe/löschte außerhalb der Ablage
        raise ValueError("Ungültige Kennung der Besprechung")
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
                          str(g.get("t", "")), bool(g.get("e"))) for g in o.get("segments") or []],
        speakers=[Speaker(int(p.get("id", 0)), str(p.get("name", "")), p.get("profileId"))
                  for p in o.get("speakers") or []],
        summary=Summary(
            overview=str(sm.get("overview") or ""),
            topics=[Topic(str(t.get("title") or ""), _strs(t.get("points")), _ints(t.get("refs")),
                          bool(t.get("edited"))) for t in sm.get("topics") or []],
            decisions=_strs(sm.get("decisions")),
            open_points=_strs(sm.get("openPoints")),
            decision_refs=_ints(sm.get("decisionRefs")),
            open_point_refs=_ints(sm.get("openPointRefs")),
            overview_edited=bool(sm.get("overviewEdited")),
            decisions_edited=bool(sm.get("decisionsEdited")),
            open_points_edited=bool(sm.get("openPointsEdited")),
        ),
        tasks=[TaskItem(str(t.get("text") or ""), str(t.get("owner") or "offen"),
                        str(t.get("due") or "offen"), bool(t.get("done")),
                        id=str(t.get("id") or f"{mid}-{i}"), ref=int(t.get("ref", -1)),
                        done_note=t.get("doneNote"), edited=bool(t.get("edited")),
                        done_at=max(0, int(t.get("doneAt") or 0)))
               for i, t in enumerate(o.get("tasks") or [])],
        agenda=_strs(o.get("agenda")),
        sensitive_terms=_strs(o.get("sensitiveTerms")),
        audio_deleted=bool(o.get("audioDeleted")),
        template=template_of(o.get("template")).name,
        location=str(o.get("location") or ""),
        chair=str(o.get("chair") or ""),
        minute_taker=str(o.get("minuteTaker") or ""),
        imported_from=o.get("importedFrom"),
        imported_at=int(o.get("importedAt") or 0),
        custom_template_id=(str(o.get("customTemplateId")).strip() or None) if o.get("customTemplateId") else None,
        template_chosen=bool(o.get("templateChosen")),
        template_auto=bool(o.get("templateAuto")),
        language=str(o.get("language") or ""),
        protocol_language=str(o.get("protocolLanguage") or ""),
        spoken_languages=[str(x) for x in (o.get("spokenLanguages") or []) if x],
        highlights=_floats(o.get("highlights")),
        notes=notes_from_json(o.get("notes")),
        phone_call=bool(o.get("phoneCall")),
        participants=_strs(o.get("participants")),
        tags=[t.strip() for t in _strs(o.get("tags")) if t.strip()],
        consent_noted=bool(o.get("consentNoted")),
        bot_notice=o["botNotice"] if o.get("botNotice") in BOT_NOTICE_VALUES else "",
        redacted=bool(o.get("redacted")),
        evidence=o["belege"] if isinstance(o.get("belege"), dict) else None,
        kind="note" if o.get("kind") == "note" else "meeting",
        folder_id=str(o.get("folderId") or "").strip(),
        follow_ups=[FollowUp(str(f.get("taskId", "")), str(f.get("meetingId", "")),
                             str(f.get("text", "")), str(f.get("owner", "")),
                             bool(f.get("done")), int(f.get("ref", -1)))
                    for f in o.get("followUps") or []],
        versions=[v for v in (version_from_json(x, mid) for x in o.get("versions") or [] if isinstance(x, dict)) if v],
        consent=consent_from_json(o["consent"]) if isinstance(o.get("consent"), dict) else None,
        approval=approval_from_json(o["approval"]) if isinstance(o.get("approval"), dict) else None,
        history=[history_from_json(h) for h in o.get("history") or [] if isinstance(h, dict)],
        decision_states=[DecisionState(str(d.get("key")).strip(), str(d.get("status") or "offen"), str(d.get("due") or ""),
                                       str(d.get("note") or ""), int(d.get("changedAt") or 0))
                         for d in o.get("decisionStates") or [] if isinstance(d, dict) and str(d.get("key") or "").strip()],
    )


# ---------------------------------------------------------------- weitere Fassungen (wie Model.kt)

def _summary_json(s: Summary) -> dict:
    return {
        "overview": s.overview,
        "topics": [{"title": t.title, "points": list(t.points), "refs": list(t.refs)} for t in s.topics],
        "decisions": list(s.decisions), "openPoints": list(s.open_points),
        "decisionRefs": list(s.decision_refs), "openPointRefs": list(s.open_point_refs),
    }


def _summary_from(sm: dict) -> Summary:
    return Summary(
        overview=str(sm.get("overview") or ""),
        topics=[Topic(str(t.get("title") or ""), _strs(t.get("points")), _ints(t.get("refs")))
                for t in sm.get("topics") or [] if isinstance(t, dict)],
        decisions=_strs(sm.get("decisions")), open_points=_strs(sm.get("openPoints")),
        decision_refs=_ints(sm.get("decisionRefs")), open_point_refs=_ints(sm.get("openPointRefs")),
    )


def version_to_json(v: MeetingVersion) -> dict:
    out = {"id": v.id, "kind": v.kind, "role": v.role, "lang": v.lang, "text": v.text,
           "createdAt": v.created_at, "model": v.model}
    if v.summary is not None:
        out["summary"] = _summary_json(v.summary)
    if v.summary is not None or v.tasks:   # Übersetzung bzw. Fristen als Aufgaben (Branchen-Fassungen)
        out["tasks"] = [{"text": t.text, "owner": t.owner, "due": t.due, "done": t.done, "id": t.id,
                         "ref": t.ref, "doneNote": t.done_note} for t in v.tasks]
    return out


def version_from_json(o: dict, mid: str = "") -> MeetingVersion | None:
    kind = str(o.get("kind") or "").strip()
    if not kind:
        return None
    sm = o.get("summary")
    try:
        created = int(o.get("createdAt") or 0)
    except (TypeError, ValueError):
        created = 0
    return MeetingVersion(
        id=str(o.get("id") or f"{mid}-{kind}"), kind=kind, role=str(o.get("role") or ""),
        lang=str(o.get("lang") or "de"), text=str(o.get("text") or ""), created_at=created,
        model=str(o.get("model") or ""),
        summary=_summary_from(sm) if isinstance(sm, dict) else None,
        tasks=[TaskItem(str(t.get("text") or ""), str(t.get("owner") or "offen"), str(t.get("due") or "offen"),
                        bool(t.get("done")), id=str(t.get("id") or f"{mid}-{i}"), ref=int(t.get("ref", -1)),
                        done_note=t.get("doneNote"))
               for i, t in enumerate(o.get("tasks") or []) if isinstance(t, dict)],
    )


# ---------------------------------------------------------------- Einwilligung, Freigabe, Verlauf

def _int(v, default: int = 0) -> int:
    try:
        return int(v)
    except (TypeError, ValueError):
        return default


def _float(v, default: float = 0.0) -> float:
    try:
        return float(v)
    except (TypeError, ValueError):
        return default


def _str(v) -> str:
    return "" if v is None else str(v)


def _rest(o: dict, known: tuple[str, ...]) -> dict:
    return {k: v for k, v in o.items() if k not in known}


_CONSENT_KEYS = ("method", "at", "participants", "text", "audioStart", "audioEnd")
_SIGNER_KEYS = ("by", "at", "signature")
_APPROVAL_KEYS = ("status", "by", "at", "contentHash", "signature", "signatures")
_HISTORY_KEYS = ("at", "by", "action", "contentHash", "note", "snapshot")


def consent_to_json(c: MeetingConsent) -> dict:
    return {"method": c.method, "at": c.at, "participants": list(c.participants), "text": c.text,
            "audioStart": float(c.audio_start), "audioEnd": float(c.audio_end), **c.extra}


def consent_from_json(o: dict) -> MeetingConsent:
    return MeetingConsent(method=_str(o.get("method")) or "abgehakt", at=_int(o.get("at")),
                          participants=_strs(o.get("participants")), text=_str(o.get("text")),
                          audio_start=_float(o.get("audioStart")), audio_end=_float(o.get("audioEnd")),
                          extra=_rest(o, _CONSENT_KEYS))


def approval_to_json(a: Approval) -> dict:
    out = {"status": a.status, "by": a.by, "at": a.at, "contentHash": a.content_hash, "signature": a.signature}
    if a.signatures:
        out["signatures"] = [{"by": x.by, "at": x.at, "signature": x.signature, **x.extra} for x in a.signatures]
    out.update(a.extra)
    return out


def approval_from_json(o: dict) -> Approval:
    return Approval(
        status=o["status"] if o.get("status") in ("freigegeben", "zur_freigabe") else "entwurf",
        by=_str(o.get("by")), at=_int(o.get("at")), content_hash=_str(o.get("contentHash")),
        signature=_str(o.get("signature")),
        signatures=[ApprovalSigner(_str(x.get("by")), _int(x.get("at")), _str(x.get("signature")),
                                   _rest(x, _SIGNER_KEYS))
                    for x in o.get("signatures") or [] if isinstance(x, dict)],
        extra=_rest(o, _APPROVAL_KEYS))


def history_to_json(h: HistoryEntry) -> dict:
    out = {"at": h.at, "by": h.by, "action": h.action, "contentHash": h.content_hash, "note": h.note}
    if h.snapshot:
        out["snapshot"] = h.snapshot
    out.update(h.extra)
    return out


def history_from_json(o: dict) -> HistoryEntry:
    return HistoryEntry(at=_int(o.get("at")), by=_str(o.get("by")), action=_str(o.get("action")),
                        content_hash=_str(o.get("contentHash")), note=_str(o.get("note")),
                        snapshot=_str(o.get("snapshot")), extra=_rest(o, _HISTORY_KEYS))
