"""Golden-Files: die fertige Protokollausgabe (Markdown, Mindmap) einer festen Besprechung wird Zeichen für Zeichen
mit einer gespeicherten Datei verglichen. Jede ungewollte Änderung an Überschriften, Reihenfolge, Fristen,
Vermerken oder Schwärzung fällt sofort auf (docs/testbibliothek.md, Schicht „Golden“).

Gewollte Änderung: PK_GOLDEN_UPDATE=1 pytest tests/test_golden.py  → Dateien neu schreiben und im Diff prüfen.
Weitere Golden-Files: ios/Core/Tests/ProtokollCoreTests/Fixtures/*.json (Fristen, Prompt, Auswertung,
erzeugt von scripts/ios/gen_fixtures.py, geprüft in test_ios_parity.py) und app/src/test/resources/*_paritaet.json.
"""
from __future__ import annotations

import os
from pathlib import Path

import pytest

from pkpc import export, redact
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic

GOLDEN = Path(__file__).parent / "golden"


def _besprechung() -> Meeting:
    segs = [Segment(0, 0, 5, "Guten Morgen, ich eröffne die Teamsitzung."),
            Segment(1, 5, 12, "Frau Kowalski, können Sie den Antrag auf Pflegegrad bis Freitag stellen?"),
            Segment(0, 12, 18, "Ja, das mache ich. Die Telefonnummer ist 0171 2345678."),
            Segment(2, 18, 25, "Wir beschließen, den Dienstplan ab Januar umzustellen.")]
    return Meeting(
        id="golden-1", title="Teamsitzung Wohngruppe 3", created_at=1796112000000, audio_file="",
        status="DONE", duration_sec=1520.0, segments=segs,
        speakers=[Speaker(0, "Frau Kowalski"), Speaker(1, "Herr Thiel"), Speaker(2, "Frau Graf")],
        summary=Summary(overview="Besprochen wurden der Pflegegrad-Antrag und der Dienstplan.",
                        topics=[Topic("Pflegegrad", ["Antrag für Herrn M. vorbereiten [1]"], [1]),
                                Topic("Dienstplan", ["Umstellung ab Januar [3]"], [3])],
                        decisions=["Dienstplan wird ab Januar umgestellt [3]"], decision_refs=[3],
                        open_points=["Vertretung im Februar klären"]),
        tasks=[TaskItem("Antrag auf Pflegegrad stellen", "Frau Kowalski", "Fr., 18.12.2026", ref=1, id="t1"),
               TaskItem("Dienstplan anpassen", "Frau Graf", "offen", ref=3, id="t2")],
        agenda=["Pflegegrad", "Dienstplan"], sensitive_terms=["Frau Kowalski"])


def _vergleiche(name: str, text: str) -> None:
    p = GOLDEN / name
    if os.environ.get("PK_GOLDEN_UPDATE") == "1" or not p.exists():
        p.write_text(text, "utf-8")
        if os.environ.get("PK_GOLDEN_UPDATE") != "1":
            pytest.fail(f"{name} neu angelegt – bitte prüfen und mit einchecken")
        return
    erwartet = p.read_text("utf-8")
    if text != erwartet:
        import difflib
        diff = "".join(difflib.unified_diff(erwartet.splitlines(True), text.splitlines(True), "erwartet", "jetzt", n=1))
        pytest.fail(f"Ausgabe weicht von {name} ab (gewollt? PK_GOLDEN_UPDATE=1):\n{diff[:3000]}")


def test_golden_protokoll_markdown():
    m = _besprechung()
    _vergleiche("protokoll.md", export.render_markdown(export.build_blocks(m, organization="Wohnverbund Nord"),
                                                       export.mindmap_mermaid(m)))


def test_golden_protokoll_geschwaerzt():
    m = redact.redact(_besprechung())
    _vergleiche("protokoll_geschwaerzt.md", export.render_markdown(export.build_blocks(m, organization="Wohnverbund Nord")))
