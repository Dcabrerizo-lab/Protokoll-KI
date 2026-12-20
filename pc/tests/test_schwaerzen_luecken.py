"""Schwärzen: Lücken, die der Mutationstest aller 229 Mutanten von ``redact.py`` am 20.12.2026 gezeigt hat
(vorher 72 % erkannt). Jeder Test hält eine Regel fest, die vorher kein Test bemerkt hätte: Grenzwerte bei
Namen, Anreden, abgewählte Fundstellen, Kurz- und Langformen von Personen, Sprechernamen, Vorschlagsliste."""
from __future__ import annotations

import pytest

from pkpc import redact as R
from pkpc.model import Meeting, Speaker


def plan(terms, participants=()):
    return R.RedactionPlan.build(list(terms), list(participants))


# ------------------------------------------------------------------ feste Muster, abgewählte Fundstellen

def test_abgewaehltes_geburtsdatum_bleibt_stehen():
    text = "Herr Ott, geb. 12.03.1961, wohnt allein."
    assert R.apply_patterns(text, None, frozenset()) == "Herr Ott, geb. [Geburtsdatum], wohnt allein."
    found = []
    assert R.apply_patterns(text, lambda o, r: found.append(o), frozenset({"12.03.1961"})) == text
    assert found == []       # abgewählt: nicht einmal in der Vorschau


def test_abgewaehlte_fundstelle_mit_sink_wird_nicht_gemeldet():
    found = []
    out = R.apply_patterns("Mail an info@heim.de oder ott@web.de", lambda o, r: found.append((o, r)),
                           frozenset({"info@heim.de"}))
    assert out == "Mail an info@heim.de oder [E-Mail]"
    assert found == [("ott@web.de", "[E-Mail]")]


# ------------------------------------------------------------------ Kennbuchstaben

@pytest.mark.parametrize("i,label", [(0, "A"), (1, "B"), (25, "Z"), (26, "AA"), (27, "AB"), (51, "AZ"), (52, "BA"),
                                     (701, "ZZ"), (702, "AAA")])
def test_kennbuchstaben(i, label):
    assert R.letters(i) == label


# ------------------------------------------------------------------ Wann ist ein Begriff eine Person?

@pytest.mark.parametrize("core,person", [
    ("Meier", True),
    ("Anna Meier", True),
    ("Anna Maria von Meier", True),             # Partikel in der Mitte erlaubt
    ("Anna Maria Lisa von Meier", False),       # mehr als 4 Wörter
    ("von Meier", False),                       # Partikel am Anfang: klein geschrieben
    ("Anna von", False),                        # Partikel am Ende
    ("Meier 2", False),                         # Ziffer
    ("", False),
    ("Caritas", False),                         # Einrichtung
    ("Lindenstraße", False),                    # Endung Straße (lang genug)
    ("Station", False),                         # gleich Endung mit ≥ 5 Buchstaben
    ("Amt", True),                              # gleich Endung, aber kürzer als 5: Name möglich
    ("Kamt", True),                             # Endung „amt“, aber Wort nur 1 Buchstabe länger
    ("Ruamt", True),                            # 2 Buchstaben länger: noch Name
    ("Bauamt", False),                          # 3 Buchstaben länger: Einrichtung
    ("AWO", False),                             # Abkürzung in Großbuchstaben
    ("OK", False),
    ("O", True),                                # ein einzelner Großbuchstabe ist keine Abkürzung
    ("Dr. Meier", True),                        # Punkt erlaubt
    ("Meier/Schulz", False),                    # fremdes Zeichen
    ("Jean-Luc O’Neil", True),
])
def test_looks_like_person(core, person):
    assert R.looks_like_person(core) is person


@pytest.mark.parametrize("w,ok", [("Ott", True), ("Ot", False), ("ott", False), ("Herr", False), ("Von", False),
                                  ("Dr.", False), ("Meier-Ott", True), ("Me1er", False)])
def test_namenswort(w, ok):
    assert R._is_name_word(w) is ok


