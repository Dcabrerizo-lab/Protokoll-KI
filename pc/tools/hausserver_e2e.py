"""Ende-zu-Ende-Test des Hausservers mit echter KI (in GitHub Actions, kleines Testmodell).

  python tools/hausserver_e2e.py ../scripts/e2e/meeting.wav

Startet den Hausserver als eigenen Prozess (wie im Puckenhof), koppelt ein „Handy“ über die
Verwaltungsschnittstelle, schickt die Testbesprechung als .protokoll-Paket, wartet auf das Protokoll und
prüft Inhalt und vollständiges Löschen auf dem Server.
"""
import json
import os
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import audio, hausclient, package  # noqa: E402
from pkpc.model import Meeting  # noqa: E402
from pkpc.paths import app_data  # noqa: E402


def to_m4a(pkg: Path, d: Path) -> Path:
    import av
    import numpy as np
    pcm = (np.clip(audio.read_mono16k(d / "audio.wav"), -1, 1) * 32767).astype("<i2")
    m4a = d / "audio.m4a"
    with av.open(str(m4a), "w", format="mp4") as c:
        s = c.add_stream("aac", rate=16000)
        s.bit_rate = 32000
        s.layout = "mono"
        fr = av.AudioFrame.from_ndarray(pcm.reshape(1, -1), format="s16", layout="mono")
        fr.sample_rate = 16000
        rs = av.AudioResampler(format=s.codec_context.format.name, layout="mono", rate=16000)
        for f in rs.resample(fr) + rs.resample(None):
            for p in s.encode(f):
                c.mux(p)
        for p in s.encode(None):
            c.mux(p)
    out = d / "zwei-m4a.protokoll"
    with zipfile.ZipFile(pkg) as zi, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zo:
        zo.writestr("protokoll.json", zi.read("protokoll.json"))
        zo.write(m4a, "audio.m4a", compress_type=zipfile.ZIP_STORED)
    print("Komprimiert gesendet:", round(m4a.stat().st_size / 1024), "KB statt",
          round((d / "audio.wav").stat().st_size / 1024), "KB")
    return out


