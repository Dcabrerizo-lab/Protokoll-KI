"""Messprobe: Protokoll-Schreiben mit und ohne Entwurfsmodell (spekulatives Dekodieren) auf demselben Rechner.

Nutzt den echten PC-Protokollweg (pkpc.generator) gegen einen laufenden llama-server (PK_LLAMA_URL).
Transkript = Drehbuch der fünf Vergleichsbesprechungen (scripts/vergleich/szenarien.py), damit nur das
Sprachmodell gemessen wird. Ausgabe je Besprechung: Sekunden und Qualitätspunkte (pkpc.vergleich, ohne Sprecher).

  python scripts/bench/spec_probe.py <name> [nur]   → JSON-Zeilen auf stdout
"""
import json
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pc"))
sys.path.insert(0, str(ROOT / "scripts" / "vergleich"))

import szenarien as S  # noqa: E402
from pkpc import branchen, vergleich, vocabulary  # noqa: E402
from pkpc.generator import ProtocolGenerator  # noqa: E402
from pkpc.llm import LocalLlm  # noqa: E402
from pkpc.model import Segment, Speaker  # noqa: E402

name = sys.argv[1]
nur = set(sys.argv[2].split(",")) if len(sys.argv) > 2 and sys.argv[2] else None
muster = vergleich.load()
llm = LocalLlm(Path("unused"), 8192)
for sc in S.SZENARIEN:
    if nur and sc["id"][0] not in nur:
        continue
    voices = list(dict.fromkeys(v for v, _ in sc["lines"]))
    segs, t = [], 0.0
    for v, text in sc["lines"]:
        d = max(1.5, len(text) / 14)
        segs.append(Segment(voices.index(v), t, t + d, text))
        t += d + 0.4
    names = sc.get("teilnehmende") or []
    speakers = [Speaker(i, names[i] if i < len(names) else f"Person {i + 1}") for i in range(len(voices))]
    domain = branchen.terms(sc["branche"], sc.get("unterbereiche"))
    gen = ProtocolGenerator(llm)
    t0 = time.time()
    res = gen.generate(title=sc["titel"], date_millis=1796637600000, segments=segs, speakers=speakers,
                       want_summary=True, template=sc["vorlage"],
                       vocabulary=vocabulary.for_prompt("\n".join(s.text for s in segs), [], domain),
                       participants=names)
    sec = time.time() - t0
    text = "\n".join([json.dumps(res.summary.__dict__, ensure_ascii=False, default=str),
                      json.dumps([x.__dict__ for x in res.tasks], ensure_ascii=False, default=str),
                      "Transkript", *[s.text for s in segs]])
    sco = vergleich.score(vergleich.scenario(muster, sc["id"]), text, speakers=len(voices))
    print(json.dumps({"lauf": name, "id": sc["id"], "sekunden": round(sec, 1), "punkte": sco["punkte"],
                      "bereiche": sco["bereiche"], "aufgaben": len(res.tasks)}, ensure_ascii=False), flush=True)