# ------------------------------------------------------------------ Plan: Begriffe, Anreden, Kurzformen

def test_punkt_am_ende_nur_bei_langem_letztem_wort_entfernt():
    p = plan(["Frau Dr. Meierhofer."])
    assert p.apply("Frau Dr. Meierhofer kommt.") == "Person A kommt."
    # Kurzes letztes Wort mit Punkt (Abkürzung) bleibt Teil des Begriffs
    p2 = plan(["Zimmer 12."])
    assert p2.apply("im Zimmer 12. Stock") == "im [geschwärzt] Stock"
    assert p2.apply("im Zimmer 12 Stock") == "im Zimmer 12 Stock"


def test_zu_kurze_und_doppelte_begriffe():
    p = plan(["A", "  Meier ", "meier", "Schulz"])
    assert p.apply("A, Meier und Schulz") == "A, Person A und Person B"   # „meier“ doppelt: kein neuer Buchstabe


def test_zu_kurzer_name_nach_anrede():
    # Nach dem Abziehen der Anrede bliebe nur ein Buchstabe: der ganze Begriff gilt (Person), „X“ allein nicht
    p = plan(["Frau X"])
    assert p.apply("Frau X kommt, X nicht") == "Person A kommt, X nicht"


def test_mit_anrede_immer_person_ohne_anrede_nur_wenn_namensartig():
    p = plan(["Herr Bauamt", "Bauamt Nord"])
    out = p.apply("Herr Bauamt und das Bauamt Nord")
    assert out == "Person A und das [geschwärzt]"


def test_genitiv_s_bei_personen_und_anrede_beim_begriff():
    p = plan(["Frau Ott", "Lindenhof gGmbH"])
    assert p.apply("Frau Otts Zimmer") == "Person As Zimmer"
    assert p.apply("im Lindenhof gGmbH") == "im [geschwärzt]"
    assert p.apply("die Lindenhof gGmbHs Leitung") == "die [geschwärzt] Leitung"


def test_vor_und_nachname_einzeln_derselben_person_zugeordnet():
    p = plan(["Anna Meier", "Bernd Ott"])
    assert p.apply("Anna kam, dann Meier, dann Bernd und Ott.") == "Person A kam, dann Person A, dann Person B und Person B."


def test_gleicher_vorname_zweier_personen_wird_neutral_geschwaerzt():
    p = plan(["Anna Meier", "Anna Ott"])
    out = p.apply("Anna sagte, Meier und Ott stimmen zu.")
    assert out == "[geschwärzt] sagte, Person A und Person B stimmen zu."


def test_einzelner_nachname_gehoert_zur_vollen_person():
    # „Meier“ allein und „Anna Meier“: dieselbe Person, ein Buchstabe
    p = plan(["Meier", "Anna Meier"])
    assert p.apply("Meier und Anna Meier") == "Person A und Person A"
    # zwei volle Namen mit „Meier“: „Meier“ allein ist nicht eindeutig → eigene Person
    p2 = plan(["Meier", "Anna Meier", "Karl Meier"])
    assert p2.apply("Meier") == "Person A"
    assert p2.apply("Anna Meier, Karl Meier") == "Person B, Person C"


def test_teilnehmernamen_schuetzen_gleiche_vornamen():
    # Teilnehmerin „Anna Schulz“ steht nicht in den Begriffen: ihr Vorname darf nicht aus „Anna Meier“
    # abgeleitet geschwärzt werden
    p = plan(["Anna Meier"], participants=["Anna Schulz"])
    assert p.apply("Anna sagt, Meier kommt.") == "Anna sagt, Person A kommt."
    # Teilnehmer, der einen Begriff enthält, bekommt dessen Platzhalter auch in der Langform
    p2 = plan(["Ott"], participants=["Bernd  Ott"])
    assert p2.apply("Bernd Ott kommt") == "Person A kommt"


def test_abgewaehlter_name_bleibt_stehen_in_text_und_sprechername():
    p = plan(["Anna Meier"])
    p.keep = frozenset({"anna meier"})
    assert p.apply("Anna Meier kommt") == "Anna Meier kommt"
    assert p.speaker_name("Anna Meier") == "Anna Meier"