def main() -> int:
    wav = Path(sys.argv[1])
    port = int(os.environ.get("PK_HAUS_PORT", "18443"))
    root = app_data() / "hausserver"
    proc = subprocess.Popen([sys.executable, "-m", "pkpc.hausserver", "--host", "127.0.0.1", "--port", str(port)],
                            cwd=Path(__file__).resolve().parents[1])
    try:
        cfg = None
        for _ in range(600):           # Modelle laden ggf. noch
            if (root / "tls" / "cert.pem").exists() and (root / "hausserver.json").exists():
                cfg = json.loads((root / "hausserver.json").read_text("utf-8"))
                try:
                    from pkpc.hausserver import fingerprint
                    fp = fingerprint(root / "tls" / "cert.pem")
                    c = hausclient.HausClient(f"https://127.0.0.1:{port}", fp)
                    if c.info()["model"]["ready"]:
                        break
                except Exception:  # noqa: BLE001
                    pass
            time.sleep(2)
        else:
            print("Hausserver nicht bereit")
            return 2
        st, raw = c._req("GET", f"/admin/state?t={cfg['adminKey']}")
        assert st == 200, st
        state = json.loads(raw)
        p = hausclient.parse_pair_uri(state["pairUri"])
        assert p.fingerprint == fp
        c.pair(p.code, "Testhandy")
        print("Gekoppelt:", c.info()["name"])

        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            samples = audio.read_mono16k(wav)
            audio.write_wav(d / "audio.wav", samples)
            # gleiche Kopfdaten wie der Ende-zu-Ende-Test der PC-Version (Titel = Dateiname), damit das
            # kleine Testmodell dieselbe Eingabe sieht und die Ergebnisse vergleichbar bleiben
            m = Meeting(id="e2e-haus-1", title=wav.stem, created_at=int(wav.stat().st_mtime * 1000),
                        audio_file="", status="RECORDED", template="DIENSTBESPRECHUNG")
            pkg = package.write(d / "senden.protokoll", package.Package(m, created_by="android"), d / "audio.wav")
            t0 = time.time()
            last = [""]

            def prog(s):
                line = f"{s['status']} {int(100 * s.get('progress', 0))} % {s.get('text', '')}"
                if line != last[0]:
                    print(f"{time.time() - t0:6.0f} s  {line}", flush=True)
                    last[0] = line
                return True
            out = c.run(pkg, d / "ergebnis.protokoll", prog, poll=1.0, max_wait=40 * 60)
            dauer = time.time() - t0
            with zipfile.ZipFile(out) as z:
                assert "audio.wav" not in z.namelist(), "Audio darf nicht zurückkommen"
                info = json.loads(z.read("protokoll.json"))
        mt = info["meeting"]
        segs = mt.get("segments") or []
        speakers = mt.get("speakers") or []
        tasks = mt.get("tasks") or []
        overview = (mt.get("summary") or {}).get("overview", "")
        print(json.dumps({"sekunden": round(dauer), "segmente": len(segs), "sprecher": len(speakers),
                          "aufgaben": tasks, "zusammenfassung": overview}, ensure_ascii=False, indent=1))
        assert mt["id"] == "e2e-haus-1"
        assert len(segs) >= 3, "zu wenig Transkript"
        assert len(speakers) >= 2, "Sprecher nicht erkannt"
        # Aufgabenqualität prüfen die PC-/App-Tests und die Qualitätsläufe; das kleine Testmodell
        # (Temperatur 0,2) findet sie nicht in jedem Lauf. Hier zählt der Weg Handy -> Server -> Handy.
        assert isinstance(tasks, list), "Aufgabenliste fehlt im Ergebnis"
        if len(tasks) < 2:
            print("Hinweis: Testmodell fand", len(tasks), "Aufgaben (kein Fehler des Servers)")
        assert overview.strip(), "Zusammenfassung fehlt"
        # zweiter Auftrag: Sprachmodell muss geladen bleiben (kein erneutes Laden)
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            audio.write_wav(d / "audio.wav", audio.read_mono16k(wav))
            m2 = Meeting(id="e2e-haus-2", title=wav.stem, created_at=int(wav.stat().st_mtime * 1000),
                         audio_file="", status="RECORDED", template="DIENSTBESPRECHUNG")
            pkg2 = package.write(d / "zwei.protokoll", package.Package(m2, created_by="android"), d / "audio.wav")
            # wie das Handy unterwegs: Tonspur als AAC 32 kbit/s (audio.m4a) statt WAV
            pkg2 = to_m4a(pkg2, d)
            t1 = time.time()
            out2 = c.run(pkg2, d / "e2.protokoll", poll=1.0, max_wait=40 * 60)
            with zipfile.ZipFile(out2) as z:
                mt2 = json.loads(z.read("protokoll.json"))["meeting"]
            assert len(mt2.get("segments") or []) >= 3, "komprimierte Aufnahme nicht ausgewertet"
            print("Zweiter Auftrag:", round(time.time() - t1), "s (erster:", round(dauer), "s)")
        # dritter Auftrag im geschützten Modus (Gremium): Ergebnis verschlüsselt, Klartext sofort weg
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            audio.write_wav(d / "audio.wav", audio.read_mono16k(wav))
            m3 = Meeting(id="e2e-haus-3", title=wav.stem, created_at=int(wav.stat().st_mtime * 1000),
                         audio_file="", status="RECORDED", template="DIENSTBESPRECHUNG")
            pkg3 = package.write(d / "drei.protokoll", package.Package(m3, created_by="android"), d / "audio.wav")
            out3 = c.run(pkg3, d / "e3.protokoll", poll=1.0, max_wait=40 * 60, protect=True)
            with zipfile.ZipFile(out3) as z:
                mt3 = json.loads(z.read("protokoll.json"))["meeting"]
            assert mt3["id"] == "e2e-haus-3" and len(mt3.get("segments") or []) >= 3
            print("Geschützter Auftrag OK (verschlüsselt zurück, entschlüsselt auf dem Gerät)")
        loads = (root / "hausserver.log").read_text("utf-8").count("Sprachmodell geladen")
        assert loads == 1, f"Sprachmodell {loads}-mal geladen, sollte geladen bleiben"
        time.sleep(1)
        left = [x for x in (root / "meetings").iterdir()] if (root / "meetings").exists() else []
        import glob
        left += glob.glob("/dev/shm/protokoll-ki-haus-*/meetings/*")
        assert not left, f"Server hat Daten behalten: {left}"
        log = (root / "hausserver.log").read_text("utf-8")
        assert "Tourenplanung" not in log and "Becker" not in log, "Inhalt im Logbuch"
        print("OK: Hausserver Ende-zu-Ende in", round(dauer), "s")
        return 0
    finally:
        proc.terminate()
        try:
            proc.wait(10)
        except subprocess.TimeoutExpired:
            proc.kill()


if __name__ == "__main__":
    sys.exit(main())
