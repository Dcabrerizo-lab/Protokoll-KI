"""Schlanker PDF/A-1b-Schreiber für Dokumente, die in Akten- und Fachsysteme übernommen werden.

Eingebettete TrueType-Schrift als CID-Schrift (Identity-H mit ToUnicode: Namen wie Yıldız, Łukasz, Dvořák bleiben
erhalten und sind durchsuchbar), sRGB-Ausgabeprofil, XMP-Metadaten passend zum Info-Wörterbuch
(Titel, Verfasser, Betreff, Stichwörter mit Dokumentart, Datum und Fall-/Patientennummer), Dokument-ID.
Gleicher Aufbau wie export/PdfA.kt der App.
"""
from __future__ import annotations

import base64
import hashlib
import math
import re
import struct
import unicodedata
import zlib
from dataclasses import dataclass
from pathlib import Path

PRODUCER = "Protokoll KI"

FONT_CANDIDATES = [
    "C:/Windows/Fonts/arial.ttf", "C:/Windows/Fonts/segoeui.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/liberation/LiberationSans-Regular.ttf",
    "/Library/Fonts/Arial.ttf", "/System/Library/Fonts/Supplemental/Arial.ttf",
]

# sRGB-Ausgabeprofil (ICC v2, 456 Bytes, „sRGB-v2-micro“ aus Compact-ICC-Profiles, CC0)
SRGB_ICC = "AAAByGxjbXMCEAAAbW50clJHQiBYWVogB+IAAwAUAAkADgAdYWNzcE1TRlQAAAAAc2F3c2N0cmwAAAAAAAAAAAAAAAAAAPbWAAEAAAAA0y1oYW5knZEAPUCAsD1AdCyBnqUijgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJZGVzYwAAAPAAAABfY3BydAAAAQwAAAAMd3RwdAAAARgAAAAUclhZWgAAASwAAAAUZ1hZWgAAAUAAAAAUYlhZWgAAAVQAAAAUclRSQwAAAWgAAABgZ1RSQwAAAWgAAABgYlRSQwAAAWgAAABgZGVzYwAAAAAAAAAFdVJHQgAAAAAAAAAAAAAAAHRleHQAAAAAQ0MwAFhZWiAAAAAAAADzVAABAAAAARbJWFlaIAAAAAAAAG+gAAA48gAAA49YWVogAAAAAAAAYpYAALeJAAAY2lhZWiAAAAAAAAAkoAAAD4UAALbEY3VydgAAAAAAAAAqAAAAfAD4AZwCdQODBMkGTggSChgMYg70Ec8U9hhqHC4gQySsKWoufjPrObM/1kZXTTZUdlwXZB1shnVWfo2ILJI2nKunjLLbvpnKx9dl5Hfx+f//"


@dataclass
class Meta:
    title: str
    author: str
    subject: str
    keywords: str
    created: str                    # ISO 8601 mit Zeitzone
    lang: str = "de-DE"


@dataclass
class Content:
    kicker: str
    title: str
    meta: list[tuple[str, str]]
    sections: list[tuple[str, str]]
    footer: str                     # {0} = Seite, {1} = Seitenzahl


def system_font() -> bytes | None:
    from .paths import resource
    for p in [str(resource("fonts/DejaVuSans.ttf"))] + FONT_CANDIDATES:
        try:
            data = Path(p).read_bytes()
            Ttf(data)
            return data
        except (OSError, ValueError, struct.error, KeyError):
            continue
    return None


