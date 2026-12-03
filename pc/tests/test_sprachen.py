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
