"""Bewertung eines Protokolls gegen die Musterlösung des Vergleichstests (pc/selbsttest/musterloesung.json).

Bewertet wird reiner Text, damit Protokoll KI und andere Dienste (Plaud, Otter, Fireflies, Copilot …)
mit genau demselben Maßstab gemessen werden: Protokoll und Transkript als Text (Markdown, kopierter Text,
.txt; .docx wird gelesen, wenn python-docx da ist).

  python -m pkpc.vergleich <szenario-id> <datei> [--sprecher N] [--sekunden S] [--name Dienst]
  python -m pkpc.vergleich --ordner <ordner> [--name Dienst]     Dateien heißen wie die Szenarien (1-teamsitzung.txt …)

Punkte je Besprechung (100 = alles da):
  Aufgaben 35 (gefunden, richtige Person, richtige Frist), Beschlüsse 20, Fachbegriffe und Zahlen 20,
  Namen 10, Termine 5, Sprecheranzahl 10. Fehlt ein Bereich in einer Besprechung, zählen die übrigen anteilig.
Ampel: ab 90 grün, ab 75 gelb, darunter rot.
"""
from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path

DATA = Path(__file__).resolve().parents[1] / "selbsttest"
WEIGHTS = {"aufgaben": 35, "beschluesse": 20, "begriffe": 20, "namen": 10, "termine": 5, "sprecher": 10}
LABELS = {"aufgaben": "Aufgaben, Zuständige, Fristen", "beschluesse": "Beschlüsse", "begriffe": "Fachbegriffe und Zahlen",
          "namen": "Namen", "termine": "Termine", "sprecher": "Sprecher"}


def load(path: Path | None = None) -> dict:
    return json.loads(((path or DATA) / "musterloesung.json").read_text("utf-8"))


def scenario(muster: dict, sid: str) -> dict:
    for s in muster["szenarien"]:
        if s["id"] == sid or s["id"].split("-", 1)[0] == sid:
            return s
    raise KeyError(sid)


def ampel(p: float) -> str:
    return "gruen" if p >= 90 else "gelb" if p >= 75 else "rot"


def _stem(k: str) -> str:
    k = k.lower()
    return k if len(k) <= 5 else k[:-2]


def _compact(s: str) -> str:
    return re.sub(r"[^0-9a-zäöüß]", "", s.lower())


def _has_term(text_low: str, text_compact: str, term: str) -> bool:
    if "|" in term:                              # Schreibweisen: „38,4|achtunddreißig komma vier“
        return any(_has_term(text_low, text_compact, x) for x in term.split("|"))
    t = term.lower()
    if re.search(r"\d", t):                      # Zahlen: 38,4 = 38.4
        return any(v in text_low for v in {t, t.replace(",", "."), t.replace(".", ",")})
    if len(t) <= 4:                              # kurze Begriffe (TÜV, LED, SIS) nur als ganzes Wort
        return re.search(rf"(?<![0-9a-zäöüß]){re.escape(t)}(?![0-9a-zäöüß])", text_low) is not None
    return _compact(t) in text_compact


def _names(w) -> list[str]:
    return [w] if isinstance(w, str) else list(w or [])


def lines_of(text: str) -> list[str]:
    out = []
    for ln in text.splitlines():
        ln = ln.strip()
        if ln:
            out.append(ln.lower())
    return out


def guess_speakers(text: str) -> int:
    """Sprecheranzahl aus einem Transkript mit Zeilen wie „Sprecher 2: …“, „Speaker B …“, „Frau Celik: …“."""
    labels = {}
    for ln in text.splitlines():
        m = re.match(r"^\s*(?:\[?[\d:]{4,8}\]?\s*)?((?:sprecher|speaker|teilnehmer|person|spk)\s*[\w]{1,3})\b", ln, re.I)
        if not m:
            m = re.match(r"^\s*(?:\[?[\d:]{4,8}\]?\s*)?([A-ZÄÖÜ][\wäöüß.]+(?: [A-ZÄÖÜ][\wäöüß.]+){0,2})\s*(?:\(|:|\s\d{1,2}:\d{2})", ln)
        if m:
            k = m.group(1).lower()
            labels[k] = labels.get(k, 0) + 1
    return len([k for k, n in labels.items() if n >= 2])


_TRANSCRIPT_HEAD = re.compile(r"^\s*#*\s*\**\s*(transkript|transcript|wortlaut|mitschrift)\b", re.I | re.M)


def split_text(text: str) -> tuple[str, str]:
    """Protokoll und Transkript trennen (Überschrift „Transkript“). Aufgaben, Beschlüsse und Termine zählen nur
    im Protokoll, sonst bekäme jedes Transkript Punkte für Aufgaben, die nie ins Protokoll kamen."""
    m = _TRANSCRIPT_HEAD.search(text)
    return (text[:m.start()], text[m.start():]) if m else (text, "")


