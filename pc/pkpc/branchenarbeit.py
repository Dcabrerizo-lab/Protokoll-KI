"""Branchen-Werkzeuge ohne Sprachmodell (wie engine/Branchenarbeit.kt der App, wortgleich).

- Welche weiteren Fassungen je Branche angeboten werden ([kinds_for]).
- Fristen aus dem Gespräch (Mitbestimmung nach BetrVG, MVG-EKD, MAVO; Rechtsbehelfs- und Prozessfristen)
  mit Fristberechnung nach §§ 187, 188 BGB und bundesweiten Feiertagen ([fristen]).
- Risikohinweise aus Pflege-Übergaben (Sturz, Haut, Ernährung …) mit Fundstelle ([risikohinweise]).
- ICD-10-Kategorien zu im Gespräch genannten Diagnosen, nur als Vorschlag ([icd_vorschlaege]).
- Beschlussfähigkeit und Mehrheiten im Verein ([beschlusspruefung]).

Alles regelbasiert und nachprüfbar: jeder Eintrag nennt die Stelle im Gespräch. Kein Ersatz für fachliche,
ärztliche oder rechtliche Prüfung; das steht in jedem Text. Prüfung der Gleichheit mit der App:
app/src/test/resources/branchen_paritaet.json (pc/tools/make_branchen_golden.py).
"""
from __future__ import annotations

import calendar
import math
import re
from dataclasses import dataclass
from datetime import date, datetime, timedelta

from . import beschluesse
from .model import Meeting, TaskItem

# ------------------------------------------------------------------ Arten je Branche

RULE_KINDS = ("fristen", "risikohinweise", "icd_vorschlaege", "beschlusspruefung")
LLM_KINDS = ("sis", "teilhabeplan", "verlaufsbericht", "stellungnahme", "patientenbrief", "mandantenmemo", "anhoerung",
             "bescheid_bausteine", "mitgliederinfo", "fortbildungsnachweis")
ALL_KINDS = LLM_KINDS + RULE_KINDS

LAWS = ("BetrVG", "MVG-EKD", "MAVO")


def kinds_for(branche: str, subareas: list[str] | tuple[str, ...] = ()) -> list[str]:
    """Branchen-Fassungen in der Reihenfolge der Auswahl (ohne die allgemeinen Fassungen)."""
    subs = set(subareas)
    if branche == "MEDIZIN":
        out = ["patientenbrief", "icd_vorschlaege"]
    elif branche == "PFLEGE":
        out = ["sis", "uebergabe_bericht", "risikohinweise"]
    elif branche == "SOZIAL":
        out = []
        if not subs or "JUGENDHILFE" in subs:
            out.append("hilfeplan")
        if not subs or subs - {"JUGENDHILFE"}:
            out.append("teilhabeplan")
        out.append("verlaufsbericht")
    elif branche == "RECHT":
        out = ["mandantenmemo", "fristen"]
    elif branche == "VERWALTUNG":
        out = ["anhoerung", "bescheid_bausteine", "fristen"]
    elif branche == "MITBESTIMMUNG":
        out = ["fristen", "stellungnahme"]
    elif branche == "VEREIN":
        out = ["beschlusspruefung", "mitgliederinfo"]
    else:
        out = []
    return out + ["fortbildungsnachweis"]


# ------------------------------------------------------------------ Datum und Fristberechnung

_WD = ["Mo", "Di", "Mi", "Do", "Fr", "Sa", "So"]


def fmt(d: date) -> str:
    """„Fr, 04.12.2026“ (lesbar für Erinnerungen und Kalender, siehe data/DueTasks.kt)."""
    return f"{_WD[d.weekday()]}, {d.day:02d}.{d.month:02d}.{d.year}"


def easter(year: int) -> date:
    """Ostersonntag (gregorianisch, Meeus/Jones/Butcher)."""
    a, b, c = year % 19, year // 100, year % 100
    d, e = b // 4, b % 4
    f = (b + 8) // 25
    g = (b - f + 1) // 3
    h = (19 * a + b - d - g + 15) % 30
    i, k = c // 4, c % 4
    l_ = (32 + 2 * e + 2 * i - h - k) % 7
    m = (a + 11 * h + 22 * l_) // 451
    month = (h + l_ - 7 * m + 114) // 31
    day = (h + l_ - 7 * m + 114) % 31 + 1
    return date(year, month, day)


def holidays(year: int) -> dict[date, str]:
    """Bundesweite gesetzliche Feiertage (Landesfeiertage sind nicht enthalten)."""
    e = easter(year)
    return {
        date(year, 1, 1): "Neujahr", e - timedelta(days=2): "Karfreitag", e + timedelta(days=1): "Ostermontag",
        date(year, 5, 1): "Tag der Arbeit", e + timedelta(days=39): "Christi Himmelfahrt",
        e + timedelta(days=50): "Pfingstmontag", date(year, 10, 3): "Tag der Deutschen Einheit",
        date(year, 12, 25): "1. Weihnachtstag", date(year, 12, 26): "2. Weihnachtstag",
    }


def is_workday(d: date) -> bool:
    return d.weekday() < 5 and d not in holidays(d.year)


def add_period(start: date, n: int, unit: str) -> date:
    """Fristende nach §§ 187 Abs. 1, 188 BGB: der Ereignistag zählt nicht mit.
    unit: "tage", "wochen" (gleicher Wochentag) oder "monate" (gleiche Zahl, sonst Monatsletzter)."""
    if unit == "tage":
        return start + timedelta(days=n)
    if unit == "wochen":
        return start + timedelta(days=7 * n)
    mo = start.month - 1 + n
    y, mo = start.year + mo // 12, mo % 12 + 1
    return date(y, mo, min(start.day, calendar.monthrange(y, mo)[1]))


