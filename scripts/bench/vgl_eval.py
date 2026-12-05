"""Hausserver-Vergleichstest (vergleich.yml) auswerten: Punkte, Sprecherzahl und Namen im Protokoll je Modell
und Besprechung, aus den Job-Logs eines oder mehrerer Läufe (nebeneinander, z. B. vorher/nachher).

    python3 scripts/bench/vgl_eval.py <run-id> [<run-id> ...] [--muster PFAD] [--repo OWNER/REPO]

Braucht `gh` (nur REST). Die Musterlösung liegt auf dem Benchmark-Branch (pc/selbsttest/musterloesung.json);
ohne --muster wird sie aus dem Repo geladen (Branch --muster-ref, Standard claude/project-thread-r2u3iw).
„Namen richtig“: Namen nach Frau/Herr im Protokoll (pkpc.namen.mentions), die in der Musterlösung vorkommen.
"""
import argparse
import base64
import json
import re
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "pc"))
from pkpc import namen  # noqa: E402


def gh(path: str, jq: str | None = None) -> str:
    cmd = ["gh", "api", path] + (["--jq", jq] if jq else [])
    return subprocess.run(cmd, capture_output=True, text=True, check=True).stdout


def muster(args) -> dict:
    if args.muster:
        return json.loads(Path(args.muster).read_text("utf-8"))
    raw = gh(f"repos/{args.repo}/contents/pc/selbsttest/musterloesung.json?ref={args.muster_ref}", ".content")
    return json.loads(base64.b64decode(raw))


def jobs(repo: str, run: str) -> list[list[str]]:
    out = gh(f"repos/{repo}/actions/runs/{run}/jobs?per_page=100", '.jobs[] | "\\(.id)\\t\\(.name)\\t\\(.conclusion)"')
    return [ln.split("\t") for ln in out.strip().splitlines()]


def analyse(repo: str, run: str, ref: dict) -> dict:
    res = {}
    for jid, name, concl in jobs(repo, run):
        if "·" not in name:
            continue
        model, sc = [x.strip() for x in name.split("·", 1)]
        if sc not in ref:
            continue
        try:
            log = gh(f"repos/{repo}/actions/jobs/{jid}/logs")
        except subprocess.CalledProcessError:
            continue
        # Zeitstempel am Zeilenanfang entfernen
        txt = "\n".join(re.sub(r"^\d{4}-\d\d-\d\dT[\d:.]+Z ", "", ln) for ln in log.splitlines())
        m = re.search(r"Qualität (\d+)/100", txt)
        tm = re.search(r"\*\*Teilnehmende:\*\* (.*)", txt)
        proto = txt.split("## Transkript")[0]
        start = proto.find("Bitte den Ordner")
        proto = proto[start:] if start >= 0 else ""
        r = ref[sc]
        good = set(r["muster"].get("namen", [])) | {t.split()[-1] for t in r.get("teilnehmende", [])}
        ment = [n for _, n in namen.mentions(proto)]
        res[(model, sc)] = dict(punkte=int(m.group(1)) if m else None,
                                sprecher=len(tm.group(1).split(",")) if tm else None, echt=r["sprecher"],
                                namen_ok=sum(1 for n in ment if n in good), namen=len(ment),
                                falsch=sorted({n for n in ment if n not in good}), status=concl)
    return res


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("runs", nargs="+")
    ap.add_argument("--repo", default="Dcabrerizo-lab/Protokoll-KI")
    ap.add_argument("--muster", default="", help="lokale musterloesung.json")
    ap.add_argument("--muster-ref", default="claude/project-thread-r2u3iw")
    a = ap.parse_args(argv)
    ref = {s["id"].split("-")[0]: s for s in muster(a)["szenarien"]}
    data = {r: analyse(a.repo, r, ref) for r in a.runs}
    for k in sorted({k for d in data.values() for k in d}):
        print(k, " | ".join(f"{r}: {data[r].get(k)}" for r in a.runs))
    for r in a.runs:
        for model in sorted({m for m, _ in data[r]}):
            vals = [v for (m, _), v in data[r].items() if m == model and v["punkte"] is not None]
            if not vals:
                continue
            dev = [abs(v["sprecher"] - v["echt"]) for v in vals if v["sprecher"]]
            print(f"{r} {model}: Ø Punkte {sum(v['punkte'] for v in vals) / len(vals):.1f} ({len(vals)} Läufe), "
                  f"Namen im Protokoll richtig {sum(v['namen_ok'] for v in vals)}/{sum(v['namen'] for v in vals)}, "
                  f"Ø Sprecher-Abweichung {sum(dev) / max(1, len(dev)):.2f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
