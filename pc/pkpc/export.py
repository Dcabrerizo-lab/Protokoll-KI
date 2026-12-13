"""Protokoll als Word, PDF, Markdown und Text (Aufbau wie export/ExportContent.kt der App)."""
from __future__ import annotations

import re
import sys
from dataclasses import dataclass, field
from datetime import datetime, timedelta
from pathlib import Path

from .kalender import write_tasks_csv
from .model import PROTOCOL_MODES, Meeting, Summary, Topic, template_of
from .paths import resource

FOOTER_NOTE = "Erstellt mit Protokoll KI (KI-gestützt, vor Weitergabe bitte prüfen)."
SIGNATURE_LINE = "______________________________"
SIGNATURE_PLACE_DATE = "Ort, Datum"
MINUTE_TAKER_ROLE = "Protokollführung"
CONSENT_SENTENCE = "Alle Anwesenden wurden über die Aufnahme informiert."
# Meeting-Bot (M3): Vermerk, ob die Teilnehmenden per Chat-Hinweis über die Mitschrift informiert wurden
BOT_NOTICE_SENT_SENTENCE = "Die Teilnehmenden wurden per Hinweis im Chat der Online-Besprechung über die Mitschrift informiert."
BOT_NOTICE_MISSING_SENTENCE = ("Der Hinweis auf die Mitschrift konnte im Chat der Online-Besprechung nicht gesendet werden. "
                               "Die Teilnehmenden wurden dadurch nicht automatisch informiert.")
TASK_HEADER = ["Nr.", "Aufgabe", "Verantwortlich", "Frist", "Erledigt"]
TASK_WEIGHTS = [0.07, 0.45, 0.2, 0.16, 0.12]
FOLLOWUP_HEADER = ["Aufgabe", "Verantwortlich", "Stand"]
FOLLOWUP_WEIGHTS = [0.58, 0.24, 0.18]
NOTES_HEADING = "Notizen und Fotos"
MARK_SIGN = "★"


@dataclass
class Block:
    kind: str                       # title meta divider heading sub para bullet num table utter note sign remark image
    text: str = ""
    label: str = ""
    number: int = 0
    header: list[str] = field(default_factory=list)
    rows: list[list[str]] = field(default_factory=list)
    weights: list[float] = field(default_factory=list)
    lines: list[tuple[str, str]] = field(default_factory=list)
    images: list[tuple[str, bytes]] = field(default_factory=list)   # vermerk: Unterschriften (Name, PNG)
    marked: bool = False            # utter: während der Aufnahme markiert
    image: str | None = None        # image: Bilddatei (None = nur Beschriftung, z. B. Datei fehlt)


def participants(m: Meeting) -> list[str]:
    ids = list(dict.fromkeys(s.speaker_id for s in m.segments))
    names = [m.speaker_name(i) for i in ids] or [s.name for s in m.speakers]
    return list(dict.fromkeys(n for n in names if n.strip()))


def _dt(ms: int) -> datetime:
    return datetime.fromtimestamp(ms / 1000)


def format_date(ms: int) -> str:
    return f"{_dt(ms):%d.%m.%Y, %H:%M} Uhr"


def format_duration(sec: float) -> str:
    total = 0 if sec != sec or sec < 0 else round(sec)
    if total < 60:
        return f"{total} Sek."
    h, mi = total // 3600, (total % 3600) // 60
    return f"{h} Std. {mi} Min." if h else f"{mi} Min."


def format_timestamp(sec: float) -> str:
    total = 0 if sec != sec or sec < 0 else int(sec)
    h, m, s = total // 3600, (total % 3600) // 60, total % 60
    return f"{h}:{m:02d}:{s:02d}" if h else f"{m:02d}:{s:02d}"


def sanitize_file_name(title: str) -> str:
    c = re.sub(r"\s+", " ", re.sub(r'[\\/:*?"<>|\x00-\x1f]', "_", title)).strip().strip("._ ")
    c = (c[:80].strip() if len(c) > 80 else c).rstrip(". ")
    # unter Windows reservierte Namen (CON, NUL, COM1 …) lassen sich dort nicht speichern
    if c.split(".")[0].upper() in _WINDOWS_RESERVED:
        c += "_"
    # Dateisysteme begrenzen auf 255 Bytes (nicht Zeichen): 80 Emojis wären 320 Bytes; Platz für Endung/Zusatz
    while len(c.encode("utf-8")) > 180:
        c = c[:-1].rstrip(". ")
    return c or "Protokoll"


_WINDOWS_RESERVED = {"CON", "PRN", "AUX", "NUL"} | {f"{p}{i}" for p in ("COM", "LPT") for i in range(1, 10)}


def chair_role(template: str) -> str:
    return next((s for s in template_of(template).signatures if s != MINUTE_TAKER_ROLE), "Leitung")


def _chair(signatures) -> str:
    return next((s for s in signatures if s != MINUTE_TAKER_ROLE), "Leitung")


EVIDENCE_HEADING = {"de": "Belege", "en": "Sources"}
EVIDENCE_MISSING = {"de": "[?] = nicht im Transkript gefunden", "en": "[?] = not found in the transcript"}


def evidence_notes(m: Meeting) -> tuple[Meeting, list[str]]:
    """Kopie mit Fußnotenmarken hinter jedem Satz („[1]“, „[?]“ = nicht im Transkript gefunden) und die Fußnoten
    („[1] 00:12 Anna: „…““); gleiche Belegstelle = gleiche Nummer (wie evidenceNotes in ExportContent.kt)."""
    from . import belege
    ev = belege.resolve(m)
    numbers: dict[int, int] = {}
    missing = False

    def marker(r):
        nonlocal missing
        if r is None:
            return ""
        if not r:
            missing = True
            return "[?]"
        numbers.setdefault(r[0], len(numbers) + 1)
        return f"[{numbers[r[0]]}]"

    def mark(key: str, text: str) -> str:
        refs = ev.get(key)
        return text if refs is None else belege.footnoted(text, refs, marker)

    s = m.summary
    summary = Summary(
        mark("o", s.overview),
        [Topic(t.title, [mark(f"t{i}.{j}", p) for j, p in enumerate(t.points)], list(t.refs), t.edited)
         for i, t in enumerate(s.topics)],
        [mark(f"d{i}", d) for i, d in enumerate(s.decisions)],
        [mark(f"p{i}", d) for i, d in enumerate(s.open_points)],
        list(s.decision_refs), list(s.open_point_refs), s.overview_edited, s.decisions_edited, s.open_points_edited)
    tasks = [type(t)(**{**t.__dict__, "text": mark(f"a{i}", t.text)}) for i, t in enumerate(m.tasks)]
    en = m.language == "en"
    notes = []
    for ref, n in numbers.items():
        seg = m.segments[ref]
        quote = seg.text.strip()
        if len(quote) > 140:
            quote = quote[:139].rstrip() + "…"
        q = f"“{quote}”" if en else f"„{quote}“"
        notes.append(f"[{n}] {format_timestamp(seg.start)} {m.speaker_name(seg.speaker_id)}: {q}")
    if missing:
        notes.append(EVIDENCE_MISSING["en" if en else "de"])
    return m.copy(summary=summary, tasks=tasks), notes