def next_workday(d: date) -> date:
    while not is_workday(d):
        d += timedelta(days=1)
    return d


def prev_workday(d: date) -> date:
    while not is_workday(d):
        d -= timedelta(days=1)
    return d


def _free_name(d: date) -> str:
    return holidays(d.year).get(d) or ("Samstag" if d.weekday() == 5 else "Sonntag")


# ------------------------------------------------------------------ Fristen-Regeln

@dataclass(frozen=True)
class FristRegel:
    id: str
    law: str            # BetrVG, MVG-EKD, MAVO oder "" (Verfahrensrecht, gilt für Recht und Behörde)
    title: str
    basis: str
    n: int
    unit: str           # tage, wochen, monate
    start: str          # „ab Unterrichtung“ …
    note: str
    pattern: str        # Suchmuster (klein geschrieben, Wortgrenzen über [a-zäöüß])
    exclude: str = ""   # Satz passt nicht, wenn dieses Muster vorkommt
    shift: bool = True  # § 193 BGB / § 222 Abs. 2 ZPO: Fristende am Wochenende/Feiertag → nächster Werktag


_B = "(?<![a-zäöüß])"
_E = "(?![a-zäöüß])"
_PERSONELL = _B + "(?:einstellung|einstellen|eingestellt|neueinstellung|eingruppierung|eingruppiert|umgruppierung|" \
                  "höhergruppierung|herabgruppierung|versetzung|versetzt|versetzen)"
_KUENDIGUNG = "kündigung|kündigen|gekündigt"
_AUSSER = "außerordentlich|ausserordentlich|fristlos"
_IN_PROBEZEIT = "(?:in|während|innerhalb) der probezeit"
# Vorgang erledigt oder nicht anstehend („steht nicht an“, „ist erledigt“): kein Fristlauf
_DONE = re.compile(r"(?<![a-zäöüß])(?:nicht|nichts) (?:an|vor)(?![a-zäöüß])|erledigt|entfällt|entfallen|zurückgenommen|hinfällig")

