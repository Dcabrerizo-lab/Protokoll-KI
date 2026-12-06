"""Erzeugt app/src/test/resources/namen_paritaet.json: einheitliche Namensschreibung (namen.py / NameCanon.kt)
und Zusammenlegen von Sprechern (sprecher.py / SpeakerMerge.kt).

Beide Seiten (App-Unit-Test NameCanonParityTest und pc/tests/test_namen.py) vergleichen ihre Ausgabe mit dieser
Datei, so bleiben Handy, PC und Hausserver wortgleich. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_namen_golden.py
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import namen as N, sprecher as S  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/namen_paritaet.json"

TEXTS = [
    "Wir besprechen heute Frau Haller aus Zimmer zwölf. Herr Kraus, wie ist der Stand?",
    "Frau Haller hat seit letzter Woche einen Dekubitus. Ich bin Anna Lorenz von der Station.",
    "Dann besprechen wir Frau Maller wieder in zwei Wochen. Herr Krauss, informieren Sie bitte Doktor Nowak.",
    "Mein Name ist Jansen. Frau Lorenz, bestellen Sie bitte die Matratze. Herrn Kraus' Bericht kommt morgen.",
    "Herr Meier und Frau Mayer waren auch da. Herr Meier bringt die Liste, Frau Mayer den Plan.",
    "Frau Doktor Nowak hat angerufen. Hier spricht Herr Brandt aus der Verwaltung.",
    "Frau Kollegin, bitte. Herr Vorsitzender, danke. Frau Sie hat recht.",
    "Herr Jemats hat das übernommen, Herr Jemats ruft an.",
    "",
]
GROUPS = [
    (TEXTS[:4], []),
    (TEXTS[:4], ["Möller", "Krauß"]),
    (TEXTS[4:6], []),
    (TEXTS[4:6], ["Maier"]),
    (TEXTS[6:9], ["Yilmaz", "Jemads"]),
    (["Frau Schmitt sagt ja.", "Frau Schmidt sagt nein.", "Frau Schmidt kommt."], []),
    (["Frau Schmitt sagt ja.", "Frau Schmidt sagt nein."], []),
    (["Frau Schmitt sagt ja.", "Frau Schmidt sagt nein."], ["Schmitt"]),
    (["Herr Becker kommt.", "Frau Bäcker geht.", "Herr Becker bleibt."], []),
    (["Herr Wagener kommt.", "Herr Wagner geht.", "Herr Wagner bleibt.", "Herrn Wageners Auto."], []),
    # verbreitete Schreibweisen werden nicht überstimmt, nur bekannte Namen entscheiden
    (["Frau Meyer kommt.", "Frau Meyer bleibt.", "Frau Meyer geht.", "Frau Meier ruft an."], []),
    (["Frau Meyer kommt.", "Frau Meyer bleibt.", "Frau Meier ruft an."], ["Meier"]),
    (["Herr Maier kommt.", "Herr Mayer geht.", "Herr Mayer bleibt."], []),
    (["Frau Hallerr kommt.", "Frau Haller geht.", "Frau Haller bleibt.", "Frau Hallerr ruft."], []),
]
PAIRS = [("Haller", "Maller"), ("Kraus", "Krauss"), ("Kraus", "Graus"), ("Meier", "Meyer"), ("Jansen", "Janssen"),
         ("Becker", "Bäcker"), ("Wolf", "Golf"), ("Schmidt", "Schmitt"), ("Lorenz", "Lorenzen"),
         ("Hoffmann", "Hofmann"), ("Müller", "Möller"), ("Celik", "Zelik"), ("Albers", "Albert"),
         ("Ulrich", "Ullrich"), ("Thiel", "Till"), ("Kowalczyk", "Kowalschik"), ("Ab", "Ab")]
ENTRIES = ["Frau Dr. Anna Becker", "Becker, Anna", "Herr Wagner (Leitung)", "Person 2", "Sprecher 3", "offen",
           "Frau Meier", "Klientin Schulz", "Anna", "Team Nord", "  ", "Frau Kollegin", "Herr Müller-Lüdenscheidt",
           "Jemats", "Frau Doktor Nowak", "Prof. Dr. Thiel"]
PROTO = [
    ("Frau Maller soll die Matratze bestellen, Herr Krauss informiert Dr. Nowak.",
     ["Haller", "Kraus", "Lorenz", "Nowak"], "frau haller und herr kraus sprechen mit frau lorenz und doktor nowak"),
    ("Frau Zimmermann übernimmt, Frau Lorenz hilft.", ["Haller", "Kraus", "Lorenz"],
     "frau lorenz hilft, herr kraus auch"),
    ("Herr Graf und Herr Grave sprechen.", ["Graf", "Grabe"], "herr graf spricht"),
    ("", ["Haller"], "x"),
    ("Herrn Dr. Bekker bitte informieren.", ["Becker"], "herr becker ist da"),
]
OWNERS = [
    ("Frau Maller", ["Haller", "Kraus"], "frau haller ist da", []),
    ("Frau Zimmermann", ["Haller", "Kraus"], "frau haller ist da", []),
    ("Frau Zimmermann, Herr Kraus", ["Haller", "Kraus"], "frau haller und herr kraus", []),
    ("offen", ["Haller"], "", []),
    ("Person 2", ["Haller"], "", []),
    ("Pflegedienstleitung", ["Haller"], "frau haller", []),
    ("Anna Lorenz", ["Lorenz"], "frau lorenz", ["Anna Lorenz"]),
    ("Herr Krauss und Frau Haller", ["Haller", "Kraus"], "herr kraus, frau haller", []),
    ("Herr Brand", ["Brandt"], "herr brandt", []),
    ("Frau Haller", ["Haller"], "frau haller", []),
    ("", ["Haller"], "", []),
]


def golden() -> dict:
    out = {
        "mentions": [[t, [list(m) for m in N.mentions(t)]] for t in TEXTS],
        "similar": [[a, b, N.similar(a, b)] for a, b in PAIRS],
        "surname": [[e, N.surname(e)] for e in ENTRIES],
        "learned": [ENTRIES, N.learned(ENTRIES), N.learned(ENTRIES, 3)],
        "unify": [],
        "fixText": [[t, names, low, N.fix_name_text(t, names, low)] for t, names, low in PROTO],
        "fixOwner": [[o, names, low, sp, N.fix_owner(o, names, low, sp)] for o, names, low, sp in OWNERS],
        "transcriptNames": [TEXTS[:6], ["Frau Peters", "Person 1"], N.transcript_names(TEXTS[:6], ["Frau Peters", "Person 1"])],
    }
    for texts, known in GROUPS:
        new, mapping = N.unify(texts, known)
        out["unify"].append({"texts": texts, "known": known, "out": new, "map": mapping})
    out["sprecher"] = S.golden_cases()
    return out


if __name__ == "__main__":
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print(OUT)