def build_blocks(m: Meeting, organization: str = "", custom=None, note: str = "",
                 photo_dir: Path | None = None, evidence: bool = False) -> list[Block]:
    """custom: eigene Vorlage der Besprechung (templates.CustomTemplate), falls vorhanden.
    Englische Besprechungen (m.language == "en") erhalten englische Überschriften und Datumsangaben.
    note: zusätzliche Kopfzeile „Hinweis“ (z. B. Einwilligung bei Online-Besprechungen).
    photo_dir: Ordner der Besprechung mit den Fotos der Notizen (notes/…), None = ohne Bilder.
    evidence: Belege je Satz als Fußnoten und Abschnitt „Belege“ (Einstellung export_evidence)."""
    notes: list[str] = []
    original = m
    if evidence and m.segments:
        m, notes = evidence_notes(m)
    blocks = _build_blocks(m, organization, custom, photo_dir)
    if notes:
        at = len(blocks) - 1 if blocks and blocks[-1].kind == "note" else len(blocks)
        blocks[at:at] = [Block("heading", EVIDENCE_HEADING["en" if m.language == "en" else "de"])] + [Block("para", n) for n in notes]
    m = original                        # Freigabevermerk aus dem unveränderten Inhalt
    if note.strip():
        at = next((i for i, bl in enumerate(blocks) if bl.kind == "divider"), len(blocks))
        blocks.insert(at, Block("meta", note.strip(), label="Hinweis"))
    blocks = _english(m, blocks) if m.language == "en" else blocks
    vermerke = _vermerke(m)
    if vermerke:                        # Einwilligung und Freigabe am Ende, vor dem Hinweis zur KI
        at = len(blocks) - 1 if blocks and blocks[-1].kind == "note" else len(blocks)
        blocks[at:at] = vermerke
    return _printable(blocks)


_CONTROL = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f]")


def _printable(blocks: list[Block]) -> list[Block]:
    """Steuerzeichen aus allen Texten entfernen: Word (XML) lehnt sie ab, dann entstünde gar keine Datei."""
    def c(t):
        return _CONTROL.sub(" ", t) if isinstance(t, str) else t
    for bl in blocks:
        bl.text, bl.label = c(bl.text), c(bl.label)
        bl.header = [c(h) for h in bl.header]
        bl.rows = [[c(x) for x in r] for r in bl.rows]
        bl.lines = [(c(a), c(b)) for a, b in bl.lines]
    return blocks


def bot_notice_sentence(m: Meeting) -> str:
    """Vermerk zum Chat-Hinweis des Meeting-Bots (M3); ohne Bot: leer. Englisch bei englischer Besprechung."""
    from .model import BOT_NOTICE_MISSING, BOT_NOTICE_SENT
    s = {BOT_NOTICE_SENT: BOT_NOTICE_SENT_SENTENCE, BOT_NOTICE_MISSING: BOT_NOTICE_MISSING_SENTENCE}.get(m.bot_notice, "")
    if s and m.language == "en":
        from . import english
        s = english.t("en", s)
    return s


def _vermerke(m: Meeting) -> list[Block]:
    """Einwilligungs- und Freigabevermerk (approval.py); ohne Einwilligung/Freigabe: nichts."""
    from . import approval
    out = []
    # erfasste Einwilligung, sonst der Hinweis-Vermerk aus dem Aufnahme-Dialog (wie ExportContent.kt)
    c = approval.consent_note(m)
    if not c and m.consent_noted:
        from . import english
        c = english.t("en", CONSENT_SENTENCE) if m.language == "en" else CONSENT_SENTENCE
    if c:
        out.append(Block("vermerk", c))
    b = bot_notice_sentence(m)
    if b:
        out.append(Block("vermerk", b))
    a = approval.approval_note(m)
    if a:
        out.append(Block("vermerk", a, images=approval.signature_images(m)))
        more = approval.signer_names(m)
        if more:
            out.append(Block("vermerk", "Unterschrieben von " + ", ".join(more)))
    return out


def _english(m: Meeting, blocks: list[Block]) -> list[Block]:
    from . import english
    tx = lambda s: english.t("en", s)  # noqa: E731
    start = _dt(m.created_at)
    for bl in blocks:
        if bl.kind == "meta":
            if bl.label == "Datum":
                bl.text = f"{start.day} {start:%b %Y, %H:%M}" if "," in bl.text else f"{start.day} {start:%b %Y}"
            elif bl.label == "Dauer":
                total = 0 if m.duration_sec != m.duration_sec or m.duration_sec < 0 else round(m.duration_sec)
                h, mi = total // 3600, (total % 3600) // 60
                bl.text = f"{total} sec" if total < 60 else (f"{h} h {mi} min" if h else f"{mi} min")
            elif bl.label == "Uhrzeit":
                bl.text = bl.text.replace(" Uhr", "")
            elif bl.label == "Hinweis":
                bl.text = tx(bl.text)
            bl.label = tx(bl.label)
        elif bl.kind == "title":
            bl.label = tx(bl.label)
            if bl.text == "Besprechung" and not m.title:
                bl.text = tx("Besprechung")
        elif bl.kind in ("heading", "para", "note") or (bl.kind == "sub" and bl.text == "Thema"):
            bl.text = tx(bl.text)
        elif bl.kind == "remark":
            bl.label = bl.label.replace("Notiz (", "Note (", 1)
        elif bl.kind == "image":
            bl.text = bl.text.replace("Foto (", "Photo (", 1)
        elif bl.kind == "table":
            bl.header = [tx(h) for h in bl.header]
            bl.rows = [[tx(c) if c in ("offen", "erledigt") else c for c in r] for r in bl.rows]
        elif bl.kind == "sign":
            bl.text = tx(SIGNATURE_PLACE_DATE)
            bl.lines = [(tx(role), name) for role, name in bl.lines]
    return blocks