REGELN: tuple[FristRegel, ...] = (
    # ---- Betriebsverfassungsgesetz
    FristRegel("betrvg_99", "BetrVG", "Zustimmung verweigern (Einstellung, Eingruppierung, Umgruppierung, Versetzung)",
               "§ 99 Abs. 3 BetrVG", 1, "wochen", "ab Unterrichtung durch den Arbeitgeber",
               "Verweigerung schriftlich mit Gründen; ohne fristgerechte Verweigerung gilt die Zustimmung als erteilt.",
               _PERSONELL, shift=False),
    FristRegel("betrvg_102", "BetrVG", "Bedenken gegen eine ordentliche Kündigung", "§ 102 Abs. 2 Satz 1 BetrVG", 1, "wochen",
               "ab Anhörung durch den Arbeitgeber",
               "Bedenken schriftlich mit Gründen; ohne Äußerung gilt die Zustimmung als erteilt. Widerspruch nach § 102 Abs. 3 "
               "in derselben Frist.", _B + "(?:" + _KUENDIGUNG + ")", exclude=_AUSSER, shift=False),
    FristRegel("betrvg_102a", "BetrVG", "Bedenken gegen eine außerordentliche Kündigung", "§ 102 Abs. 2 Satz 3 BetrVG", 3,
               "tage", "ab Anhörung durch den Arbeitgeber", "unverzüglich, spätestens innerhalb von drei Tagen, schriftlich.",
               "(?:" + _AUSSER + ")[a-zäöüß]*(?:\\s+[a-zäöüß-]+){0,3}?\\s*(?:" + _KUENDIGUNG + ")|"
               "(?:" + _KUENDIGUNG + ")(?:\\s+[a-zäöüß-]+){0,3}?\\s*(?:" + _AUSSER + ")", shift=False),
    # ---- Mitarbeitervertretungsgesetz der EKD (Neufassung 2024, Stand 12/2025)
    FristRegel("mvg_42", "MVG-EKD", "Zustimmung verweigern oder Erörterung beantragen (Einstellung, Eingruppierung, "
               "ordentliche Kündigung nach der Probezeit)", "§ 41 Abs. 3 i. V. m. § 38 Abs. 3 MVG-EKD", 2, "wochen",
               "ab Antrag der Dienststellenleitung",
               "schriftlich; sonst gilt die Maßnahme als gebilligt. In dringenden Fällen kann die Dienststellenleitung auf "
               "drei Arbeitstage abkürzen, auf Antrag verlängern. Abkürzung prüfen.",
               _B + "(?:einstellung|einstellen|eingestellt|neueinstellung|eingruppierung|eingruppiert|" + _KUENDIGUNG + ")",
               exclude=_AUSSER + "|" + _IN_PROBEZEIT, shift=False),
    FristRegel("mvg_46", "MVG-EKD", "Erörterung verlangen (Mitberatung: außerordentliche Kündigung, Kündigung in der "
               "Probezeit, Versetzung oder Abordnung über drei Monate)", "§ 45 Abs. 1 i. V. m. § 46 MVG-EKD", 2, "wochen",
               "ab Bekanntgabe der beabsichtigten Maßnahme",
               "sonst gilt die Maßnahme als gebilligt. Bei außerordentlicher Kündigung kann die Dienststellenleitung auf "
               "drei Arbeitstage verkürzen. Verkürzung prüfen.",
               "(?:" + _AUSSER + ")|" + _IN_PROBEZEIT + "|" + _B + "(?:versetzung|versetzt|versetzen|abordnung|abgeordnet)",
               shift=False),
    # ---- Mitarbeitervertretungsordnung (katholisch)
    FristRegel("mavo_33", "MAVO", "Einwendungen erheben (Einstellung, Eingruppierung, Versetzung)", "§ 33 Abs. 2 MAVO", 1,
               "wochen", "ab Eingang des Antrags bei der MAV",
               "sonst gilt die Zustimmung als erteilt. Auf Antrag Verlängerung um eine Woche; in dringenden Fällen Verkürzung "
               "auf drei Tage, bei Einstellungen bis auf 24 Stunden möglich. Verkürzung prüfen.", _PERSONELL, shift=False),
    FristRegel("mavo_30", "MAVO", "Einwendungen gegen eine ordentliche Kündigung", "§ 30 Abs. 2 MAVO", 1, "wochen",
               "ab Mitteilung der Kündigungsabsicht", "schriftlich mit Gründen; sonst gilt die Kündigung als nicht beanstandet.",
               _B + "(?:" + _KUENDIGUNG + ")", exclude=_AUSSER, shift=False),
    FristRegel("mavo_31", "MAVO", "Einwendungen gegen eine außerordentliche Kündigung", "§ 31 Abs. 2 MAVO", 3, "tage",
               "ab Mitteilung der Kündigungsabsicht", "schriftlich; der Dienstgeber kann auf 48 Stunden verkürzen.",
               "(?:" + _AUSSER + ")[a-zäöüß]*(?:\\s+[a-zäöüß-]+){0,3}?\\s*(?:" + _KUENDIGUNG + ")|"
               "(?:" + _KUENDIGUNG + ")(?:\\s+[a-zäöüß-]+){0,3}?\\s*(?:" + _AUSSER + ")", shift=False),
    # ---- Verfahrensrecht (Recht und Behörde)
    FristRegel("kschg_4", "", "Kündigungsschutzklage erheben", "§ 4 KSchG", 3, "wochen", "ab Zugang der Kündigung",
               "danach gilt die Kündigung als wirksam (§ 7 KSchG).", "kündigungsschutz|kündigungsschutzklage"),
    FristRegel("widerspruch", "", "Widerspruch gegen einen Bescheid einlegen", "§ 70 VwGO, § 84 SGG", 1, "monate",
               "ab Bekanntgabe des Bescheids",
               "mit Rechtsbehelfsbelehrung; ohne oder bei falscher Belehrung ein Jahr (§ 58 VwGO, § 66 SGG).",
               _B + "widerspruch" + _E + "|widerspruchsfrist|widerspruch einlegen|widerspruch gegen",
               exclude="mahnbescheid|widerspruchsbescheid"),
    FristRegel("klage_bescheid", "", "Klage gegen den Widerspruchsbescheid erheben", "§ 74 VwGO, § 87 SGG", 1, "monate",
               "ab Zustellung des Widerspruchsbescheids", "ohne oder bei falscher Belehrung ein Jahr (§ 58 VwGO, § 66 SGG).",
               "widerspruchsbescheid"),
    FristRegel("einspruch_steuer", "", "Einspruch gegen den Steuerbescheid", "§ 355 AO", 1, "monate",
               "ab Bekanntgabe (Zugangsvermutung § 122 AO beachten)", "", "steuerbescheid|einspruch beim finanzamt"),
    FristRegel("berufung", "", "Berufung einlegen", "§ 517 ZPO", 1, "monate", "ab Zustellung des vollständigen Urteils",
               "Begründung binnen zwei Monaten ab Zustellung (§ 520 Abs. 2 ZPO). Andere Verfahrensordnungen abweichend prüfen.",
               _B + "berufung"),
    FristRegel("berufung_begruendung", "", "Berufung begründen", "§ 520 Abs. 2 ZPO", 2, "monate",
               "ab Zustellung des vollständigen Urteils", "auf Antrag verlängerbar.", _B + "berufung"),
    FristRegel("revision", "", "Revision einlegen", "§ 548 ZPO", 1, "monate", "ab Zustellung des vollständigen Urteils",
               "Andere Verfahrensordnungen abweichend prüfen.", _B + "revision" + _E),
    FristRegel("versaeumnisurteil", "", "Einspruch gegen das Versäumnisurteil", "§ 339 ZPO", 2, "wochen", "ab Zustellung",
               "Notfrist.", "versäumnisurteil"),
    FristRegel("vollstreckungsbescheid", "", "Einspruch gegen den Vollstreckungsbescheid", "§ 700 Abs. 1, § 339 ZPO", 2,
               "wochen", "ab Zustellung", "Notfrist.", "vollstreckungsbescheid"),
    FristRegel("mahnbescheid", "", "Widerspruch gegen den Mahnbescheid", "§ 692 Abs. 1 Nr. 3, § 694 ZPO", 2, "wochen",
               "ab Zustellung", "danach möglich, solange kein Vollstreckungsbescheid verfügt ist.", "mahnbescheid"),
    FristRegel("strafbefehl", "", "Einspruch gegen den Strafbefehl", "§ 410 Abs. 1 StPO", 2, "wochen", "ab Zustellung", "",
               "strafbefehl"),
    FristRegel("bussgeld", "", "Einspruch gegen den Bußgeldbescheid", "§ 67 Abs. 1 OWiG", 2, "wochen", "ab Zustellung", "",
               "bußgeldbescheid|bussgeldbescheid"),
    FristRegel("sofortige_beschwerde", "", "Sofortige Beschwerde einlegen", "§ 569 Abs. 1 ZPO", 2, "wochen",
               "ab Zustellung der Entscheidung", "Notfrist.", "sofortige beschwerde"),
)

_LAW_HINTS = (
    ("MAVO", "(?<![a-zäöüß])(?:mavo|dienstgeber|caritas|bistum|diözese)(?![a-zäöüß])"),
    ("MVG-EKD", "(?<![a-zäöüß])(?:mvg|mvg-ekd|dienststellenleitung|diakonie|landeskirche)(?![a-zäöüß])"),
    ("BetrVG", "(?<![a-zäöüß])(?:betriebsrat|betrvg|arbeitgeber)(?![a-zäöüß])"),
)


