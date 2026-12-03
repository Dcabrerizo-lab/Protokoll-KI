"""Untertitel, Kalender und Mindmap der PC-Version (gleiche Fälle wie die Kotlin-Tests der App)."""
import re
import xml.etree.ElementTree as ET
from datetime import date, datetime, time, timedelta, timezone

from pkpc import export, extras
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic

CET = timezone(timedelta(hours=1))
EST = timezone(timedelta(hours=-5))
# Montag, 23.11.2026, 10:00 MEZ
CREATED = int(datetime(2026, 11, 23, 10, 0, tzinfo=CET).timestamp() * 1000)
NOW = datetime(2026, 11, 23, 12, 34, 56, tzinfo=timezone.utc)


def _m(**kw) -> Meeting:
    base = dict(id="m-1", title="Teamsitzung; Fuhrpark, Ü-Wagen", created_at=CREATED,
                speakers=[Speaker(0, "Frau Müller"), Speaker(1, "Herr Öztürk")], location="Raum 1")
    base.update(kw)
    return Meeting(**base)


def _unfold(s: str) -> str:
    return s.replace("\r\n ", "")


# ---------------------------------------------------------------- Untertitel

def test_srt_format_crlf_speaker():
    m = _m(segments=[Segment(0, 0, 2.5, "Guten Morgen."), Segment(1, 2.5, 3725.25, "Hallo & willkommen <alle>.")])
    assert extras.srt(m) == ("1\r\n00:00:00,000 --> 00:00:02,500\r\nFrau Müller: Guten Morgen.\r\n\r\n"
                             "2\r\n00:00:02,500 --> 01:02:05,250\r\nHerr Öztürk: Hallo & willkommen <alle>.\r\n\r\n")


def test_vtt_escapes_and_header():
    v = extras.vtt(_m(segments=[Segment(1, 61.004, 62, "A & B <c> --> d")]))
    assert v.startswith("WEBVTT\n\n")
    assert "00:01:01.004 --> 00:01:02.000\n" in v
    assert "Herr Öztürk: A &amp; B &lt;c&gt; --&gt; d\n" in v


def test_long_contribution_split():
    text = ("Wir haben heute sehr viele Punkte auf der Tagesordnung und ich möchte zunächst "
            "über die neue Telefonanlage sprechen, dann über die Tourenplanung im Frühjahr, "
            "anschließend über die Spenden und zuletzt über den Dienstplan für die Feiertage.")
    cs = extras.cues(_m(segments=[Segment(0, 10, 40, text)]))
    assert len(cs) >= 3
    for c in cs:
        assert 1 <= len(c.lines) <= 2 and all(len(x) <= 42 for x in c.lines) and c.end > c.start
    assert cs[0].start == 10 and abs(cs[-1].end - 40) < 1e-9
    assert " ".join(x for c in cs for x in c.lines) == "Frau Müller: " + text


def test_subtitles_only_with_timestamps():
    assert extras.subtitles_available(_m(segments=[Segment(0, 0, 2, "Hallo")]))
    assert not extras.subtitles_available(_m(segments=[Segment(0, 0, 0, "Absatz")]))
    assert not extras.subtitles_available(_m(segments=[Segment(0, 0, 2, "x")], imported_from="alt.pdf"))


def test_subtitles_same_as_app_chunking():
    # Wie SubtitlesTest.kt: zwei ausgewogene Zeilen
    (a, b), = extras.chunk("Das ist ein Satz, der ziemlich genau in zwei Zeilen passen soll ok")
    assert abs(len(a) - len(b)) <= 14


# ---------------------------------------------------------------- Kalender

def test_ics_structure_all_day_open_tasks():
    m = _m(tasks=[TaskItem("Angebote einholen", "Frau Becker", "Fr., 27.11.2026", id="t1"),
                  TaskItem("Erledigtes", "Ben", "01.12.2026", done=True, id="t2"),
                  TaskItem("Ohne Frist", "Ben", "offen", id="t3"),
                  TaskItem("Relativ", "offen", "bis Freitag", id="t4")])
    s = extras.ics(m, CET, NOW)
    assert s.startswith("BEGIN:VCALENDAR\r\nVERSION:2.0\r\n") and s.endswith("END:VCALENDAR\r\n")
    assert not re.search(r"(?<!\r)\n", s)
    u = _unfold(s)
    assert u.count("BEGIN:VEVENT") == 2
    assert "UID:t1@protokoll-ki\r\n" in u and "DTSTAMP:20261123T123456Z\r\n" in u
    assert "DTSTART;VALUE=DATE:20261127\r\nDTEND;VALUE=DATE:20261128\r\n" in u
    assert "SUMMARY:Frist: Angebote einholen – Frau Becker\r\n" in u
    assert u.count("DTSTART;VALUE=DATE:20261127") == 2
    assert "Erledigtes" not in u and "VTODO" not in u
    assert "X-WR-CALNAME:Teamsitzung\\; Fuhrpark\\, Ü-Wagen\r\n" in u


def test_ics_escape_and_fold():
    assert extras.ics_escape("a\\b;c,d\ne\r\nf") == "a\\\\b\\;c\\,d\\ne\\nf"
    line = "DESCRIPTION:" + "Ärger über Größe – ✓ 😀 " * 12
    folded = extras.ics_fold(line)
    parts = folded.split("\r\n")
    assert len(parts) > 1
    for i, p in enumerate(parts):
        assert len(p.encode("utf-8")) <= 75
        assert i == 0 or p.startswith(" ")
    assert folded.replace("\r\n ", "") == line


