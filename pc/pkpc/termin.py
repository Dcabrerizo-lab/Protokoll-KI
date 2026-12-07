"""Nächster Termin aus dem Gespräch („Die nächste Teamsitzung ist am vierzehnten Dezember.“) ins Protokoll, wenn
das Sprachmodell ihn nicht übernommen hat (wie engine/NextMeeting.kt). Nur eindeutige Nennungen mit Datum."""
from __future__ import annotations

import re
from dataclasses import replace

MONATE = ["Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober",
          "November", "Dezember"]
ORDINALE = ["erst", "zweit", "dritt", "viert", "fünft", "sechst", "siebt", "acht", "neunt", "zehnt", "elft", "zwölft",
            "dreizehnt", "vierzehnt", "fünfzehnt", "sechzehnt", "siebzehnt", "achtzehnt", "neunzehnt", "zwanzigst",
            "einundzwanzigst", "zweiundzwanzigst", "dreiundzwanzigst", "vierundzwanzigst", "fünfundzwanzigst",
            "sechsundzwanzigst", "siebenundzwanzigst", "achtundzwanzigst", "neunundzwanzigst", "dreißigst",
            "einunddreißigst"]
_M = "|".join(MONATE)
_O = "|".join(sorted(ORDINALE, key=len, reverse=True))
_ART = r"(?:[Ss]itzung|[Rr]unde|[Bb]esprechung|[Tt]reffen|[Kk]onferenz|[Tt]ermin)"
_NAECHSTE = re.compile(
    rf"(?<![^\W\d_])[Nn]ächste[nrs]?\s+((?:[^\W\d_]+[\s-])?[^\W\d_]*{_ART})(?![^\W\d_])[^.?!]{{0,30}}?"
    rf"(?<![^\W\d_])(?:am|zum|für den|auf den)\s+(?:(?:Montag|Dienstag|Mittwoch|Donnerstag|Freitag|Samstag|Sonntag),?\s+"
    rf"(?:den\s+)?)?(?:(\d{{1,2}})\.\s*({_M})|({_O})(?:en|e)\s+({_M}))(?![^\W\d_])")
_ART_WORT = re.compile(rf"[^\W\d_]*{_ART}$")


def naechster_termin(texts: list[str]) -> tuple[str, int, int] | None:
    """(Bezeichnung, Tag, Monat) der zuletzt genannten nächsten Sitzung/Runde/Besprechung mit Datum, sonst None."""
    found = None
    for t in texts:
        for m in _NAECHSTE.finditer(t):
            day = int(m.group(2)) if m.group(2) else ORDINALE.index(m.group(4).lower()) + 1
            month = MONATE.index(m.group(3) or m.group(5)) + 1
            if not 1 <= day <= 31:
                continue
            w = _ART_WORT.search(m.group(1).split()[-1].split("-")[-1])
            label = (w.group(0) if w else "Sitzung")
            found = (label[:1].upper() + label[1:], day, month)
    return found


def _genannt(text: str, day: int, month: int) -> bool:
    low = text.lower()
    return bool(re.search(rf"(?<!\d)0?{day}\.\s*(?:0?{month}\.|{MONATE[month - 1].lower()})", low)
                or f"{ORDINALE[day - 1]}en {MONATE[month - 1].lower()}" in low)


def ergaenze(summary, texts: list[str]):
    """Summary mit „Nächster Termin: …“ am Ende der Zusammenfassung, wenn das Datum im Protokoll fehlt."""
    t = naechster_termin(texts)
    if not t or summary.is_empty:
        return summary
    label, day, month = t
    alles = " ".join([summary.overview, *summary.decisions, *summary.open_points,
                      *(p for tp in summary.topics for p in [tp.title, *tp.points])])
    if _genannt(alles, day, month):
        return summary
    zeile = f"Nächster Termin: {label} am {day}. {MONATE[month - 1]}."
    return replace(summary, overview=(summary.overview.rstrip() + " " + zeile).strip())
