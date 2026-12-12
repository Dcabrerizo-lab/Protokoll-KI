"""Notizen, Fotos und markierte Stellen als Kontext: gleiche Regeln wie MeetingContext.kt, Paket, Export, Prompt."""
import json
import os
import re
import struct
import zipfile
import zlib
from pathlib import Path

from pkpc import context, english, export, generator as g, package
from pkpc.model import (Meeting, MeetingNote, Segment, Speaker, Summary, TaskItem, Topic, meeting_from_json,
                        meeting_to_json, notes_from_json, safe_note_image)

KT = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/engine/MeetingContext.kt").read_text("utf-8")
EN_KT = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/engine/EnglishProtocol.kt").read_text("utf-8")

SEGS = [
    Segment(0, 0.0, 10.0, "Wir beginnen mit dem Umzug der Wohngruppe."),
    Segment(1, 12.0, 20.0, "Die Möbel kommen am Montag, das ist fest vereinbart."),
    Segment(0, 25.0, 30.0, "Dann zum Dienstplan im Dezember."),
    Segment(1, 31.0, 40.0, "Frau Becker übernimmt die Spätdienste an Heiligabend."),
]


def _png(w: int, h: int) -> bytes:
    def chunk(t, d):
        return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    raw = b"".join(b"\x00" + b"\xff\x80\x00" * w for _ in range(h))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def _kt_const(name: str, src: str = KT) -> str:
    m = re.search(rf'const val {name} = "((?:[^"\\]|\\.)*)"', src)
    assert m, name
    return m.group(1).replace('\\"', '"')


def test_constants_identical_to_app():
    for name in ["HEAD_DE", "HEAD_EN", "MORE_DE", "MORE_EN", "MARKED_DE", "MARKED_EN", "MARKED_TOPIC_DE", "MARKED_TOPIC_EN"]:
        assert getattr(context, name) == _kt_const(name), name
    assert context.MAX_CHARS == int(re.search(r"const val MAX_CHARS = (\d+)", KT).group(1))
    assert context.MAX_ITEM == int(re.search(r"const val MAX_ITEM = (\d+)", KT).group(1))
    assert english.MARKED_RULE == _kt_const("MARKED_RULE", EN_KT)


def test_segment_at():
    assert context.segment_at([], 3) == -1
    assert context.segment_at(SEGS, 5) == 0
    assert context.segment_at(SEGS, 22) == 1
    assert context.segment_at(SEGS, 99) == 3
    assert context.segment_at([Segment(0, 5, 8, "x")], 1) == 0


def test_prompt_block_like_app():
    notes = [
        MeetingNote(at_sec=26, text="Dienstplan\nhängt aus"),
        MeetingNote(at_sec=2, text="Tafel", image="notes/a.jpg", ocr="Umzug 14.12.\nMöbel Montag"),
        MeetingNote(at_sec=3, image="notes/b.jpg"),
    ]
    lines = context.prompt_block(notes, SEGS, "de").split("\n")
    assert lines == [context.HEAD_DE,
                     "- Zu Zeile [0]: Foto „Tafel“, darauf erkannter Text: Umzug 14.12. / Möbel Montag",
                     "- Zu Zeile [2]: Notiz: Dienstplan / hängt aus"]
    en = context.prompt_block(notes, SEGS, "en")
    assert '- At line [0]: Photo "Tafel", recognised text: Umzug 14.12.' in en
    assert context.prompt_block([], SEGS) == ""
    assert context.prompt_block([MeetingNote(image="notes/x.jpg")], SEGS) == ""


def test_prompt_block_limited():
    long = " ".join(f"Wort{i}" for i in range(1, 401))
    b = context.prompt_block([MeetingNote(at_sec=i, text=long) for i in range(20)], SEGS)
    assert b.endswith(context.MORE_DE)
    assert len(b) <= context.MAX_CHARS + len(context.MORE_DE) + 1
    assert context.clip("eins zwei drei", 12) == "eins zwei …"


