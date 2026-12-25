"""Regressionstests: jeder Fall war einmal ein echter Fehler (Nummern siehe docs/testbibliothek.md).

Neue Funde kommen hierher (oder in die gemeinsame Datei app/src/test/resources/regression_paritaet.json,
wenn App und PC dieselbe Regel haben) – mit Prüfungsnummer im Namen, damit man den Anlass wiederfindet.
"""
import json
import logging
import os
import stat
import sys
import time
from datetime import date
from pathlib import Path

import numpy as np
import pytest

from pkpc import audio as au, core, dates, export, hausserver, package, redact, templates
from pkpc.model import Meeting, MeetingNote, meeting_from_json, valid_meeting_id

GOLDEN = json.loads((Path(__file__).resolve().parents[2] / "app/src/test/resources/regression_paritaet.json")
                    .read_text("utf-8"))


# ------------------------------------------------------------------ P2026-12-01 Kopplungscode durchprobieren

def test_p01_kopplung_sperrt_nach_fehlversuchen(monkeypatch):
    now = [1_000_000.0]
    monkeypatch.setattr(hausserver.time, "time", lambda: now[0])
    p = hausserver.Pairing()
    code = p.current()
    wrong = "000000" if code != "000000" else "111111"
    for _ in range(hausserver.PAIR_MAX_FAILS):
        assert p.check(wrong) == (False, "")
    # gesperrt: auch der richtige (alte) Code gilt nicht, und es gibt keinen Code, der weiter gilt
    assert p.check(code) == (False, "")
    assert p.codes == {}
    assert p.locked_until - now[0] == hausserver.PAIR_LOCK_MIN
    # nach der Sperre zeigt die Verwaltung einen neuen Code, der gilt
    now[0] += hausserver.PAIR_LOCK_MIN + 1
    fresh = p.current()
    assert p.check(fresh) == (True, "")


def test_p01_sperre_waechst_und_endet_nach_erfolg(monkeypatch):
    now = [2_000_000.0]
    monkeypatch.setattr(hausserver.time, "time", lambda: now[0])
    p = hausserver.Pairing()
    locks = []
    for _ in range(8):
        p.current()
        for _ in range(hausserver.PAIR_MAX_FAILS):
            p.check("x")
        locks.append(p.lock_sec)
        now[0] = p.locked_until + 1
    assert locks[:3] == [60, 120, 240] and max(locks) == hausserver.PAIR_LOCK_MAX
    assert p.check(p.current()) == (True, "")
    assert p.lock_sec == 0


def test_p01_dauerraten_haelt_code_nicht_am_leben(monkeypatch):
    """Früher erneuerte jeder 5. Fehlversuch die Codes: 40 Versuche in 60 Minuten, Code blieb gültig."""
    now = [3_000_000.0]
    monkeypatch.setattr(hausserver.time, "time", lambda: now[0])
    p = hausserver.Pairing()
    p.current()
    for _ in range(40):
        p.check("999999x")
        now[0] += 90
    assert p.codes == {}          # kein Code mehr im Umlauf, bis die Verwaltung einen neuen anzeigt


# ------------------------------------------------------------------ P2026-12-02 Kennung als Pfad

@pytest.mark.parametrize("mid", GOLDEN["kennungen"]["ungueltig"])
def test_p02_ungueltige_kennung_wird_abgelehnt(mid):
    assert not valid_meeting_id(mid)
    with pytest.raises(ValueError):
        meeting_from_json({"id": mid, "title": "t", "createdAt": 1, "audioFile": "", "status": "RECORDED"})


@pytest.mark.parametrize("mid", GOLDEN["kennungen"]["gueltig"])
def test_p02_gueltige_kennung(mid):
    assert meeting_from_json({"id": mid, "title": "t", "createdAt": 1, "audioFile": "", "status": "RECORDED"}).id == mid


def _lib(tmp_path):
    return core.Library(tmp_path / "ablage")


