"""Nachprüfung (Hausserver): fehlende Aufgaben mit Beleg ergänzen, nichts doppeln, nichts ohne Beleg."""
from __future__ import annotations

import json

from pkpc import generator as g
from pkpc.model import Segment, Speaker, Summary, TaskItem


class Fake:
    context_size = 32768

    def __init__(self, answer):
        self.answer = answer
        self.prompts = []

    def count_tokens(self, text):
        return len(text) // 4

    def complete(self, system, user, max_tokens, temperature, grammar=None, progress=None):
        self.prompts.append(user)
        return json.dumps({"aufgaben": self.answer})


SEGS = [Segment(0, 0, 5, "Frau Sommer, wie ist der Stand bei der Weihnachtsfeier?"),
        Segment(1, 5, 9, "Es fehlt noch jemand, der eine kurze Rede hält."),
        Segment(0, 9, 12, "Die Rede übernehme ich."),
        Segment(1, 12, 15, "Ich schicke die Einladung bis Freitag.")]
SPK = [Speaker(0, "Herr Richter"), Speaker(1, "Frau Sommer")]


def test_ergaenzt_nur_belegte_neue_aufgaben():
    res = g.Result(Summary(overview="x"), [TaskItem("Einladung verschicken", "Frau Sommer", "Freitag", ref=3)])
    fake = Fake([{"aufgabe": "Rede auf der Weihnachtsfeier halten [2]", "verantwortlich": "Herr Richter", "frist": "offen"},
                 {"aufgabe": "Einladung verschicken [3]", "verantwortlich": "Frau Sommer", "frist": "Freitag"},
                 {"aufgabe": "Budget beim Träger beantragen [1]", "verantwortlich": "offen", "frist": "offen"},
                 {"aufgabe": "Ohne Beleg erledigen", "verantwortlich": "offen", "frist": "offen"}])
    out = g.nachpruefen(g.ProtocolGenerator(fake), "Leitungsrunde", SEGS, SPK, res, 1765100000000)
    assert [t.text for t in out.tasks] == ["Einladung verschicken", "Rede auf der Weihnachtsfeier halten"]
    assert out.tasks[1].owner == "Herr Richter"
    assert "Die Rede übernehme ich" in fake.prompts[0] and "Einladung verschicken (Frau Sommer" in fake.prompts[0]


def test_zu_lang_oder_fehler_unveraendert():
    res = g.Result(Summary(), [])
    fake = Fake([])
    fake.context_size = 50
    assert g.nachpruefen(g.ProtocolGenerator(fake), "T", SEGS, SPK, res, 0) is res
