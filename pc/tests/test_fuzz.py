"""Zufallstests (Fuzzing) für fremde Eingaben: Pakete vom Handy, Anfragen an den Hausserver, freie Texte.

Die Abschlussprüfung 12.12. fand die schwersten Fehler bei fremden Dateien und Anfragen. Diese Tests werfen
tausende verdrehte Eingaben auf dieselben Stellen und prüfen Eigenschaften statt fester Ergebnisse:
- kaputte Datei → verständliche Meldung (ValueError), nie Absturz, nie Reste in der Ablage, nie Schreiben außerhalb;
- kaputte Anfrage → Antwort 4xx, nie „Interner Fehler“ (500) und nie hängende Verbindung;
- freier Text → kein Absturz, Ergebnis in Grenzen.

Fester Startwert (reproduzierbar). Mehr Durchläufe: PK_FUZZ_N=5000 pytest tests/test_fuzz.py
Fund aus dem ersten Lauf (12.12.): P2026-12-26 (Paket), P2026-12-27 (Hausserver-Anfragen), testbibliothek.md.
"""
from __future__ import annotations

import copy
import http.client
import json
import os
import random
import ssl
import string
import urllib.parse
import zipfile
from datetime import date
from pathlib import Path

import numpy as np
import pytest

from pkpc import audio as au
from pkpc import catalog, core, dates, generator, hausserver, package, redact
from pkpc.export import sanitize_file_name
from pkpc.model import Meeting, Segment

N = int(os.environ.get("PK_FUZZ_N", "150"))
WEIRD = [None, 0, -1, 10 ** 30, 1e308, "", "x" * 3000, [], [1, "a", None], {}, {"a": 1}, True, "../..", "\x00",
         "NaN", "ä€😀"]


def _weird(rnd):
    return copy.deepcopy(rnd.choice(WEIRD))


def _mutate(rnd, o, depth=0):
    if isinstance(o, dict) and o:
        k = rnd.choice(list(o))
        o[k] = _weird(rnd) if rnd.random() < 0.5 or depth > 4 else _mutate(rnd, o[k], depth + 1)
        return o
    if isinstance(o, list) and o:
        i = rnd.randrange(len(o))
        o[i] = _weird(rnd) if rnd.random() < 0.5 or depth > 4 else _mutate(rnd, o[i], depth + 1)
        return o
    return _weird(rnd)


# ------------------------------------------------------------------ Pakete (.protokoll) vom Handy

def _base_package(tmp_path):
    wav = tmp_path / "a.wav"
    au.write_wav(str(wav), np.zeros(1600, dtype=np.float32))
    m = Meeting(id="m-1", title="T", created_at=1764590000000, audio_file="", status="DONE")
    good = package.write(tmp_path / "g.protokoll", package.Package(m, created_by="android", vocabulary=["x"]), wav)
    with zipfile.ZipFile(good) as z:
        entries = {n: z.read(n) for n in z.namelist()}
    info = json.loads(entries["protokoll.json"])
    info["meeting"].update({
        "segments": [{"s": 0, "a": 0, "b": 1, "t": "Hallo"}], "speakers": [{"id": 0, "name": "A"}],
        "summary": {"overview": "o", "topics": [{"title": "t", "points": ["p"], "refs": [0]}], "decisions": ["d"]},
        "tasks": [{"text": "x", "owner": "A", "due": "offen", "id": "t1"}], "notes": [{"id": "n1", "text": "n"}]})
    info["settings"] = {"language": "de", "vocabulary": ["a"], "versions": [{"kind": "x"}], "subareas": ["s"]}
    info["folder"] = {"id": "f1", "name": "F", "type": "KLIENT"}
    info["templates"] = [{"id": "u1", "name": "V", "sections": [{"title": "a"}]}]
    info["openTasks"] = [{"taskId": "t", "meetingId": "m", "text": "x", "owner": "o"}]
    return entries, info