def test_ensure_highlights_like_app():
    s = Summary(topics=[Topic("Umzug", ["Möbel kommen Montag."], [1]), Topic("Dienstplan", ["Plan steht."], [2])])
    assert context.ensure_highlights(s, SEGS, {3}, []) == s
    segs2 = SEGS + [Segment(0, 41, 50, "Und die Schlüssel bekommt ab Januar Herr Kühn.")]
    out = context.ensure_highlights(s, segs2, {4}, [])
    assert out.topics[1].points == ["Plan steht.", "Markierte Stelle: „Und die Schlüssel bekommt ab Januar Herr Kühn“"]
    assert out.topics[1].refs == [2, 4]
    assert s.topics[1].points == ["Plan steht."]              # Eingabe bleibt unverändert
    assert context.ensure_highlights(s, segs2, {4}, [TaskItem("Schlüssel", ref=4)]) == s
    en = context.ensure_highlights(Summary(), segs2, {4}, [], "en")
    assert en.topics[0].title == context.MARKED_TOPIC_EN
    assert en.topics[0].points == ['Marked passage: "Und die Schlüssel bekommt ab Januar Herr Kühn"']


def test_place_in_topics():
    s = Summary(topics=[Topic("Umzug", ["a"], [0]), Topic("Dienstplan", ["b"], [3])])
    n1, n2 = MeetingNote(at_sec=15, text="Möbel"), MeetingNote(at_sec=35, text="Heiligabend")
    placed = context.place_in_topics(s, SEGS, [n2, n1])
    assert placed == {0: [n1], 1: [n2]}
    assert context.place_in_topics(s, [], [n1]) == {-1: [n1]}


def test_json_roundtrip_and_old_files():
    notes = [MeetingNote("n1", 12.5, "Rückruf", None, "", 99), MeetingNote("n2", 30, "Tafel", "notes/n2.jpg", "TOP 1")]
    m = Meeting(id="x", title="T", created_at=1, notes=notes, phone_call=True)
    back = meeting_from_json(json.loads(json.dumps(meeting_to_json(m))))
    assert back.notes == notes and back.phone_call
    old = meeting_to_json(Meeting(id="x", title="T", created_at=1))
    del old["notes"], old["phoneCall"]
    assert meeting_from_json(old).notes == [] and not meeting_from_json(old).phone_call
    bad = notes_from_json([{"id": "a", "at": 1, "image": "../../x.jpg"}, {"id": "", "at": -3, "image": "notes/ok.png"}, "x"])
    assert bad[0].image is None and bad[1].image == "notes/ok.png" and bad[1].at_sec == 0 and bad[1].id == "note-1"


def test_json_matches_app_format():
    # gleiche Schlüssel wie notesToJson in Model.kt
    kt = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/data/Model.kt").read_text("utf-8")
    body = kt[kt.index("fun notesToJson"):kt.index("fun notesFromJson")]
    keys = re.findall(r'\.put\("(\w+)"', body)
    assert keys == list(meeting_to_json(Meeting(id="x", title="", created_at=0, notes=[MeetingNote()]))["notes"][0])
    assert '"phoneCall"' in kt


def test_safe_note_image():
    assert safe_note_image("notes/3f2a-b.jpg") and safe_note_image("notes/a.png")
    for bad in [None, "", "notes/../a.jpg", "notes/sub/a.jpg", "/notes/a.jpg", "audio.wav", "notes/a.exe", "notes/..jpg"]:
        assert not safe_note_image(bad), bad


def test_package_carries_photos(tmp_path):
    src = tmp_path / "src"
    (src / "notes").mkdir(parents=True)
    (src / "notes" / "n2.jpg").write_bytes(b"\xff\xd8bild")
    notes = [MeetingNote("n1", 4, "Rückruf"), MeetingNote("n2", 9, "Tafel", "notes/n2.jpg", "TOP 1")]
    m = Meeting(id="m1", title="B", created_at=1, notes=notes, phone_call=True)
    f = package.write(tmp_path / "x.protokoll", package.Package(m), None, src)
    with zipfile.ZipFile(f) as z:
        assert "notes/n2.jpg" in z.namelist()
    dst = tmp_path / "dst"
    pkg = package.read(f, dst / "audio.wav")
    assert pkg.meeting.notes == notes and pkg.meeting.phone_call
    assert (dst / "notes" / "n2.jpg").read_bytes() == b"\xff\xd8bild"


