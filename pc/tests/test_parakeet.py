"""Port von TokenAlignTest.kt und shortenEvenly-Test (Parakeet-Spracherkennung wie in der App)."""
from pkpc.generator import shorten_evenly
from pkpc.transcribe import (Turn, Word, fill_gap, silent_gaps, speaker_at, speech_seconds, tokens_to_words, windows,
                             words_to_segments)

TOKENS = [" G", "uten", " Mor", "gen", ".", " Ja", ",", " gern", "e", "."]
TS = [0.1, 0.2, 0.4, 0.5, 0.6, 3.0, 3.1, 3.3, 3.4, 3.5]


def test_tokens_become_words_with_offset():
    w = tokens_to_words(TOKENS, TS, None, 10.0)
    assert [x.text for x in w] == ["Guten", "Morgen.", "Ja,", "gerne."]
    assert abs(w[0].start - 10.1) < 1e-3 and abs(w[2].start - 13.0) < 1e-3


def test_words_grouped_by_speaker_and_renumbered():
    w = tokens_to_words(TOKENS, TS, None, 0.0)
    s = words_to_segments(w, [Turn(0, 1, 5), Turn(2.8, 4, 2)])
    assert [(x.speaker_id, x.text) for x in s] == [(0, "Guten Morgen."), (1, "Ja, gerne.")]


def test_words_between_turns_go_to_nearest_speaker():
    turns = [Turn(0, 1, 0), Turn(5, 6, 1)]
    assert speaker_at(1.5, turns) == 0 and speaker_at(4.2, turns) == 1 and speaker_at(3, []) == 0


def test_single_stray_word_is_merged():
    w = [Word("Wir", 0, 0.3), Word("teilen", 0.3, 0.6), Word("die", 0.6, 0.8), Word("Tour.", 0.8, 1.2)]
    s = words_to_segments(w, [Turn(0, 0.6, 0), Turn(0.6, 0.8, 1), Turn(0.8, 2, 0)])
    assert [x.text for x in s] == ["Wir teilen die Tour."]


def test_windows_cut_at_quiet_points():
    assert windows(60, lambda a, b: a + 2) == [(0, 17), (17, 34), (34, 51), (51, 60)]
    assert windows(10, lambda a, b: a) == [(0, 10)]


def test_shorten_evenly_keeps_every_part():
    text = "\n\n".join(f"Notizen zu Teil {n}:\n" + "\n".join(f"- Punkt {i} aus Teil {n}" for i in range(1, 21))
                       for n in range(1, 4))
    short = shorten_evenly(text, 0.5)
    assert len(short) < len(text) * 0.6
    assert all(f"Notizen zu Teil {n}:" in short for n in range(1, 4))


def test_silent_gaps_filled_without_duplicates_like_app():
    import numpy as np

    def w(t, a):
        return Word(t, a, a + 0.3)
    words = [w("Meine", 0.2), w("Einschätzung.", 0.6), w("Bis", 3.0), w("zum", 3.4)]
    gaps = silent_gaps(words, 0.0, 5.0)
    assert [(round(a, 3), round(b, 3)) for a, b in gaps] == [(0.9, 3.0), (3.7, 5.0)]
    assert silent_gaps(words[:2], 0.0, 1.5) == []
    heard = [w("Einschätzung", 0.62), w("Frau", 1.2), w("Schmidt", 1.6), w("beantragt", 2.1),
             w("bis", 2.6), w("zum", 2.75), w("Pflegekasse", 3.3)]
    filled = fill_gap(words, (0.9, 3.0), heard)
    assert [x.text for x in filled] == ["Meine", "Einschätzung.", "Frau", "Schmidt", "beantragt", "Bis", "zum"]
    a = np.zeros(32000, dtype=np.float32)
    a[8000:24000:2], a[8001:24000:2] = 0.05, -0.05
    assert abs(speech_seconds(a, 0, len(a)) - 1.0) < 0.03
    assert speech_seconds(a, 0, 8000) == 0.0

