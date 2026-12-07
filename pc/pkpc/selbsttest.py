"""Selbsttest des Hausservers: ein Befehl, kein Handy nötig.

  python -m pkpc.selbsttest                      alle fünf Testbesprechungen
  python -m pkpc.selbsttest --nur 1,3            nur einzelne
  python -m pkpc.selbsttest --ausdauer 60        zusätzlich eine 60-Minuten-Besprechung (nur Tempo und Stabilität)

Läuft auf dem Server selbst (oder einem Rechner im selben Netz, dann mit --server und --daten): koppelt sich
wie ein Handy über die Verwaltungsschnittstelle, schickt die erfundenen Testbesprechungen aus pc/selbsttest/
nacheinander, holt die Protokolle ab, vergleicht sie mit der Musterlösung (pkpc.vergleich) und schreibt einen
Bericht mit Ampel und Zeiten:
  ~/Protokoll-KI-Selbsttest/<Datum>/bericht.html   (zum Anschauen und Weiterschicken)
  ~/Protokoll-KI-Selbsttest/<Datum>/<id>.md        die Protokolle selbst
  ~/Protokoll-KI-Selbsttest/<Datum>/ergebnis.json  alles zum genauen Auswerten
Am Ende wird das Testgerät wieder entkoppelt. Auf dem Server bleibt nichts zurück (Aufträge werden gelöscht).
"""
from __future__ import annotations

import argparse
import html
import json
import os
import platform
import sys
import tempfile
import time
import zipfile
from datetime import datetime
from pathlib import Path

from . import audio, export, hausclient, package, vergleich
from .model import Meeting, meeting_from_json
from .paths import app_data

AMPEL = {"gruen": "🟢", "gelb": "🟡", "rot": "🔴"}
AMPEL_FARBE = {"gruen": "#1e8e3e", "gelb": "#f9ab00", "rot": "#d93025"}


def tempo_ampel(secs: float, audio_s: float) -> str:
    """Grün: höchstens ein Viertel der Besprechungsdauer (mind. 2 Minuten Spielraum), gelb: bis 60 %."""
    if secs <= max(120.0, 0.25 * audio_s):
        return "gruen"
    if secs <= max(240.0, 0.6 * audio_s):
        return "gelb"
    return "rot"


def _ms(iso: str) -> int:
    return int(datetime.fromisoformat(iso).timestamp() * 1000)


def connect(server: str, daten: Path) -> tuple[hausclient.HausClient, str]:
    from .hausserver import fingerprint
    cfg_file, cert = daten / "hausserver.json", daten / "tls" / "cert.pem"
    if not cfg_file.exists() or not cert.exists():
        raise SystemExit(f"Kein Hausserver gefunden in {daten}.\n"
                         "Läuft der Server schon (protokoll-ki-hausserver)? Sonst mit --daten den Ordner angeben.")
    cfg = json.loads(cfg_file.read_text("utf-8"))
    c = hausclient.HausClient(server, fingerprint(cert), timeout=60)
    for i in range(900):                         # beim ersten Start lädt der Server noch die Modelle
        try:
            info = c.info()
            if info.get("model", {}).get("ready"):
                break
            if i % 15 == 0:
                print("Server lädt noch die Modelle …", flush=True)
        except Exception as e:  # noqa: BLE001
            if i % 15 == 0:
                print(f"Warte auf den Server ({e}) …", flush=True)
        time.sleep(4)
    else:
        raise SystemExit("Der Server ist nach einer Stunde noch nicht bereit.")
    st, raw = c._req("GET", f"/admin/state?t={cfg['adminKey']}")
    if st != 200:
        raise SystemExit(f"Verwaltungsschnittstelle antwortet mit {st}")
    pair = hausclient.parse_pair_uri(json.loads(raw)["pairUri"])
    dev = c.pair_info(pair.code, "Selbsttest")["deviceId"]
    return c, dev


def unpair(c: hausclient.HausClient, daten: Path, dev: str) -> None:
    try:
        key = json.loads((daten / "hausserver.json").read_text("utf-8"))["adminKey"]
        c._req("POST", f"/admin/remove?t={key}", json.dumps({"deviceId": dev}).encode())
    except Exception:  # noqa: BLE001
        pass


def protocol_text(m: Meeting) -> str:
    """Protokoll als Markdown (wie der Export der App) plus Transkript: das bewertet pkpc.vergleich."""
    md = export.render_markdown(export.build_blocks(m))
    names = {s.id: s.name for s in m.speakers}
    tr = "\n".join(f"{names.get(g.speaker_id) or f'Sprecher {g.speaker_id + 1}'}: {g.text}" for g in m.segments)
    return md + "\n\n## Transkript\n\n" + tr + "\n"


