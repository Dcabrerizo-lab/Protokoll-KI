"""Untertitel (SRT/WebVTT), Kalender (ICS) und Mindmap (SVG).

Port von export/Subtitles.kt, export/CalendarIcs.kt und export/Mindmap.kt der App – gleiche Regeln,
gleiche Ausgabe. Keine zusätzlichen Abhängigkeiten (die Mindmap wird als SVG geschrieben; die
Textbreiten werden geschätzt).
"""
from __future__ import annotations

import re
from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta, timezone, tzinfo

from . import dates
from .model import Meeting, TaskItem

CRLF = "\r\n"
_WS = re.compile(r"\s+")

# ================================================================ Untertitel

MAX_LINE = 42
MAX_LINES = 2
_SENTENCE_BREAK_MIN = 30
_CHARS_PER_SEC = 15.0


@dataclass
class Cue:
    start: float
    end: float
    lines: list[str]


def subtitles_available(m: Meeting) -> bool:
    """Nur mit echten Zeitstempeln – importierte Protokolle haben keine."""
    return m.imported_from is None and any(s.text.strip() and s.end > 0 for s in m.segments)


def _fits(words: list[str]) -> bool:
    lines, ln = 1, 0
    for w in words:
        if ln == 0:
            ln = len(w)
        elif ln + 1 + len(w) <= MAX_LINE:
            ln += 1 + len(w)
        else:
            lines += 1
            ln = len(w)
    return lines <= MAX_LINES


def _balance(words: list[str]) -> list[str]:
    one = " ".join(words)
    if len(one) <= MAX_LINE:
        return [one]
    best, best_score = None, float("inf")
    for k in range(1, len(words)):
        a, b = " ".join(words[:k]), " ".join(words[k:])
        if len(a) > MAX_LINE or len(b) > MAX_LINE:
            continue
        score = max(len(a), len(b)) - (4.0 if a[-1] in ",;:.!?" else 0.0)
        if score < best_score:
            best, best_score = [a, b], score
    return best or [one]


def chunk(text: str) -> list[list[str]]:
    words: list[str] = []
    for w in text.split(" "):
        if w:
            words += [w[i:i + MAX_LINE] for i in range(0, len(w), MAX_LINE)]
    out: list[list[str]] = []
    cur: list[str] = []
    for w in words:
        if cur and not _fits(cur + [w]):
            out.append(_balance(cur))
            cur = []
        cur.append(w)
        if w[-1] in ".!?" and len(" ".join(cur)) >= _SENTENCE_BREAK_MIN:
            out.append(_balance(cur))
            cur = []
    if cur:
        out.append(_balance(cur))
    return out


def cues(m: Meeting) -> list[Cue]:
    segs = [s for s in m.segments if s.text.strip()]
    out: list[Cue] = []
    for i, seg in enumerate(segs):
        text = _WS.sub(" ", seg.text).strip()
        speaker = _WS.sub(" ", m.speaker_name(seg.speaker_id)).strip()
        full = f"{speaker}: {text}" if speaker else text
        chunks = chunk(full)
        if not chunks:
            continue
        start = max(0.0, float(seg.start))
        end = float(seg.end)
        if end <= start:
            end = start + max(1.5, len(full) / _CHARS_PER_SEC)
        if i + 1 < len(segs):
            nxt = float(segs[i + 1].start)
            if start < nxt < end:
                end = nxt
        if end - start < 0.001:
            end = start + 0.001
        weights = [max(1, sum(len(x) for x in c)) for c in chunks]
        total = float(sum(weights))
        t, acc = start, 0
        for k, lines in enumerate(chunks):
            acc += weights[k]
            c_end = end if k == len(chunks) - 1 else start + (end - start) * acc / total
            out.append(Cue(t, c_end, lines))
            t = c_end
    return out


def _time(sec: float, sep: str) -> str:
    ms = 0 if sec != sec or sec < 0 else int(sec * 1000 + 0.5)
    return f"{ms // 3_600_000:02d}:{ms % 3_600_000 // 60_000:02d}:{ms % 60_000 // 1000:02d}{sep}{ms % 1000:03d}"


