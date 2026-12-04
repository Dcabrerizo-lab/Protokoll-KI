"""Belege je Satz (belege.py): Parität mit der App über app/src/test/resources/belege_paritaet.json
(auch von app/src/test/java/de/protokollki/engine/BelegeTest.kt geprüft) und Trefferquote auf den e2e-Szenarien."""
import json
from pathlib import Path

from pkpc import belege as B
from pkpc.model import (Meeting, MeetingVersion, Segment, Speaker, Summary, TaskItem, Topic, meeting_from_json,
                        meeting_to_json)

GOLDEN = json.loads((Path(__file__).resolve().parents[2] / "app/src/test/resources/belege_paritaet.json")
                    .read_text("utf-8"))


def test_satztrennung_wie_golden():
    for c in GOLDEN["split"]:
        assert B.sentences(c["text"]) == c["sentences"], c["text"]


def test_woerter_wie_golden():
    for c in GOLDEN["tokens"]:
        assert B.token_strings(c["text"]) == c["tokens"], c["text"]


def test_pruefsumme_wie_golden():
    for c in GOLDEN["hash"]:
        assert B.text_hash(c["text"]) == c["h"]


def _prior(item, n):
    return B.prior_for(item["own"], n, item["topic"])


def test_ausrichtung_wie_golden():
    for case in GOLDEN["align"]:
        segs = case["segments"]
        al = B.Aligner([s["t"] for s in segs], case["speakers"], [s["n"] for s in segs])
        for it in case["items"]:
            assert B.sentences(it["text"]) == it["sentences"]
            assert al.align(it["text"], _prior(it, len(segs))) == it["refs"], (case["name"], it["key"])


def _quote(sets: tuple[str, ...]) -> tuple[int, int, int, int]:
    """(richtig, Sätze, belegbare Sätze, davon fälschlich „nicht gefunden“)."""
    ok = tot = sup = miss = 0
    for case in GOLDEN["align"]:
        for it in case["items"]:
            if it["set"] not in sets:
                continue
            for e, g in zip(it["expect"], it["refs"]):
                if e is None:
                    continue
                tot += 1
                ok += (bool(g) and g[0] in e) if e else g == []
                if e:
                    sup += 1
                    miss += g == []
    return ok, tot, sup, miss


def test_trefferquote():
    """Anteil korrekt belegter Sätze (erfundene Sätze müssen unbelegt bleiben) und Anteil belegbarer Sätze, die
    fälschlich „nicht im Transkript gefunden“ heißen. final = blind gemessener Prüfsatz (belege_pruefsatz.py)."""
    limits = {("tuned",): 0.95, ("holdout",): 0.80, ("dev",): 0.92, ("kontrolle",): 0.95, ("final",): 0.92,
              ("holdout", "final"): 0.90}
    for sets, low in limits.items():
        ok, tot, sup, miss = _quote(sets)
        print(f"\nBelege {'+'.join(sets)}: {ok}/{tot} = {ok / tot:.1%}, fälschlich nicht gefunden {miss}/{sup} = "
              f"{miss / sup:.1%}")
        assert ok / tot >= low, sets
    ok, tot, sup, miss = _quote(("final",))
    assert miss / sup <= 0.05


def _meeting() -> Meeting:
    segs = [Segment(0, 0, 5, "Guten Morgen, heute geht es um den Umzug des Büros."),
            Segment(1, 5, 9, "Der Mietvertrag für das neue Büro ist unterschrieben, Einzug am ersten Februar."),
            Segment(0, 9, 14, "Frau Becker, holen Sie bitte bis Freitag drei Angebote für Möbel ein?"),
            Segment(1, 14, 18, "Ja, die Angebote habe ich bis Freitag.")]
    return Meeting(
        id="b1", title="Umzug", created_at=1, segments=segs, speakers=[Speaker(0, "Thomas"), Speaker(1, "Anna Becker")],
        summary=Summary("Der Mietvertrag ist unterschrieben, Einzug am 1. Februar. Die Kantine wird renoviert.",
                        [Topic("Umzug", ["Frau Becker holt drei Angebote für Möbel ein."], [2])]),
        tasks=[TaskItem("Drei Angebote für Möbel einholen", "Frau Becker", "Freitag", id="t1", ref=2)],
        versions=[MeetingVersion("v1", "kurzfassung", text="Einzug am 1. Februar.\n\nViele Grüße"),
                  MeetingVersion("v2", "uebersetzung", lang="en", text="", summary=Summary("Move on 1 February."))],
    )