def test_p02_paket_mit_pfad_in_der_kennung_schreibt_nichts_nach_aussen(tmp_path):
    lib = _lib(tmp_path)
    wav = tmp_path / "a.wav"
    au.write_wav(str(wav), np.zeros(32000, dtype=np.float32))
    good = Meeting(id="m-1", title="T", created_at=1764590000000, audio_file="", status="RECORDED")
    pkg = package.write(tmp_path / "x.protokoll", package.Package(good, created_by="android"), wav)
    # Kennung nachträglich fälschen (wie eine präparierte Datei)
    import zipfile
    bad = tmp_path / "boese.protokoll"
    with zipfile.ZipFile(pkg) as zin, zipfile.ZipFile(bad, "w") as zout:
        for n in zin.namelist():
            data = zin.read(n)
            if n == "protokoll.json":
                o = json.loads(data.decode("utf-8"))
                o["meeting"]["id"] = "../../ausbruch"
                data = json.dumps(o).encode("utf-8")
            zout.writestr(n, data)
    with pytest.raises(Exception):
        core.import_file(lib, bad, "ALLGEMEIN")
    assert not (tmp_path / "ausbruch").exists() and not (tmp_path.parent / "ausbruch").exists()
    assert lib.list() == [] if hasattr(lib, "list") else True
    # kein liegengebliebener Zwischenordner mit dem Audio der abgelehnten Datei
    assert [p for p in lib.root.rglob("audio.wav")] == []


# ------------------------------------------------------------------ P2026-12-03 Skript in Vorlagen (PC-Oberfläche)

def test_p03_vorlage_aus_fremder_datei_ohne_html():
    t = templates.from_json({"id": "u1", "name": "<img src=x onerror=alert(1)>\x07 Team",
                             "description": "Zeile\x00 eins\n<script>"})
    assert t is not None and "\x07" not in t.name and "\x00" not in t.description and "\n" not in t.description
    assert templates.from_json({"id": "a'b\"><x", "name": "Team"}) is None


def test_p03_oberflaeche_setzt_vorlagentexte_nie_roh_ein():
    html = (Path(export.__file__).parent / "ui" / "index.html").read_text("utf-8")
    for raw in ("${x.label}", "${x.description}", 'value="${x.id}"'):
        assert raw not in html, f"{raw} ohne esc() in index.html"


# ------------------------------------------------------------------ P2026-12-04 Schwärzen: Notizen

def test_p04_notizen_und_fototext_werden_geschwaerzt(tmp_path):
    c = GOLDEN["notizen"]
    m = Meeting(id="n1", title="Fall", created_at=1, audio_file="", status="DONE", sensitive_terms=c["terms"],
                notes=[MeetingNote(id=str(i), text=n["text"], ocr=n["ocr"], image=n.get("image"))
                       for i, n in enumerate(c["notes"])])
    r = redact.redact(m)
    assert [[n.text, n.ocr] for n in r.notes] == c["expect"]
    files = export.export_redacted(m, tmp_path)
    text = Path(files["redacted-md"]).read_text("utf-8")
    assert "Wagner" not in text and "0171" not in text and "1950" not in text


@pytest.mark.parametrize("case", GOLDEN["schwaerzen"], ids=lambda c: c["name"])
def test_p07_p08_schwaerzen_eszett_und_fremde_grossbuchstaben(case):
    assert redact.RedactionPlan.build(case["terms"], []).apply(case["text"]) == case["expect"]


# ------------------------------------------------------------------ P2026-12-05 Löschfrist und importierte Aufnahme

def test_p05_alte_aufnahme_wird_nach_import_nicht_sofort_geloescht(tmp_path):
    lib = _lib(tmp_path)
    wav = tmp_path / "Sitzung_Mai.wav"
    au.write_wav(str(wav), (np.random.default_rng(1).standard_normal(48000) * 0.1).astype(np.float32))
    old = time.time() - 200 * 86400
    os.utime(wav, (old, old))
    m, _ = core.import_file(lib, wav, "ALLGEMEIN")
    now_ms = int(time.time() * 1000)
    assert m.created_at < now_ms - 199 * 86400_000          # Datum der Sitzung bleibt das der Datei
    assert core.retention_start(m) >= now_ms - 60_000       # die Frist zählt ab dem Import
    assert not core.is_expired(core.retention_start(m), now_ms, 90)
    assert core.is_expired(core.retention_start(m), now_ms + 91 * 86400_000, 90)


# ------------------------------------------------------------------ P2026-12-06 Logbuch ohne Inhalte

def test_p06_logbuch_nennt_keine_namen_und_saetze():
    src = Path(core.__file__).read_text("utf-8")
    assert 'log.info("Namen vereinheitlicht %s: %s"' not in src
    assert 'log.info("Fachbegriffe: „%s“' not in src