def srt(m: Meeting) -> str:
    """SubRip, Zeilenende CRLF."""
    parts = []
    for i, c in enumerate(cues(m), 1):
        body = CRLF.join(x.replace("-->", "->") for x in c.lines)
        parts.append(f"{i}{CRLF}{_time(c.start, ',')} --> {_time(c.end, ',')}{CRLF}{body}{CRLF}{CRLF}")
    return "".join(parts)


def _vtt_escape(s: str) -> str:
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def vtt(m: Meeting) -> str:
    parts = ["WEBVTT\n\n"]
    for i, c in enumerate(cues(m), 1):
        body = "\n".join(_vtt_escape(x) for x in c.lines)
        parts.append(f"{i}\n{_time(c.start, '.')} --> {_time(c.end, '.')}\n{body}\n\n")
    return "".join(parts)


# ================================================================ Kalender (RFC 5545)
# Ganztägige VEVENTs statt VTODO: Google-/Samsung-Kalender und Outlook-Import übernehmen
# Termine zuverlässig, Aufgaben (VTODO) werden von vielen Kalendern beim Import übersprungen.

_UID_DOMAIN = "protokoll-ki"
_FOOTER = "Erstellt mit Protokoll KI (offline)."


@dataclass
class NextMeeting:
    date: date
    time: time | None
    source: str


def _meeting_date(m: Meeting, tz: tzinfo | None) -> date:
    dt = datetime.fromtimestamp(m.created_at / 1000, tz) if tz else datetime.fromtimestamp(m.created_at / 1000)
    return dt.date()


def _is_open(v: str) -> bool:
    return not v.strip() or v.strip().lower() == "offen"


def dated_tasks(m: Meeting, tz: tzinfo | None = None) -> list[tuple[TaskItem, date]]:
    day = _meeting_date(m, tz)
    out = []
    for t in m.tasks:
        if t.done or not t.text.strip():
            continue
        d = dates.parse(t.due, day)
        if d is not None:
            out.append((t, d))
    return sorted(out, key=lambda x: x[1])


_KEYWORD = re.compile(
    r"(?:nächste[nrsm]?|kommende[nrsm]?)\s+(?:[^\W\d_]+\s+)?[^\W\d_]*(?:besprechung|sitzung|treffen|termin|runde|"
    r"versammlung|meeting|jour fixe)"
    r"|folge(?:termin|sitzung|besprechung|treffen)"
    r"|(?:treffen|sehen)\s+(?:wir\s+)?uns\s+(?:wieder|erneut|das nächste mal|am)", re.IGNORECASE)
_SENTENCE_END = re.compile(r"(?<!\d)[.!?;](?=\s|$)|\n")
_TIME = re.compile(r"\b(?:um\s+)?([01]?\d|2[0-3])(?:[:.]([0-5]\d))?\s*uhr\b|\bum\s+([01]?\d|2[0-3])[:.]([0-5]\d)\b",
                   re.IGNORECASE)


def _parse_next(part: str, day: date):
    tm = _TIME.search(part)
    t = None
    rest = part
    if tm:
        h = int(tm.group(1) or tm.group(3))
        mi = int(tm.group(2) or tm.group(4) or 0)
        t = time(h, mi)
        rest = part[:tm.start()] + part[tm.end():]
    d = dates.parse(rest, day)
    if d is None or d <= day or d > day + timedelta(days=366):
        return None
    return d, t


def find_next(text: str, day: date) -> NextMeeting | None:
    if not text.strip():
        return None
    ends = list(_SENTENCE_END.finditer(text))
    for k in _KEYWORD.finditer(text):
        before = [e for e in ends if e.end() - 1 < k.start()]
        s_start = before[-1].end() if before else 0
        after = [e for e in ends if e.start() >= k.end()]
        s_end = after[0].start() if after else len(text)
        for part in (text[k.start():s_end], text[s_start:s_end]):
            r = _parse_next(part, day)
            if r:
                return NextMeeting(r[0], r[1], text[s_start:s_end].strip())
    return None