def detect_law(m: Meeting) -> str:
    """Rechtsgrundlage der Mitbestimmung aus dem Gespräch; "" = nicht erkennbar."""
    text = "\n".join(s.text for s in m.segments).lower()
    best, score = "", 0
    for law, pat in _LAW_HINTS:
        n = len(re.findall(pat, text))
        if n > score:
            best, score = law, n
    return best


def normalize_law(role: str) -> str:
    r = role.strip().lower().replace(" ", "")
    for law in LAWS:
        if r == law.lower() or r == law.lower().replace("-", ""):
            return law
    return ""


@dataclass
class Frist:
    regel: FristRegel
    ref: int                # Index des Segments, -1 = keiner
    quote: str
    start: date
    end: date               # gesetzliches Fristende
    safe: date              # spätester sicherer Tag (Erinnerung)
    shifted: str            # Hinweis auf Wochenende/Feiertag, "" = keiner


def compute(regel: FristRegel, start: date) -> tuple[date, date, str]:
    """(gesetzliches Fristende, sicherer Tag, Hinweis)."""
    end = add_period(start, regel.n, regel.unit)
    if is_workday(end):
        return end, end, ""
    free = _free_name(end)
    if regel.shift:
        nxt = next_workday(end)
        return nxt, nxt, f"{fmt(end)} ist {free}: Fristende verschiebt sich auf den nächsten Werktag."
    prev = prev_workday(end)
    return end, prev, f"Fristende fällt auf {free}; vorsorglich bis {fmt(prev)} abgeben."


_SENT = re.compile(r"(?<=[.!?])\s+")


def _clock(sec: float) -> str:
    s = max(0, int(sec))
    h, mi, x = s // 3600, s % 3600 // 60, s % 60
    return f"{h}:{mi:02d}:{x:02d}" if h > 0 else f"{mi:02d}:{x:02d}"


def _sentences(m: Meeting):
    """(Segment-Index, Satz, Satz klein) für alle Sätze des Transkripts."""
    for i, s in enumerate(m.segments):
        for p in _SENT.split(s.text.strip()):
            if p.strip():
                yield i, p.strip(), p.strip().lower()


def rules_for(branche: str, law: str) -> list[FristRegel]:
    if branche == "MITBESTIMMUNG":
        return [r for r in REGELN if r.law == (law or "BetrVG")]
    return [r for r in REGELN if r.law == ""]


def meeting_date(m: Meeting) -> date:
    return datetime.fromtimestamp(m.created_at / 1000).date()


def fristen(m: Meeting, branche: str, role: str = "", start: date | None = None) -> tuple[list[Frist], str, bool]:
    """Fristen aus dem Gespräch: (Fristen, Rechtsgrundlage, Rechtsgrundlage erkannt)."""
    law, known = "", True
    if branche == "MITBESTIMMUNG":
        law = normalize_law(role) or detect_law(m)
        known = bool(law)
        law = law or "BetrVG"
    begin = start or meeting_date(m)
    out: list[Frist] = []
    for regel in rules_for(branche, law):
        pat = re.compile(regel.pattern)
        exc = re.compile(regel.exclude) if regel.exclude else None
        for i, sent, low in _sentences(m):
            mt = pat.search(low)
            if mt and not (exc and exc.search(low)) and not _negated(low, mt.start()) and not _DONE.search(low):
                end, safe, note = compute(regel, begin)
                out.append(Frist(regel, i, sent, begin, end, safe, note))
                break
    return out, law, known


def _unit_text(n: int, unit: str) -> str:
    if unit == "tage":
        return "1 Tag" if n == 1 else f"{n} Tage"
    if unit == "wochen":
        return "1 Woche" if n == 1 else f"{n} Wochen"
    return "1 Monat" if n == 1 else f"{n} Monate"


FRISTEN_NOTE = ("Hinweis: Fristen ohne Gewähr und keine Rechtsberatung. Berechnet nach §§ 187, 188 BGB mit bundesweiten "
                "Feiertagen; Landesfeiertage, abweichende Zustellung und Verkürzungen bitte prüfen.")


def fristen_text(m: Meeting, branche: str, role: str = "", start: date | None = None) -> tuple[str, list[TaskItem]]:
    fs, law, known = fristen(m, branche, role, start)
    begin = start or meeting_date(m)
    head = f"Fristen aus der Besprechung „{m.title}“"
    if branche == "MITBESTIMMUNG":
        head += f" (Rechtsgrundlage: {law})"
    lines = [head, f"Berechnet ab {fmt(begin)} als Tag des Eingangs bzw. der Zustellung. Bitte das tatsächliche Datum prüfen."]
    if branche == "MITBESTIMMUNG" and not known:
        lines.append("Rechtsgrundlage nicht erkannt: BetrVG angenommen. Für MVG-EKD oder MAVO bitte neu erstellen.")
    tasks: list[TaskItem] = []
    if not fs:
        lines += ["", "In dieser Besprechung wurde kein fristgebundener Vorgang erkannt."]
    for f in fs:
        r = f.regel
        lines += ["", f"## {r.title}", f"- Rechtsgrundlage: {r.basis}", f"- Frist: {_unit_text(r.n, r.unit)} {r.start}",
                  f"- Fristende: {fmt(f.end)}"]
        if f.shifted:
            lines.append(f"- {f.shifted}")
        if r.note:
            lines.append(f"- Hinweis: {r.note}")
        if f.ref >= 0:
            lines.append(f"- Anlass im Gespräch: „{f.quote}“ ({_clock(m.segments[f.ref].start)})")
        tasks.append(TaskItem(f"Frist {r.basis}: {r.title} (Fristende {fmt(f.end)})", "offen", fmt(f.safe),
                              id=f"frist-{r.id}-{m.id}", ref=f.ref, edited=True))
        if branche != "MITBESTIMMUNG":
            pre = f.safe - timedelta(days=7)
            if pre > begin:
                tasks.append(TaskItem(f"Vorfrist {r.basis}: {r.title} (Fristende {fmt(f.end)})", "offen", fmt(prev_workday(pre)),
                                      id=f"vorfrist-{r.id}-{m.id}", ref=f.ref, edited=True))
    lines += ["", FRISTEN_NOTE]
    return "\n".join(lines), tasks