def test_besprechung_belegen_und_speichern():
    m = _meeting()
    ev = B.compute(m)
    items = ev["items"]
    assert set(items) == {"o", "t0.0", "a0", "v:v1"}       # Übersetzung erbt, Titel nicht
    assert items["o"]["s"][0] == [1]
    assert items["o"]["s"][1] == []                         # erfunden: nicht im Transkript gefunden
    assert items["t0.0"]["s"][0][0] == 2
    assert items["v:v1"]["s"] == [[1], None]                # Gruß: nichts zu belegen
    m2 = meeting_from_json(json.loads(json.dumps(meeting_to_json(m.copy(evidence=ev)))))
    assert m2.evidence == ev
    # ohne Belege bleibt die Datei wie bisher (kein neues Feld)
    assert "belege" not in meeting_to_json(m)
    assert "redacted" not in meeting_to_json(m)


def test_resolve_rechnet_geaenderte_texte_neu():
    m = _meeting()
    ev = B.compute(m)
    ev["items"]["o"]["s"] = [[3], [3]]                      # gespeichert (passt zum Text)
    m = m.copy(evidence=ev)
    assert B.resolve(m)["o"] == [[3], [3]]
    changed = m.copy(summary=Summary("Einzug am 1. Februar.", m.summary.topics))
    assert B.resolve(changed)["o"] == [[1]]


def test_fussnoten():
    text = "Einzug am 1. Februar. Die Kantine wird renoviert."
    out = B.footnoted(text, [[1], []], lambda r: "[1]" if r else "[?]")
    assert out == "Einzug am 1. Februar.[1] Die Kantine wird renoviert.[?]"


def test_zahlwoerter():
    assert B.token_strings("am fünfzehnten Januar") == ["#15", "#m1"]
    assert B.token_strings("zweitausendfünfhundert Euro") == ["#2500", "euro"]
    assert B.token_strings("am 20.12. bei 38,1 Grad") == ["#20", "#m12", "#38", "#1", "grad"]
    assert B.token_strings("on the eighteenth of December") == ["#18", "#m12"]


def _md(blocks) -> str:
    from pkpc import export
    return export.render_markdown(blocks).replace("\\[", "[").replace("\\]", "]")


def test_export_mit_belegen():
    from pkpc import approval, export
    from pkpc.model import Approval
    m = _meeting()
    md = _md(export.build_blocks(m, evidence=True))
    assert "Einzug am 1. Februar.[1] Die Kantine wird renoviert.[?]" in md
    assert "Frau Becker holt drei Angebote für Möbel ein.[2]" in md
    assert "[1] 00:05 Anna Becker: „Der Mietvertrag" in md
    assert "[?] = nicht im Transkript gefunden" in md
    assert "[1]" not in _md(export.build_blocks(m))
    leer = m.copy(segments=[])
    assert (_md(export.build_blocks(leer, evidence=True))
            == _md(export.build_blocks(leer)))
    en = _md(export.build_blocks(m.copy(language="en"), evidence=True))
    assert "Sources" in en and "[?] = not found in the transcript" in en
    ok = m.copy(approval=Approval("freigegeben", "Anna", 1, approval.content_hash(m)))
    md = _md(export.build_blocks(ok, evidence=True))
    assert "Entwurf" not in md and "[1]" in md