def detect_next_meeting(m: Meeting, tz: tzinfo | None = None) -> NextMeeting | None:
    day = _meeting_date(m, tz)
    s = m.summary
    texts = s.decisions + s.open_points + [p for t in s.topics for p in t.points] + [s.overview]
    for t in texts:
        r = find_next(t, day)
        if r:
            return r
    for seg in reversed(m.segments):
        r = find_next(seg.text, day)
        if r:
            return r
    return None


def ics_available(m: Meeting, tz: tzinfo | None = None) -> bool:
    return bool(dated_tasks(m, tz)) or detect_next_meeting(m, tz) is not None


def ics_escape(s: str) -> str:
    s = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
    s = s.replace("\r\n", "\\n").replace("\r", "\\n").replace("\n", "\\n")
    return "".join(" " if (c < " " and c != "\t") else c for c in s)


def ics_fold(line: str) -> str:
    """Nach höchstens 75 Byte (UTF-8) falten, nie mitten in einem Zeichen."""
    out, n = [], 0
    for ch in line:
        b = len(ch.encode("utf-8"))
        if n + b > 75:
            out.append(CRLF + " ")
            n = 1
        out.append(ch)
        n += b
    return "".join(out)


def _uid_part(s: str) -> str:
    return re.sub(r"[^A-Za-z0-9._-]", "-", s) or "x"


def _utc(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).strftime("%Y%m%dT%H%M%SZ")


def ics(m: Meeting, tz: tzinfo | None = None, now: datetime | None = None) -> str:
    now = now or datetime.now(timezone.utc)
    title = m.title.strip() or "Besprechung"
    day = _meeting_date(m, tz)
    origin = f"Aus der Besprechung „{title}“ vom {day:%d.%m.%Y}."
    stamp = _utc(now)
    lines = ["BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Protokoll KI//Protokoll KI//DE", "CALSCALE:GREGORIAN",
             "METHOD:PUBLISH", "X-WR-CALNAME:" + ics_escape(title)]
    for t, d in dated_tasks(m, tz):
        owner = None if _is_open(t.owner) else t.owner.strip()
        summary = "Frist: " + t.text.strip() + (f" – {owner}" if owner else "")
        desc = "\n".join([f"Aufgabe: {t.text.strip()}", f"Verantwortlich: {owner or 'offen'}",
                          f"Frist laut Protokoll: {t.due.strip()}", origin, _FOOTER])
        lines += ["BEGIN:VEVENT", f"UID:{_uid_part(t.id)}@{_UID_DOMAIN}", f"DTSTAMP:{stamp}",
                  f"DTSTART;VALUE=DATE:{d:%Y%m%d}", f"DTEND;VALUE=DATE:{d + timedelta(days=1):%Y%m%d}",
                  "SUMMARY:" + ics_escape(summary), "DESCRIPTION:" + ics_escape(desc),
                  "CATEGORIES:Aufgabe", "TRANSP:TRANSPARENT", "END:VEVENT"]
    n = detect_next_meeting(m, tz)
    if n:
        lines += ["BEGIN:VEVENT", f"UID:{_uid_part(m.id)}-folgetermin@{_UID_DOMAIN}", f"DTSTAMP:{stamp}"]
        if n.time is not None:
            local = datetime.combine(n.date, n.time)
            start = local.replace(tzinfo=tz) if tz else local.astimezone()
            lines += [f"DTSTART:{_utc(start)}", f"DTEND:{_utc(start + timedelta(hours=1))}"]
        else:
            lines += [f"DTSTART;VALUE=DATE:{n.date:%Y%m%d}",
                      f"DTEND;VALUE=DATE:{n.date + timedelta(days=1):%Y%m%d}", "TRANSP:TRANSPARENT"]
        lines.append("SUMMARY:" + ics_escape(f"Folgetermin: {title}"))
        if m.location.strip():
            lines.append("LOCATION:" + ics_escape(m.location.strip()))
        lines.append("DESCRIPTION:" + ics_escape(
            f"Im Protokoll erkannt: „{n.source}“\nBitte Datum und Uhrzeit prüfen.\n{origin}\n{_FOOTER}"))
        lines += ["CATEGORIES:Besprechung", "END:VEVENT"]
    lines.append("END:VCALENDAR")
    return "".join(ics_fold(x) + CRLF for x in lines)