def test_package_ignores_unsafe_entries(tmp_path):
    f = tmp_path / "evil.protokoll"
    info = {"format": "protokoll-ki", "version": 1, "meeting": meeting_to_json(Meeting(id="e", title="E", created_at=1))}
    with zipfile.ZipFile(f, "w") as z:
        z.writestr("protokoll.json", json.dumps(info))
        z.writestr("../evil.jpg", b"x")
        z.writestr("notes/../../evil.jpg", b"x")
    dst = tmp_path / "dst" / "m"
    package.read(f, dst / "audio.wav")
    assert not (tmp_path / "dst" / "evil.jpg").exists() and not (tmp_path / "evil.jpg").exists()


def _meeting_with_notes(mode="ERGEBNIS"):
    return Meeting(
        id="m1", title="Team", created_at=0, duration_sec=3725, mode=mode,
        segments=[Segment(1, 0, 3, "Guten Morgen."), Segment(0, 65, 70, "Hallo zusammen."), Segment(1, 3700, 3710, "Danke.")],
        speakers=[Speaker(0, "Anna"), Speaker(1, "Ben")],
        summary=Summary("Kurz.", [Topic("Budget", ["Freigabe"], [1])]),
        notes=[MeetingNote("p1", 66, "Flipchart", "notes/p1.png", "Budget 2027\nFreigabe Q3"),
               MeetingNote("n1", 1, "Raum war zu kalt")],
        highlights=[66.0],
    )


def test_export_places_notes_and_embeds_photo(tmp_path):
    (tmp_path / "notes").mkdir()
    (tmp_path / "notes" / "p1.png").write_bytes(_png(40, 20))
    m = _meeting_with_notes()
    blocks = export.build_blocks(m, photo_dir=tmp_path)
    kinds = [(b.kind, b.text) for b in blocks]
    topic = kinds.index(("sub", "Budget"))
    img = next(i for i, b in enumerate(blocks) if b.kind == "image")
    assert topic < img < kinds.index(("heading", "Beschlüsse"))
    assert blocks[img].text == "Foto (01:06): Flipchart"
    assert blocks[img].label == "Budget 2027 / Freigabe Q3"
    assert blocks[img].image == str(tmp_path / "notes" / "p1.png")
    rem = next(b for b in blocks if b.kind == "remark")
    assert (rem.label, rem.text) == ("Notiz (00:01)", "Raum war zu kalt")
    md = export.render_markdown(blocks)
    assert "> *Foto (01:06): Flipchart*" in md and "> **Notiz (00:01):** Raum war zu kalt" in md
    out = export.export_all(m, tmp_path / "out", photo_dir=tmp_path)
    with zipfile.ZipFile(out["docx"]) as z:
        assert any(n.startswith("word/media/") for n in z.namelist())
    assert out["pdf"].stat().st_size > 1000
    # ohne Bildordner: nur Beschriftung
    assert next(b for b in export.build_blocks(m) if b.kind == "image").image is None


def test_export_verbatim_notes_in_place_and_marks(tmp_path):
    m = _meeting_with_notes("WORT")
    blocks = export.build_blocks(m)
    order = [b.text if b.kind == "utter" else {"remark": "N", "image": "F"}.get(b.kind) for b in blocks]
    order = [x for x in order if x]
    assert order == ["Guten Morgen.", "N", "Hallo zusammen.", "F", "Danke."]
    assert [b.marked for b in blocks if b.kind == "utter"] == [False, True, False]
    assert f"{export.MARK_SIGN} **Anna** [01:05]: Hallo zusammen." in export.render_markdown(blocks)
    export.write_docx(blocks, tmp_path / "w.docx")
    export.write_pdf(blocks, tmp_path / "w.pdf", "Team")