def test_sprechername():
    found = []
    p = plan(["Anna Meier"])
    assert p.speaker_name(" Anna Meier ", lambda o, r: found.append((o, r))) == "Person A"
    assert found == [("Anna Meier", "Person A")]
    assert p.speaker_name("Person 2") == "Person 2"
    assert plan([]).speaker_name("Anna Meier") == "Anna Meier"
    p.keep = frozenset({"meier"})
    assert p.speaker_name("Herr Meier") == "Herr Meier"


def test_leerer_text_und_leerer_plan():
    p = plan(["Meier"])
    assert p.apply("") == "" and p.apply("   ") == "   "
    assert plan([]).apply("Meier, 0171 2345678") == "Meier, [Telefon]"


def test_eigene_platzhalter_je_person():
    p = R.RedactionPlan.build(["Anna Meier", "Ott"], [], labeler=lambda k: "Klient " + k.split(" ")[-1][0].upper())
    assert p.apply("Anna Meier und Ott") == "Klient M und Klient O"


def test_weiss_und_weiss_mit_ss_treffen_denselben_platzhalter():
    p = plan(["Frau Weiß", "Ott"])
    assert p.apply("Weiss, WEISS, Ott") == "Person A, Person A, Person B"


# ------------------------------------------------------------------ Vorschlagsliste

def test_vorschlaege_ohne_allgemeine_namen_und_doppelte():
    m = Meeting(id="x", title="t", created_at=0)
    m = m.copy(sensitive_terms=["Ott", "  ", "X"], speakers=[Speaker(0, "Person 1"), Speaker(1, "Anna Meier"),
                                                          Speaker(2, "ott"), Speaker(3, "Sprecherin 2"),
                                                          Speaker(4, "Ich")],
               chair="Anna Meier", minute_taker="Bernd Ott")
    out = R.suggested_terms(m)
    assert out == [{"term": "Ott", "source": "Erkannt"}, {"term": "Anna Meier", "source": "Teilnehmende"},
                   {"term": "Bernd Ott", "source": "Teilnehmende"}]


# ------------------------------------------------------------------ Grenzwerte (zweiter Mutationslauf)

def test_grenzwerte_einrichtungswoerter_und_kurze_begriffe():
    assert R.looks_like_person("Kasse") is False           # Endung mit genau 5 Buchstaben = Einrichtung
    assert plan(["Xy"]).apply("Xy kommt") == "Person A kommt"   # 2 Zeichen sind ein gültiger Begriff
    p = plan(["Zimmer 1234."])                             # letztes Wort mit Punkt nur 5 Zeichen: Punkt bleibt
    assert p.apply("Zimmer 1234 ist frei") == "Zimmer 1234 ist frei"
    p2 = plan(["Herr Abcde."])                             # 6 Zeichen: Satzpunkt wird entfernt
    assert p2.apply("Herr Abcde kommt") == "Person A kommt"


def test_kurzer_name_nach_anrede_wird_einzeln_geschwaerzt():
    assert plan(["Frau Ab"]).apply("Ab kommt") == "Person A kommt"


def test_teilnehmer_langform_ohne_beachtung_der_schreibweise():
    p = plan(["Ott"], participants=["Bernd Ott"])
    assert p.apply("bernd ott kommt") == "Person A kommt"


def test_abgeleiteter_nachname_mit_anrede_und_genitiv():
    p = plan(["Anna Meier"])
    assert p.apply("Frau Meiers Akte") == "Person As Akte"
    assert p.apply("ein meier ist") == "ein meier ist"     # abgeleitet: nur mit großem Anfangsbuchstaben


def test_vorschlag_mit_zwei_zeichen():
    m = Meeting(id="x", title="t", created_at=0).copy(chair="Xy", minute_taker="Z")
    assert R.suggested_terms(m) == [{"term": "Xy", "source": "Teilnehmende"}]