# ================================================================ Mindmap (SVG)

MAX_LEAVES = 6
MAX_TASK_LEAVES = 8


@dataclass
class Branch:
    title: str
    kind: str                   # TOPIC DECISIONS OPEN TASKS
    leaves: list[str]


def _limit(items: list[str], mx: int) -> list[str]:
    return items if len(items) <= mx else items[:mx - 1] + [f"+ {len(items) - mx + 1} weitere"]


def mindmap_model(m: Meeting) -> tuple[str, list[Branch]]:
    s = m.summary
    out: list[Branch] = []
    for t in s.topics:
        pts = [p.strip() for p in t.points if p.strip()]
        if t.title.strip() or pts:
            out.append(Branch(t.title.strip() or "Thema", "TOPIC", _limit(pts, MAX_LEAVES)))
    dec = [d.strip() for d in s.decisions if d.strip()]
    if dec:
        out.append(Branch("Beschlüsse", "DECISIONS", _limit(dec, MAX_LEAVES)))
    op = [d.strip() for d in s.open_points if d.strip()]
    if op:
        out.append(Branch("Offene Punkte", "OPEN", _limit(op, MAX_LEAVES)))
    tasks = []
    for t in m.tasks:
        if not t.text.strip():
            continue
        extra = [v.strip() for v in (t.owner, t.due) if not _is_open(v)]
        tasks.append(("✓ " if t.done else "") + t.text.strip() + (f" ({', '.join(extra)})" if extra else ""))
    if tasks:
        out.append(Branch("Aufgaben", "TASKS", _limit(tasks, MAX_TASK_LEAVES)))
    return m.title.strip() or "Besprechung", out


@dataclass(frozen=True)
class Style:
    size: float
    bold: bool
    max_w: float
    max_lines: int
    pad_x: float
    pad_y: float
    centered: bool
    radius: float


ROOT = Style(18, True, 220, 3, 18, 14, True, 18)
BRANCH = Style(15, True, 170, 2, 14, 9, True, 14)
LEAF = Style(13, False, 210, 3, 10, 7, False, 9)

_NARROW = set("iljtfrI.,:;!|'()[] ")
_WIDE = set("mwMWÄÖÜ@%")


def text_width(s: str, size: float, bold: bool) -> float:
    """Geschätzte Breite in einer serifenlosen Schrift (bewusst eher großzügig)."""
    w = 0.0
    for c in s:
        if c in _NARROW:
            w += 0.32
        elif c in _WIDE:
            w += 0.86
        elif c.isupper() or c.isdigit():
            w += 0.64
        else:
            w += 0.54
    return w * size * (1.07 if bold else 1.0)


def wrap(text: str, st: Style) -> list[str]:
    def w(x: str) -> float:
        return text_width(x, st.size, st.bold)
    words = [x for x in _WS.sub(" ", text).strip().split(" ") if x]
    lines: list[str] = []
    cur = ""
    for word in words:
        cand = word if not cur else f"{cur} {word}"
        if w(cand) <= st.max_w:
            cur = cand
            continue
        if cur:
            lines.append(cur)
        rest = word
        while w(rest) > st.max_w and len(rest) > 1:
            n = len(rest) - 1
            while n > 1 and w(rest[:n] + "-") > st.max_w:
                n -= 1
            lines.append(rest[:n] + "-")
            rest = rest[n:]
        cur = rest
    if cur:
        lines.append(cur)
    if not lines:
        return [""]
    if len(lines) <= st.max_lines:
        return lines
    kept = lines[:st.max_lines]
    last = kept[-1]
    while last and w(last + "…") > st.max_w:
        last = last[:-1]
    kept[-1] = last.rstrip(" ,;:-") + "…"
    return kept


