"""Weitere Besprechungssprachen: Wahl der Spracherkennung, Audiostellen für die Spracherkennung, Protokoll auf
Deutsch aus fremdsprachigem Transkript bzw. in der Originalsprache."""
import pytest

from pkpc import catalog, core, generator as g, transcribe as tr
from pkpc.model import Segment, Speaker


class RecordingModel:
    context_size = 8192

    def __init__(self):
        self.calls = []

    def count_tokens(self, text):
        return len(text) // 4 + 1

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append(user)
        return ('{"zusammenfassung":"Dienstplan besprochen.","themen":[{"titel":"Dienstplan","punkte":["Plan bis Mittwoch. [1]"]}],'
                '"beschluesse":[],"offene_punkte":[],"aufgaben":[{"aufgabe":"Dienstplan aushängen [1]",'
                '"verantwortlich":"Frau Nowak","frist":"Mittwoch"}],"erledigte_aufgaben":[],"sensible_daten":[]}')


SEGS = [Segment(0, 0.0, 4.0, "Dzień dobry, pani Nowak, krótko o grafiku dyżurów na grudzień."),
        Segment(1, 4.5, 9.0, "Tak, do środy będzie wywieszony.")]
SPK = [Speaker(0, "Person 1"), Speaker(1, "Frau Nowak")]


def test_parakeet_languages_keep_set():
    s = catalog.by_id("premium")
    for lang in ("de", "en", "pl", "ru", "uk", "fr", "es", "it", "auto"):
        assert core.Processor.asr_set(lang, s) is s


def test_turkish_needs_whisper_package(monkeypatch):
    s = catalog.by_id("premium")
    monkeypatch.setattr(catalog, "is_installed", lambda pack: False)
    with pytest.raises(RuntimeError, match="Türkisch"):
        core.Processor.asr_set("tr", s)
    monkeypatch.setattr(catalog, "is_installed", lambda pack: True)
    assert core.Processor.asr_set("tr", s).whisper == "turbo"
    assert core.Processor.asr_set("ar", s).whisper == "turbo"
    assert s.whisper == "parakeet"      # Paket selbst unverändert


def test_speech_pieces_take_first_30_seconds():
    assert tr.speech_pieces([(0.0, 10.0), (12.0, 32.0), (40.0, 60.0)]) == [(0.0, 10.0), (12.0, 32.0)]
    assert tr.speech_pieces([(5.0, 50.0)], 30.0) == [(5.0, 35.0)]
    assert tr.speech_pieces([(0.0, 0.1), (1.0, 2.0)]) == [(1.0, 2.0)]
    assert tr.speech_pieces([]) == []


def test_german_minutes_from_polish_transcript():
    model = RecordingModel()
    res = g.ProtocolGenerator(model, language="de", spoken="pl").generate("Dienstplan", 1795392000000, SEGS, SPK, True)
    assert g.CROSS_LANGUAGE_RULE % "Polnisch" in model.calls[0]
    assert res.tasks and res.tasks[0].owner == "Frau Nowak"


def test_original_language_and_unchanged_german_prompt():
    a, b = RecordingModel(), RecordingModel()
    g.ProtocolGenerator(a).generate("T", 1795392000000, SEGS, SPK, True)
    g.ProtocolGenerator(b, language="pl", spoken="pl").generate("T", 1795392000000, SEGS, SPK, True)
    assert "Sprache des Transkripts" not in a.calls[0]
    assert "Polnisch" in b.calls[0] and "Sprache des Transkripts" not in b.calls[0]


def test_language_mix_per_speaker_and_interpreter():
    T = tr.Turn
    # Fachkraft (0) Deutsch, Familie (1) Türkisch, Dolmetscherin (2) mit viel Redezeit in beiden Sprachen
    chunks = [T(0, 10, 0), T(10, 20, 1), T(20, 60, 2), T(60, 70, 0), T(70, 110, 2), T(110, 111, 2)]
    samples = tr.mix_samples(chunks)
    assert len(samples[0]) == 1 and len(samples[2]) == 2
    assert samples[2][1] == [(81, 110), (110, 111)]
    by, two, langs = tr.mix_plan(chunks, {0: ["de"], 1: ["tr"], 2: ["tr", "de"]}, {"de", "tr"})
    assert two == {2} and langs[0] == "tr" and set(langs) == {"de", "tr"}
    out = tr.mix_chunk_languages(chunks, by, two, langs, {2: "tr", 4: "de"})
    assert out == ["de", "tr", "tr", "de", "de", "de"]
    # eine Sprache, Unbekanntes zählt nicht
    by, two, langs = tr.mix_plan(chunks, {0: ["pl"], 1: ["xx"], 2: ["pl"]}, {"pl", "de"})
    assert langs == ["pl"] and not two


def test_mixed_transcript_gets_rule_with_both_languages():
    assert g.cross_language_rule("de", ["tr"]).startswith("Sprachen des Transkripts: Deutsch und Türkisch.")
    model = RecordingModel()
    g.ProtocolGenerator(model, language="de", spoken="de", also_spoken=["de", "tr"]).generate(
        title="T", date_millis=1795431600000, segments=SEGS, speakers=SPK, want_summary=True)
    assert "Sprachen des Transkripts: Deutsch und Türkisch" in model.calls[0]


