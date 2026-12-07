from pkpc.generator import client_owners
from pkpc.model import Segment, TaskItem


def _segs():
    return [Segment(0, 0, 1, "Frau Wagner ist gestürzt. Heute Abend die Vitalzeichen kontrollieren."),
            Segment(1, 1, 2, "Mache ich. Sonst noch etwas?"),
            Segment(0, 2, 3, "Herr Schuster bekommt morgen Besuch.")]


def _name(i):
    return {0: "Frau Peters", 1: "Herr Quast"}[i]


def test_klientin_als_verantwortliche_wird_zusagende_stimme():
    t = [TaskItem("Vitalzeichen von Frau Wagner kontrollieren", owner="Frau Wagner", ref=0)]
    out = client_owners(t, ["Frau Wagner", "Herr Schuster"], _segs(), _name, ["Frau Peters", "Herr Quast"])
    assert out[0].owner == "Herr Quast"


def test_ohne_zusage_offen_und_team_bleibt():
    t = [TaskItem("Besuch bei Herrn Schuster vorbereiten", owner="Herr Schuster", ref=2),
         TaskItem("Messen", owner="Herr Quast", ref=0)]
    out = client_owners(t, ["Herr Schuster"], _segs(), _name, [])
    assert out[0].owner == "offen" and out[1].owner == "Herr Quast"


def test_angesprochene_person_ist_kein_klient():
    segs = [Segment(0, 0, 1, "Frau Sommer, schreiben Sie bitte die Rundmail."), Segment(1, 1, 2, "Gut.")]
    t = [TaskItem("Rundmail schreiben", owner="Frau Sommer", ref=0)]
    out = client_owners(t, ["Frau Sommer"], segs, lambda i: f"Person {i + 1}", [])
    assert out[0].owner == "Frau Sommer"