def test_next_meeting_with_time_in_utc():
    m = _m(summary=Summary(decisions=["Die nächste Sitzung findet am 15.01.2027 um 14 Uhr statt."]))
    n = extras.detect_next_meeting(m, CET)
    assert n.date == date(2027, 1, 15) and n.time == time(14, 0)
    u = _unfold(extras.ics(m, CET, NOW))
    assert "DTSTART:20270115T130000Z\r\nDTEND:20270115T140000Z\r\n" in u
    assert "LOCATION:Raum 1" in u and "UID:m-1-folgetermin@protokoll-ki" in u
    ny = _m(summary=m.summary, created_at=int(datetime(2026, 11, 23, 10, 0, tzinfo=EST).timestamp() * 1000))
    assert "DTSTART:20270115T190000Z" in _unfold(extras.ics(ny, EST, NOW))


def test_next_meeting_variants_like_app():
    day = date(2026, 11, 23)
    f = lambda s: extras.find_next(s, day)  # noqa: E731
    assert f("Wir treffen uns wieder in zwei Wochen.").date == date(2026, 12, 7)
    assert f("Die nächste Dienstbesprechung ist am 15. Januar.").date == date(2027, 1, 15)
    r = f("Folgetermin: Dienstag, 10:00 Uhr")
    assert r.date == date(2026, 11, 24) and r.time == time(10, 0)
    assert f("Die nächste Sitzung ist heute.") is None
    assert f("Herr Wagner holt bis Freitag Angebote ein.") is None
    assert f("Die nächste Sitzung wird noch abgestimmt. Bis Ende Januar läuft die Anlage.") is None
    r = f("Nächste Teamsitzung am 04.12.")
    assert r.date == date(2026, 12, 4) and r.time is None
    m = _m(segments=[Segment(0, 0, 3, "Gut, dann sehen wir uns wieder am 04.12.2026.")])
    assert "DTSTART;VALUE=DATE:20261204\r\nDTEND;VALUE=DATE:20261205" in _unfold(extras.ics(m, CET, NOW))
    assert extras.ics_available(m, CET) and not extras.ics_available(_m(), CET)


# ---------------------------------------------------------------- Mindmap

def _rich(topics: int) -> Meeting:
    return _m(title="Große Teamsitzung <Fuhrpark & Touren>",
              summary=Summary("Kurz.", [Topic(f"Thema {i} mit etwas längerem Namen",
                                              [f"Punkt {p}: eine ausführliche Aussage, die umbrochen und notfalls "
                                               "gekürzt werden muss, damit alles lesbar bleibt" for p in range(3)])
                                        for i in range(topics)], ["Beschluss A"], ["Offen 1"]),
              tasks=[TaskItem("Angebote einholen", "Frau Becker", "27.11.2026"), TaskItem("Erledigt", done=True)])


def test_mindmap_model_like_app():
    title, br = extras.mindmap_model(_rich(2))
    assert [b.title for b in br][-3:] == ["Beschlüsse", "Offene Punkte", "Aufgaben"]
    assert br[-1].leaves == ["Angebote einholen (Frau Becker, 27.11.2026)", "✓ Erledigt"]
    assert not extras.mindmap_available(_m())


def test_mindmap_layout_no_overlap_many_topics():
    for two in (True, False):
        title, br = extras.mindmap_model(_rich(10))
        lay = extras.mindmap_layout(title, br, two)
        ns = lay.nodes
        for i, a in enumerate(ns):
            assert len(a.lines) <= a.style.max_lines
            for b in ns[i + 1:]:
                assert not (a.x < b.x + b.w and b.x < a.x + a.w and a.y < b.y + b.h and b.y < a.y + a.h)
        assert len(lay.edges) == len(ns) - 1


def test_mindmap_svg_is_valid_xml():
    svg = extras.mindmap_svg(_rich(3))
    root = ET.fromstring(svg.encode("utf-8"))
    assert root.tag.endswith("svg")
    texts = " ".join(t.text or "" for t in root.iter("{http://www.w3.org/2000/svg}text"))
    assert "Beschlüsse" in texts and "Angebote einholen" in texts and "&" in texts


def test_export_extras_writes_files_with_exact_line_endings(tmp_path):
    m = _rich(2)
    m.segments = [Segment(0, 0, 3, "Hallo zusammen."), Segment(1, 3, 6, "Guten Tag.")]
    out = export.export_extras(m, tmp_path)
    assert set(out) == {"srt", "vtt", "ics", "svg"}
    raw = out["srt"].read_bytes()
    assert raw.startswith(b"\xef\xbb\xbf1\r\n") and b"\r\r\n" not in raw
    assert b"\r\n" in out["ics"].read_bytes() and b"\r\r\n" not in out["ics"].read_bytes()
    # Ohne Zeitstempel/Fristen entfallen die Dateien (alte werden entfernt)
    m2 = _m(title=m.title, summary=m.summary, imported_from="alt.pdf", segments=[Segment(0, 0, 0, "Absatz")])
    out2 = export.export_extras(m2, tmp_path)
    assert set(out2) == {"svg"} and not (tmp_path / out["srt"].name).exists()
