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


def test_englisch_wie_app():
    from pkpc import english as E
    segs = [seg(0, "Mr Wagner, could you send the budget by Friday?"), seg(1, "Sure, I'll do that."),
            seg(2, "I'll book the room."), seg(0, "Thank you, Ms Becker. Next item.")]
    assert E.speaker_names(segs) == {1: "Mr Wagner", 2: "Ms Becker"}
    sp = [Speaker(0, "Person 1"), Speaker(1, "Person 2"), Speaker(2, "Person 3")]
    assert [s.name for s in SN.name_speakers(segs, sp, lang="en")] == ["Person 1", "Mr Wagner", "Ms Becker"]


def test_faelle_aus_der_app():
    """Fälle aus TranscriptRulesTest (Android) mit der Namensregel."""
    assert SN.guess([seg(0, "Frau Brandt, können Sie bitte die Liste aktualisieren?"), seg(1, "Ja, mache ich."),
                     seg(2, "Ich übernehme die Bestellung bis Freitag."),
                     seg(0, "Danke, Herr Okafor. Dann zum nächsten Punkt.")]) == {1: "Frau Brandt", 2: "Herr Okafor"}
    assert SN.guess([seg(0, "Wir besprechen heute Herrn Krüger aus der Lindenstraße."),
                     seg(1, "Frau Schmidt beantragt die Höherstufung."),
                     seg(0, "Danke. Frau Lange, holen Sie bitte Angebote ein."),
                     seg(2, "Ja, das übernehme ich.")]) == {2: "Frau Lange"}
    assert SN.guess([seg(0, "Frau Kaiser, übernehmen Sie das?"), seg(1, "Ja."),
                     seg(0, "Frau Becker, können Sie das prüfen?"), seg(1, "Ja.")]) == {}