# ------------------------------------------------------------------ P2026-12-10 erneut geschickte Besprechung

def test_p10_erneut_eingereiht_waehrend_sie_laeuft(tmp_path, monkeypatch):
    import threading
    lib = _lib(tmp_path)
    m = lib.create("T", status="RECORDED")
    started, release, runs = threading.Event(), threading.Event(), []

    def fake_run(self, mid, summary_only):
        runs.append(mid)
        started.set()
        release.wait(5)

    monkeypatch.setattr(core.Processor, "_run", fake_run)
    proc = core.Processor(lib, core.SettingsStore(tmp_path / "s.json"), tmp_path / "docs")
    proc.enqueue(m.id)
    assert started.wait(5)
    proc.enqueue(m.id)             # dasselbe Gerät schickt erneut, der alte Lauf endet gerade erst
    release.set()
    deadline = time.time() + 5
    while len(runs) < 2 and time.time() < deadline:
        time.sleep(0.02)
    assert runs == [m.id, m.id]


# ------------------------------------------------------------------ P2026-12-09 Export bei ungewöhnlichem Text

@pytest.mark.parametrize("case", GOLDEN["dateinamen"], ids=lambda c: c["name"])
def test_p09_dateiname_passt_in_255_bytes(case):
    name = export.sanitize_file_name(case["title"])
    assert name and len(name.encode("utf-8")) <= case["maxBytes"]


def test_p09_steuerzeichen_verhindern_word_nicht(tmp_path):
    m = Meeting(id="c1", title="Team\x0bsitzung\x01", created_at=1764590000000, audio_file="", status="DONE")
    blocks = export.build_blocks(m)
    assert all("\x0b" not in b.text and "\x01" not in b.text for b in blocks)
    assert export.write_docx(blocks, tmp_path / "x.docx").stat().st_size > 0


def test_p11_riesige_frist_bricht_nicht_ab():
    assert dates.resolve("in 4000000 Tagen", date(2026, 12, 12)) == "in 4000000 Tagen"
    assert dates.parse("in 3 Tagen", date(2026, 12, 12)) == date(2026, 12, 15)


@pytest.mark.skipif(sys.platform == "win32", reason="Dateirechte nur unter Linux/macOS")
def test_p12_zugangsdatei_nur_fuer_eigenen_benutzer(tmp_path, monkeypatch):
    from pkpc import server
    monkeypatch.setattr(server, "app_data", lambda: tmp_path)

    class _App:
        token = "geheim"
    monkeypatch.setattr(server, "make_handler", lambda app: __import__("http.server").server.BaseHTTPRequestHandler)
    srv = server.serve(_App(), 0)
    try:
        assert stat.S_IMODE((tmp_path / "instance.json").stat().st_mode) == 0o600
    finally:
        srv.shutdown()
        srv.server_close()


def test_p22_team_gilt_ueberall_als_niemand_bestimmtes():
    """P2026-12-22: „Das Team“/„alle Beteiligten“ galt nur in der Android-App als „niemand Bestimmtes“ (Dubletten,
    Klientenregel); PC und iPhone behandelten es wie einen Namen. Muster jetzt gleich (ProtocolGenerator.kt GENERIC)."""
    from pkpc.generator import GENERIC
    for o in ("Das Team", "alle Beteiligten", "Alle Mitarbeitenden", "team", "offen", "Person 2"):
        assert GENERIC.match(o), o
    for o in ("Frau Celik", "Teamleitung", "Herr Brandt"):
        assert not GENERIC.match(o), o
    kt = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/engine/ProtocolGenerator.kt").read_text("utf-8")
    sw = (Path(__file__).resolve().parents[2] / "ios/Core/Sources/ProtokollCore/Generator.swift").read_text("utf-8")
    muster = GENERIC.pattern
    assert muster.replace("\\", "\\\\") in kt and muster in sw