# ------------------------------------------------------------------ Pflege: Risikohinweise

@dataclass(frozen=True)
class Risiko:
    id: str
    label: str
    pattern: str
    hint: str


RISIKEN: tuple[Risiko, ...] = (
    Risiko("sturz", "Sturz", "gestürzt|stürzt|(?<![a-zäöüß])sturz(?![a-zäöüß])|sturzereignis|hingefallen|umgefallen|"
           "aus dem bett gefallen|ausgerutscht|gestolpert",
           "Sturzrisiko einschätzen, Sturzereignisprotokoll prüfen (Expertenstandard Sturzprophylaxe)."),
    Risiko("haut", "Haut und Dekubitus", "dekubitus|druckstelle|druckgeschwür|gerötet|rötung|wunde|wundgelegen|"
           "offene stelle|hautdefekt|hautriss",
           "Haut beurteilen, Dekubitusrisiko einschätzen, Wunddokumentation prüfen (Expertenstandard Dekubitusprophylaxe)."),
    Risiko("ernaehrung", "Ernährung und Flüssigkeit", "trinkt wenig|trinkt zu wenig|trinkt kaum|trinkt nicht genug|"
           "wenig getrunken|nur \\d+ ?ml|exsikk|dehydr|gewichtsverlust|gewichtsabnahme|abgenommen|isst wenig|isst kaum|"
           "isst nichts|kaum gegessen|nichts gegessen|wenig gegessen|appetitlos|schluckbeschwerden|verschluckt",
           "Ess- und Trinkmenge beobachten, Gewicht kontrollieren (Expertenstandard Ernährungsmanagement)."),
    Risiko("schmerz", "Schmerz", "schmerz",
           "Schmerz einschätzen und dokumentieren (Expertenstandard Schmerzmanagement)."),
    Risiko("kognition", "Verhalten und Orientierung", "verwirrt|desorientiert|unruhig|weglauf|hinlauf|aggressiv|delir",
           "Veränderung beobachten und dokumentieren; bei plötzlicher Verwirrtheit ärztlich abklären lassen."),
    Risiko("kontinenz", "Kontinenz", "inkontinen|eingenässt|eingekotet|harnverhalt",
           "Kontinenz einschätzen (Expertenstandard Kontinenzförderung)."),
    Risiko("medikation", "Medikation", "(?:tablette|tabletten|medikament|medikamente|medikation)[a-zäöüß]*(?: [a-zäöüß]+){0,4} "
           "(?:verweigert|nicht genommen|vergessen|ausgespuckt)|verweigert (?:die |ihre |seine )?(?:tablette|medikament)",
           "Einnahme dokumentieren und ärztlich informieren."),
    Risiko("vital", "Vitalzeichen", "fieber|unterzucker|überzucker|hypoglyk|blutzucker(?: [a-zäöüß]+){0,2} (?:zu )?(?:hoch|niedrig)|"
           "blutdruck(?: [a-zäöüß]+){0,2} (?:zu )?(?:hoch|niedrig)|atemnot|luftnot|kurzatmig",
           "Vitalzeichen kontrollieren, bei Auffälligkeit ärztlich informieren."),
)

_NEG = re.compile(r"(?<![a-zäöüß])(?:kein|keine|keinen|keinem|nicht|nie|ohne)(?![a-zäöüß])")
_PERSON = re.compile(r"(?<![A-Za-zÄÖÜäöüß])(?:Frau|Herrn?)\s+(?:Dr\.\s+)?([A-ZÄÖÜ][a-zäöüß]+(?:-[A-ZÄÖÜ][a-zäöüß]+)?)")


_NEG_AFTER = re.compile(r"nicht (?:vor|bestätigt|gesichert)|ausgeschlossen|unauffällig")


def _negated(low: str, start: int) -> bool:
    """Verneinung kurz vor der Fundstelle („nicht gestürzt“, „keine Rötung“) oder danach im selben Satzteil
    („Depression liegt nicht vor“, „Sturz ausgeschlossen“)."""
    if _NEG.search(low[max(0, start - 25):start]):
        return True
    clause = re.split(r"[,;:]| aber | jedoch ", low[start:], maxsplit=1)[0]
    return _NEG_AFTER.search(clause) is not None


def _person_key(name: str, title: str) -> str:
    return ("Frau " if title.startswith("Frau") else "Herr ") + name


def risikohinweise(m: Meeting) -> list[tuple[str, Risiko, int, str]]:
    """(Person oder "", Risiko, Segment, Satz) in Reihenfolge des Gesprächs, je Person und Risiko einmal."""
    out: list[tuple[str, Risiko, int, str]] = []
    seen: set[tuple[str, str]] = set()
    current = ""
    for i, sent, low in _sentences(m):
        names = [_person_key(mt.group(1), mt.group(0)) for mt in _PERSON.finditer(sent)]
        if names:
            current = names[0]
        for r in RISIKEN:
            mt = re.search(r.pattern, low)
            if not mt or _negated(low, mt.start()):
                continue
            key = (current, r.id)
            if key in seen:
                continue
            seen.add(key)
            out.append((current, r, i, sent))
    return out


RISIKO_NOTE = ("Hinweise aus dem Gespräch, regelbasiert erkannt. Keine Risikoeinschätzung und kein Ersatz für die "
               "fachliche Beurteilung durch die Pflegefachkraft.")


