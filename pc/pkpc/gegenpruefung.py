"""Gegenprüfung (nur Hausserver): ein zweiter Durchgang prüft Aufgaben und Beschlüsse gegen das Transkript.

Auf dem Handy fehlt dafür die Rechenzeit; auf dem Server kostet es Sekunden. Der Durchgang ist
vorsichtig: Ein Punkt fliegt nur raus, wenn das Modell ihn ausdrücklich als nicht belegt einstuft.
Zuständige und Fristen werden nur übernommen, wenn sie wörtlich im Transkript vorkommen, damit die
Prüfung keine neuen Fehler erfindet. Schlägt der Durchgang fehl, bleibt das Protokoll unverändert.
"""
from __future__ import annotations

import logging

from .generator import _json_object
from .model import Meeting

log = logging.getLogger("pkpc.gegenpruefung")

SYSTEM = ("Du prüfst ein Besprechungsprotokoll streng gegen das Transkript. Du antwortest nur mit JSON. "
          "Erfinde nichts. Wenn du unsicher bist, gilt der Punkt als belegt.")

PROMPT = """Transkript (Zeilennummer, Sprecher: Text):
%s

Aus dem Transkript wurden diese Aufgaben ermittelt:
%s

Und diese Beschlüsse:
%s

Prüfe jeden Punkt:
- "belegt": false nur, wenn das Transkript den Punkt eindeutig nicht hergibt (erfunden, verwechselt oder nur eine Idee ohne Zusage/Beschluss).
- "verantwortlich": Name der Person, die die Aufgabe laut Transkript übernimmt, sonst "".
- "frist": Frist wörtlich wie im Transkript, sonst "".

Antworte genau so:
{"aufgaben": [{"nr": 1, "belegt": true, "verantwortlich": "", "frist": ""}], "beschluesse": [{"nr": 1, "belegt": true}]}"""


def transcript_lines(m: Meeting, limit_chars: int) -> str:
    lines = [f"{i + 1}. {m.speaker_name(g.speaker_id)}: {g.text}" for i, g in enumerate(m.segments)]
    text = "\n".join(lines)
    return text if len(text) <= limit_chars else text[:limit_chars]


def _in_transcript(value: str, transcript: str) -> bool:
    v = value.strip().lower()
    return len(v) >= 3 and v in transcript.lower()


def verify(m: Meeting, llm, max_chars: int = 90_000) -> tuple[Meeting, dict]:
    """Gibt (geprüfte Besprechung, Statistik) zurück."""
    stats = {"aufgaben": len(m.tasks), "beschluesse": len(m.summary.decisions), "entfernt": 0, "ergaenzt": 0}
    if not m.segments or (not m.tasks and not m.summary.decisions):
        return m, stats
    transcript = transcript_lines(m, max_chars)
    tasks = "\n".join(f"{i + 1}. {t.text} (verantwortlich: {t.owner}, Frist: {t.due})"
                      for i, t in enumerate(m.tasks)) or "(keine)"
    decisions = "\n".join(f"{i + 1}. {d}" for i, d in enumerate(m.summary.decisions)) or "(keine)"
    raw = llm.complete(SYSTEM, PROMPT % (transcript, tasks, decisions), 1200, 0.0, None, None)
    try:
        data = _json_object(raw)
    except Exception:  # noqa: BLE001
        log.info("Gegenprüfung: Antwort nicht lesbar, Protokoll bleibt unverändert")
        return m, stats
    verdict_t = {int(x.get("nr", 0)): x for x in data.get("aufgaben") or [] if isinstance(x, dict)}
    verdict_d = {int(x.get("nr", 0)): x for x in data.get("beschluesse") or [] if isinstance(x, dict)}

    new_tasks = []
    for i, t in enumerate(m.tasks, start=1):
        v = verdict_t.get(i, {})
        if v.get("belegt") is False and not t.done:
            stats["entfernt"] += 1
            continue
        owner, due = t.owner, t.due
        vo, vd = str(v.get("verantwortlich") or ""), str(v.get("frist") or "")
        if owner in ("", "offen") and _in_transcript(vo, transcript):
            owner = vo.strip()
            stats["ergaenzt"] += 1
        if due in ("", "offen") and _in_transcript(vd, transcript):
            due = vd.strip()
            stats["ergaenzt"] += 1
        new_tasks.append(type(t)(**{**t.__dict__, "owner": owner, "due": due}))

    keep = [i for i in range(len(m.summary.decisions)) if verdict_d.get(i + 1, {}).get("belegt") is not False]
    stats["entfernt"] += len(m.summary.decisions) - len(keep)
    s = m.summary
    refs = s.decision_refs
    summary = type(s)(**{**s.__dict__, "decisions": [s.decisions[i] for i in keep],
                         "decision_refs": [refs[i] for i in keep if i < len(refs)] if refs else refs})
    return m.copy(tasks=new_tasks, summary=summary), stats