def note_block(n, photo_dir: Path | None) -> Block:
    """Notiz oder Foto als Block (wie noteBlock in ExportContent.kt)."""
    from .context import clip
    from .model import safe_note_image
    time_ = format_timestamp(n.at_sec)
    if n.is_photo:
        label = f"Foto ({time_})"
        f = Path(photo_dir) / n.image if photo_dir is not None and safe_note_image(n.image) else None
        return Block("image", f"{label}: {n.text.strip()}" if n.text.strip() else label, label=clip(n.ocr, 600),
                     image=str(f) if f is not None and f.is_file() else None)
    return Block("remark", n.text.strip(), label=f"Notiz ({time_})")


def _build_blocks(m: Meeting, organization: str = "", custom=None, photo_dir: Path | None = None) -> list[Block]:
    from . import context
    from .templates import look
    b: list[Block] = []
    tpl = look(m.template, custom)
    formal = tpl.formal
    title = m.title or "Besprechung"
    if formal:
        b.append(Block("title", title, label=tpl.document_title))
        start = _dt(m.created_at)
        rng = f"{start:%H:%M} Uhr"
        if m.duration_sec >= 60:
            rng = f"{start:%H:%M} – {start + timedelta(seconds=round(m.duration_sec)):%H:%M} Uhr"
        for label, value in [("Einrichtung", organization), ("Datum", f"{start:%d.%m.%Y}"),
                             ("Uhrzeit", rng), ("Ort", m.location), (_chair(tpl.signatures), m.chair),
                             (MINUTE_TAKER_ROLE, m.minute_taker),
                             ("Teilnehmende", ", ".join(participants(m)) if tpl.show_participants else "")]:
            if value.strip():
                b.append(Block("meta", value.strip(), label=label))
    else:
        b.append(Block("title", title, label=PROTOCOL_MODES.get(m.mode, "Ergebnisprotokoll")))
        b.append(Block("meta", format_date(m.created_at), label="Datum"))
        b.append(Block("meta", format_duration(m.duration_sec), label="Dauer"))
        b.append(Block("meta", ", ".join(participants(m)) or "–", label="Teilnehmende"))
    b.append(Block("divider"))

    agenda = [a.strip() for a in m.agenda if a.strip()]
    if agenda:
        b.append(Block("heading", "Tagesordnung"))
        b += [Block("num", a, number=i + 1) for i, a in enumerate(agenda)]

    def tasks():
        b.append(Block("heading", "Aufgaben"))
        if not m.tasks:
            b.append(Block("para", "Keine Aufgaben erfasst."))
        else:
            rows = [[str(i + 1), t.text, t.owner or "offen", t.due or "offen", "✓" if t.done else ""]
                    for i, t in enumerate(m.tasks)]
            b.append(Block("table", header=TASK_HEADER, rows=rows, weights=TASK_WEIGHTS))
        follow = [[f.text.strip(), f.owner.strip() or "offen", "erledigt" if f.done else "offen"]
                  for f in m.follow_ups if f.text.strip()]
        if follow:
            b.append(Block("heading", "Stand offener Aufgaben aus früheren Besprechungen"))
            b.append(Block("table", header=FOLLOWUP_HEADER, rows=follow, weights=FOLLOWUP_WEIGHTS))

    if m.mode == "ERGEBNIS":
        s = m.summary
        # Notizen und Fotos beim Thema mit den nächstgelegenen Belegen, sonst im eigenen Abschnitt
        placed = context.place_in_topics(s, m.segments, m.notes)
        b.append(Block("heading", "Zusammenfassung"))
        b.append(Block("para", s.overview.strip() or "Noch keine Zusammenfassung vorhanden."))
        b.append(Block("heading", "Besprochene Themen"))
        if not s.topics:
            b.append(Block("para", "Keine"))
        for i, t in enumerate(s.topics):
            b.append(Block("sub", t.title or "Thema"))
            b += [Block("bullet", p.strip()) for p in t.points if p.strip()]
            b += [note_block(n, photo_dir) for n in placed.get(i, [])]
        if placed.get(-1):
            b.append(Block("heading", NOTES_HEADING))
            b += [note_block(n, photo_dir) for n in placed[-1]]
        b.append(Block("heading", "Beschlüsse"))
        dec = [d.strip() for d in s.decisions if d.strip()]
        b += [Block("num", d, number=i + 1) for i, d in enumerate(dec)] or [Block("para", "Keine")]
        b.append(Block("heading", "Offene Punkte"))
        op = [d.strip() for d in s.open_points if d.strip()]
        b += [Block("bullet", d) for d in op] or [Block("para", "Keine")]
        tasks()
        b += guest_blocks(m)
    else:
        tasks()
        b.append(Block("heading", "Wortlaut"))
        if not m.segments:
            b.append(Block("para", "Kein Transkript vorhanden."))
        marked = m.highlighted_segment_indices()
        # Notizen und Fotos an ihrer Stelle im Wortlaut (vor dem ersten Beitrag, der danach beginnt)
        pending = sorted(m.notes, key=lambda n: n.at_sec)
        for i, seg in enumerate(m.segments):
            if seg.text.strip():
                while pending and pending[0].at_sec < seg.start:
                    b.append(note_block(pending.pop(0), photo_dir))
                b.append(Block("utter", seg.text.strip(), label=m.speaker_name(seg.speaker_id),
                               number=int(seg.start), marked=i in marked))
        if pending:
            if not m.segments:
                b.append(Block("heading", NOTES_HEADING))
            b += [note_block(n, photo_dir) for n in pending]
    if formal and tpl.signatures:
        chair = _chair(tpl.signatures)
        lines = []
        for role in tpl.signatures:
            name = m.minute_taker if role == MINUTE_TAKER_ROLE else (m.chair if role == chair else "")
            lines.append((role, name.strip()))
        b.append(Block("sign", lines=lines))
    b.append(Block("note", FOOTER_NOTE))
    return b