def test_export_english_labels():
    m = _meeting_with_notes().copy(language="en", segments=[])
    blocks = export.build_blocks(m)
    assert any(b.kind == "heading" and b.text == "Notes and photos" for b in blocks)
    assert next(b for b in blocks if b.kind == "image").text.startswith("Photo (01:06)")
    assert next(b for b in blocks if b.kind == "remark").label == "Note (00:01)"


def test_image_size(tmp_path):
    f = tmp_path / "a.png"
    f.write_bytes(_png(40, 20))
    assert export._image_size(str(f)) == (40, 20)
    assert export._fit(str(f), 1e9, 1e9, 9525) == (40 * 9525, 20 * 9525)     # nie größer als 96 dpi
    f.write_bytes(b"kein Bild" * 10)
    assert export._image_size(str(f)) is None


class FakeModel:
    context_size = 16384

    def __init__(self, answer):
        self.calls, self.answer = [], answer

    def count_tokens(self, text):
        return len(text) // 4 + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append(user)
        return self.answer


ANSWER = ('{"zusammenfassung":"Z.","themen":[{"titel":"Umzug","punkte":["Möbel kommen Montag. [1]"]}],'
          '"beschluesse":[],"offene_punkte":[],"aufgaben":[],"erledigte_aufgaben":[],"sensible_daten":[]}')


def test_prompt_contains_notes_behind_fixed_part():
    spk = [Speaker(0, "Anna"), Speaker(1, "Ben")]
    plain, withn = FakeModel(ANSWER), FakeModel(ANSWER)
    g.ProtocolGenerator(plain).generate("T", 1795392000000, SEGS, spk, True)
    notes = [MeetingNote(at_sec=26, text="Dienstplan hängt aus")]
    g.ProtocolGenerator(withn).generate("T", 1795392000000, SEGS, spk, True, notes=notes)
    assert context.HEAD_DE not in plain.calls[0]
    assert context.HEAD_DE + "\n- Zu Zeile [2]: Notiz: Dienstplan hängt aus" in withn.calls[0]
    # gleicher Anfang bis in die Kopfdaten: der vorberechnete Teil bleibt nutzbar
    assert "Besprechung: T" in os.path.commonprefix([plain.calls[0], withn.calls[0]])


def test_marked_passage_is_not_lost():
    spk = [Speaker(0, "Anna"), Speaker(1, "Ben")]
    res = g.ProtocolGenerator(FakeModel(ANSWER)).generate("T", 1795392000000, SEGS, spk, True, highlights=[35.0])
    pts = [p for t in res.summary.topics for p in t.points]
    # Die markierte Zuweisung („Frau Becker übernimmt …“) wird als Aufgabe ergänzt (wie die App) oder als Punkt gezeigt
    assert any(p.startswith(context.MARKED_DE) and "Heiligabend" in p for p in pts) or \
        any("Heiligabend" in t.text and t.ref == 3 for t in res.tasks)


def test_english_prompt_has_marks_and_notes():
    spk = [Speaker(0, "Anna"), Speaker(1, "Ben")]
    segs = [Segment(0, 0, 5, "We start with the move of the group home."), Segment(1, 6, 12, "The furniture arrives on Monday."),
            Segment(0, 13, 20, "Becker takes the late shifts on Christmas Eve, that is agreed.")]
    model = FakeModel('{"summary":"S.","topics":[{"title":"Move","points":["Group home moves. [0]"]}],"decisions":[],'
                      '"open_points":[],"tasks":[],"completed_tasks":[],"sensitive_data":[]}')
    res = g.ProtocolGenerator(model, language="en").generate("T", 1795392000000, segs, spk, True, highlights=[15.0],
                                                             notes=[MeetingNote(at_sec=7, text="Truck booked")])
    prompt = model.calls[0]
    assert english.MARKED_RULE % "[2]" in prompt
    assert context.HEAD_EN + "\n- At line [1]: Note: Truck booked" in prompt
    assert any(p.startswith(context.MARKED_EN) for t in res.summary.topics for p in t.points)