def risikohinweise_text(m: Meeting, person: str = "") -> str:
    items = risikohinweise(m)
    if person.strip():
        want = {w for w in re.findall(r"[a-zäöüß]{3,}", person.lower()) if w not in ("frau", "herr", "herrn")}
        items = [x for x in items if want & set(re.findall(r"[a-zäöüß]{3,}", x[0].lower()))]
    lines = [f"Risikohinweise aus „{m.title}“ – fachlich prüfen", RISIKO_NOTE]
    if not items:
        lines += ["", "Keine Hinweise auf Sturz, Haut, Ernährung, Schmerz, Orientierung, Kontinenz, Medikation oder "
                      "Vitalzeichen erkannt."]
        return "\n".join(lines)
    order: list[str] = []
    for p, *_ in items:
        if p not in order:
            order.append(p)
    for p in order:
        lines += ["", f"## {p or 'Ohne Namensnennung'}"]
        for q, r, i, sent in items:
            if q == p:
                lines.append(f"- {r.label}: „{sent}“ ({_clock(m.segments[i].start)}). {r.hint}")
    return "\n".join(lines)


# ------------------------------------------------------------------ Medizin: ICD-10-Vorschläge

# (Suchmuster, Bezeichnung, ICD-10-Kategorie). Nur dreistellige Kategorien (bzw. eindeutige Schlüssel), damit der
# endständige ICD-10-GM-Kode im Praxisverwaltungssystem gewählt wird. Spezifische Muster vor allgemeinen.
ICD: tuple[tuple[str, str, str], ...] = (
    ("diabetes mellitus typ (?:2|ii|zwei)|typ[- ]2[- ]diabet|typ[- ]ii[- ]diabet|diabetes typ (?:2|ii|zwei)",
     "Diabetes mellitus Typ 2", "E11"),
    ("diabetes mellitus typ (?:1|i|eins)(?![a-zäöüß0-9])|typ[- ]1[- ]diabet|diabetes typ (?:1|i|eins)(?![a-zäöüß0-9])",
     "Diabetes mellitus Typ 1", "E10"),
    ("diabetes|zuckerkrank", "Diabetes mellitus, nicht näher bezeichnet", "E14"),
    ("hypertonie|bluthochdruck", "Essentielle Hypertonie", "I10"),
    ("hypercholesterin|fettstoffwechselstörung|hyperlipid", "Störung des Lipoproteinstoffwechsels", "E78"),
    ("hypothyreose|schilddrüsenunterfunktion", "Hypothyreose", "E03"),
    ("hyperthyreose|schilddrüsenüberfunktion", "Hyperthyreose", "E05"),
    ("adipositas", "Adipositas", "E66"),
    ("exsikkose|dehydratation|dehydration", "Volumenmangel", "E86"),
    ("eisenmangelanämie", "Eisenmangelanämie", "D50"),
    ("anämie|blutarmut", "Anämie", "D64"),
    ("vorhofflimmern", "Vorhofflimmern und Vorhofflattern", "I48"),
    ("herzinsuffizienz|herzschwäche", "Herzinsuffizienz", "I50"),
    ("koronare herzkrankheit|(?<![a-zäöüß])khk(?![a-zäöüß])", "Chronische ischämische Herzkrankheit", "I25"),
    ("herzinfarkt|myokardinfarkt", "Akuter Myokardinfarkt", "I21"),
    ("(?<![a-zäöüß])tia(?![a-zäöüß])|transitorische ischämische attacke", "Transitorische zerebrale Ischämie", "G45"),
    ("schlaganfall|hirninfarkt|apoplex", "Hirninfarkt", "I63"),
    ("lungenembolie", "Lungenembolie", "I26"),
    ("beinvenenthrombose|tiefe venenthrombose|thrombose", "Venenthrombose", "I80"),
    ("asthma", "Asthma bronchiale", "J45"),
    ("(?<![a-zäöüß])copd(?![a-zäöüß])|chronisch obstruktive lungen", "Chronische obstruktive Lungenkrankheit", "J44"),
    ("pneumonie|lungenentzündung", "Pneumonie", "J18"),
    ("akute bronchitis|(?<![a-zäöüß])bronchitis", "Akute Bronchitis", "J20"),
    ("covid|corona-infektion|coronainfektion", "COVID-19, Virus nachgewiesen", "U07.1"),
    ("influenza|(?<![a-zäöüß])grippe(?![a-zäöüß])", "Grippe", "J11"),
    ("grippaler infekt|erkältung|infekt der oberen atemwege", "Akute Infektion der oberen Atemwege", "J06"),
    ("sinusitis|nasennebenhöhlenentzündung", "Akute Sinusitis", "J01"),
    ("tonsillitis|mandelentzündung", "Akute Tonsillitis", "J03"),
    ("mittelohrentzündung|otitis media", "Otitis media", "H66"),
    ("harnwegsinfekt|harnwegsinfektion|blasenentzündung|zystitis", "Harnwegsinfektion", "N39.0"),
    ("gastroenteritis|magen-darm-infekt|magen-darm-grippe", "Gastroenteritis", "A09"),
    ("refluxkrankheit|(?<![a-zäöüß])reflux|sodbrennen", "Gastroösophageale Refluxkrankheit", "K21"),
    ("obstipation|verstopfung", "Obstipation", "K59"),
    ("chronische niereninsuffizienz|niereninsuffizienz", "Chronische Nierenkrankheit", "N18"),
    ("bandscheibenvorfall", "Bandscheibenschaden", "M51"),
    ("rückenschmerz|kreuzschmerz|lumbago|lumbalgie", "Rückenschmerzen", "M54"),
    ("gonarthrose|kniearthrose|arthrose im knie|arthrose des knie", "Gonarthrose", "M17"),
    ("koxarthrose|hüftarthrose|arthrose der hüfte|arthrose in der hüfte", "Koxarthrose", "M16"),
    ("arthrose", "Arthrose, sonstige", "M19"),
    ("osteoporose", "Osteoporose", "M81"),
    ("gicht", "Gicht", "M10"),
    ("dekubitus|druckgeschwür", "Dekubitalgeschwür", "L89"),
    ("neurodermitis|atopisches ekzem|atopische dermatitis", "Atopisches Ekzem", "L20"),
    ("psoriasis|schuppenflechte", "Psoriasis", "L40"),
    ("rezidivierende depressi", "Rezidivierende depressive Störung", "F33"),
    ("depressi", "Depressive Episode", "F32"),
    ("panikstörung|panikattacke", "Panikstörung", "F41"),
    ("angststörung", "Andere Angststörung", "F41"),
    ("posttraumatische belastungsstörung|(?<![a-zäöüß])ptbs(?![a-zäöüß])", "Posttraumatische Belastungsstörung", "F43"),
    ("anpassungsstörung", "Anpassungsstörung", "F43"),
    ("alzheimer", "Alzheimer-Krankheit", "G30"),
    ("demenz", "Demenz, nicht näher bezeichnet", "F03"),
    ("parkinson", "Primäres Parkinson-Syndrom", "G20"),
    ("multiple sklerose|(?<![a-zäöüß])ms-schub", "Multiple Sklerose", "G35"),
    ("epilepsie|krampfanfall", "Epilepsie", "G40"),
    ("migräne", "Migräne", "G43"),
    ("schlafstörung|insomnie", "Schlafstörung", "G47"),
    ("alkoholabhängig|alkoholkrank|alkoholsucht", "Psychische und Verhaltensstörungen durch Alkohol", "F10"),
    ("nikotinabhängig|tabakabhängig", "Psychische und Verhaltensstörungen durch Tabak", "F17"),
    ("schizophren", "Schizophrenie", "F20"),
    ("(?<![a-zäöüß])adhs(?![a-zäöüß])|aufmerksamkeitsdefizit", "Hyperkinetische Störung", "F90"),
    ("autismus|autistisch", "Tiefgreifende Entwicklungsstörung", "F84"),
    ("harninkontinenz", "Harninkontinenz, nicht näher bezeichnet", "R32"),
    ("stuhlinkontinenz", "Stuhlinkontinenz", "R15"),
    ("schwindel", "Schwindel und Taumel", "R42"),
)

