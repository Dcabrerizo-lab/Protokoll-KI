"""Ende-zu-Ende-Test des Mietservers (deploy/mietserver) in GitHub Actions: zwei Mandanten-Container,
ein gemeinsamer Inferenzdienst, echte KI (kleines Testmodell).

  sudo python tools/mietserver_e2e.py <PK_ROOT> <public host> <wav> a:8443 b:8444

Prüft: Kopplungslink nur mit der öffentlichen Adresse, Fingerabdruck je Mandant verschieden,
Auftrag bei Mandant a mit Ergebnis, Mandant b kennt weder das Gerät noch den Auftrag von a,
nach dem Abholen keine Besprechungsdaten auf der Platte, Logbuch ohne Inhalte, Sprachmodell nicht
im Mandanten-Container gestartet (gemeinsamer Dienst).
"""
import json
import sys
import tempfile
import time
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import audio, hausclient, package  # noqa: E402
from pkpc.hausserver import fingerprint  # noqa: E402
from pkpc.model import Meeting  # noqa: E402


def tenant(root: Path, host: str, name: str, port: int):
    d = root / "mandanten" / name / "data" / "hausserver"
    for _ in range(300):
        if (d / "tls" / "cert.pem").exists() and (d / "hausserver.json").exists():
            fp = fingerprint(d / "tls" / "cert.pem")
            c = hausclient.HausClient(f"https://{host}:{port}", fp)
            try:
                if c.info()["model"]["ready"]:
                    return d, fp, c, json.loads((d / "hausserver.json").read_text("utf-8"))
            except Exception:  # noqa: BLE001
                pass
        time.sleep(2)
    raise SystemExit(f"Mandant {name} nicht bereit")


def main() -> int:
    root, host, wav = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
    (na, pa), (nb, pb) = [(x.split(":")[0], int(x.split(":")[1])) for x in sys.argv[4:6]]
    da, fpa, ca, cfga = tenant(root, host, na, pa)
    db, fpb, cb, cfgb = tenant(root, host, nb, pb)
    assert fpa != fpb, "Mandanten dürfen kein gemeinsames Zertifikat haben"
    assert cfga["adminKey"] != cfgb["adminKey"]

    st, raw = ca._req("GET", f"/admin/state?t={cfga['adminKey']}")
    assert st == 200, st
    p = hausclient.parse_pair_uri(json.loads(raw)["pairUri"])
    assert p.urls == [f"https://{host}:{pa}"], f"Kopplungslink mit internen Adressen: {p.urls}"
    assert p.fingerprint == fpa
    # Verwaltungsschlüssel von a gilt nicht bei b
    assert cb._req("GET", f"/admin/state?t={cfga['adminKey']}")[0] == 403
    ca.pair(p.code, "Testhandy A")
    print("Gekoppelt bei", na)

    with tempfile.TemporaryDirectory() as d:
        d = Path(d)
        audio.write_wav(d / "audio.wav", audio.read_mono16k(wav))
        m = Meeting(id="miet-1", title=wav.stem, created_at=int(wav.stat().st_mtime * 1000),
                    audio_file="", status="RECORDED", template="DIENSTBESPRECHUNG")
        pkg = package.write(d / "s.protokoll", package.Package(m, created_by="android"), d / "audio.wav")
        job = ca.submit(pkg)
        # Gerät und Auftrag von a sind bei b unbekannt
        foreign = hausclient.HausClient(f"https://{host}:{pb}", fpb, token=ca.token)
        assert foreign._req("GET", f"/api/v1/jobs/{job}")[0] in (401, 403), "Token von a gilt bei b"
        t0 = time.time()
        while True:
            s = ca.status(job)
            if s["status"] in ("DONE", "ERROR"):
                break
            assert time.time() - t0 < 40 * 60, "zu langsam"
            time.sleep(2)
        assert s["status"] == "DONE", s
        out = ca.result(job, d / "e.protokoll")
        ca.delete(job)
        with zipfile.ZipFile(out) as z:
            mt = json.loads(z.read("protokoll.json"))["meeting"]
    print(json.dumps({"sekunden": round(time.time() - t0), "segmente": len(mt.get("segments") or []),
                      "zusammenfassung": (mt.get("summary") or {}).get("overview", "")}, ensure_ascii=False))
    assert len(mt.get("segments") or []) >= 3, "zu wenig Transkript"
    assert (mt.get("summary") or {}).get("overview", "").strip(), "Zusammenfassung fehlt"

    time.sleep(1)
    left = [str(x) for x in (da / "meetings").iterdir()] if (da / "meetings").exists() else []
    assert not left, f"Daten auf der Platte geblieben: {left}"
    assert not any((db / "meetings").iterdir()) if (db / "meetings").exists() else True
    log = (da / "hausserver.log").read_text("utf-8")
    assert "gemeinsamer Dienst" in log and "Sprachmodell gestartet" not in log, "eigenes Sprachmodell im Mandanten"
    assert "Tourenplanung" not in log and "Becker" not in log, "Inhalt im Logbuch"
    assert "miet-1" not in (db / "hausserver.log").read_text("utf-8")
    print("OK: Mietserver mit zwei Mandanten, gemeinsamer KI, getrennten Daten")
    return 0


if __name__ == "__main__":
    sys.exit(main())