def run_one(c, sc: dict, wav_samples, title: str, out: Path, created: int, names: bool = False) -> dict:
    with tempfile.TemporaryDirectory() as d:
        d = Path(d)
        audio.write_wav(d / "audio.wav", wav_samples)
        m = Meeting(id=f"selbsttest-{sc['id']}-{int(time.time())}", title=title, created_at=created,
                    audio_file="", status="RECORDED", template=sc["vorlage"], template_chosen=True,
                    participants=list(sc.get("teilnehmende") or []) if names else [])
        # wie das Handy: Arbeitsfeld mitschicken (der Server nimmt dessen Fachwortschatz), eigenes Wörterbuch leer
        pkg = package.Package(m, created_by="android", branche=sc["branche"],
                              subareas=list(sc.get("unterbereiche") or []))
        pf = package.write(d / "senden.protokoll", pkg, d / "audio.wav")
        t0 = time.time()
        marks: dict[str, float] = {}
        last = [""]

        def prog(s):
            txt = (s.get("text") or s["status"]).strip()
            if txt and txt != last[0]:
                marks.setdefault(txt, round(time.time() - t0, 1))
                print(f"   {time.time() - t0:6.0f} s  {txt}", flush=True)
                last[0] = txt
            return True
        res = c.run(pf, d / "ergebnis.protokoll", prog, poll=1.0, max_wait=4 * 3600)
        secs = time.time() - t0
        with zipfile.ZipFile(res) as z:
            info = json.loads(z.read("protokoll.json"))
    mt = meeting_from_json(info["meeting"])
    return {"meeting": info["meeting"], "m": mt, "sekunden": round(secs, 1), "schritte": marks}