@dataclass
class Node:
    x: float
    y: float
    w: float
    h: float
    lines: list[str]
    style: Style
    branch: int


@dataclass
class Layout:
    nodes: list[Node] = field(default_factory=list)
    edges: list[tuple[float, float, float, float, int, bool]] = field(default_factory=list)
    width: float = 0
    height: float = 0
    kinds: list[str] = field(default_factory=list)


def _lh(st: Style) -> float:
    return st.size * 1.3


def mindmap_layout(title: str, branches: list[Branch], two_sided: bool = True) -> Layout:
    margin, gap_root, gap_leaf, leaf_sp, branch_sp = 24.0, 56.0, 36.0, 8.0, 22.0

    def box(text: str, st: Style):
        lines = wrap(text, st)
        tw = max((text_width(x, st.size, st.bold) for x in lines), default=0.0)
        return lines, min(tw, st.max_w) + 2 * st.pad_x, len(lines) * _lh(st) + 2 * st.pad_y

    root = box(title, ROOT)
    subs = []
    for i, b in enumerate(branches):
        head = box(b.title, BRANCH)
        leaves = [box(x, LEAF) for x in b.leaves]
        leaves_h = sum(x[2] for x in leaves) + leaf_sp * max(0, len(leaves) - 1)
        subs.append({"idx": i, "head": head, "leaves": leaves, "leaves_h": leaves_h, "height": max(head[2], leaves_h)})
    total = sum(s["height"] for s in subs)
    right, left, acc = [], [], 0.0
    for s in subs:
        if not left and (not two_sided or not right or acc + s["height"] / 2 <= total / 2):
            right.append(s)
            acc += s["height"]
        else:
            left.append(s)
    lay = Layout(kinds=[b.kind for b in branches])
    rw, rh = root[1], root[2]
    lay.nodes.append(Node(-rw / 2, -rh / 2, rw, rh, root[0], ROOT, -1))

    def place(side, d):
        if not side:
            return
        col_h = sum(s["height"] for s in side) + branch_sp * (len(side) - 1)
        top = -col_h / 2
        head_w = max(s["head"][1] for s in side)
        for s in side:
            cy = top + s["height"] / 2
            hl, hw, hh = s["head"]
            hx = rw / 2 + gap_root if d > 0 else -rw / 2 - gap_root - hw
            lay.nodes.append(Node(hx, cy - hh / 2, hw, hh, hl, BRANCH, s["idx"]))
            lay.edges.append((d * rw / 2, 0.0, hx if d > 0 else hx + hw, cy, s["idx"], True))
            x0 = rw / 2 + gap_root + head_w + gap_leaf if d > 0 else -rw / 2 - gap_root - head_w - gap_leaf
            ly = cy - s["leaves_h"] / 2
            for ll, lw, lh in s["leaves"]:
                lx = x0 if d > 0 else x0 - lw
                lay.nodes.append(Node(lx, ly, lw, lh, ll, LEAF, s["idx"]))
                lay.edges.append((hx + hw if d > 0 else hx, cy, lx if d > 0 else lx + lw, ly + lh / 2, s["idx"], False))
                ly += lh + leaf_sp
            top += s["height"] + branch_sp

    place(right, 1)
    place(left, -1)
    min_x = min(n.x for n in lay.nodes)
    min_y = min(n.y for n in lay.nodes)
    max_x = max(n.x + n.w for n in lay.nodes)
    max_y = max(n.y + n.h for n in lay.nodes)
    dx, dy = margin - min_x, margin - min_y
    for n in lay.nodes:
        n.x += dx
        n.y += dy
    lay.edges = [(a + dx, b + dy, c + dx, e + dy, i, t) for a, b, c, e, i, t in lay.edges]
    lay.width = max_x - min_x + 2 * margin
    lay.height = max_y - min_y + 2 * margin
    return lay


# Farben wie MindmapColors.LIGHT der App
_TOPICS = ["#4F46E5", "#0F766E", "#C2410C", "#BE185D", "#0369A1", "#7E22CE", "#A16207", "#4D7C0F"]
_FIXED = {"DECISIONS": "#15803D", "OPEN": "#D97706", "TASKS": "#334155"}


