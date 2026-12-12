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
# „Dann sprechen wir Frau Möller wieder … am einundzwanzigsten Dezember“, „Wir sehen uns am 3. Mai wieder“
# (Folgetermin ohne das Wort „nächste“; Vergleichsmessung 12.12.: Handy verlor den Termin in Besprechung Nr. 3)
_WIEDER = re.compile(
    rf"(?<![^\W\d_])(?:(?:sprechen|sehen|treffen|besprechen|hören)\s+wir\s+(?:[^.?!]{{0,40}}?\s)?(?:uns\s+)?wieder"
    rf"|[Ww]ir\s+(?:sehen|treffen)\s+uns(?:\s+wieder)?)(?![^\W\d_])[^.?!]{{0,30}}?"
    rf"(?<![^\W\d_])(?:am|zum)\s+(?:(?:Montag|Dienstag|Mittwoch|Donnerstag|Freitag|Samstag|Sonntag),?\s+"
    rf"(?:den\s+)?)?(?:(\d{{1,2}})\.\s*({_M})|({_O})(?:en|e)\s+({_M}))(?![^\W\d_])")


_WOCHENTAGE = ("montag", "dienstag", "mittwoch", "donnerstag", "freitag", "samstag", "sonntag")
_ANLASS = re.compile(r"(?<![^\W\d_])(?:zur|zum|zu\s+unserer|zu\s+unserem)\s+([^\W\d_]+)", re.I)
_SATZENDE = re.compile(r"(?<!\d)[.?!](?=\s|$)")         # nicht der Punkt in „24. Dezember“
_TREFFEN_WORT = re.compile(r"(?:sitzung|runde|besprechung|treffen|konferenz|termin|gespräch|übergabe|versammlung|visite|jour|team|austausch|abstimmung|kreis|ausschuss|gremium|plenum)$")
_WIEDER_WORT = re.compile(r"(?<![^\W\d_])wieder(?![^\W\d_])", re.I)


def anderer_anlass(text: str, pos: int) -> bool:
    """„Wir treffen uns am 24. Dezember zur Weihnachtsfeier“: ein anderer Anlass als die Besprechung (P2026-12-42).
    Mit „wieder“ ist es immer der Folgetermin."""
    ends = [m.end() for m in _SATZENDE.finditer(text)]
    a = max([i for i in ends if i <= pos] or [0])
    e = min([i for i in ends if i > pos] or [len(text)])
    satz = text[a:e]
    if _WIEDER_WORT.search(satz):
        return False
    for m in _ANLASS.finditer(satz):
        w = m.group(1).lower()
        if (_TREFFEN_WORT.search(w) or w in _WOCHENTAGE or w.startswith("nächst")
                or any(w.startswith(o) for o in ORDINALE)):
            continue
        return True
    return False


def naechster_termin(texts: list[str]) -> tuple[str, int, int] | None:
    """(Bezeichnung, Tag, Monat) der zuletzt genannten nächsten Sitzung/Runde/Besprechung mit Datum, sonst None."""
    found = None
    for t in texts:
        treffer = [(m.start(), m, True) for m in _NAECHSTE.finditer(t)] + \
                  [(m.start(), m, False) for m in _WIEDER.finditer(t)]
        for _, m, naechste in sorted(treffer, key=lambda x: x[0]):
            if not naechste and anderer_anlass(t, m.start()):
                continue
            g = (lambda i: m.group(i + 1)) if naechste else m.group
            day = int(g(1)) if g(1) else ORDINALE.index(g(3).lower()) + 1
            month = MONATE.index(g(2) or g(4)) + 1
            if not 1 <= day <= 31:
                continue
            w = _ART_WORT.search(m.group(1).split()[-1].split("-")[-1]) if naechste else None
            label = (w.group(0) if w else "Sitzung") if naechste else "Besprechung"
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