def report_html(rep: dict) -> str:
    e = html.escape
    rows, blocks = [], []
    for r in rep["ergebnisse"]:
        if r.get("fehler"):
            rows.append(f"<tr><td>{e(r['titel'])}</td><td colspan=5 style='color:#d93025'>Fehler: {e(r['fehler'])}</td></tr>")
            continue
        b = r["bewertung"]
        rows.append(
            f"<tr><td>{e(r['titel'])}<br><small>{e(r['beschreibung'])}</small></td>"
            f"<td><span class=dot style='background:{AMPEL_FARBE[b['ampel']]}'></span><b>{b['punkte']:.0f}</b> / 100</td>"
            f"<td><span class=dot style='background:{AMPEL_FARBE[r['tempo_ampel']]}'></span>{r['sekunden'] / 60:.1f} min"
            f"<br><small>für {r['dauer_s'] / 60:.1f} min Aufnahme</small></td>"
            + "".join(f"<td>{b['bereiche'].get(k, '–') if k in b['bereiche'] else '–'}</td>"
                      for k in ("aufgaben", "beschluesse", "begriffe", "sprecher")) + "</tr>")
        miss = []
        for dt in b["details"]:
            if dt["bereich"] in ("aufgaben", "beschluesse") and not dt.get("optional") and dt["wert"] < 1:
                why = "fehlt" if not dt["gefunden"] else ", ".join(
                    x for x, ok in (("Person falsch/fehlt", dt.get("wer", True)),
                                    ("Frist falsch/fehlt", dt.get("frist", True)),
                                    ("Abstimmung fehlt", dt.get("abstimmung", True))) if not ok)
                miss.append(f"<li>{'Aufgabe' if dt['bereich'] == 'aufgaben' else 'Beschluss'}: {e(dt['was'])} – <i>{e(why)}</i></li>")
            if dt["bereich"] in ("begriffe", "namen", "termine") and dt["fehlt"]:
                miss.append(f"<li>{e(vergleich.LABELS[dt['bereich']])} nicht richtig: {e(', '.join(dt['fehlt']))}</li>")
            if dt["bereich"] == "sprecher" and dt["erkannt"] != dt["richtig"]:
                miss.append(f"<li>Sprecher: {dt['erkannt']} erkannt, richtig sind {dt['richtig']}</li>")
        blocks.append(f"<h3>{e(r['titel'])}</h3><ul>{''.join(miss) or '<li>Alles gefunden.</li>'}</ul>"
                      f"<details><summary>Protokoll ansehen</summary><pre>{e(r['text'])}</pre></details>")
    s = rep["summe"]
    return f"""<!DOCTYPE html><html lang=de><meta charset=utf-8><title>Selbsttest Protokoll KI</title>
<style>body{{font:15px/1.5 system-ui,sans-serif;max-width:1000px;margin:2em auto;padding:0 1em;color:#202124}}
table{{border-collapse:collapse;width:100%}}td,th{{border-bottom:1px solid #ddd;padding:8px;text-align:left;vertical-align:top}}
.dot{{display:inline-block;width:12px;height:12px;border-radius:6px;margin-right:6px}}
.big{{font-size:28px;font-weight:600}}pre{{white-space:pre-wrap;background:#f6f6f6;padding:1em;font-size:13px}}small{{color:#5f6368}}</style>
<h1>Selbsttest Protokoll KI – Hausserver</h1>
<p>{e(rep['zeit'])} · Server „{e(rep['server']['name'])}“ · Modell: {e(rep['server']['modell'])} · {e(rep['rechner'])}
· {'mit' if rep.get('teilnehmerliste') else 'ohne'} Teilnehmerliste</p>
<p class=big><span class=dot style='width:20px;height:20px;border-radius:10px;background:{AMPEL_FARBE[s['ampel']]}'></span>
Qualität {s['punkte']:.0f} / 100 · Tempo {s['tempo_faktor']:.2f}× Echtzeit</p>
<p><small>Qualität: Vergleich mit der Musterlösung (Aufgaben mit Person und Frist, Beschlüsse, Fachbegriffe, Namen,
Termine, Sprecheranzahl). Grün ab 90, gelb ab 75. Tempo: Zeit vom Senden bis zum fertigen Protokoll, grün bis ein Viertel
der Aufnahmedauer (mind. 2 Minuten).</small></p>
<table><tr><th>Besprechung</th><th>Qualität</th><th>Dauer</th><th>Aufgaben</th><th>Beschlüsse</th><th>Fachbegriffe</th><th>Sprecher</th></tr>
{''.join(rows)}</table>{rep.get('ausdauer_html', '')}
<h2>Was gefehlt hat</h2>{''.join(blocks)}
<p><small>Alle Personen und Inhalte der Testaufnahmen sind erfunden. Bitte diese Datei an David schicken.</small></p></html>"""


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="pkpc.selbsttest", description=__doc__.split("\n")[0])
    ap.add_argument("--server", default=os.environ.get("PK_SELBSTTEST_SERVER", "https://127.0.0.1:8443"))
    ap.add_argument("--daten", default=str(app_data() / "hausserver"), help="Datenordner des Hausservers")
    ap.add_argument("--nur", default="", help="z. B. 1,3")
    ap.add_argument("--ausdauer", type=int, default=0, help="zusätzlich eine lange Besprechung (Minuten)")
    ap.add_argument("--ziel", default=str(Path.home() / "Protokoll-KI-Selbsttest"))
    ap.add_argument("--mit-teilnehmern", action="store_true",
                    help="Namen der Teilnehmenden mitschicken (wie in der App eingetragen); Standard: ohne, wie bei anderen Diensten")
    a = ap.parse_args(argv)
    mu = vergleich.load()
    wanted = {x.strip() for x in a.nur.split(",") if x.strip()}
    scs = [s for s in mu["szenarien"] if not wanted or s["id"].split("-", 1)[0] in wanted or s["id"] in wanted]
    out = Path(a.ziel) / datetime.now().strftime("%Y-%m-%d_%H-%M")
    out.mkdir(parents=True, exist_ok=True)
    daten = Path(a.daten)
    c, dev = connect(a.server, daten)
    info = c.info()
    model = info.get("model", {})
    rep = {"zeit": datetime.now().strftime("%d.%m.%Y %H:%M"),
           "server": {"name": info.get("name", ""), "version": info.get("version", ""),
                      "modell": model.get("label") or model.get("id") or json.dumps(model, ensure_ascii=False)},
           "rechner": f"{platform.node()} · {os.cpu_count()} Kerne",
           "teilnehmerliste": bool(a.mit_teilnehmern), "ergebnisse": []}
    print(f"Gekoppelt mit „{rep['server']['name']}“, Modell: {rep['server']['modell']}\n")
    created = _ms(mu["datum"])
    try:
        for sc in scs:
            print(f"▶ {sc['titel']} ({sc['beschreibung']})", flush=True)
            r = {"id": sc["id"], "titel": sc["titel"], "beschreibung": sc["beschreibung"], "dauer_s": sc["dauer_s"]}
            try:
                samples = audio.read_mono16k(vergleich.DATA / sc["datei"])
                x = run_one(c, sc, samples, sc["titel"], out, created, a.mit_teilnehmern)
                text = protocol_text(x["m"])
                (out / f"{sc['id']}.md").write_text(text, "utf-8")
                spk = len({g.speaker_id for g in x["m"].segments}) or None
                b = vergleich.score(sc, text, spk)
                r.update(sekunden=x["sekunden"], schritte=x["schritte"], bewertung=b, text=text,
                         tempo_ampel=tempo_ampel(x["sekunden"], sc["dauer_s"]), meeting=x["meeting"])
                print(f"   {AMPEL[b['ampel']]} Qualität {b['punkte']:.0f}/100   "
                      f"{AMPEL[r['tempo_ampel']]} {x['sekunden'] / 60:.1f} min für {sc['dauer_s'] / 60:.1f} min Aufnahme\n", flush=True)
            except Exception as e:  # noqa: BLE001
                r["fehler"] = str(e)
                print(f"   🔴 Fehler: {e}\n", flush=True)
            rep["ergebnisse"].append(r)
        if a.ausdauer > 0:
            rep["ausdauer"] = ausdauer(c, mu, a.ausdauer, created)
            d = rep["ausdauer"]
            rep["ausdauer_html"] = (f"<h2>Ausdauertest</h2><p>{d['minuten']:.0f} Minuten Aufnahme: "
                                    + (f"fertig nach {d['sekunden'] / 60:.1f} min ({d['faktor']:.2f}× Echtzeit), "
                                       f"{d['aufgaben']} Aufgaben, {d['sprecher']} Sprecher." if not d.get("fehler")
                                       else f"<b style='color:#d93025'>Fehler: {html.escape(d['fehler'])}</b>") + "</p>")
    finally:
        unpair(c, daten, dev)
    ok = [r for r in rep["ergebnisse"] if not r.get("fehler")]
    pts = sum(r["bewertung"]["punkte"] for r in ok) / len(rep["ergebnisse"]) if rep["ergebnisse"] else 0
    fak = sum(r["sekunden"] for r in ok) / max(1.0, sum(r["dauer_s"] for r in ok))
    rep["summe"] = {"punkte": round(pts, 1), "ampel": vergleich.ampel(pts), "tempo_faktor": round(fak, 3)}
    (out / "bericht.html").write_text(report_html(rep), "utf-8")
    for r in rep["ergebnisse"]:
        r.pop("text", None)
    (out / "ergebnis.json").write_text(json.dumps(rep, ensure_ascii=False, indent=1), "utf-8")
    print("=" * 60)
    print(f"{AMPEL[rep['summe']['ampel']]} Gesamt: Qualität {pts:.0f} / 100, Tempo {fak:.2f}× Echtzeit")
    print(f"Bericht: {out / 'bericht.html'}")
    print("Bitte den Ordner (oder nur bericht.html und ergebnis.json) an David schicken.")
    return 0 if len(ok) == len(rep["ergebnisse"]) else 1