_DOUBT = re.compile(r"verdacht auf|(?<![a-zäöüß])v\. ?a\.|verdachtsdiagnose|vermutlich|möglicherweise")
_HISTORY = re.compile(r"zustand nach|(?<![a-zäöüß])z\. ?n\.")
_FAMILY = re.compile(r"(?<![a-zäöüß])(?:vater|mutter|bruder|schwester|eltern|großvater|großmutter|oma|opa|familie)(?![a-zäöüß])")


def icd_vorschlaege(m: Meeting) -> list[tuple[str, str, int, str, str]]:
    """(Kode, Bezeichnung, Segment, Satz, Zusatz) – je Kode einmal, in Reihenfolge des Gesprächs.
    Zusatz: "Verdacht", "Zustand nach" oder ""; verneinte Nennungen und Familienanamnese fallen weg."""
    out: list[tuple[str, str, int, str, str]] = []
    seen: set[str] = set()
    for i, sent, low in _sentences(m):
        taken: list[tuple[int, int]] = []
        for pat, name, code in ICD:
            for mt in re.finditer(pat, low):
                if any(a <= mt.start() < b for a, b in taken):
                    continue
                taken.append((mt.start(), mt.end()))
                if code in seen or _negated(low, mt.start()) or _FAMILY.search(low):
                    break
                seen.add(code)
                extra = "Verdacht" if _DOUBT.search(low) else "Zustand nach" if _HISTORY.search(low) else ""
                out.append((code, name, i, sent, extra))
                break
    return _drop_general(out)


# Allgemeiner Kode entfällt, wenn ein spezifischer derselben Gruppe genannt ist
ICD_GENERAL = {"E14": ("E10", "E11"), "F32": ("F33",), "M19": ("M16", "M17"), "D64": ("D50",), "F03": ("G30",),
               "I80": ("I26",)}


def _drop_general(items: list) -> list:
    codes = {x[0] for x in items}
    return [x for x in items if not any(c in codes for c in ICD_GENERAL.get(x[0], ()))]


ICD_NOTE = ("Nur Diagnosen, die im Gespräch ausdrücklich genannt wurden, als ICD-10-Kategorie. Den endständigen "
            "ICD-10-GM-Kode und die Zusatzkennzeichen (G, V, Z, A) bitte im Praxisverwaltungssystem wählen. "
            "Keine Abrechnungsziffern (EBM/GOÄ).")


def icd_text(m: Meeting, person: str = "") -> str:
    items = icd_vorschlaege(m)
    lines = ["Entwurf – ärztlich zu prüfen", f"ICD-10-Vorschläge aus „{m.title}“" + (f" für {person.strip()}" if person.strip() else ""),
             ICD_NOTE, ""]
    if not items:
        lines.append("Im Gespräch wurde keine Diagnose aus der Vorschlagsliste genannt.")
    for code, name, i, sent, extra in items:
        add = f" ({extra})" if extra else ""
        lines.append(f"- {code} – {name}{add}: „{sent}“ ({_clock(m.segments[i].start)})")
    return "\n".join(lines)


# ------------------------------------------------------------------ Verein: Beschlussfähigkeit und Mehrheiten

def parse_quorum(role: str) -> tuple[int, int, str]:
    """„anwesend/Mitglieder/erforderlich“ (z. B. „12/30/50%“ oder „12/30/10“) → (anwesend, Mitglieder, erforderlich)."""
    parts = [p.strip() for p in role.split("/")] + ["", "", ""]

    def num(s: str) -> int:
        return int(s) if s.isdigit() and len(s) <= 6 else 0

    req = parts[2].replace(" ", "")
    if not re.fullmatch(r"\d{1,6}%?", req):
        req = ""
    return num(parts[0]), num(parts[1]), req