def guest_blocks(m: Meeting) -> list[Block]:
    """Kurzfassungen für Gäste (gaeste.py) als eigene Abschnitte: „Özet · Türkçe“, darunter der Text."""
    from . import gaeste
    out: list[Block] = []
    for v in sorted((v for v in m.versions if v.kind == gaeste.KIND and v.text.strip()), key=lambda v: v.lang):
        out.append(Block("heading", gaeste.heading(v.lang)))
        for raw in v.text.strip().split("\n"):
            line = raw.strip()
            if not line or (line.startswith("# ") and not line.startswith("## ")):
                continue                                  # Titelzeile steht schon in der Überschrift
            num = _MD_NUM.match(line)
            if line.startswith("#"):
                out.append(Block("sub", line.lstrip("#").strip()))
            elif line[:2] in ("- ", "* ", "• "):
                out.append(Block("bullet", line[2:].strip()))
            elif num:
                out.append(Block("num", num.group(2).strip(), number=int(num.group(1))))
            else:
                out.append(Block("para", line))
    return out


def _sig_label(role: str, name: str) -> str:
    return f"{role} ({name})" if name else role


# ------------------------------------------------------------------ Markdown / Text

def _md(s: str) -> str:
    out = []
    for c in s:
        if c in "\\*_`[]<>#|":
            out.append("\\" + c)
        elif c in "\r\n":
            out.append(" ")
        else:
            out.append(c)
    return "".join(out)


# ------------------------------------------------------------------ Mindmap (wie engine/MindMap.kt)

MINDMAP_HEADING = "Mindmap"
LEAF_MAX, BRANCH_MAX, ROOT_MAX = 60, 40, 50


def shorten(s: str, max_len: int = LEAF_MAX) -> str:
    """Kürzt auf höchstens max_len Zeichen, möglichst an einer Wortgrenze, mit „…“."""
    t = re.sub(r"\s+", " ", s).strip()
    if len(t) <= max_len:
        return t
    cut = t[:max_len - 1]
    space = cut.rfind(" ")
    if space >= max_len * 0.6:
        cut = cut[:space]
    return cut.rstrip(" ,;:-–.") + "…"


def mindmap_tree(m: Meeting) -> tuple[str, list[tuple[str, list[str]]]]:
    """(Titel, [(Ast, [Blätter])]) – Themen, dann Beschlüsse, Aufgaben, offene Punkte."""
    s = m.summary
    branches: list[tuple[str, list[str]]] = []
    for t in s.topics:
        leaves = [shorten(p) for p in t.points if p.strip()]
        if t.title.strip() or leaves:
            branches.append((shorten(t.title.strip() or "Thema", BRANCH_MAX), leaves))
    dec = [shorten(d) for d in s.decisions if d.strip()]
    if dec:
        branches.append(("Beschlüsse", dec))
    tasks = []
    for t in m.tasks:
        if not t.text.strip():
            continue
        owner = t.owner.strip()
        label = t.text if not owner or owner.lower() == "offen" else f"{owner}: {t.text.strip()}"
        tasks.append(shorten(label))
    if tasks:
        branches.append(("Aufgaben", tasks))
    op = [shorten(p) for p in s.open_points if p.strip()]
    if op:
        branches.append(("Offene Punkte", op))
    return shorten(m.title.strip() or "Besprechung", ROOT_MAX), branches


def _mermaid_text(s: str) -> str:
    t = re.sub(r"[()\[\]{}\r\n\t]", " ", s).replace('"', "'").replace("`", "'")
    while "::" in t:
        t = t.replace("::", ":")
    return re.sub(r"\s+", " ", t).strip() or "–"


def mindmap_mermaid(m: Meeting) -> str | None:
    """Mermaid-`mindmap` für den Markdown-Export; None bei Wortprotokoll oder ohne Inhalt."""
    if m.mode != "ERGEBNIS":
        return None
    root, branches = mindmap_tree(m)
    if not branches:
        return None
    out = ["mindmap", f"  root(({_mermaid_text(root)}))"]
    for label, leaves in branches:
        out.append("    " + _mermaid_text(label))
        out += ["      " + _mermaid_text(leaf) for leaf in leaves]
    return "\n".join(out) + "\n"


def render_markdown(blocks: list[Block], mindmap: str | None = None) -> str:
    out: list[str] = []
    for bl in blocks:
        k = bl.kind
        if k == "title":
            out.append(f"# {_md(bl.label)}: {_md(bl.text)}\n\n")
        elif k == "meta":
            out.append(f"**{_md(bl.label)}:** {_md(bl.text)}  \n")
        elif k == "divider":
            out.append("\n---\n\n")
        elif k == "heading":
            out.append(f"\n## {_md(bl.text)}\n\n")
        elif k == "sub":
            out.append(f"\n### {_md(bl.text)}\n\n")
        elif k == "para":
            out.append(f"{_md(bl.text)}\n\n")
        elif k == "bullet":
            out.append(f"- {_md(bl.text)}\n")
        elif k == "num":
            out.append(f"{bl.number}. {_md(bl.text)}\n")
        elif k == "table":
            out.append("\n| " + " | ".join(_md(h) for h in bl.header) + " |\n")
            out.append("|" + "|".join("---" for _ in bl.header) + "|\n")
            out += ["| " + " | ".join(_md(c) for c in r) + " |\n" for r in bl.rows]
            out.append("\n")
        elif k == "utter":
            out.append(f"{MARK_SIGN + ' ' if bl.marked else ''}**{_md(bl.label)}** [{format_timestamp(bl.number)}]: {_md(bl.text)}\n\n")
        elif k == "remark":
            out.append(f"> **{_md(bl.label)}:** {_md(bl.text)}\n\n")
        elif k == "image":
            out.append(f"> *{_md(bl.text)}*" + (f"  \n> {_md(bl.label)}" if bl.label.strip() else "") + "\n\n")
        elif k == "sign":
            for role, name in bl.lines:
                out.append(f"\n{_md(SIGNATURE_LINE)}  \n{bl.text or SIGNATURE_PLACE_DATE}  \n**{_md(role)}**"
                           + (f" ({_md(name)})" if name else "") + "\n\n")
        elif k == "vermerk":
            out.append(f"\n{_md(bl.text)}\n\n")
        elif k == "note":
            if mindmap and mindmap.strip():
                out.append(f"\n## {MINDMAP_HEADING}\n\n```mermaid\n{mindmap.rstrip()}\n```\n\n")
            out.append(f"\n---\n\n*{_md(bl.text)}*\n")
    return re.sub(r"\n{3,}", "\n\n", "".join(out))


