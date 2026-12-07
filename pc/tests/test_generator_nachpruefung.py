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


def test_gleiches_hauptwort_und_unsinnige_frist():
    segs = [Segment(0, 0, 5, "Herr Vogt, erstellen Sie bitte bis Ende Januar einen Schulungsplan mit allen Terminen."),
            Segment(1, 5, 9, "Den Schulungsplan mache ich. Die Weihnachtsfeier organisiere ich auch, das rechnet sich.")]
    res = g.Result(Summary(overview="x"), [TaskItem("Schulungsplan mit Datenschutzschulung erstellen", "Herr Vogt", "Ende Januar", ref=0)])
    fake = Fake([{"aufgabe": "Schulungsplan mit Terminen erstellen [0]", "verantwortlich": "Herr Vogt", "frist": "Ende Januar"},
                 {"aufgabe": "Weihnachtsfeier organisieren [1]", "verantwortlich": "Herr Vogt", "frist": "knapp vier Jahre"}])
    out = g.nachpruefen(g.ProtocolGenerator(fake), "Runde", segs, [Speaker(0, "Herr Richter"), Speaker(1, "Herr Vogt")],
                        res, 1765100000000)
    assert [t.text for t in out.tasks] == ["Schulungsplan mit Datenschutzschulung erstellen", "Weihnachtsfeier organisieren"]
    assert out.tasks[1].due == "offen"


def test_dedupe_gleiche_person_und_frist():
    a = TaskItem("Zwei Angebote für gebrauchten Sitzer demnächst übermitteln", "Herr Brandt", "Di., 08.12.2026")
    b = TaskItem("die beiden Angebote für einen gebrauchten Sitzer übermitteln", "Herr Brandt", "Di., 08.12.2026")
    c = TaskItem("die beiden Angebote für einen gebrauchten Sitzer übermitteln", "Frau Albers", "Di., 08.12.2026")
    assert len(g.dedupe([a, b])) == 1 and len(g.dedupe([a, c])) == 2
    assert g.split_ref("Wird beschlossen. [3].", 10) == ("Wird beschlossen.", 3)


def test_beschluss_der_nur_aufgabe_wiederholt():
    s = Summary("x", [], ["Der Bus wird nicht repariert.",
                         "Herr Brandt sendet die beiden Angebote bis morgen an Frau Albers.",
                         "Herr Brandt wird Kassenwart – Abstimmung: 5 Ja, angenommen."], [], [1, 2, 3], [])
    t = [TaskItem("Zwei Angebote übermitteln", "Herr Brandt", "x"), TaskItem("Kassenwart-Übergabe", "Herr Brandt", "y")]
    r = g.ohne_aufgaben_beschluesse(s, t)
    assert r.decisions == ["Der Bus wird nicht repariert.", "Herr Brandt wird Kassenwart – Abstimmung: 5 Ja, angenommen."]
    assert r.decision_refs == [1, 3]


def test_ich_in_aufzaehlung_ist_sprechende_person():
    segs = [Segment(0, 0, 1, "Frau Fuchs und ich arbeiten das ein.")]
    assert g.resolve_owner("Frau Fuchs, ich", 0, segs, lambda i: "Herr Engel") == "Frau Fuchs, Herr Engel"
    assert g.ich_ersetzen("Frau Fuchs und mir", -1, segs, lambda i: "x") == "Frau Fuchs"


def test_dedupe_gleicher_beleg():
    a = g.TaskItem("Temperatur messen um 16 Uhr", owner="Person 2", due="um 16 Uhr", ref=3)
    b = g.TaskItem("Temperatur messen bei Erhöhung über 38,5 Grad", owner="Person 2", due="offen", ref=3)
    assert g.dedupe([b, a]) == [a] and g.dedupe([a, b]) == [a]
    # andere Person im Text oder anderer Beleg: bleiben getrennt
    c = g.TaskItem("Bericht für Herrn Hoffmann schreiben", owner="Frau Lenz", ref=4)
    d = g.TaskItem("Bericht für Herrn Schneider schreiben", owner="Frau Lenz", ref=4)
    assert len(g.dedupe([c, d])) == 2
    assert len(g.dedupe([a, g.TaskItem(b.text, owner="Person 2", ref=5)])) == 2


def test_dedupe_drei_kernwoerter():
    a = g.TaskItem("Herr Barand klärt mit dem Springerpool die verbleibenden zwei Nachtbereitschaften ab.",
                   owner="Herr Barand", due="Mi., 09.12.2026", ref=5)
    b = g.TaskItem("Zwei Nachtbereitschaften im Januar mit dem Springerpool klären", owner="Herr Barand",
                   due="Mi., 09.12.2026", ref=9)
    assert g.dedupe([a, b]) == [a]
    c = g.TaskItem("Hilfeplan für Lukas schreiben", owner="Frau Zelig", due="Do., 07.01.2027", ref=2)
    d = g.TaskItem("Bericht für Lukas schreiben", owner="Frau Zelig", due="Do., 07.01.2027", ref=3)
    assert len(g.dedupe([c, d])) == 2