class Ttf:
    """Die nötigen Angaben einer TrueType-Datei (keine Sammlung, keine CFF-Schrift)."""

    def __init__(self, data: bytes):
        self.data = data
        tag = data[:4]
        if tag not in (b"\x00\x01\x00\x00", b"true"):
            raise ValueError("keine TrueType-Schrift")
        n = self.u16(4)
        self.tables = {}
        for i in range(n):
            r = 12 + i * 16
            self.tables[data[r:r + 4].decode("latin-1")] = self.u32(r + 8)
        for t in ("head", "hhea", "hmtx", "cmap", "glyf", "maxp"):
            if t not in self.tables:
                raise ValueError(f"Tabelle {t} fehlt")
        head = self.tables["head"]
        self.units_per_em = self.u16(head + 18)
        self.bbox = [self.scale(self.s16(head + o)) for o in (36, 38, 40, 42)]
        hhea = self.tables["hhea"]
        self.ascent = self.scale(self.s16(hhea + 4))
        self.descent = self.scale(self.s16(hhea + 6))
        nh = self.u16(hhea + 34)
        num_glyphs = self.u16(self.tables["maxp"] + 4)
        hmtx = self.tables["hmtx"]
        self.advances = [self.u16(hmtx + 4 * min(g, nh - 1)) for g in range(max(num_glyphs, nh))]
        os2 = self.tables.get("OS/2")
        self.cap_height = self.scale(self.s16(os2 + 88)) if os2 is not None and self.u16(os2) >= 2 else (self.ascent * 7) // 10
        self.cmap: dict[int, int] = {}
        self._read_cmap()
        self.name = self._read_name()

    def u16(self, o): return struct.unpack_from(">H", self.data, o)[0]
    def s16(self, o): return struct.unpack_from(">h", self.data, o)[0]
    def u32(self, o): return struct.unpack_from(">I", self.data, o)[0]

    def scale(self, v: int) -> int:
        return math.floor(v * 1000.0 / self.units_per_em + 0.5)      # wie Math.round

    def _read_cmap(self):
        c = self.tables["cmap"]
        sub = -1
        for i in range(self.u16(c + 2)):
            r = c + 4 + i * 8
            pid, eid, off = self.u16(r), self.u16(r + 2), c + self.u32(r + 4)
            if self.u16(off) == 4 and ((pid == 3 and eid == 1) or (pid == 0 and sub < 0)):
                sub = off
        if sub < 0:
            raise ValueError("keine Unicode-Zeichentabelle")
        seg_x2 = self.u16(sub + 6)
        ends = sub + 14
        starts = ends + seg_x2 + 2
        deltas = starts + seg_x2
        ranges = deltas + seg_x2
        for s in range(seg_x2 // 2):
            end, start = self.u16(ends + 2 * s), self.u16(starts + 2 * s)
            delta, ro = self.s16(deltas + 2 * s), self.u16(ranges + 2 * s)
            if start > end:
                continue
            for ch in range(start, min(end, 0xFFFE) + 1):
                if ro == 0:
                    g = (ch + delta) & 0xFFFF
                else:
                    raw = self.u16(ranges + 2 * s + ro + 2 * (ch - start))
                    g = 0 if raw == 0 else (raw + delta) & 0xFFFF
                if g != 0:
                    self.cmap[ch] = g

    def _read_name(self) -> str:
        t = self.tables.get("name")
        if t is None:
            return "ProtokollSans"
        count, strings = self.u16(t + 2), t + self.u16(t + 4)
        for i in range(count):
            r = t + 6 + i * 12
            if self.u16(r + 6) != 6:
                continue
            pid, ln, off = self.u16(r), self.u16(r + 8), strings + self.u16(r + 10)
            raw = self.data[off:off + ln]
            s = raw.decode("utf-16-be", "replace") if pid in (0, 3) else raw.decode("latin-1")
            clean = "".join(ch for ch in s if "!" <= ch <= "~" and ch not in "[](){}<>/%#")
            if clean:
                return clean[:60]
        return "ProtokollSans"

    def glyph(self, cp: int) -> int:
        return self.cmap.get(cp, 0)

    def advance(self, gid: int) -> int:
        return self.scale(self.advances[gid] if gid < len(self.advances) else self.advances[-1])


# Ersatz, wenn die Schrift ein Zeichen nicht hat (vorher wurde jedes Zeichen außerhalb von WinAnsi zu „?“,
# z. B. „Frau Y?ld?z“, P2026-12-34). Danach: Grundbuchstabe aus der Unicode-Zerlegung (ř → r), sonst „?“.
FALLBACK = {"ı": "i", "ł": "l", "Ł": "L", "đ": "d", "Đ": "D", "ø": "o", "Ø": "O", "ħ": "h", "Ħ": "H", "ŧ": "t",
            "\u2011": "-", "\u00a0": " ", "\u202f": " "}


class Font:
    """CID-Schrift: Text als Glyphennummern (2 Bytes je Zeichen). Merkt sich die benutzten Glyphen für Breiten und
    ToUnicode."""

    def __init__(self, ttf: Ttf):
        self.ttf = ttf
        self.used: dict[int, int] = {}            # Glyphe → Unicode
        self.question = ttf.glyph(ord("?"))

    def gid(self, ch: str) -> int:
        cp = 32 if ch == "\t" else ord(ch)
        g = self.ttf.glyph(cp)
        if g == 0:
            alt = FALLBACK.get(ch) or (unicodedata.normalize("NFKD", ch)[:1] or "?")
            cp = ord(alt) if self.ttf.glyph(ord(alt)) else ord("?")
            g = self.ttf.glyph(cp)
        self.used.setdefault(g, cp)
        return g

    def encode(self, s: str) -> bytes:
        out = bytearray()
        for ch in s:
            if ord(ch) < 32 and ch != "\t":
                continue
            out += struct.pack(">H", self.gid(ch))
        return bytes(out)

    def width(self, b: bytes, size: float) -> float:
        return sum(self.ttf.advance(g) for (g,) in struct.iter_unpack(">H", b)) * size / 1000.0

    def to_unicode(self) -> bytes:
        rows = sorted((g, u) for g, u in self.used.items() if g and u <= 0xFFFF)
        out = ["/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
               "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
               "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n"]
        for i in range(0, len(rows), 100):
            part = rows[i:i + 100]
            out.append(f"{len(part)} beginbfchar\n" + "".join(f"<{g:04X}> <{u:04X}>\n" for g, u in part) + "endbfchar\n")
        out.append("endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        return "".join(out).encode("latin-1")

    def widths_array(self) -> str:
        return " ".join(f"{g} [{self.ttf.advance(g)}]" for g in sorted(self.used) if g)


W, H, MARGIN, TOP, BOTTOM = 595.0, 842.0, 56.0, 60.0, 64.0


def wrap_lines(font: Font, text: str, size: float, max_width: float) -> list[bytes]:
    out: list[bytes] = []
    for para in text.split("\n"):
        words = [w for w in para.strip().split(" ") if w]
        if not words:
            out.append(b"")
            continue
        cur = ""
        for w in words:
            while font.width(font.encode(w), size) > max_width and len(w) > 1:
                n = len(w) - 1
                while n > 1 and font.width(font.encode(w[:n]), size) > max_width:
                    n -= 1
                if cur:
                    out.append(font.encode(cur))
                    cur = ""
                out.append(font.encode(w[:n]))
                w = w[n:]
            cand = w if not cur else f"{cur} {w}"
            if not cur or font.width(font.encode(cand), size) <= max_width:
                cur = cand
            else:
                out.append(font.encode(cur))
                cur = w
        out.append(font.encode(cur))
    return out


def _fmt(v: float) -> str:
    r = math.floor(v * 100.0 + 0.5) / 100.0
    return str(int(r)) if r == int(r) else repr(r)


def _layout(font: Font, c: Content) -> list[tuple[bytes, float, float, float, bool]]:
    max_w = W - 2 * MARGIN
    lines = [(b, 9.5, MARGIN, 0.0, False) for b in wrap_lines(font, c.kicker, 9.5, max_w)]
    lines += [(b, 16.0, MARGIN, 4.0 if i == 0 else 0.0, False) for i, b in enumerate(wrap_lines(font, c.title, 16.0, max_w))]
    for i, (k, v) in enumerate(c.meta):
        lines += [(b, 9.5, MARGIN, 8.0 if i == 0 and j == 0 else 0.0, False)
                  for j, b in enumerate(wrap_lines(font, f"{k}: {v}", 9.5, max_w))]
    lines.append((b"", 1.0, MARGIN, 6.0, True))
    mark = font.encode("\u2022" if font.ttf.glyph(0x2022) != 0 else "-") + font.encode(" ")
    for title, text in c.sections:
        lines += [(b, 12.0, MARGIN, 12.0 if i == 0 else 0.0, False) for i, b in enumerate(wrap_lines(font, title, 12.0, max_w))]
        for raw in text.split("\n"):
            bullet = raw.lstrip().startswith("- ")
            body = raw.lstrip()[2:] if bullet else raw
            indent = 12.0 if bullet else 0.0
            for i, b in enumerate(wrap_lines(font, body, 10.5, max_w - indent)):
                bb = mark + b if bullet and i == 0 else b
                lines.append((bb, 10.5, MARGIN + (0.0 if bullet and i == 0 else indent), 2.0 if i == 0 else 0.0, False))
    return lines


def _pages(font: Font, c: Content) -> list[str]:
    pages: list[list[str]] = [[]]
    y = H - TOP
    for b, size, x, gap, rule in _layout(font, c):
        lh = 4.0 if rule else size * 1.38
        if y - gap - lh < BOTTOM:
            pages.append([])
            y = H - TOP
        else:
            y -= gap
        y -= lh
        if rule:
            pages[-1].append(f"0.6 G 0.6 w {_fmt(MARGIN)} {_fmt(y + 2)} m {_fmt(W - MARGIN)} {_fmt(y + 2)} l S 0 G\n")
        elif b:
            pages[-1].append(f"BT /F1 {_fmt(size)} Tf {_fmt(x)} {_fmt(y + size * 0.3)} Td <{b.hex().upper()}> Tj ET\n")
    out = []
    for i, p in enumerate(pages):
        foot = font.encode(c.footer.replace("{0}", str(i + 1)).replace("{1}", str(len(pages))))
        p.append(f"0.6 G 0.4 w {_fmt(MARGIN)} 44 m {_fmt(W - MARGIN)} 44 l S 0 G\n")
        p.append(f"BT /F1 8 Tf {_fmt(MARGIN)} 32 Td <{foot.hex().upper()}> Tj ET\n")
        out.append("".join(p))
    return out


def meta_clean(s: str) -> str:
    """Steuerzeichen machen XMP ungültig (XML 1.0) und Info/XMP ungleich → Leerzeichen (P2026-12-47)."""
    return re.sub(r"[\x00-\x1f\x7f]", " ", s)


def _xml(s: str) -> str:
    return meta_clean(s).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def _pdf_text(s: str) -> str:
    return "<FEFF" + meta_clean(s).encode("utf-16-be").hex().upper() + ">"


def pdf_date(iso: str) -> str:
    m = re.search(r"(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.\d+)?(Z|([+-])(\d{2}):(\d{2}))?", iso)
    if not m:
        return "D:19700101000000Z"
    g = m.groups()
    tz = "Z" if not g[6] or g[6] == "Z" else f"{g[7]}{g[8]}'{g[9]}'"
    return f"D:{g[0]}{g[1]}{g[2]}{g[3]}{g[4]}{g[5]}{tz}"


def xmp_date(iso: str) -> str:
    """Sekundenbruchteile weg (Info-Datum kennt keine), „Z“ → „+00:00“."""
    return re.sub(r"Z$", "+00:00", re.sub(r"(:\d{2})\.\d+", r"\1", iso))


def xmp(meta: Meta, producer: str = PRODUCER) -> str:
    created = xmp_date(meta.created)
    return f"""<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/">
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:format>application/pdf</dc:format>
<dc:title><rdf:Alt><rdf:li xml:lang="x-default">{_xml(meta.title)}</rdf:li></rdf:Alt></dc:title>
<dc:creator><rdf:Seq><rdf:li>{_xml(meta.author)}</rdf:li></rdf:Seq></dc:creator>
<dc:description><rdf:Alt><rdf:li xml:lang="x-default">{_xml(meta.subject)}</rdf:li></rdf:Alt></dc:description>
<dc:language><rdf:Bag><rdf:li>{_xml(meta.lang)}</rdf:li></rdf:Bag></dc:language>
</rdf:Description>
<rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/">
<xmp:CreateDate>{created}</xmp:CreateDate>
<xmp:ModifyDate>{created}</xmp:ModifyDate>
<xmp:CreatorTool>{_xml(producer)}</xmp:CreatorTool>
</rdf:Description>
<rdf:Description rdf:about="" xmlns:pdf="http://ns.adobe.com/pdf/1.3/">
<pdf:Producer>{_xml(producer)}</pdf:Producer>
<pdf:Keywords>{_xml(meta.keywords)}</pdf:Keywords>
</rdf:Description>
<rdf:Description rdf:about="" xmlns:pdfaid="http://www.aiim.org/pdfa/ns/id/">
<pdfaid:part>1</pdfaid:part>
<pdfaid:conformance>B</pdfaid:conformance>
</rdf:Description>
</rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""


def write(content: Content, meta: Meta, font_data: bytes) -> bytes:
    """PDF/A-1b als Bytes."""
    font = Font(Ttf(font_data))
    streams = _pages(font, content)
    out = bytearray()
    offsets: list[int] = []

    def raw(s: str):
        out.extend(s.encode("latin-1"))

    def obj(body: str):
        offsets.append(len(out))
        raw(f"{len(offsets)} 0 obj\n{body}\nendobj\n")

    def stream(d: str, data: bytes):
        offsets.append(len(out))
        raw(f"{len(offsets)} 0 obj\n<< {d} /Length {len(data)} >>\nstream\n")
        out.extend(data)
        raw("\nendstream\nendobj\n")

    out.extend(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    n = len(streams)
    first = 9
    kids = " ".join(f"{first + 2 * i} 0 R" for i in range(n))
    xmp_bytes = xmp(meta).encode("utf-8")
    t = font.ttf
    name = t.name
    obj(f"<< /Type /Catalog /Pages 2 0 R /Metadata 3 0 R /Lang {_pdf_text(meta.lang)} /OutputIntents [<< /Type /OutputIntent "
        "/S /GTS_PDFA1 /OutputConditionIdentifier (sRGB IEC61966-2.1) /Info (sRGB IEC61966-2.1) /DestOutputProfile 4 0 R >>] >>")
    obj(f"<< /Type /Pages /Kids [{kids}] /Count {n} >>")
    stream("/Type /Metadata /Subtype /XML", xmp_bytes)
    stream("/N 3", base64.b64decode(SRGB_ICC))
    cid, tounicode = first + 2 * n, first + 2 * n + 1
    obj(f"<< /Type /Font /Subtype /Type0 /BaseFont /{name} /Encoding /Identity-H /DescendantFonts [{cid} 0 R] "
        f"/ToUnicode {tounicode} 0 R >>")
    obj(f"<< /Type /FontDescriptor /FontName /{name} /Flags 32 /FontBBox [{' '.join(map(str, t.bbox))}] /ItalicAngle 0 "
        f"/Ascent {t.ascent} /Descent {t.descent} /CapHeight {t.cap_height} /StemV 80 /FontFile2 7 0 R >>")
    stream(f"/Length1 {len(font_data)} /Filter /FlateDecode", zlib.compress(font_data, 9))
    obj(f"<< /Title {_pdf_text(meta.title)} /Author {_pdf_text(meta.author)} /Subject {_pdf_text(meta.subject)} "
        f"/Keywords {_pdf_text(meta.keywords)} /Creator {_pdf_text(PRODUCER)} /Producer {_pdf_text(PRODUCER)} "
        f"/CreationDate ({pdf_date(meta.created)}) /ModDate ({pdf_date(meta.created)}) >>")
    for i, s in enumerate(streams):
        obj(f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 5 0 R >> >> "
            f"/Contents {first + 2 * i + 1} 0 R >>")
        stream("/Filter /FlateDecode", zlib.compress(s.encode("latin-1"), 9))
    obj(f"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /{name} /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) "
        f"/Supplement 0 >> /FontDescriptor 6 0 R /DW 1000 /W [{font.widths_array()}] /CIDToGIDMap /Identity >>")
    stream("/Filter /FlateDecode", zlib.compress(font.to_unicode(), 9))
    xref = len(out)
    doc_id = hashlib.md5(xmp_bytes + "".join(streams).encode("latin-1")).hexdigest().upper()
    raw(f"xref\n0 {len(offsets) + 1}\n0000000000 65535 f \n")
    for o in offsets:
        raw(f"{o:010d} 00000 n \n")
    raw(f"trailer\n<< /Size {len(offsets) + 1} /Root 1 0 R /Info 8 0 R /ID [<{doc_id}> <{doc_id}>] >>\nstartxref\n{xref}\n%%EOF\n")
    return bytes(out)


def document(doc, p, font_data: bytes | None = None, tz=None) -> bytes:
    """Fachsystem-Dokument (fachsystem.Doc) als PDF/A (Stichwörter: Dokumentart, Datum, Fall-/Patientennummer)."""
    from . import fachsystem as F
    data = font_data or system_font()
    if data is None:
        raise RuntimeError("Für PDF/A wurde keine TrueType-Schrift gefunden.")
    date = F.date_text(doc.created_at, tz)
    meta = [("Datum", f"{date}, {F.time_text(doc.created_at, tz)} Uhr")]
    person = " ".join(x for x in (p.id.strip(), ", ".join(y for y in (p.last_name.strip(), p.first_name.strip()) if y)) if x)
    if person:
        meta.append(("Patient/Klient", person))
    if doc.participants:
        meta.append(("Teilnehmende", ", ".join(doc.participants)))
    if doc.author:
        meta.append(("Verfasst von", doc.author))
    if doc.organization:
        meta.append(("Einrichtung", doc.organization))
    keywords = "; ".join(x for x in (f"Dokumentart={doc.kind.label}", f"Datum={date}",
                                       f"Fall={p.id.strip()}" if p.id.strip() else None, "Entwurf") if x)
    return write(
        Content(doc.kind.label, doc.title, meta, [(s.title, s.text) for s in doc.sections],
                "Entwurf aus Protokoll KI – vor Freigabe prüfen · Seite {0} von {1}"),
        Meta(f"{doc.kind.label}: {doc.title}", doc.author or doc.organization or PRODUCER, f"{doc.kind.label} vom {date}",
             keywords, F.iso_date_time(doc.created_at, tz)),
        data)