# ------------------------------------------------------------------ Word

def write_docx(blocks: list[Block], path: Path) -> Path:
    from docx import Document
    from docx.enum.table import WD_TABLE_ALIGNMENT
    from docx.oxml import OxmlElement
    from docx.oxml.ns import qn
    from docx.shared import Cm, Pt, RGBColor

    accent = RGBColor(0x1F, 0x4E, 0x79)
    grey = RGBColor(0x6B, 0x72, 0x80)
    doc = Document()
    sec = doc.sections[0]
    sec.page_width, sec.page_height = Cm(21.0), Cm(29.7)
    sec.left_margin = sec.right_margin = Cm(2.2)
    sec.top_margin = sec.bottom_margin = Cm(2.0)
    normal = doc.styles["Normal"]
    normal.font.name = "Calibri"
    normal.font.size = Pt(11)
    for st, size in (("Heading 1", 13.5), ("Heading 2", 11.5)):
        doc.styles[st].font.name = "Calibri"
        doc.styles[st].font.size = Pt(size)
        doc.styles[st].font.color.rgb = accent

    def shade(cell, hex_color: str):
        tcPr = cell._tc.get_or_add_tcPr()
        shd = OxmlElement("w:shd")
        shd.set(qn("w:val"), "clear")
        shd.set(qn("w:color"), "auto")
        shd.set(qn("w:fill"), hex_color)
        tcPr.append(shd)

    width = sec.page_width - sec.left_margin - sec.right_margin
    for bl in blocks:
        k = bl.kind
        if k == "title":
            p = doc.add_paragraph()
            r = p.add_run(bl.label.upper())
            r.font.size, r.font.bold, r.font.color.rgb = Pt(9.5), True, accent
            p.paragraph_format.space_after = Pt(0)
            p = doc.add_paragraph()
            r = p.add_run(bl.text)
            r.font.size, r.font.bold = Pt(20), True
        elif k == "meta":
            p = doc.add_paragraph()
            p.paragraph_format.space_after = Pt(1)
            r = p.add_run(bl.label + ": ")
            r.bold, r.font.color.rgb = True, grey
            p.add_run(bl.text)
        elif k == "divider":
            p = doc.add_paragraph()
            pPr = p._p.get_or_add_pPr()
            bdr = OxmlElement("w:pBdr")
            bottom = OxmlElement("w:bottom")
            for a, v in (("w:val", "single"), ("w:sz", "6"), ("w:space", "1"), ("w:color", "C7CDD6")):
                bottom.set(qn(a), v)
            bdr.append(bottom)
            pPr.append(bdr)
        elif k == "heading":
            doc.add_heading(bl.text, level=1)
        elif k == "sub":
            doc.add_heading(bl.text, level=2)
        elif k == "para":
            doc.add_paragraph(bl.text)
        elif k == "bullet":
            doc.add_paragraph(bl.text, style="List Bullet")
        elif k == "num":
            p = doc.add_paragraph()
            p.paragraph_format.left_indent = Cm(0.6)
            p.paragraph_format.first_line_indent = Cm(-0.6)
            p.add_run(f"{bl.number}.\t").bold = True
            p.add_run(bl.text)
        elif k == "table":
            t = doc.add_table(rows=1, cols=len(bl.header))
            t.style = "Table Grid"
            t.alignment = WD_TABLE_ALIGNMENT.CENTER
            for i, h in enumerate(bl.header):
                c = t.rows[0].cells[i]
                c.text = ""
                r = c.paragraphs[0].add_run(h)
                r.bold = True
                r.font.size = Pt(10)
                shade(c, "E8EEF5")
            for row in bl.rows:
                cells = t.add_row().cells
                for i, v in enumerate(row):
                    cells[i].text = ""
                    cells[i].paragraphs[0].add_run(v).font.size = Pt(10)
            for row in t.rows:
                for i, w in enumerate(bl.weights):
                    row.cells[i].width = int(width * w)
            doc.add_paragraph()
        elif k == "remark":
            p = doc.add_paragraph()
            p.paragraph_format.left_indent = Cm(0.5)
            p.add_run(bl.label + ": ").bold = True
            p.add_run(bl.text)
        elif k == "image":
            if bl.image:
                try:
                    p = doc.add_paragraph()
                    p.paragraph_format.left_indent = Cm(0.5)
                    p.paragraph_format.keep_with_next = True
                    _add_picture(p.add_run(), bl.image, width - Cm(0.5), Cm(9))
                except Exception:  # noqa: BLE001  (beschädigtes Bild: nur Beschriftung)
                    pass
            for line in (bl.text, bl.label):
                if line.strip():
                    p = doc.add_paragraph()
                    p.paragraph_format.left_indent = Cm(0.5)
                    r = p.add_run(line)
                    r.italic, r.font.size, r.font.color.rgb = True, Pt(9), grey
        elif k == "utter":
            p = doc.add_paragraph()
            if bl.marked:
                r = p.add_run(MARK_SIGN + " ")
                r.bold, r.font.color.rgb = True, RGBColor(0xD9, 0x77, 0x06)
            r = p.add_run(bl.label + " ")
            r.bold = True
            r = p.add_run(f"[{format_timestamp(bl.number)}]  ")
            r.font.size, r.font.color.rgb = Pt(9), grey
            p.add_run(bl.text)
        elif k == "sign":
            for role, name in bl.lines:
                doc.add_paragraph()
                doc.add_paragraph()
                doc.add_paragraph(SIGNATURE_LINE).paragraph_format.space_after = Pt(0)
                p = doc.add_paragraph()
                r = p.add_run((bl.text or SIGNATURE_PLACE_DATE) + "\n")
                r.font.size, r.font.color.rgb = Pt(9), grey
                p.add_run(_sig_label(role, name))
        elif k == "vermerk":
            p = doc.add_paragraph()
            p.paragraph_format.space_before = Pt(6)
            r = p.add_run(bl.text)
            r.bold = True
            for name, png in bl.images:
                import io
                try:
                    doc.add_picture(io.BytesIO(png), width=Cm(5))
                except Exception:  # noqa: BLE001  defektes Bild: Vermerk bleibt
                    continue
                q = doc.add_paragraph()
                rr = q.add_run(name)
                rr.font.size, rr.font.color.rgb = Pt(9), grey
        elif k == "note":
            doc.add_paragraph()
            p = doc.add_paragraph()
            r = p.add_run(bl.text)
            r.italic, r.font.size, r.font.color.rgb = True, Pt(8.5), grey
    path = Path(path)
    tmp = path.with_suffix(".tmp.docx")
    doc.save(tmp)
    tmp.replace(path)
    return path