def score(sc: dict, text: str, speakers: int | None = None) -> dict:
    """Bewertet einen Text gegen ein Szenario der Musterlösung. Ergebnis mit Punkten und Einzelbefunden.

    Der Text enthält das Protokoll und (nach einer Überschrift „Transkript“) das Transkript. Fachbegriffe und
    Namen zählen im ganzen Text, Aufgaben, Beschlüsse und Termine nur im Protokoll."""
    mu = sc["muster"]
    low = text.lower()
    comp = _compact(text)
    proto, transcript = split_text(text)
    lines = lines_of(proto)
    parts, details = {}, []

    def best_line(keys: list[str], who: list[str], due: list[str]) -> tuple[float, str, dict]:
        stems = [_stem(k) for k in keys]
        best = (0.0, "", {"gefunden": False, "wer": False, "frist": False})
        for ln in lines:
            if not any(s in ln for s in stems):
                continue
            w = (not who) or any(_stem(n) in ln for n in who)
            f = (not due) or any(d in ln for d in due)
            if who and due:
                v = 0.5 + 0.25 * w + 0.25 * f
            elif who:
                v = 0.67 + 0.33 * w
            elif due:
                v = 0.67 + 0.33 * f
            else:
                v = 1.0
            if v > best[0]:
                best = (v, ln, {"gefunden": True, "wer": bool(w), "frist": bool(f)})
        return best

    req = [a for a in mu["aufgaben"] if not a.get("optional")]
    if req:
        got = 0.0
        for a in mu["aufgaben"]:
            v, ln, st = best_line(a["schluessel"], _names(a.get("wer")), a.get("frist") or [])
            if not a.get("optional"):
                got += v
            details.append({"bereich": "aufgaben", "was": a["was"], "wer": ", ".join(_names(a.get("wer"))) or "–",
                            "optional": bool(a.get("optional")), "wert": round(v, 2), **st, "zeile": ln[:200]})
        parts["aufgaben"] = got / len(req)
    reqb = [b for b in mu["beschluesse"] if not b.get("optional")]
    if reqb:
        got = 0.0
        for b in mu["beschluesse"]:
            v, ln, st = best_line(b["schluessel"], [], b.get("stimmen") or [])
            if not b.get("optional"):
                got += v
            details.append({"bereich": "beschluesse", "was": b["was"], "optional": bool(b.get("optional")),
                            "wert": round(v, 2), "gefunden": st["gefunden"], "abstimmung": st["frist"],
                            "zeile": ln[:200]})
        parts["beschluesse"] = got / len(reqb)
    for key in ("begriffe", "namen"):
        items = mu.get(key) or []
        if items:
            hits = [t for t in items if _has_term(low, comp, t)]
            parts[key] = len(hits) / len(items)
            details.append({"bereich": key, "richtig": [t.split("|")[0] for t in hits],
                            "fehlt": [t.split("|")[0] for t in items if t not in hits]})
    if mu.get("termine"):
        plow = proto.lower()
        hits = [t["was"] for t in mu["termine"] if any(k in plow for k in t["schluessel"])]
        parts["termine"] = len(hits) / len(mu["termine"])
        details.append({"bereich": "termine", "richtig": hits,
                        "fehlt": [t["was"] for t in mu["termine"] if t["was"] not in hits]})
    if speakers is None:
        speakers = guess_speakers(transcript or text) or None
    if speakers is not None:
        d = abs(speakers - sc["sprecher"])
        parts["sprecher"] = 1.0 if d == 0 else 0.5 if d == 1 else 0.0
        details.append({"bereich": "sprecher", "erkannt": speakers, "richtig": sc["sprecher"]})
    wsum = sum(WEIGHTS[k] for k in parts)
    total = 100 * sum(WEIGHTS[k] * v for k, v in parts.items()) / wsum if wsum else 0.0
    return {"id": sc["id"], "titel": sc["titel"], "punkte": round(total, 1), "ampel": ampel(total),
            "bereiche": {k: round(100 * v, 1) for k, v in parts.items()}, "details": details}


def read_text(path: Path) -> str:
    if path.suffix.lower() == ".docx":
        import docx  # python-docx
        d = docx.Document(str(path))
        rows = [p.text for p in d.paragraphs]
        for t in d.tables:
            for r in t.rows:
                rows.append(" | ".join(c.text for c in r.cells))
        return "\n".join(rows)
    if path.suffix.lower() == ".pdf":
        from pypdf import PdfReader
        return "\n".join(p.extract_text() or "" for p in PdfReader(str(path)).pages)
    return path.read_text("utf-8", errors="replace")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="pkpc.vergleich", description=__doc__.split("\n")[0])
    ap.add_argument("szenario", nargs="?")
    ap.add_argument("datei", nargs="?")
    ap.add_argument("--ordner")
    ap.add_argument("--sprecher", type=int)
    ap.add_argument("--name", default="")
    a = ap.parse_args(argv)
    mu = load()
    jobs = []
    if a.ordner:
        for sc in mu["szenarien"]:
            f = next((p for p in sorted(Path(a.ordner).iterdir()) if p.stem.startswith(sc["id"])), None)
            if f:
                jobs.append((sc, f))
    elif a.szenario and a.datei:
        jobs.append((scenario(mu, a.szenario), Path(a.datei)))
    else:
        ap.error("Szenario und Datei oder --ordner angeben")
    res = []
    for sc, f in jobs:
        r = score(sc, read_text(f), a.sprecher)
        res.append(r)
        print(f"{r['id']:<26} {r['punkte']:5.1f}  {r['ampel']:<5}  " +
              "  ".join(f"{LABELS[k].split(',')[0]} {v:.0f}" for k, v in r["bereiche"].items()))
    if len(res) > 1:
        print(f"{'Durchschnitt':<26} {sum(r['punkte'] for r in res) / len(res):5.1f}")
    out = Path(jobs[0][1]).parent / f"bewertung{('-' + a.name) if a.name else ''}.json"
    out.write_text(json.dumps({"name": a.name, "ergebnisse": res}, ensure_ascii=False, indent=1), "utf-8")
    print("Einzelbefunde:", out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