def test_fuzz_paket_vom_handy(tmp_path):
    """P2026-12-26: kaputte Felder (Liste statt Zahl, null statt Objekt) → Absturz mit TypeError/AttributeError und
    entpackte Tonspur blieb als Rest in der Ablage liegen."""
    rnd = random.Random(1226)
    entries, info = _base_package(tmp_path)
    for it in range(N):
        o = json.loads(json.dumps(info))
        for _ in range(rnd.randint(1, 3)):
            _mutate(rnd, o)
        e = dict(entries)
        e["protokoll.json"] = json.dumps(o).encode() if rnd.random() > 0.05 else bytes(rnd.randbytes(40))
        if rnd.random() < 0.15:
            e[rnd.choice(["notes/../x.jpg", "notes/a.jpg", "../x", "notes/" + "a" * 200 + ".jpg"])] = b"junk"
        p = tmp_path / f"f{it}.protokoll"
        with zipfile.ZipFile(p, "w") as z:
            for n, d in e.items():
                z.writestr(n, d)
        lib = core.Library(tmp_path / f"lib{it}")
        try:
            core.import_file(lib, p, "ALLGEMEIN")
        except (ValueError, zipfile.BadZipFile):
            rest = [d for d in lib.root.iterdir() if d.is_dir() and any(d.rglob("*"))] if lib.root.exists() else []
            assert rest == [], f"Durchlauf {it}: Reste nach Ablehnung {rest}"
        except Exception as err:  # noqa: BLE001
            pytest.fail(f"Durchlauf {it}: {type(err).__name__}: {err} bei {json.dumps(o)[:300]}")
    erlaubt = {"a.wav", "g.protokoll"}
    fremd = [q.name for q in tmp_path.iterdir() if q.name not in erlaubt and not q.name.startswith(("f", "lib"))]
    assert fremd == [], f"außerhalb der Ablage geschrieben: {fremd}"


# ------------------------------------------------------------------ Anfragen an den Hausserver

PATHS = ["/api/v1/info", "/api/v1/jobs", "/api/v1/jobs/{x}", "/api/v1/pair", "/api/v1/templates", "/api/v1/share",
         "/api/v1/share/{x}", "/api/v1/connectors", "/api/v1/bot", "/api/v1/bot/sessions", "/api/v1/bot/sessions/{x}",
         "/api/v1/team", "/api/v1/team/{t}/join", "/api/v1/team/{t}/sync", "/api/v1/team/{t}/records/{x}",
         "/api/v1/team/{t}/invite", "/api/v1/team/{t}/members/{m}/remove", "/api/v1/team/{t}/members/{m}/role",
         "/api/v1/team/{t}", "/team/", "/team/{x}", "/admin/state", "/admin/block", "/admin/group",
         "/admin/group-remove", "/admin/remove", "/admin/settings", "/admin/team-remove", "/admin/template",
         "/admin/template-pack", "/admin/template-remove", "/admin/bot", "/admin/bot/remove", "/admin/bot/send",
         "/admin/bot/settings", "/admin/bot/stop", "/admin/connect", "/admin/connect/global",
         "/admin/connect/target", "/admin/connect/target-remove", "/admin/connect/test", "/admin/connect/state",
         "/admin"]
IDS = ["x", "..", "%2e%2e", "a" * 300, "", "0", "-1", "ä", "%00"]
KEYS = ["name", "teamId", "memberId", "code", "role", "hours", "blob", "base", "id", "deviceId", "group",
        "retentionHours", "teamInbox", "logRetentionDays", "sections", "title", "template", "url", "target", "kind",
        "text", "since", "meetingId", "templates", "enabled", "type", "device", "sessionId"]


def test_fuzz_anfragen_an_den_hausserver(tmp_path, monkeypatch):
    """P2026-12-27: Liste statt Objekt, „logRetentionDays“: null, „base“: [] → 500 „Interner Fehler“;
    Content-Length -1 → Verbindung hing bis zum Abbruch."""
    from test_hausserver import FakeProcessor, paired
    monkeypatch.setattr(catalog, "is_installed", lambda s: True)
    haus = hausserver.Haus(tmp_path / "haus", catalog.by_id("kompakt"), FakeProcessor)
    srv = hausserver.serve(haus, "127.0.0.1", 0)
    port = srv.server_address[1]
    try:
        c = paired(haus, f"https://127.0.0.1:{port}")
        admin = haus.cfg.data["adminKey"]
        rnd = random.Random(1227)
        ctx = ssl._create_unverified_context()
        fehler = []
        for _ in range(N * 2):
            p = rnd.choice(PATHS).format(x=rnd.choice(IDS), t=rnd.choice(IDS), m=rnd.choice(IDS))
            if rnd.random() < 0.3:
                p += "?since=" + rnd.choice(["abc", "-5", "1e9", "", "9" * 25]) + ("&t=" + admin if rnd.random() < .5 else "")
            meth = rnd.choice(["GET", "POST", "PUT", "DELETE"])
            hd = {}
            if rnd.random() < 0.5:
                hd["Authorization"] = "Bearer " + c.token
            if rnd.random() < 0.5:
                hd["X-Admin-Key"] = admin
            body = None
            if meth in ("POST", "PUT"):
                r = rnd.random()
                body = (b"kein json" if r < 0.1 else json.dumps(_weird(rnd)).encode() if r < 0.2 else
                        json.dumps({k: rnd.choice([_weird(rnd), "ok", 5]) for k in rnd.sample(KEYS, rnd.randint(0, 6))}).encode())
            if rnd.random() < 0.05:
                hd["Content-Length"] = rnd.choice(["-1", "abc"])
            cn = http.client.HTTPSConnection("127.0.0.1", port, context=ctx, timeout=10)
            try:
                cn.request(meth, urllib.parse.quote(p, safe="/?=&%"), body=body, headers=hd)
                st = cn.getresponse().status
            except (TimeoutError, OSError) as e:
                st = f"keine Antwort ({type(e).__name__})"
            finally:
                cn.close()
            if st == 500 or isinstance(st, str):
                fehler.append(f"{st} {meth} {p[:80]} {(body or b'')[:120]!r} {hd.get('Content-Length', '')}")
        assert fehler == [], "\n".join(fehler[:10])
    finally:
        srv.shutdown()