def _image_size(path: str) -> tuple[int, int] | None:
    """Pixelmaße aus dem Dateikopf (PNG/JPEG), wie DocxWriter.imageSize der App."""
    b = Path(path).read_bytes()[:1 << 20]
    if len(b) > 24 and b[:4] == b"\x89PNG":
        return int.from_bytes(b[16:20], "big"), int.from_bytes(b[20:24], "big")
    if len(b) > 4 and b[0] == 0xFF and b[1] == 0xD8:
        i = 2
        while i + 9 < len(b):
            if b[i] != 0xFF:
                i += 1
                continue
            mk = b[i + 1]
            if mk == 0xD8 or mk == 0x01 or 0xD0 <= mk <= 0xD7:
                i += 2
                continue
            ln = int.from_bytes(b[i + 2:i + 4], "big")
            if 0xC0 <= mk <= 0xCF and mk not in (0xC4, 0xC8, 0xCC):
                return int.from_bytes(b[i + 7:i + 9], "big"), int.from_bytes(b[i + 5:i + 7], "big")
            i += 2 + ln
    return None


def _fit(path: str, max_w: float, max_h: float, per_px: float) -> tuple[float, float] | None:
    """Maße für die Ausgabe: per_px Einheiten je Pixel (96 dpi), höchstens max_w × max_h, Seitenverhältnis bleibt."""
    size = _image_size(path)
    if not size or size[0] <= 0 or size[1] <= 0:
        return None
    w, h = size
    scale = min(per_px, max_w / w, max_h / h)
    return w * scale, h * scale


def _add_picture(run, path: str, max_w, max_h) -> None:
    fit = _fit(path, int(max_w), int(max_h), 9525)
    if fit is None:
        return
    run.add_picture(path, width=int(fit[0]), height=int(fit[1]))


# ------------------------------------------------------------------ PDF

def _font_files() -> tuple[str, str, str] | None:
    cands = [
        (resource("fonts/DejaVuSans.ttf"), resource("fonts/DejaVuSans-Bold.ttf"), resource("fonts/DejaVuSans-Oblique.ttf")),
        (Path("C:/Windows/Fonts/arial.ttf"), Path("C:/Windows/Fonts/arialbd.ttf"), Path("C:/Windows/Fonts/ariali.ttf")),
        (Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"), Path("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"),
         Path("/usr/share/fonts/truetype/dejavu/DejaVuSans-Oblique.ttf")),
        (Path("/usr/share/fonts/truetype/freefont/FreeSans.ttf"), Path("/usr/share/fonts/truetype/freefont/FreeSansBold.ttf"),
         Path("/usr/share/fonts/truetype/freefont/FreeSansOblique.ttf")),
    ]
    for c in cands:
        if all(p.exists() for p in c):
            return tuple(str(p) for p in c)  # type: ignore[return-value]
    return None


