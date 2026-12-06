"""Sprecher automatisch benennen (sprechernamen.py), wortgleich mit SpeakerNaming.kt (sprechernamen_paritaet.json)."""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pc"))
sys.path.insert(0, str(ROOT / "pc" / "tools"))

from pkpc import sprechernamen as SN  # noqa: E402
from pkpc.model import Segment, Speaker  # noqa: E402

GOLDEN = json.loads((ROOT / "app/src/test/resources/sprechernamen_paritaet.json").read_text("utf-8"))


def seg(s, t):
    return Segment(s, 0.0, 1.0, t)


def test_golden_aktuell():
    import make_sprechernamen_golden
    assert make_sprechernamen_golden.golden() == GOLDEN


def test_vorstellung_und_anrede():
    n = SN.guess([seg(0, "Mein Name ist Anna Becker."), seg(0, "Herr Yilmaz, haben Sie den Arzt erreicht?"),
                  seg(1, "Ja."), seg(2, "Danke, Herr Yilmaz.")])
    assert n == {0: "Anna Becker", 1: "Herr Yilmaz"}


def test_duzen_ohne_teilnehmerliste():
    n = SN.guess([seg(0, "Ich bin die Sabine."), seg(0, "Tobias, wie war die Woche?"), seg(1, "Ruhig."),
                  seg(0, "Gut. Was meinst du dazu, Tobias?"), seg(1, "Passt.")])
    assert n == {0: "Sabine", 1: "Tobias"}


def test_keine_falschen_namen():
    assert SN.guess([seg(0, "Ich bin der Meinung, dass wir warten."), seg(0, "Ich bin Montag Urlaub."),
                     seg(1, "Also, gut."), seg(0, "Also, weiter."), seg(1, "Also, ja.")]) == {}


def test_name_speakers_nur_unbenannte():
    segs = [seg(0, "Mein Name ist Anna Becker."), seg(1, "Ich bin Herr Kaiser.")]
    sp = [Speaker(0, "Person 1"), Speaker(1, "Person 2", "profil-1")]
    out = SN.name_speakers(segs, sp)
    assert [s.name for s in out] == ["Anna Becker", "Person 2"]
    assert [s.name for s in SN.name_speakers(segs, sp, note=True)] == ["Person 1", "Person 2"]
    assert [s.name for s in SN.name_speakers(segs, sp, lang="en")] == ["Person 1", "Person 2"]
