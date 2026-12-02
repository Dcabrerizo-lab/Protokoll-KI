"""Erzeugt app/src/test/resources/vorlagen_paritaet.json: Regel und Grammatik einer eigenen Vorlage.

Beide Seiten (App-Unit-Test und pc/tests/test_templates.py) vergleichen ihre Ausgabe mit dieser Datei,
so bleiben Handy und PC wortgleich. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_template_golden.py
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import generator as g, templates as T  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/vorlagen_paritaet.json"

TEMPLATE = {
    "id": "eigen-test-1", "name": "Übergabe \"Wohngruppe\" Nord", "description": "Je Bewohner",
    "documentTitle": "Übergabeprotokoll Wohngruppe",
    "sections": [{"title": "Bewohner", "hint": "Je Bewohner: Befinden, Maßnahmen"},
                 {"title": "  ", "hint": "leer, fällt weg"},
                 {"title": "Termine\\Fristen", "hint": ""},
                 {"title": "Für den \"nächsten\" Dienst:", "hint": "Was\n  zu tun ist"}],
    "signatures": ["Übergebende Fachkraft", "Übernehmende Fachkraft"], "showParticipants": False,
    "branche": "PFLEGE", "keywords": ["Wohngruppe", "Bewohner"], "base": "UEBERGABE",
}
HEADER = "Besprechung: Test\nDatum: Montag, 01.12.2026\nTeilnehmende: Person 1"


def golden() -> dict:
    t = T.from_json(TEMPLATE)
    rule = g.custom_rule(t)
    grammar = g.sections_grammar(t.used_sections)
    return {"template": TEMPLATE, "header": HEADER, "rule": rule, "head": g.template_head(rule, HEADER),
            "grammar": grammar, "grammarCompact": g.compact(grammar)}


if __name__ == "__main__":
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print(OUT)