def ausdauer(c, mu, minutes: int, created: int) -> dict:
    """Lange Besprechung aus der Leitungsrunde (wiederholt): misst nur Tempo und dass nichts abbricht."""
    import numpy as np
    sc = mu["szenarien"][-1]
    base = audio.read_mono16k(vergleich.DATA / sc["datei"])
    pause = np.zeros(16000 * 3, dtype=np.float32)
    parts, n = [], 0
    while n < minutes * 60 * 16000:
        parts += [base, pause]
        n += len(base) + len(pause)
    samples = np.concatenate(parts)[: minutes * 60 * 16000]
    print(f"▶ Ausdauertest: {minutes} Minuten", flush=True)
    try:
        x = run_one(c, {**sc, "id": "ausdauer"}, samples, f"Ausdauertest {minutes} Minuten", Path("."), created)
        f = x["sekunden"] / (minutes * 60)
        print(f"   fertig nach {x['sekunden'] / 60:.1f} min ({f:.2f}× Echtzeit)\n", flush=True)
        return {"minuten": minutes, "sekunden": x["sekunden"], "faktor": round(f, 3), "schritte": x["schritte"],
                "aufgaben": len(x["m"].tasks), "sprecher": len({g.speaker_id for g in x["m"].segments})}
    except Exception as e:  # noqa: BLE001
        print(f"   🔴 Fehler: {e}\n", flush=True)
        return {"minuten": minutes, "fehler": str(e)}


if __name__ == "__main__":
    sys.exit(main())
