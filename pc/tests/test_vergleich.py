"""Bewertung des Vergleichstests (pkpc.vergleich) und Erkennung der Ryzen-AI-Max-Grafik."""
from pkpc import vergleich
from pkpc.hardware import parse_list_devices


def _perfect(sc: dict) -> str:
    m = sc["muster"]
    rows = ["# Protokoll", "## Aufgaben"]
    for a in m["aufgaben"]:
        w = a.get("wer")
        w = w if isinstance(w, str) else (w[0] if w else "offen")
        rows.append(f"| {a['was']} | {w} | {(a['frist'] or ['offen'])[0]} |")
    rows += [f"- {b['was']} ({(b['stimmen'] or [''])[0]})" for b in m["beschluesse"]]
    rows += [t["schluessel"][0] for t in m["termine"]]
    rows.append("## Transkript")
    rows += [f"Sprecher {r['spk']}: {r['text']}" for r in sc["transkript"]]
    rows += [t.split("|")[0] for t in m["begriffe"]]
    return "\n".join(rows)


def test_musterloesung_ergibt_volle_punkte():
    for sc in vergleich.load()["szenarien"]:
        r = vergleich.score(sc, _perfect(sc))
        assert r["punkte"] == 100.0, (sc["id"], r["bereiche"])
        assert r["ampel"] == "gruen"


def test_transkript_allein_bringt_keine_aufgaben():
    sc = vergleich.load()["szenarien"][0]
    text = "## Transkript\n" + "\n".join(f"Sprecher {r['spk']}: {r['text']}" for r in sc["transkript"])
    r = vergleich.score(sc, text)
    assert r["bereiche"]["aufgaben"] == 0 and r["bereiche"]["beschluesse"] == 0
    assert r["bereiche"]["sprecher"] == 100.0


def test_ryzen_ai_max_zaehlt_als_grafikkarte():
    g = parse_list_devices("Vulkan0: AMD Radeon Graphics (RADV GFX1151) (98304 MiB, 97000 MiB free)")
    assert g[0].dedicated
    assert not parse_list_devices("Vulkan0: AMD Radeon(TM) Graphics (2048 MiB, 1500 MiB free)")[0].dedicated
