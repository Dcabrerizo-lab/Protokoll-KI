"""Ins Fachsystem (fachsystem.py, pdfa.py): Gliederung, Felder, GDT, FHIR, CSV, JSON, PDF/A – gleich wie die App."""
import importlib.util
import json
import re
import zlib
from pathlib import Path
from zoneinfo import ZoneInfo

import pytest

from pkpc import fachsystem as F
from pkpc import pdfa

ROOT = Path(__file__).resolve().parents[2]
GOLDEN_FILE = ROOT / "app/src/test/resources/fachsystem_paritaet.json"


def _tool():
    import sys
    sys.path.insert(0, str(ROOT / "pc/tools"))
    spec = importlib.util.spec_from_file_location("make_fachsystem_golden", ROOT / "pc/tools/make_fachsystem_golden.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


TOOL = _tool()
TZ = ZoneInfo(TOOL.TZ)


def test_golden_is_current():
    # dieselbe Datei prüft der App-Unit-Test FachsystemTest; nach gewollten Änderungen: tools/make_fachsystem_golden.py
    assert json.loads(GOLDEN_FILE.read_text("utf-8")) == json.loads(json.dumps(TOOL.fachsystem_golden(), ensure_ascii=False))


def test_version_text_wins_and_fallback_per_kind():
    m = TOOL.meeting()
    d = F.build(m, "pflegebericht")
    assert d.from_version and d.sections[0].title.startswith("Themenfeld 3")
    fb = F.fallback_sections(m, "pflegebericht")
    titles = [s.title for s in fb]
    # SIS-Themenfelder in Reihenfolge, nicht Zuordenbares unter „Weitere Beobachtungen“
    assert titles.index("Themenfeld 2: Mobilität und Beweglichkeit") < titles.index("Themenfeld 5: Leben in sozialen Beziehungen")
    assert "Weitere Beobachtungen" in titles and titles[0] == "Situation"
    assert "Das Wetter war schön." in fb[titles.index("Weitere Beobachtungen")].text
    hp = F.build(m, "hilfeplan")
    assert not hp.from_version and [s.title for s in hp.sections][0] == "Anlass der Fortschreibung"
    assert "(Clara Wiese, bis 20.01.2027)" in hp.sections[3].text
    assert "Vertretung klären" not in hp.sections[3].text           # erledigte Aufgaben nicht als nächster Schritt


def test_gdt_record_structure():
    m = TOOL.meeting()
    d = F.build(m, "arztbrief")
    o = F.GdtOptions("PVS1", "PROTOKI", "03.00", 3, "")
    lines = F.gdt_lines(d, F.Patient("123"), o, TZ)
    data = F.gdt_bytes(d, F.Patient("123"), o, TZ)
    assert lines[0] == "01380006310" and lines[1].startswith("0148100")
    assert int(lines[1][7:]) == len(data)
    for ln in lines:
        assert int(ln[:3]) == len(ln.encode("latin-1")) + 2 and ln[3:7].isdigit()
        assert len(ln) - 7 <= 60
    ids = [ln[3:7] for ln in lines]
    assert ids[:6] == ["8000", "8100", "8315", "8316", "9206", "9218"] and "3000" in ids and "6220" in ids
    assert "6305" not in ids                                         # ohne PDF kein Dateiverweis
    assert data.endswith(b"\r\n") and "Maßnahmen".encode("latin-1") in F.gdt_bytes(F.build(m, "hilfeplan"), F.Patient(), o)
    assert F.gdt_file_name(o) == "PVS1PROT.gdt"
    # CP 437: Umlaute als 8-Bit-Zeichen, Unbekanntes als „?“
    o2 = F.GdtOptions(charset=2)
    assert "ü".encode("cp437") in F.gdt_bytes(F.build(m, "protokoll"), F.Patient(last_name="Müller ✓"), o2)
    assert "0173101Müller ?" in F.gdt_lines(d, F.Patient(last_name="Müller ✓"), o2)


def test_fhir_bundle_structure():
    m = TOOL.meeting()
    b = F.fhir(F.build(m, "aktenvermerk"), F.Patient(), tz=TZ)
    assert b["resourceType"] == "Bundle" and b["type"] == "document" and len(b["entry"]) == 1
    comp = b["entry"][0]["resource"]
    assert comp["status"] == "preliminary" and comp["type"]["coding"][0]["code"] == "11506-3"
    assert "subject" not in comp and comp["author"][0]["display"] == "Anna Becker"
    assert re.fullmatch(r"[0-9a-f-]{36}", b["id"])
    assert all(s["text"]["div"].startswith('<div xmlns="http://www.w3.org/1999/xhtml">') for s in comp["section"])


def test_csv_is_excel_friendly():
    m = TOOL.meeting()
    c = F.csv(F.build(m, "protokoll"), F.Patient(), TZ)
    assert c.startswith("﻿Datum;Uhrzeit;") and c.endswith("\r\n")
    assert '"- Antrag beim Kostenträger stellen (Herr Brandt, bis Freitag)\n' in c


def test_write_files(tmp_path):
    m = TOOL.meeting()
    d = F.build(m, "pflegebericht", "Sozialstation Nord")
    p = TOOL.PATIENT
    gdt = F.write(d, "gdt", tmp_path, p, F.GdtOptions("MEDI"))
    assert gdt.name == "MEDIPROT.gdt" and gdt.read_bytes().startswith(b"01380006310\r\n")
    fh = F.write(d, "fhir", tmp_path, p)
    assert fh.name.endswith("(Pflegebericht).fhir.json") and json.loads(fh.read_text("utf-8"))["type"] == "document"
    assert F.write(d, "csv", tmp_path, p).read_bytes().startswith(b"\xef\xbb\xbf")
    assert json.loads(F.write(d, "json", tmp_path, p).read_text("utf-8"))["patient"]["id"] == "4711"


def _font():
    return pdfa.system_font()


def test_pdfa_structure(tmp_path):
    font = _font()
    if font is None:
        pytest.skip("keine TrueType-Schrift")
    m = TOOL.meeting()
    d = F.build(m, "pflegebericht", "Sozialstation Nord")
    pdf = pdfa.document(d, TOOL.PATIENT, font, TZ)
    s = pdf.decode("latin-1")
    assert s.startswith("%PDF-1.4\n%") and pdf[10] >= 128
    assert "/S /GTS_PDFA1" in s and "<pdfaid:part>1</pdfaid:part>" in s and "<pdfaid:conformance>B</pdfaid:conformance>" in s
    assert "/FontFile2 7 0 R" in s and "/Encoding /Identity-H" in s and "/CIDToGIDMap /Identity" in s and "/ToUnicode" in s
    assert "<pdf:Keywords>Dokumentart=Pflegebericht; Datum=23.11.2026; Fall=4711; Entwurf</pdf:Keywords>" in s
    assert "/CreationDate (D:20261123120000+01'00')" in s
    assert re.search(r"/ID \[<[0-9A-F]{32}> <[0-9A-F]{32}>]", s)
    xref = int(s.rsplit("startxref\n", 1)[1].split()[0])
    table = s[xref:].splitlines()
    for i in range(1, int(table[1].split()[1])):
        assert s.startswith(f"{i} 0 obj", int(table[2 + i][:10]))
    # Text lesbar (pypdf, falls installiert)
    pypdf = pytest.importorskip("pypdf")
    out = tmp_path / "x.pdf"
    out.write_bytes(pdf)
    r = pypdf.PdfReader(str(out))
    text = r.pages[0].extract_text()
    assert "Vereinbarte Maßnahmen" in text and "Seite 1 von 1" in text
    assert r.metadata.title == "Pflegebericht: Fallbesprechung Wohngruppe Nord"
    assert pdf == pdfa.document(d, TOOL.PATIENT, font, TZ)                # gleiche Eingabe, gleiche Datei


def test_pdfa_many_pages():
    font = _font()
    if font is None:
        pytest.skip("keine TrueType-Schrift")
    m = TOOL.meeting()
    d = F.build(m, "protokoll")
    d.sections = [F.Section("Lang", "\n".join(f"- Punkt {i} mit etwas Text, der eine Zeile füllt." for i in range(400)))]
    s = pdfa.document(d, F.Patient(), font, TZ).decode("latin-1")
    n = int(re.search(r"/Count (\d+)", s).group(1))
    assert n >= 8 and s.count("/Type /Page /Parent") == n
    first = re.search(r"/Contents (\d+) 0 R", s).group(1)
    i = s.index(f"\n{first} 0 obj") + 1
    ln = int(re.search(r"/Length (\d+)", s[i:]).group(1))
    start = s.index("stream\n", i) + 7
    content = zlib.decompress(s[start:start + ln].encode("latin-1")).decode("latin-1")
    ttf = pdfa.Ttf(font)
    # mehrere Zeichen auf derselben Glyphe (Windows-Schriften: Leerzeichen/geschütztes Leerzeichen): kleinstes gilt
    back = {g: chr(u) for u, g in sorted(ttf.cmap.items(), reverse=True)}
    last = bytes.fromhex(re.findall(r"<([0-9A-F]+)> Tj", content)[-1])
    assert "Seite 1 von" in "".join(back[int.from_bytes(last[i:i + 2], "big")] for i in range(0, len(last), 2))


@pytest.mark.parametrize("name", ["Frau Yıldız", "Herr Łukasz Wiśniewski", "Şahin", "Dvořák", "Ølsen", "Đorđević"])
def test_p34_pdfa_namen_ohne_fragezeichen(tmp_path, name):
    """P2026-12-34: türkische, polnische, tschechische Namen wurden in der PDF/A-Datei zu „?“."""
    font = _font()
    if font is None:
        pytest.skip("keine TrueType-Schrift")
    f = pdfa.Font(pdfa.Ttf(font))
    f.encode(name)
    assert sorted(set(f.used.values())) == sorted({ord(c) for c in name})     # jedes Zeichen mit eigener Glyphe
    d = F.build(TOOL.meeting(), "pflegebericht")
    d.title = f"Fallbesprechung {name}"
    pdf = pdfa.document(d, F.Patient(), font, TZ)
    pypdf = pytest.importorskip("pypdf")
    out = tmp_path / "n.pdf"
    out.write_bytes(pdf)
    text = pypdf.PdfReader(str(out)).pages[0].extract_text()
    assert f"Fallbesprechung {name}" in text