# ------------------------------------------------------------------ freie Texte

def _text(rnd, n=60):
    alphabet = string.ascii_letters + string.digits + " .,:;-/()äöüÄÖÜß€😀\n\t\"'[]{}<>\\" + "‮​\x00"
    words = ["am", "bis", "Freitag", "15.", "3.", "2027", "nächste", "Woche", "Ende", "Monats", "Frau", "Müller",
             "übernimmt", "Herr", "Dr.", "in", "Tagen", "4000000", "Mitte", "Januar", "KW", "52", "heute", "morgen"]
    return "".join(rnd.choice(alphabet) if rnd.random() < 0.3 else " " + rnd.choice(words) for _ in range(rnd.randint(0, n)))


def test_fuzz_dateinamen():
    rnd = random.Random(1)
    for _ in range(N * 10):
        name = sanitize_file_name(_text(rnd, 120))
        assert 0 < len(name) <= 80 and name == name.strip() and not name.endswith(".")
        assert not any(c in name for c in '<>:"/\\|?*') and not any(ord(c) < 32 for c in name)


def test_fuzz_fristen():
    rnd = random.Random(2)
    for _ in range(N * 10):
        raw = _text(rnd, 12)
        out = dates.resolve(raw, date(2026, 12, 12))
        assert isinstance(out, str)


def test_fuzz_antwort_des_sprachmodells():
    """Kaputte JSON-Antworten des Sprachmodells: kein Absturz, Verweise nur auf vorhandene Zeilen."""
    rnd = random.Random(3)
    good = {"overview": "o", "topics": [{"title": "t", "points": ["p [1]"]}], "decisions": ["d [2]"],
            "openPoints": [], "tasks": [{"text": "x [1]", "owner": "Frau A", "due": "Freitag"}]}
    for _ in range(N * 4):
        o = json.loads(json.dumps(good))
        for _ in range(rnd.randint(1, 3)):
            _mutate(rnd, o)
        raw = json.dumps(o)
        if rnd.random() < 0.3:
            raw = raw[: rnd.randint(0, len(raw))]           # abgeschnitten (Zeitlimit, Tokens)
        try:
            s = generator.parse_summary(raw, segment_count=5)
            tasks = generator.parse_tasks(raw, segment_count=5)
        except generator.LlmError:
            continue                                        # erwartete, übersetzte Meldung → neuer Versuch
        assert all(-1 <= r < 5 for t in s.topics for r in t.refs)
        assert all(isinstance(t.text, str) and t.ref < 5 for t in tasks)


def test_fuzz_schwaerzen():
    """Gesuchte Namen kommen nach dem Schwärzen nirgends mehr vor, egal was drumherum steht."""
    rnd = random.Random(4)
    for _ in range(N):
        segs = [Segment(0, i, i + 1, _text(rnd, 30) + " Frau Kowalski " + _text(rnd, 10)) for i in range(3)]
        m = Meeting(id="m-1", title="T", created_at=1, audio_file="", status="DONE", segments=segs,
                    sensitive_terms=["Frau Kowalski"])
        out = redact.redact(m)
        assert all("Kowalski" not in g.text for g in out.segments)