def test_p24_paket_mit_obergrenze_beim_entpacken(tmp_path, monkeypatch):
    """P2026-12-24: ein präpariertes .protokoll-Paket konnte am Hausserver beliebig viel entpacken."""
    import zipfile
    from pkpc import package
    p = tmp_path / "x.protokoll"
    with zipfile.ZipFile(p, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("protokoll.json", json.dumps({"format": package.FORMAT, "version": 1, "meeting": {"id": "a"}}))
        z.writestr("audio.wav", b"\0" * 2_000_000)      # gepackt winzig, entpackt 2 MB
    monkeypatch.setattr(package, "MAX_UNPACKED", 1_000_000)
    with pytest.raises(ValueError, match="zu groß"):
        package.read(p, tmp_path / "a.wav")
    assert not (tmp_path / "a.wav").exists()
    assert package.meeting_id(p) is None and package.templates_of(p) == []


# ------------------------------------------------------------------ P2026-12-30/31 Zuständige aus dem Belegsatz, „mir“
@pytest.mark.parametrize("case", GOLDEN["zustaendige"], ids=lambda c: c["name"])
def test_p30_zustaendige_aus_belegsatz(case):
    from pkpc import generator
    from pkpc.model import Segment
    segs = [Segment(s, i, i + 1, t) for i, (s, t) in enumerate(case["segments"])]
    names = {int(k): v for k, v in case["names"].items()}
    got = generator.resolve_owner(case["owner"], case["ref"], segs, lambda i: names.get(i, f"Person {i + 1}"),
                                  case["task"])
    assert got == case["out"]


@pytest.mark.parametrize("case", GOLDEN["ichbezug"], ids=lambda c: c["name"])
def test_p31_mir_in_aufgabe_aus_bitte(case):
    from pkpc import transkriptregeln as TR
    assert TR.ich_bezug(case["text"], case["speaker"]) == case["out"]


@pytest.mark.parametrize("case", GOLDEN["halluzination"], ids=lambda c: c["name"])
def test_p32_echte_saetze_sind_kein_untertitel_muell(case):
    from pkpc.transcribe import is_hallucination
    assert is_hallucination(case["text"], case["n"]) == case["out"]


def test_p38_pruefsummen_gleich_wie_app_und_wirksam(tmp_path):
    """P2026-12-38: Modelldateien ohne Prüfsumme – abgeschnittene/veränderte Downloads fielen erst beim Laden auf."""
    import re
    from pkpc import catalog
    kt = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/engine/ModelCatalog.kt").read_text("utf-8")
    assert dict(re.findall(r'"([^"]+)" to "([0-9a-f]{64})"', kt)).items() <= catalog.SHA256.items()
    assert all(f.name in catalog.SHA256 for f in catalog.whisper_files("parakeet"))
    p = tmp_path / "x"
    p.write_bytes(b"kaputt")
    assert not catalog.sha256_ok("parakeet-tokens.txt", p)
    assert catalog.sha256_ok("unbekannt.gguf", p)


def test_p60_pruefsummen_fuer_alle_modelle_auf_allen_plattformen():
    """P2026-12-60 (M5): die großen Sprachmodelle (GGUF) und die Stimmen-Modelle hatten keine Prüfsumme; Hugging-Face-
    Adressen zeigten auf „main“ (eine spätere Änderung dort hätte jeden neuen Download scheitern lassen)."""
    import re
    from pkpc import catalog, hausserver
    root = Path(__file__).resolve().parents[2]
    files = [f for s in [*catalog.SETS, *catalog.EXTRAS, *hausserver.SERVER_SETS] for f in s.all_files()]
    assert [f.name for f in files if f.name not in catalog.SHA256] == []
    assert [u for f in files for u in f.urls if "/resolve/main/" in u] == []
    kt = (root / "app/src/main/java/de/protokollki/engine/ModelCatalog.kt").read_text("utf-8")
    sw = (root / "ios/App/Sources/Engine/Models.swift").read_text("utf-8")
    kt_sha = dict(re.findall(r'"([^"]+)" to "([0-9a-f]{64})"', kt))
    sw_sha = dict(re.findall(r'"([^"]+)": "([0-9a-f]{64})"', sw))
    assert kt_sha.items() <= catalog.SHA256.items() and sw_sha.items() <= catalog.SHA256.items()
    # jede Datei, die Android bzw. das iPhone lädt, hat eine Prüfsumme; keine Adresse auf „main“
    kt_targets = set(re.findall(r'target = "([^"$]+)"', kt)) | set(re.findall(r'const val (?:EMBEDDING|VOICE_EMBEDDING|ENHANCER|SEGMENTATION) = "([^"]+)"', kt))
    kt_targets |= {f"{p}-{x}" for p in ("parakeet",) for x in ("encoder.int8.onnx", "decoder.int8.onnx", "joiner.int8.onnx", "tokens.txt")}
    kt_targets = {t for t in kt_targets if "." in t}
    assert sorted(kt_targets - kt_sha.keys()) == []
    sw_names = set(re.findall(r'ModelFile\(name: "([^"]+)"', sw)) | {"pyannote-segmentation-3-0.onnx",
                                                                    "3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx"}
    assert sorted(sw_names - sw_sha.keys()) == []
    assert "resolve/main" not in kt and "resolve/main" not in sw


def test_p60_falsche_pruefsumme_neu_laden_dann_verstaendliche_meldung(tmp_path, monkeypatch):
    """P2026-12-60 (M5): kaputte Datei wird verworfen und einmal neu geladen; bleibt sie kaputt, Laien-Meldung."""
    from pkpc import catalog
    monkeypatch.setattr(catalog, "models_dir", lambda: tmp_path)
    good = b"x" * 2000
    import hashlib
    monkeypatch.setitem(catalog.SHA256, "t.gguf", hashlib.sha256(good).hexdigest())
    f = catalog.ModelFile("t.gguf", ["https://a/t.gguf"], len(good))
    s = catalog.ModelSet("t", "T", "", 0, "parakeet", f, 1024)
    monkeypatch.setattr(s, "all_files", lambda: [f])
    for answers, ok in (([b"y" * 2000, good], True), ([b"y" * 2000, b"z" * 2000], False)):
        (tmp_path / "t.gguf").unlink(missing_ok=True)
        calls = []

        def fake(url, part, _a=answers):
            calls.append(url)
            part.write_bytes(_a[len(calls) - 1])
        d = catalog.Downloader()
        monkeypatch.setattr(d, "_download", fake)
        d._run(s, None)
        assert len(calls) == 2
        if ok:
            assert d.error is None and (tmp_path / "t.gguf").read_bytes() == good
        else:
            assert d.error == catalog.CORRUPT and not (tmp_path / "t.gguf").exists()
            assert "Prüfsumme" not in d.error and "gguf" not in d.error


def test_p85_pc_prueft_vor_dem_umbenennen(tmp_path, monkeypatch):
    """P2026-12-85 (Fable K7): Am PC wurde die Datei erst umbenannt und dann geprüft. Endete das Programm während der
    Prüfung, galt eine ungeprüfte (evtl. kaputte) Datei für immer als installiert."""
    import hashlib
    from pkpc import catalog
    monkeypatch.setattr(catalog, "models_dir", lambda: tmp_path)
    good = b"g" * 3000
    monkeypatch.setitem(catalog.SHA256, "t.gguf", hashlib.sha256(good).hexdigest())
    f = catalog.ModelFile("t.gguf", ["https://a/t.gguf"], len(good))
    seen = []
    real = catalog.sha256_ok

    def spy(name, p):
        seen.append((p.name, (tmp_path / "t.gguf").exists()))
        return real(name, p)
    monkeypatch.setattr(catalog, "sha256_ok", spy)
    d = catalog.Downloader()
    monkeypatch.setattr(d, "_download", lambda url, part: part.write_bytes(good))
    d._fetch(f)
    assert seen == [("t.gguf.part", False)]          # geprüft wird die .part-Datei, das Ziel gibt es da noch nicht
    assert (tmp_path / "t.gguf").read_bytes() == good and not (tmp_path / "t.gguf.part").exists()


def test_p86_pc_kaputtes_archiv_wird_geloescht(tmp_path, monkeypatch):
    """P2026-12-86 (Fable K8): Ein beschädigtes Archiv blieb liegen und wurde bei jedem neuen Versuch wieder benutzt;
    der Weg über das Archiv blieb gesperrt, bis jemand die Datei von Hand löschte."""
    import io
    import tarfile
    from pkpc import catalog
    monkeypatch.setattr(catalog, "models_dir", lambda: tmp_path)
    url = "https://a/paket.tar.bz2"
    f = catalog.ModelFile("x-tokens.txt", [url], 10, archive_member="paket/tokens.txt")
    monkeypatch.setattr(catalog, "SETS", [])
    monkeypatch.setattr(catalog, "EXTRAS", [catalog.ExtraPack("x", "X", "", [f])])
    calls = []

    def broken(u, target):
        calls.append(u)
        target.write_bytes(b"kein bz2" * 200)
    d = catalog.Downloader()
    monkeypatch.setattr(d, "_fetch_direct", broken)
    with pytest.raises(Exception):
        d._fetch(f)
    assert list(tmp_path.glob("_*.tar.bz2")) == []      # kaputtes Archiv weg
    # zweiter Versuch lädt neu und klappt mit einem gültigen Archiv
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w:bz2") as tar:
        data = b"hallo welt"
        ti = tarfile.TarInfo("paket/tokens.txt")
        ti.size = len(data)
        tar.addfile(ti, io.BytesIO(data))
    monkeypatch.setattr(d, "_fetch_direct", lambda u, target: target.write_bytes(buf.getvalue()))
    d._fetch(f)
    assert (tmp_path / "x-tokens.txt").read_bytes() == b"hallo welt"
    assert list(tmp_path.glob("_*.tar.bz2")) == []


@pytest.mark.parametrize("case", GOLDEN["termin"], ids=lambda c: c["name"])
def test_p42_folgetermin_nicht_bei_anderem_anlass(case):
    from pkpc.termin import naechster_termin
    t = naechster_termin([case["text"]])
    assert (list(t[1:]) if t else None) == case["out"]


def test_p43_pc_oberflaeche_lehnt_kaputte_laenge_ab(tmp_path, monkeypatch):
    """P2026-12-43: negative Content-Length ließ die Anfrage am PC hängen (Lesen bis Verbindungsende), riesige Länge
    füllte den Speicher, eine JSON-Liste endete im Handler. Jetzt sofort 400."""
    import socket
    from pkpc import server
    monkeypatch.setattr(server, "app_data", lambda: tmp_path)

    class _App:
        token = "geheim"
    srv = server.serve(_App(), 0)
    port = srv.server_address[1]

    def post(length: str, body: bytes = b"") -> bytes:
        with socket.create_connection(("127.0.0.1", port), timeout=5) as s:
            s.sendall(b"POST /api/dismiss HTTP/1.1\r\nHost: x\r\nX-Token: geheim\r\nContent-Length: " + length.encode()
                      + b"\r\nConnection: close\r\n\r\n" + body)
            data = b""
            while True:
                chunk = s.recv(4096)
                if not chunk:
                    return data
                data += chunk
    try:
        assert b" 400 " in post("-1").split(b"\r\n")[0]
        assert b" 400 " in post(str(1 << 30)).split(b"\r\n")[0]
        assert b" 400 " in post("2", b"[]").split(b"\r\n")[0]
    finally:
        srv.shutdown()
        srv.server_close()


def test_p45_besprechungsprogramm_nur_ganzer_name_und_wav_kopf(tmp_path):
    """P2026-12-45: „teams“ traf „steamservice“, „zoom“ „zoomit“, „opera“ „operator“. Hängt ein Gerät beim Beenden,
    blieb der WAV-Kopf auf 0 Proben (Aufnahme wirkte leer)."""
    import wave
    import numpy as np
    from pkpc import online
    for raw in ("steamservice.exe", "zoomit64.exe", "operator.exe", r"C:#Tools#steam.exe"):
        assert online.app_name(raw) is None, raw
    for raw, want in (("ms-teams.exe", "Microsoft Teams"), ("Zoom.exe", "Zoom"), ("DiscordPTB.exe", "Discord"),
                      ("opera.exe", "Browser (z. B. Google Meet)"), ("3CXDesktopApp.exe", "Telefon (3CX)"),
                      ("firefox-esr", "Browser (z. B. Google Meet)")):
        assert online.app_name(raw) == want, raw
    p = tmp_path / "mic.wav"
    w = wave.open(str(p), "wb")
    w.setnchannels(1)
    w.setsampwidth(2)
    w.setframerate(16000)
    w.writeframes(b"")                               # Kopf mit 0 Proben, wie beim Start geschrieben
    w._file.flush()
    with open(p, "ab") as f:
        f.write(np.zeros(16000, "<i2").tobytes())    # 1 s Ton, Kopf nicht aktualisiert (Gerät hängt)
    online.fix_wav_header(p)
    with wave.open(str(p), "rb") as r:
        assert r.getnframes() == 16000


def test_p47_pdfa_datum_mit_bruchteilen_und_steuerzeichen():
    """P2026-12-47: Zeit mit Sekundenbruchteilen verlor die Zeitzone, Steuerzeichen im Titel machten XMP ungültig."""
    import xml.dom.minidom
    from pkpc import pdfa
    assert pdfa.pdf_date("2026-12-12T10:00:00.123+01:00") == "D:20261212100000+01'00'"
    assert pdfa.pdf_date("2026-12-12T10:00:00.5Z") == "D:20261212100000Z"
    assert pdfa.xmp_date("2026-12-12T10:00:00.123+01:00") == "2026-12-12T10:00:00+01:00"
    m = pdfa.Meta(title="Team\x0bsitzung\x01", author="A", subject="S", keywords="K", lang="de-DE",
                  created="2026-12-12T10:00:00.123+01:00")
    x = pdfa.xmp(m)
    xml.dom.minidom.parseString(x.split("?>", 1)[1].rsplit("<?xpacket", 1)[0])   # wohlgeformt
    assert "Team sitzung " in x


def test_p49_aufgaben_erkennen_aus():
    """P2026-12-49: Schalter „Aufgaben erkennen“ (David, S23+ zu langsam). Aus: Grammatik gibt "aufgaben": [] fest vor
    (Modell schreibt keine Aufgaben, Prompt bleibt gleich für die Vorberechnung), keine Regel-Aufgaben aus Zusagen,
    kein Nachfassen; Wortprotokoll braucht dann gar keinen Modelllauf. Gleiche Ersetzung in Kotlin und Swift."""
    from pkpc import generator as g
    from pkpc.model import Segment, Speaker
    for gr in (g.SUMMARY_GRAMMAR, g.compact(g.SUMMARY_GRAMMAR), g.sections_grammar([])):
        out = g.without_tasks(gr)
        assert '[]" tail' in out and '" tasks tail' not in out

    class M:
        context_size = 4096

        def __init__(self):
            self.grammars = []

        def count_tokens(self, t):
            return len(t) // 4 + 1

        def complete(self, system, user, max_tokens, temperature, grammar, progress):
            self.grammars.append(grammar)
            return ('{"zusammenfassung":"Z.","themen":[],"beschluesse":[],"offene_punkte":[],'
                    '"aufgaben":[{"aufgabe":"Angebote schicken","verantwortlich":"Herr Brandt","frist":"morgen"}],'
                    '"erledigte_aufgaben":[],"sensible_daten":[]}')
    segs = [Segment(0, 0, 4, "Herr Brandt, schicken Sie mir bitte die Angebote bis morgen."),
            Segment(1, 4, 6, "Ja, das mache ich bis morgen.")]
    sp = [Speaker(0, "Frau Albers"), Speaker(1, "Herr Brandt")]
    an = M()
    assert g.ProtocolGenerator(an).generate("T", 1795392000000, segs, sp, True).tasks
    aus = M()
    res = g.ProtocolGenerator(aus, tasks_on=False).generate("T", 1795392000000, segs, sp, True)
    assert res.tasks == [] and len(aus.grammars) == 1 and '[]" tail' in aus.grammars[0]
    wort = M()
    assert g.ProtocolGenerator(wort, tasks_on=False).generate("T", 1795392000000, segs, sp, False).tasks == []
    assert wort.grammars == []
    kt = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/engine/ProtocolGenerator.kt").read_text("utf-8")
    sw = (Path(__file__).resolve().parents[2] / "ios/Core/Sources/ProtokollCore/Generator.swift").read_text("utf-8")
    assert 'grammar.replace("\\" tasks tail", "[]\\" tail")' in kt
    assert 'replacingOccurrences(of: "\\" tasks tail", with: "[]\\" tail")' in sw


def test_p49_aufgaben_aus_gilt_auch_am_hausserver(tmp_path):
    """P2026-12-49: Das Handy schickt „Aufgaben erkennen: aus“ im Paket mit; der Hausserver übernimmt es."""
    from pkpc import package
    from pkpc.model import Meeting
    m = Meeting(id="m1", title="T", created_at=1795392000000, audio_file="", status="RECORDED")
    p = package.write(tmp_path / "a.protokoll", package.Package(m, detect_tasks=False), None)
    assert package.read(p, tmp_path / "x.wav").detect_tasks is False
    p2 = package.write(tmp_path / "b.protokoll", package.Package(m), None)
    assert package.read(p2, tmp_path / "y.wav").detect_tasks is True