def _branch_color(lay: Layout, i: int) -> str:
    kind = lay.kinds[i] if 0 <= i < len(lay.kinds) else "TOPIC"
    if kind in _FIXED:
        return _FIXED[kind]
    return _TOPICS[sum(1 for k in lay.kinds[:i] if k == "TOPIC") % len(_TOPICS)]


def _rgb(h: str) -> tuple[int, int, int]:
    return int(h[1:3], 16), int(h[3:5], 16), int(h[5:7], 16)


def _luminance(h: str) -> float:
    def ch(v: int) -> float:
        s = v / 255
        return s / 12.92 if s <= 0.03928 else ((s + 0.055) / 1.055) ** 2.4
    r, g, b = _rgb(h)
    return 0.2126 * ch(r) + 0.7152 * ch(g) + 0.0722 * ch(b)


def _tint(h: str, a: float = 0.12) -> str:
    r, g, b = _rgb(h)
    return "#%02X%02X%02X" % tuple(int(255 * (1 - a) + v * a) for v in (r, g, b))


def _xml(s: str) -> str:
    s = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")
    return "".join(" " if (c < " " and c != "\t") else c for c in s)


def _f(v: float) -> str:
    r = round(v, 1)
    return str(int(r)) if r == int(r) else str(r)


def mindmap_available(m: Meeting) -> bool:
    return bool(mindmap_model(m)[1])


def mindmap_svg(m: Meeting, two_sided: bool = True) -> str:
    title, branches = mindmap_model(m)
    lay = mindmap_layout(title, branches, two_sided)
    w, h = _f(lay.width), _f(lay.height)
    out = ['<?xml version="1.0" encoding="UTF-8"?>\n',
           f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}" '
           "font-family=\"Roboto, 'Segoe UI', Arial, Helvetica, sans-serif\">\n",
           f"<title>{_xml(title)}</title>\n", '<rect width="100%" height="100%" fill="#FFFFFF"/>\n']
    for x1, y1, x2, y2, i, thick in lay.edges:
        mx = (x1 + x2) / 2
        out.append(f'<path d="M{_f(x1)} {_f(y1)} C{_f(mx)} {_f(y1)} {_f(mx)} {_f(y2)} {_f(x2)} {_f(y2)}" fill="none" '
                   f'stroke="{_branch_color(lay, i)}" stroke-width="{"3" if thick else "1.6"}" stroke-linecap="round"/>\n')
    for n in lay.nodes:
        if n.style is ROOT:
            fill, stroke, text = "#221A8F", None, "#FFFFFF"
        elif n.style is BRANCH:
            fill = _branch_color(lay, n.branch)
            stroke, text = None, ("#111827" if _luminance(fill) > 0.45 else "#FFFFFF")
        else:
            b = _branch_color(lay, n.branch)
            fill, stroke, text = _tint(b), b, "#1F2937"
        rect = (f'<rect x="{_f(n.x)}" y="{_f(n.y)}" width="{_f(n.w)}" height="{_f(n.h)}" rx="{_f(n.style.radius)}" '
                f'fill="{fill}"')
        rect += f' stroke="{stroke}" stroke-width="1.2"/>\n' if stroke else "/>\n"
        out.append(rect)
        anchor = "middle" if n.style.centered else "start"
        tx = n.x + n.w / 2 if n.style.centered else n.x + n.style.pad_x
        lh = _lh(n.style)
        for i, line in enumerate(n.lines):
            y = n.y + n.style.pad_y + i * lh + (lh - n.style.size) / 2 + n.style.size * 0.8
            bold = ' font-weight="bold"' if n.style.bold else ""
            out.append(f'<text x="{_f(tx)}" y="{_f(y)}" font-size="{_f(n.style.size)}" text-anchor="{anchor}"{bold} '
                       f'fill="{text}">{_xml(line)}</text>\n')
    out.append("</svg>\n")
    return "".join(out)