def write_pdf(blocks: list[Block], path: Path, title: str, page: str = "Seite") -> Path:
    from fpdf import FPDF, FontFace
    from fpdf.enums import XPos, YPos

    fonts = _font_files()

    class Doc(FPDF):
        def footer(self):
            self.set_y(-12)
            self.set_font(F, "", 8)
            self.set_text_color(120, 120, 120)
            self.cell(0, 6, f"{title} – {page} {self.page_no()}/{{nb}}", align="C")

    pdf = Doc(format="A4")
    if fonts:
        pdf.add_font("pk", "", fonts[0])
        pdf.add_font("pk", "B", fonts[1])
        pdf.add_font("pk", "I", fonts[2])
        F = "pk"
    else:
        F = "helvetica"
    check = "✓" if fonts and "dejavu" in fonts[0].lower() else "ja"

    def txt(s: str) -> str:
        if fonts:
            return s
        return s.encode("latin-1", "replace").decode("latin-1")

    pdf.set_margins(20, 18, 20)
    pdf.set_auto_page_break(True, 18)
    pdf.set_title(title)
    pdf.set_creator("Protokoll KI")
    pdf.add_page()
    W = pdf.w - pdf.l_margin - pdf.r_margin
    accent = (31, 78, 121)
    nl = {"new_x": XPos.LMARGIN, "new_y": YPos.NEXT}

    for bl in blocks:
        k = bl.kind
        pdf.set_text_color(20, 20, 20)
        if k == "title":
            pdf.set_font(F, "B", 9)
            pdf.set_text_color(*accent)
            pdf.cell(W, 5, txt(bl.label.upper()), **nl)
            pdf.set_text_color(20, 20, 20)
            pdf.set_font(F, "B", 18)
            pdf.multi_cell(W, 8, txt(bl.text), **nl)
            pdf.ln(2)
        elif k == "meta":
            pdf.set_font(F, "B", 10)
            pdf.set_text_color(107, 114, 128)
            lw = pdf.get_string_width(txt(bl.label + ": ")) + 1
            pdf.cell(lw, 5.5, txt(bl.label + ": "))
            pdf.set_font(F, "", 10)
            pdf.set_text_color(20, 20, 20)
            pdf.multi_cell(W - lw, 5.5, txt(bl.text), **nl)
        elif k == "divider":
            pdf.ln(2)
            pdf.set_draw_color(199, 205, 214)
            pdf.line(pdf.l_margin, pdf.get_y(), pdf.l_margin + W, pdf.get_y())
            pdf.ln(3)
        elif k == "heading":
            if pdf.get_y() > pdf.h - 45:
                pdf.add_page()
            pdf.ln(3)
            pdf.set_font(F, "B", 13)
            pdf.set_text_color(*accent)
            pdf.multi_cell(W, 7, txt(bl.text), **nl)
            pdf.ln(1)
        elif k == "sub":
            if pdf.get_y() > pdf.h - 35:
                pdf.add_page()
            pdf.ln(1.5)
            pdf.set_font(F, "B", 11)
            pdf.multi_cell(W, 6, txt(bl.text), **nl)
        elif k == "para":
            pdf.set_font(F, "", 10.5)
            pdf.multi_cell(W, 5.5, txt(bl.text), **nl)
            pdf.ln(1)
        elif k in ("bullet", "num"):
            pdf.set_font(F, "B" if k == "num" else "", 10.5)
            mark = f"{bl.number}." if k == "num" else "•"
            pdf.cell(6, 5.5, txt(mark))
            pdf.set_font(F, "", 10.5)
            pdf.multi_cell(W - 6, 5.5, txt(bl.text), **nl)
            pdf.ln(0.8)
        elif k == "table":
            pdf.set_font(F, "", 9.5)
            widths = tuple(w * W for w in bl.weights)
            head = FontFace(family=F, emphasis="BOLD", color=(20, 20, 20), fill_color=(232, 238, 245))
            with pdf.table(col_widths=widths, line_height=5.2, text_align="LEFT", padding=1.6,
                           headings_style=head, borders_layout="HORIZONTAL_LINES",
                           first_row_as_headings=True) as table:
                r = table.row()
                for h in bl.header:
                    r.cell(txt(h))
                for row in bl.rows:
                    r = table.row()
                    for v in row:
                        r.cell(txt(check if v == "✓" else v))
            pdf.ln(2)
        elif k == "remark":
            pdf.set_x(pdf.l_margin + 4)
            pdf.set_font(F, "B", 10)
            pdf.write(5.2, txt(bl.label + ": "))
            pdf.set_font(F, "", 10)
            pdf.write(5.2, txt(bl.text))
            pdf.ln(7)
        elif k == "image":
            if bl.image:
                fit = None
                try:
                    fit = _fit(bl.image, W - 4, 105.0, 25.4 / 96)     # mm; höchstens etwa 300 pt hoch
                except OSError:
                    pass
                if fit is not None:
                    if pdf.get_y() + fit[1] > pdf.h - 25:
                        pdf.add_page()
                    try:
                        pdf.image(bl.image, x=pdf.l_margin + 4, y=pdf.get_y(), w=fit[0], h=fit[1])
                        pdf.set_y(pdf.get_y() + fit[1] + 1.5)
                    except Exception:  # noqa: BLE001
                        pass
            pdf.set_font(F, "I", 9)
            pdf.set_text_color(107, 114, 128)
            for line in (bl.text, bl.label):
                if line.strip():
                    pdf.set_x(pdf.l_margin + 4)
                    pdf.multi_cell(W - 4, 4.6, txt(line), **nl)
            pdf.ln(1.5)
        elif k == "utter":
            if bl.marked:
                pdf.set_font(F, "B", 10)
                pdf.set_text_color(217, 119, 6)
                pdf.write(5.2, MARK_SIGN + " " if fonts else "* ")
                pdf.set_text_color(20, 20, 20)
            pdf.set_font(F, "B", 10)
            label = f"{bl.label}  "
            pdf.write(5.2, txt(label))
            pdf.set_font(F, "", 8.5)
            pdf.set_text_color(107, 114, 128)
            pdf.write(5.2, txt(f"[{format_timestamp(bl.number)}]  "))
            pdf.set_text_color(20, 20, 20)
            pdf.set_font(F, "", 10)
            pdf.write(5.2, txt(bl.text))
            pdf.ln(7)
        elif k == "sign":
            if pdf.get_y() > pdf.h - 70:
                pdf.add_page()
            for role, name in bl.lines:
                pdf.ln(14)
                pdf.set_font(F, "", 10)
                pdf.cell(W, 5, SIGNATURE_LINE, **nl)
                pdf.set_font(F, "", 8.5)
                pdf.set_text_color(107, 114, 128)
                pdf.cell(W, 4.5, bl.text or SIGNATURE_PLACE_DATE, **nl)
                pdf.set_text_color(20, 20, 20)
                pdf.set_font(F, "", 10)
                pdf.cell(W, 5, txt(_sig_label(role, name)), **nl)
        elif k == "vermerk":
            pdf.ln(3)
            pdf.set_font(F, "B", 10)
            pdf.multi_cell(W, 5.5, txt(bl.text), **nl)
            for name, png in bl.images:
                import io
                if pdf.get_y() > pdf.h - 45:
                    pdf.add_page()
                try:
                    pdf.image(io.BytesIO(png), x=pdf.l_margin, w=50)
                except Exception:  # noqa: BLE001  defektes Bild: Vermerk bleibt
                    continue
                pdf.set_font(F, "", 8.5)
                pdf.set_text_color(107, 114, 128)
                pdf.cell(W, 4.5, txt(name), **nl)
                pdf.set_text_color(20, 20, 20)
        elif k == "note":
            pdf.ln(5)
            pdf.set_font(F, "I", 8.5)
            pdf.set_text_color(107, 114, 128)
            pdf.multi_cell(W, 4.5, txt(bl.text), **nl)
    path = Path(path)
    tmp = path.with_suffix(".tmp.pdf")
    pdf.output(str(tmp))
    tmp.replace(path)
    return path


def export_all(m: Meeting, folder: Path, organization: str = "", custom=None, note: str = "",
               photo_dir: Path | None = None, evidence: bool = False) -> dict[str, Path]:
    folder.mkdir(parents=True, exist_ok=True)
    blocks = build_blocks(m, organization, custom, note, photo_dir, evidence)
    base = sanitize_file_name(m.title)
    out = {
        "docx": write_docx(blocks, folder / f"{base}.docx"),
        "pdf": write_pdf(blocks, folder / f"{base}.pdf", m.title or ("Minutes" if m.language == "en" else "Protokoll"),
                         "Page" if m.language == "en" else "Seite"),
    }
    md = folder / f"{base}.md"
    md.write_text(render_markdown(blocks, mindmap_mermaid(m)), encoding="utf-8")
    out["md"] = md
    out.update(export_extras(m, folder))
    if m.tasks:
        # Aufgabenliste für Excel, Planner oder Notion (nur Datei, nichts verlässt den PC)
        out["csv"] = write_tasks_csv(m, folder / f"{base} (Aufgaben).csv")
    if m.versions:                      # weitere Fassungen: je eine eigene Datei (ohne Fassungen: nichts Neues)
        out.update(export_versions(m, folder))
    return out