def _vote_kind(text: str) -> tuple[str, str]:
    """(Art, erforderliche Mehrheit) nach BGB, falls die Satzung nichts anderes bestimmt (§ 40 BGB)."""
    t = text.lower()
    if "zweck" in t and ("änder" in t or "geändert" in t):
        return "Zweckänderung", "Zustimmung aller Mitglieder (§ 33 Abs. 1 Satz 2 BGB)"
    if "satzung" in t and ("änder" in t or "geändert" in t or "neufassung" in t):
        return "Satzungsänderung", "drei Viertel der abgegebenen Stimmen (§ 33 Abs. 1 Satz 1 BGB)"
    if "auflösung" in t and "verein" in t:
        return "Auflösung", "drei Viertel der abgegebenen Stimmen (§ 41 BGB)"
    return "", "Mehrheit der abgegebenen Stimmen (§ 32 Abs. 1 Satz 3 BGB)"


def check_vote(text: str) -> str:
    yes, no, abst = beschluesse.vote_counts(text)
    kind, need = _vote_kind(text)
    low = text.lower()
    if yes is None and no is None:
        if "einstimmig" in low or "ohne gegenstimme" in low:
            if kind == "Zweckänderung":
                return f"einstimmig – erforderlich: {need}; erreicht, wenn alle Mitglieder zugestimmt haben"
            return f"einstimmig – erforderlich: {need}; erreicht"
        return f"Abstimmungsergebnis nicht erfasst – erforderlich: {need}; bitte Ja, Nein und Enthaltungen nachtragen"
    y, n = yes or 0, no or 0
    parts = ([f"{yes} Ja"] if yes is not None else []) + ([f"{no} Nein"] if no is not None else []) + \
        ([f"{abst} Enthaltung{'en' if abst != 1 else ''}"] if abst is not None else [])
    counts = ", ".join(parts)
    if kind == "Zweckänderung":
        return f"{counts} – erforderlich: {need}; nur mit Zustimmung aller Mitglieder wirksam, bitte prüfen"
    if kind in ("Satzungsänderung", "Auflösung"):
        ok = y + n > 0 and 4 * y >= 3 * (y + n)
    else:
        ok = y > n
    return f"{counts} (Enthaltungen zählen nicht) – erforderlich: {need}; {'erreicht' if ok else 'nicht erreicht'}"


VEREIN_NOTE = ("Hinweis: Prüfung nach den Regeln des BGB. Die Satzung geht vor (§ 40 BGB): Beschlussfähigkeit, "
               "Mehrheiten und Ladung bitte mit der Satzung abgleichen. Keine Rechtsberatung.")


def beschlusspruefung_text(m: Meeting, role: str = "") -> str:
    present, members, req = parse_quorum(role)
    lines = [f"Beschlussprüfung „{m.title}“"]
    if present == 0:
        names = {s.name.strip().lower() for s in m.speakers if s.name.strip()} | {p.strip().lower() for p in m.participants if p.strip()}
        present = len(names)
        src = f"{present} (Teilnehmende laut Aufnahme, bitte prüfen)"
    else:
        src = str(present)
    lines.append(f"Anwesend: {src}" + (f" von {members} Mitgliedern" if members else ""))
    if req.endswith("%"):
        if members:
            need = math.ceil(members * int(req[:-1]) / 100)
            ok = present >= need
            lines.append(f"Beschlussfähigkeit: {'gegeben' if ok else 'nicht gegeben'} (erforderlich laut Satzung {req} "
                         f"= {need} Mitglieder)")
        else:
            lines.append("Beschlussfähigkeit: nicht prüfbar – Zahl der Mitglieder fehlt")
    elif req:
        ok = present >= int(req)
        lines.append(f"Beschlussfähigkeit: {'gegeben' if ok else 'nicht gegeben'} (erforderlich laut Satzung {req} Anwesende)")
    else:
        lines.append("Beschlussfähigkeit: Das BGB verlangt keine Mindestzahl; ordnungsgemäße Einladung vorausgesetzt. "
                     "Mindestzahl laut Satzung bitte angeben.")
    decisions = m.summary.decisions
    lines += ["", "## Beschlüsse"]
    if not decisions:
        lines.append("- Im Protokoll stehen keine Beschlüsse.")
    for j, d in enumerate(decisions, 1):
        lines.append(f"- {j}. {d.strip()} → {check_vote(d)}")
    lines += ["", VEREIN_NOTE]
    return "\n".join(lines)


# ------------------------------------------------------------------ Einstieg für versions.generate

def fristen_branche(role: str) -> str:
    """Fristen-Art aus der Zielgruppe der Anfrage: Rechtsgrundlage der Mitbestimmung („BetrVG“, „MVG-EKD“, „MAVO“,
    „auto“ = aus dem Gespräch erkennen) oder leer = Rechtsbehelfs- und Prozessfristen."""
    return "MITBESTIMMUNG" if normalize_law(role) or role.strip().lower() == "auto" else "RECHT"


def generate_text(m: Meeting, kind: str, role: str) -> tuple[str, list[TaskItem]]:
    """Text (bei Fristen auch die Fristen als Aufgaben) einer regelbasierten Fassung."""
    if kind == "fristen":
        return fristen_text(m, fristen_branche(role), normalize_law(role))
    if kind == "risikohinweise":
        return risikohinweise_text(m, role), []
    if kind == "icd_vorschlaege":
        return icd_text(m, role), []
    if kind == "beschlusspruefung":
        return beschlusspruefung_text(m, role), []
    raise ValueError(kind)