def test_meeting_json_keeps_spoken_languages():
    from pkpc.model import Meeting, meeting_from_json, meeting_to_json
    m = Meeting(id="m1", title="T", created_at=1, audio_file="/a.wav", language="de", spoken_languages=["de", "tr"])
    back = meeting_from_json(meeting_to_json(m))
    assert back.spoken_languages == ["de", "tr"]
    assert "spokenLanguages" not in meeting_to_json(Meeting(id="m2", title="T", created_at=1, audio_file="/a.wav"))


# ------------------------------------------------------------------ Fremdsprachige Namen, abgeschriebene Aufgaben

class AnswerModel(RecordingModel):
    def __init__(self, answer):
        super().__init__()
        self.answer = answer

    def complete(self, system, user, max_tokens, temperature, grammar, progress):
        self.calls.append(user)
        return self.answer


PL = [Segment(0, 0.0, 4.0, "Dzień dobry, Pani Nowak, krótko o grafiku dyżurów na grudzień."),
      Segment(1, 4.5, 8.0, "Oczywiście, w drugim tygodniu brakuje mi jeszcze dwóch nocnych dyżurów."),
      Segment(0, 8.5, 12.0, "Czy może Pani dokończyć grafik i wywiesić go do środy?"),
      Segment(1, 12.5, 15.0, "Tak, do środy będzie wywieszony.")]
TR1 = [Segment(0, 0.0, 24.0, "Günaydın Yılmaz Bey, Aralık ayının nöbet planına kısaca bakalım. O nöbetleri ben alırım. "
                             "Planı tamamlayıp Çarşamba'ya kadar panoya asabilir misiniz? Evet, Çarşamba'ya kadar asarım.")]


def test_foreign_address_names():
    from pkpc import fremdnamen as fn
    assert fn.speaker_names(PL) == {1: "Pani Nowak"}
    assert fn.addressed_all(TR1) == ["Yılmaz Bey"]
    assert fn.addressed("Thank you, Mrs Brown.") == ["Mrs Brown"]
    assert fn.addressed("Czy może pani dokończyć grafik?") == []
    assert fn.surname("Yılmaz Bey") == "Yılmaz"
    assert fn.owner("Person 2", "Plan aushängen", TR1, {}) == "Yılmaz Bey"
    assert fn.owner("Person 1", "Nachtdienste übernehmen", TR1, {}) == "Person 1"
    assert fn.owner("offen", "Yılmaz hängt den Plan aus", TR1, {}) == "Yılmaz Bey"
    assert fn.owner("Person 1", "Planı tamamlayıp Çarşamba'ya kadar panoya as", TR1, {}, 0) == "Yılmaz Bey"
    assert fn.owner("Person 1", "O nöbetleri ben alırım", TR1, {}, 0) == "Person 1"


def test_polish_owner_from_address():
    model = AnswerModel('{"zusammenfassung":"","themen":[],"beschluesse":[],"offene_punkte":[],"aufgaben":[{"aufgabe":'
                        '"Grafik fertigstellen und aushängen [2]","verantwortlich":"Person 2","frist":"Mittwoch"}],'
                        '"erledigte_aufgaben":[],"sensible_daten":[]}')
    res = g.ProtocolGenerator(model, language="de", spoken="pl").generate(
        "Dienstplan", 1795392000000, PL, [Speaker(0, "Person 1"), Speaker(1, "Person 2")], True)
    assert "Pani Nowak: Oczywiście" in model.calls[0]
    assert [t.owner for t in res.tasks] == ["Pani Nowak"]


def test_copied_open_tasks_of_other_meeting_are_dropped():
    copied = ('{"zusammenfassung":"Nöbetplanung.","themen":[{"titel":"Nöbetplanung","punkte":["Plan. [0]"]}],'
              '"beschluesse":[],"offene_punkte":[],"aufgaben":['
              '{"aufgabe":"Erledigen der Grafik und Aushängen am Freitagnachmittag [0]","verantwortlich":"Person 2","frist":"Freitag"},'
              '{"aufgabe":"Organisieren des Späthandlings am 8. Grudnia","verantwortlich":"Person 2","frist":"offen"}],'
              '"erledigte_aufgaben":[],"sensible_daten":[]}')
    opens = [g.OpenTask("A1", "t1", "pl", "Erledigen der Grafik und Aushängen am Freitagnachmittag", "Person 2"),
             g.OpenTask("A2", "t2", "pl", "Organisieren des Späthandlings am 8. Grudnia", "Person 2")]
    model = AnswerModel(copied)
    res = g.ProtocolGenerator(model, language="de", spoken="tr").generate(
        "Nöbet", 1795392000000, TR1, [Speaker(0, "Person 1")], True, open_tasks=opens)
    assert res.tasks == []
    assert "Im Gespräch angeredet: Yılmaz Bey" in model.calls[0]
    # deutsche Folgesitzung: dieselbe Aufgabe mit Beleg im Gespräch bleibt
    de = [Segment(0, 0, 5, "Frau Kurz, erledigen Sie bitte die Grafik und das Aushängen bis Freitagnachmittag?")]
    kept = g.TaskItem("Erledigen der Grafik und Aushängen am Freitagnachmittag", ref=0)
    assert not g.is_copied_open_task(kept, opens, de)
    assert g.is_copied_open_task(kept, opens, TR1)


def test_open_task_candidates_only_same_language():
    assert not core._same_language("pl", "tr")
    assert core._same_language("auto", "de") and core._same_language("", "de") and core._same_language("pt-BR", "pt")
