"""Zweiter Korrekturschritt des Branchen-Wortschatzes (wie FachkorrekturTest.kt)."""
import json
from pathlib import Path

import pytest

from pkpc import branchen
from pkpc import vocabulary as v

ROOT = Path(__file__).resolve().parents[2]
FAELLE = json.loads((ROOT / "app/src/test/resources/fachkorrektur_faelle.json").read_text("utf-8"))


def dom(b):
    return branchen.terms(b, list(branchen.UNTERBEREICHE))


ALLE = v.clean_terms([t for b in branchen.BRANCHEN for t in dom(b)])


def fix(text, b):
    return v.correct(text, [], dom(b))


def test_buchstabierte_und_verhoerte_abkuerzungen():
    assert fix("nach dem be te ha ge läuft", "SOZIAL") == "nach dem BTHG läuft"
    assert fix("die WFBN hat zugesagt", "SOZIAL") == "die WfbM hat zugesagt"
    assert fix("Laut BTRVG hat", "MITBESTIMMUNG") == "Laut BetrVG hat"
    assert fix("nach TfÖD zustimmen", "VERWALTUNG") == "nach TVöD zustimmen"
    assert fix("das BTH gilt", "SOZIAL") == "das BTHG gilt"
    # "SGB" allein passt zu vielen Büchern: bleibt
    assert fix("nach SGB 11 und SGB 2-Leistungen", "SOZIAL") == "nach SGB XI und SGB II-Leistungen"


def test_verhoerte_zerlegte_und_abgeschnittene_fachwoerter():
    assert fix("macht die Blutentnah und", "MEDIZIN") == "macht die Blutentnahme und"
    assert fix("Ein Zugebinn Ausgleich und", "RECHT") == "Ein Zugewinnausgleich und"
    assert fix("über den TI-Connector verschickt", "MEDIZIN") == "über den TI-Konnektor verschickt"
    assert fix("brauchen eine Folge für Ordnung vom", "PFLEGE") == "brauchen eine Folgeverordnung vom"
    assert fix("liegt beim Kostenträge.", "SOZIAL") == "liegt beim Kostenträger."
    assert fix("bei der Fliegekasse.", "PFLEGE") == "bei der Pflegekasse."
    assert fix("die Jugend und auszubildenden Vertretung wird", "MITBESTIMMUNG") == \
        "die Jugend- und Auszubildendenvertretung wird"
    assert fix("Das Demenscaffee und", "SOZIAL") == "Das Demenzcafé und"


@pytest.mark.parametrize("text,b", [
    ("Die Mitarbeit der Vertretung ist wichtig.", "MITBESTIMMUNG"),
    ("Die gesamte Mitarbeitervertretung war da.", "MITBESTIMMUNG"),
    ("Der medizinische Dienst kommt, die medizinische Fachangestellte auch.", "PFLEGE"),
    ("Bei der eingeschränkten Mitbestimmung gilt das.", "MITBESTIMMUNG"),
    ("Die Kassenärztliche Vereinigung hat die Abrechnung zurückgeschickt.", "MEDIZIN"),
    ("Die Prüfung der Unterlagen dauert, die Werkstatt ruft an.", "VERWALTUNG"),
    ("Die Bürgermeister tagen, die Klassenfahrt ist beschlossen.", "VEREIN"),
    ("Die Kostenträgern schreiben wir, die Rücklage reicht.", "SOZIAL"),
])
def test_richtige_woerter_bleiben(text, b):
    assert fix(text, b) == text


# Normale Sätze (Fehlkorrekturen aus dem Europarl-Test), mit dem Wortschatz aller Branchen
@pytest.mark.parametrize("text", [
    "Das hat man dann gesagt.",
    "Das Personal hat zugestimmt.",
    "Die EU-Haushaltsmittel reichen.",
    "Erste Gespräche laufen.",
    "Wir tragen die volle Verantwortung.",
    "Die Paritätische Versammlung tagt.",
    "Ein sozialgerechtes Handeln ist nötig.",
    "Das passt zu den sozialen Gegebenheiten.",
    "Wir helfen mit Aufenthaltserlaubnissen.",
    "Die GATT-Verhandlungen laufen.",
])
def test_normale_saetze_bleiben(text):
    assert v.correct(text, [], ALLE) == text


def test_eigene_begriffe_bleiben():
    assert v.correct("Herr Markomar kommt.", ["Markomar"], dom("MEDIZIN")) == "Herr Markomar kommt."


def test_paritaetsfaelle():
    """Dieselben Fälle prüft FachkorrekturTest.kt in der App (erzeugt mit scripts/bench/fach_faelle.py)."""
    assert len(FAELLE) > 200
    bad = [c for c in FAELLE
           if v.correct(c["text"], [], ALLE if c["branche"] == "ALLE" else dom(c["branche"])) != c["erwartet"]]
    assert not bad, bad[:5]


def test_schreibvarianten_gleichen_klangs():
    """th/t, ph/f, chs/x, y/i: über die Editierdistanz hinaus, aber nur bei gleichem Klang."""
    d = dom("PFLEGE")
    assert v.correct("und die Tromboseprofylachse und", [], d) == "und die Thromboseprophylaxe und"
    assert v.correct("Die Tromboseprofilachse wird gemacht.", [], d) == "Die Thromboseprophylaxe wird gemacht."
    assert v.correct("Wir gehen morgen in die Stadt.", [], d) == "Wir gehen morgen in die Stadt."
