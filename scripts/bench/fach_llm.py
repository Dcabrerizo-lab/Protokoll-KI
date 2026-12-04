#!/usr/bin/env python3
"""Gezielte Fachbegriff-Korrektur mit dem Sprachmodell (Messung).

Nur Sätze mit „offenen“ Kandidaten (Fenster ähnelt einem Branchenbegriff, steht aber nicht genau so da)
gehen an das Modell. Je Stelle darf es nur „0“ (unverändert) oder einen der Kandidaten wählen – per
Grammatik erzwungen. So kann das Modell nichts erfinden, nur zwischen Original und Kandidat wählen.

  items:  python3 fach_llm.py items --wav <dir> --asr asr.json --normal-asr normal.json --szen szen.json
                  --europarl europarl_raw.zip --out items.json
  run:    python3 fach_llm.py run --items items.json --server <llama-server> --model m.gguf --out res.jsonl
  apply:  fach_llm.apply(item, antwort) -> korrigierter Text
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
sys.path.insert(0, os.path.join(HERE, "..", "..", "pc"))

THR = 0.72
TOP = 6
LETTERS = "abc"
BRANCHE_NAME = {"MEDIZIN": "Arztpraxis/Medizin", "PFLEGE": "Pflege", "SOZIAL": "Wohlfahrtspflege/Soziale Arbeit",
                "RECHT": "Recht/Kanzlei", "VEREIN": "Verein", "VERWALTUNG": "Öffentliche Verwaltung",
                "MITBESTIMMUNG": "Betriebsrat/Mitarbeitervertretung"}

SYSTEM = (
    "Du prüfst Ausschnitte aus automatisch erkannten Besprechungen. Die Spracherkennung verhört manchmal "
    "Fachbegriffe, z. B. „Dauerkuteter“ statt „Dauerkatheter“ oder „Prozess von Macht“ statt „Prozessvollmacht“. "
    "Für jede markierte Stelle gibt es Vorschläge aus dem Fachwortschatz. Wähle einen Vorschlag nur, wenn die "
    "Stelle eindeutig ein verhörter Fachbegriff ist und der Satz mit dem Vorschlag Sinn ergibt. Normale, im Satz "
    "sinnvolle Wörter bleiben unverändert (Antwort 0). Antworte nur im verlangten Format."
)


def groups(text, dom, thr=THR, top=TOP):
    """Stellen mit offenen Kandidaten: [{"start", "end", "win", "cands": [[Begriff, Score], ...]}]."""
    import branchen_bench as bb
    from pkpc import fach_zweitdurchgang as fz   # gleiche Kandidaten wie PC-Programm und App
    cs = [(t, sc, s, e, w) for t, sc, (s, e, w) in fz.kandidaten(text, dom, top=top, min_score=thr, strict=True)
          if not bb.found(t, text)]
    out = []
    for t, sc, s, e, w in sorted(cs, key=lambda x: -x[1]):
        g = next((g for g in out if s < g["end"] and e > g["start"]), None)
        if g is None:
            out.append({"start": s, "end": e, "win": w, "cands": [[t, round(sc, 3)]]})
        elif len(g["cands"]) < len(LETTERS):
            g["cands"].append([t, round(sc, 3)])
    return sorted(out, key=lambda g: g["start"])


def user_prompt(item):
    lines = [f"Branche: {BRANCHE_NAME.get(item['branche'], item['branche'])}", f"Ausschnitt: „{item['text']}“", "Stellen:"]
    for i, g in enumerate(item["groups"], 1):
        opts = " ".join(f"{LETTERS[j]}) {c[0]}" for j, c in enumerate(g["cands"]))
        lines.append(f"{i}. „{g['win']}“ – Vorschläge: {opts}")
    fmt = " ".join(f"{i}:<0|{'|'.join(LETTERS[:len(g['cands'])])}>" for i, g in enumerate(item["groups"], 1))
    lines.append(f"Antwortformat: {fmt}")
    return "\n".join(lines)


def grammar(item):
    parts = []
    for i, g in enumerate(item["groups"], 1):
        alts = " | ".join(f'"{x}"' for x in ["0"] + list(LETTERS[:len(g["cands"])]))
        parts.append(f'"{"" if i == 1 else " "}{i}:" ({alts})')
    return "root ::= " + " ".join(parts)


def apply(item, answer, min_score=0.0):
    """Antwort („1:a 2:0“) anwenden; Kandidaten unter min_score bleiben unverändert."""
    picks = dict(re.findall(r"(\d+):([0a-c])", answer or ""))
    text, shift = item["text"], 0
    for i, g in enumerate(item["groups"], 1):
        p = picks.get(str(i), "0")
        if p == "0":
            continue
        term, sc = g["cands"][LETTERS.index(p)]
        if sc < min_score:
            continue
        s, e = g["start"] + shift, g["end"] + shift
        text = text[:s] + term + text[e:]
        shift += len(term) - (g["end"] - g["start"])
    return text


def make_items(a):
    import branchen_bench as bb
    import normaltext
    from pkpc import vocabulary as v
    items = []

    def add(kind, iid, branche, cond, text):
        dom = bb.domain_terms(branche) if branche != "ALLE" else bb.ALL_TERMS
        text = v.correct(text, [], dom)
        g = groups(text, dom)
        items.append({"id": iid, "kind": kind, "branche": branche, "cond": cond, "text": text, "groups": g})

    man = json.load(open(os.path.join(a.wav, "manifest.json"), encoding="utf-8"))
    asr = json.load(open(a.asr, encoding="utf-8"))
    for it in man:
        if it["set"] == "pruef":
            add("pruef", it["id"], it["branche"], it["cond"], asr[it["id"]])
    nm = {x["id"]: x for x in json.load(open(os.path.join(a.wav, "normal_manifest.json"), encoding="utf-8"))}
    branches = list(bb.SAETZE)
    for j, (k, t) in enumerate(json.load(open(a.normal_asr, encoding="utf-8")).items()):
        add("normal", k, branches[j % len(branches)], nm.get(k, {}).get("cond", ""), t)
    if a.szen:
        for k, t in json.load(open(a.szen, encoding="utf-8")).items():
            for j, s in enumerate(re.split(r"(?<=[.!?])\s+", t)):
                if s.strip():
                    add("szen", f"{k}-{j}", "SOZIAL", "", s)
    if a.europarl:
        sents = normaltext.europarl(a.europarl)[3::37][:3000]
        for j, s in enumerate(sents):
            add("europarl", f"ep-{j}", branches[j % len(branches)], "", s)
    json.dump(items, open(a.out, "w", encoding="utf-8"), ensure_ascii=False, indent=0)
    for kind in ("pruef", "normal", "szen", "europarl"):
        ks = [x for x in items if x["kind"] == kind]
        print(kind, len(ks), "Sätze,", sum(bool(x["groups"]) for x in ks), "mit Stellen,",
              sum(len(x["groups"]) for x in ks), "Stellen,", sum(len(x["text"].split()) for x in ks), "Wörter")


def run(a):
    si, sn = map(int, a.shard.split("/"))
    items = [x for x in json.load(open(a.items, encoding="utf-8")) if x["groups"]][si::sn]
    port = 8089
    srv = subprocess.Popen([a.server, "-m", a.model, "--port", str(port), "--host", "127.0.0.1", "-c", "4096",
                            "-t", str(a.threads), "--no-webui", "-np", "1"],
                           stdout=subprocess.DEVNULL, stderr=open("server.log", "w"))
    url = f"http://127.0.0.1:{port}"
    for _ in range(300):
        try:
            if json.load(urllib.request.urlopen(url + "/health", timeout=2)).get("status") == "ok":
                break
        except Exception:
            time.sleep(1)
    out = open(a.out, "w", encoding="utf-8")
    t0 = time.time()
    for n, it in enumerate(items):
        body = {"messages": [{"role": "system", "content": SYSTEM}, {"role": "user", "content": user_prompt(it)}],
                "grammar": grammar(it), "temperature": 0, "max_tokens": 8 * len(it["groups"]) + 4,
                "cache_prompt": True}
        req = urllib.request.Request(url + "/v1/chat/completions", data=json.dumps(body).encode(),
                                     headers={"Content-Type": "application/json"})
        r = json.load(urllib.request.urlopen(req, timeout=300))
        ans = r["choices"][0]["message"]["content"]
        tm = r.get("timings", {})
        rec = {"id": it["id"], "antwort": ans, "prompt_n": tm.get("prompt_n"), "cache_n": tm.get("cache_n"),
               "predicted_n": tm.get("predicted_n"), "ms": round(tm.get("prompt_ms", 0) + tm.get("predicted_ms", 0))}
        print("LLM\t" + json.dumps(rec, ensure_ascii=False), flush=True)
        out.write(json.dumps(rec, ensure_ascii=False) + "\n")
    print(f"SUMME\t{len(items)} Sätze in {time.time() - t0:.0f} s")
    srv.terminate()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("cmd", choices=["items", "run"])
    ap.add_argument("--wav")
    ap.add_argument("--asr")
    ap.add_argument("--normal-asr")
    ap.add_argument("--szen")
    ap.add_argument("--europarl")
    ap.add_argument("--items")
    ap.add_argument("--server")
    ap.add_argument("--model")
    ap.add_argument("--threads", type=int, default=4)
    ap.add_argument("--shard", default="0/1")
    ap.add_argument("--out")
    a = ap.parse_args()
    make_items(a) if a.cmd == "items" else run(a)


if __name__ == "__main__":
    main()