# ------------------------------------------------------------------ geschwärzte Ausgabe

REDACTED_SUFFIX = " (geschwärzt)"


def export_redacted(m: Meeting, folder: Path, organization: str = "", custom=None, note: str = "",
                    terms: list[str] | None = None, keep: list[str] | None = None,
                    extra_terms: list[str] | None = None) -> dict[str, Path]:
    """„Geschwärzt exportieren“: Word, PDF und Markdown mit geschwärzten Texten (redact.py, wie die App),
    dazu die weiteren Fassungen. Dateiname aus dem geschwärzten Titel, damit auch er keinen Namen verrät.
    Rückgabe mit Schlüsseln „redacted-…“ (stehen in den Ausgabedateien und werden mit gelöscht)."""
    from . import redact
    r = redact.redact(m, extra_terms, keep, terms)
    folder.mkdir(parents=True, exist_ok=True)
    blocks = build_blocks(r, organization, custom, note)
    base = sanitize_file_name(sanitize_file_name(r.title) + REDACTED_SUFFIX)
    out = {
        "redacted-docx": write_docx(blocks, folder / f"{base}.docx"),
        "redacted-pdf": write_pdf(blocks, folder / f"{base}.pdf", r.title or "Protokoll",
                                  "Page" if r.language == "en" else "Seite"),
    }
    md = folder / f"{base}.md"
    md.write_text(render_markdown(blocks, mindmap_mermaid(r)), encoding="utf-8")
    out["redacted-md"] = md
    for i, v in enumerate(r.versions):
        if not v.text.strip():
            continue
        vb = version_blocks(r, v)
        vp = folder / f"{sanitize_file_name(version_file_base(r, v) + REDACTED_SUFFIX)}.md"
        vp.write_text(render_markdown(vb), encoding="utf-8")
        out[f"redacted-version{i + 1}-md"] = vp
    return out


# ------------------------------------------------------------------ weitere Fassungen

def version_file_base(m: Meeting, v) -> str:
    """Dateiname einer Fassung ohne Endung, z. B. „Teamsitzung (Englisch)“ oder „Teamsitzung (Kurzfassung)“."""
    from . import versions
    return sanitize_file_name(f"{sanitize_file_name(m.title)} ({versions.label(v)})")


_MD_NUM = re.compile(r"^(\d{1,3})[.)]\s+(.*)$")


def version_blocks(m: Meeting, v) -> list[Block]:
    """Fassung als Abschnitte: Titel, Datum, Text (Überschriften „##“, Listen „-“/„1.“), Hinweis."""
    from . import versions
    lines = v.text.strip().split("\n")
    first = lines[0].strip() if lines else ""
    if first.startswith("# ") and ": " in first:        # Übersetzung: übersetzte Art und Titel
        kind, title = first[2:].split(": ", 1)
        lines = lines[1:]
    else:
        kind, title = versions.label(v), m.title or "Besprechung"
    b = [Block("title", title, kind), Block("meta", f"{_dt(m.created_at):%d.%m.%Y}", "Datum"), Block("divider")]
    for raw in lines:
        line = raw.strip()
        if not line:
            continue
        num = _MD_NUM.match(line)
        if line.startswith("### "):
            b.append(Block("sub", line[4:].strip()))
        elif line.startswith("## ") or line.startswith("# "):
            b.append(Block("heading", line.lstrip("#").strip()))
        elif line[:2] in ("- ", "* ", "• "):
            b.append(Block("bullet", line[2:].strip()))
        elif num:
            b.append(Block("num", num.group(2).strip(), number=int(num.group(1))))
        else:
            b.append(Block("para", line))
    b.append(Block("note", FOOTER_NOTE))
    return b


def export_versions(m: Meeting, folder: Path) -> dict[str, Path]:
    """Je Fassung eine Markdown-Datei, Übersetzungen zusätzlich als Word-Dokument, Fachsystem-Entwürfe
    (Pflegebericht, Hilfeplan, Arztbrief, Übergabe) zusätzlich als Text fürs Fachsystem (.txt, ohne
    Markdown, Windows-Zeilenenden) zum Einfügen in Pflege-, Praxis- oder Jugendhilfesoftware."""
    from . import versions
    out: dict[str, Path] = {}
    for i, v in enumerate(m.versions):
        if not v.text.strip():
            continue
        base = version_file_base(m, v)
        blocks = version_blocks(m, v)
        md = folder / f"{base}.md"
        md.write_text(render_markdown(blocks), encoding="utf-8")
        out[f"version{i + 1}-md"] = md
        if v.kind == "uebersetzung":
            out[f"version{i + 1}-docx"] = write_docx(blocks, folder / f"{base}.docx")
        if v.kind in versions.FACH_KINDS:
            txt = folder / f"{base}.txt"
            txt.write_bytes(versions.to_fachsystem_text(v.text, crlf=True).encode("utf-8-sig"))
            out[f"version{i + 1}-txt"] = txt
    return out


def export_extras(m: Meeting, folder: Path) -> dict[str, Path]:
    """Untertitel, Kalender und Mindmap (nur wenn es dafür Inhalte gibt). Als Bytes geschrieben,
    damit Windows die Zeilenenden nicht verändert (SRT/ICS: CRLF)."""
    from . import extras
    base = sanitize_file_name(m.title)
    out: dict[str, Path] = {}

    def put(key: str, name: str, data: bytes) -> None:
        p = folder / name
        tmp = p.with_name(p.name + ".tmp")
        tmp.write_bytes(data)
        tmp.replace(p)
        out[key] = p

    for stale in (f"{base}.srt", f"{base}.vtt", f"{base}-Termine.ics", f"{base}-Mindmap.svg"):
        (folder / stale).unlink(missing_ok=True)
    if extras.subtitles_available(m):
        put("srt", f"{base}.srt", extras.srt(m).encode("utf-8-sig"))
        put("vtt", f"{base}.vtt", extras.vtt(m).encode("utf-8"))
    if extras.ics_available(m):
        put("ics", f"{base}-Termine.ics", extras.ics(m).encode("utf-8"))
    if extras.mindmap_available(m):
        put("svg", f"{base}-Mindmap.svg", extras.mindmap_svg(m).encode("utf-8"))
    return out


if __name__ == "__main__" and len(sys.argv) > 1:  # pragma: no cover
    print(_font_files())
