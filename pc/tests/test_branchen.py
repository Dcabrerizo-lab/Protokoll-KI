"""Branchen-Wortschatz: Korrektur, Schutz vor Fehlkorrekturen, Prompt-Auswahl (wie VocabularyTest.kt)."""
from pkpc import branchen as b
from pkpc import vocabulary as v

SOZIAL = b.terms("SOZIAL", list(b.UNTERBEREICHE))
ALLE = v.clean_terms([t for x in b.BRANCHEN for t in b.terms(x, list(b.UNTERBEREICHE))])


def dom(text, domain=ALLE, own=()):
    return v.correct(text, list(own), domain)


def test_branchenbegriffe_wie_von_der_spracherkennung_verhoert():
    assert dom("der Hilfsplan liegt beim Kostenträger.", SOZIAL) == "der Hilfeplan liegt beim Kostenträger."
    assert dom("braucht der Dienstleber die Zustimmung") == "braucht der Dienstgeber die Zustimmung"
    assert dom("Die AVR Diakonie und die Mavo regeln das") == "Die AVR Diakonie und die MAVO regeln das"
    assert dom("die WFBM hat zugesagt, nach VWVFG") == "die WfbM hat zugesagt, nach VwVfG"
    assert dom("wegen Tindeswohlgefährdung") == "wegen Kindeswohlgefährdung"
    assert dom("eine Wechseltruckmatraxe") == "eine Wechseldruckmatratze"
    assert dom("die Klagewiderung") == "die Klageerwiderung"
    assert dom("laut Bradenskalar") == "laut Braden-Skala"


def test_getrennte_komposita():
    assert dom("Die Pflege Kasse zahlt.") == "Die Pflegekasse zahlt."
    assert dom("das hilfplang sprech ist am Montag") == "das Hilfeplangespräch ist am Montag"
    assert v.correct("Das Ordnungs Amt kommt.", ["Ordnungsamt"]) == "Das Ordnungsamt kommt."
    ok = "Wir müssen die Hilfe planen, haben mehr Arbeit und fahren auf Sicht. Die gesamte Mitarbeitervertretung war da."
    assert dom(ok) == ok
    assert dom("die Mitarbeit der Vertretung") == "die Mitarbeit der Vertretung"


def test_sgb_roemisch():
    assert dom("nach SGB 11 und SGB acht, SGB 2-Leistungen") == "nach SGB XI und SGB VIII, SGB II-Leistungen"
    assert dom("Sozialgesetzbuch zwölf") == "Sozialgesetzbuch XII"
    assert dom("SGB 15 bleibt") == "SGB 15 bleibt"
    assert v.correct("SGB 11", ["Schmitt"]) == "SGB 11"


def test_keine_fehlkorrekturen():
    for t in [
        "Die Sitzung beginnt um neun, die Prüfung der Unterlagen dauert länger.",
        "Er hat sich eine Verletzung am Knie zugezogen, die Vernetzung im Stadtteil klappt gut.",
        "Die Medikation wurde angepasst, Meditation hilft ihr beim Einschlafen.",
        "In der Natur fühlt er sich wohl, der Besitzer des Hauses ist informiert.",
        "Die Mandanten haben angerufen, die Vorsitzenden der Ausschüsse auch.",
        "Die Hilfepläne liegen vor, die Pflegekassen zahlen, die Pflegegrade wurden erhöht.",
        "Im betreuten Wohnen ziehen zwei ein, die Gutachten des Medizinischen Dienstes fehlen.",
        "Das Absturzprotokoll liegt vor, die Fortsetzung folgt, die Satzung bleibt.",
        "Einstimmig angenommen. Gemeinnützig ist der Verein seit Jahren.",
    ]:
        assert dom(t) == t


def test_eigene_begriffe_vorrang():
    assert dom("Frau Satzinger kommt.", own=["Satzinger"]) == "Frau Satzinger kommt."
    assert dom("Die hilfe-plan-akte", own=["Hilfe-Plan-Akte"]) == "Die Hilfe-Plan-Akte"


def test_bestehendes_verhalten_eigenes_woerterbuch():
    # wie VocabularyTest.kt (unverändert)
    assert v.correct("Frau Schmidt übernimmt das.", ["Schmitt"]) == "Frau Schmitt übernimmt das."
    assert v.correct("Herr Maier ruft an.", ["Meyer"]) == "Herr Meyer ruft an."
    assert v.correct("Der Antrag nach sgb xi läuft.", ["SGB XI"]) == "Der Antrag nach SGB XI läuft."
    assert v.correct("Das Haus Sonnenschain meldet sich.", ["Haus Sonnenschein"]) == "Das Haus Sonnenschein meldet sich."
    assert v.correct("Schmidts Antrag, Schmidt!", ["Schmitt"]) == "Schmitts Antrag, Schmitt!"
    t = "Wir machen das morgen, danke für den Termin und die Woche."
    assert v.correct(t, ["Marchen", "Mogen", "Termine", "Wache"]) == t
    # zwei ähnliche eigene Begriffe: ein vorhandener bleibt stehen
    assert v.correct("Herr Meyer und Herr Maier", ["Maier", "Meyer"]) == "Herr Meyer und Herr Maier"


def test_prompt_auswahl():
    text = "Der Hilfeplan ist fertig. Die Pflegekassen zahlen nach SGB XI, die Medizinischen Dienste prüfen."
    p = v.for_prompt(text, ["Kowalczyk", "Haus Sonnenschein"], ALLE)
    assert p[:2] == ["Kowalczyk", "Haus Sonnenschein"]
    assert {"Hilfeplan", "Pflegekasse", "SGB XI", "Medizinischer Dienst"} <= set(p)
    assert "Inobhutnahme" not in p and "SGB XII" not in p
    assert len(p) < 12
    assert len(v.for_prompt(text, [f"Name{i}" for i in range(80)], ALLE)) == 60
    assert v.for_prompt(text, ["A b", " "], []) == ["A b"]


def test_prompt_nahe_begriffe():
    """Wohl verhörte Branchenbegriffe gehen als Schreibhilfe mit (Vergleich Nr. 1/3 am 12.12.: Begriffe 67 → 89 %);
    gebeugte Begriffe, Begriffe selbst, kleingeschriebene Einzelwörter und anderer Anlaut nicht."""
    text = ("Zwei Angebote für einen gebrauchten neuen Sitzer.\nDie Tochter fragt nach dem Pflegekart.\n"
            "Die Einstellung ist eigentlich gut, die Eingruppierung auch. Vier Nachtbereitschaften fehlen.")
    assert v.nahe_begriffe(text, ALLE) == ["Neunsitzer", "Pflegegrad"]
    p = v.for_prompt(text, ["Meyer"], ALLE)
    assert p[0] == "Meyer" and p[-2:] == ["Neunsitzer", "Pflegegrad"]
    assert not {"Freistellung", "Eigenmittel", "Umgruppierung"} & set(p)
    assert v.nahe_begriffe(text, []) == []


def test_branchen_daten():
    assert b.terms("ALLGEMEIN") == []
    for name in b.BRANCHEN:
        if name == "ALLGEMEIN":
            continue
        n = len(b.terms(name))
        assert 80 <= n <= 200, (name, n)
        assert len(set(t.lower() for t in b.terms(name))) == n
    # Unterbereiche nur bei der eigenen Branche
    assert b.terms("PFLEGE", ["JUGENDHILFE"]) == b.terms("PFLEGE")
    assert "Inobhutnahme" in b.terms("SOZIAL", ["JUGENDHILFE"]) and "Inobhutnahme" not in b.terms("SOZIAL")
    mit = b.terms("MITBESTIMMUNG")
    assert {"BetrVG", "Betriebsvereinbarung", "Einigungsstelle", "MVG-EKD", "MAVO", "AVR", "Dienstgeber",
            "Dienstvereinbarung", "Schlichtungsstelle"} <= set(mit)
    assert {"SGB I", "SGB XIV", "Hilfeplan", "Fachleistungsstunde", "Leistungsberechtigte"} <= set(b.terms("SOZIAL"))
    # Schutzliste: normalisiert und kein Eintrag ist selbst ein Fachbegriff
    norms = {v.norm(t) for t in ALLE}
    assert b.protected_norms() and not (b.protected_norms() & norms)
    assert all(x == v.norm(x) for x in b.protected_norms())


def test_vorlage_folgt_branche():
    assert b.branche_of("PFLEGE").template == "UEBERGABE"
    assert b.branche_of("SOZIAL").template == "FALLBESPRECHUNG"
    assert b.branche_of("VEREIN").template == "VEREINSSITZUNG"
    assert b.branche_of("MITBESTIMMUNG").template == "GREMIENSITZUNG"
    assert b.branche_of("unbekannt").name == "ALLGEMEIN"
    assert b.next_template("ALLGEMEIN", "ALLGEMEIN", "PFLEGE") == "UEBERGABE"
    assert b.next_template("UEBERGABE", "PFLEGE", "VEREIN") == "VEREINSSITZUNG"
    assert b.next_template("DIENSTBESPRECHUNG", "PFLEGE", "VEREIN") == "DIENSTBESPRECHUNG"   # eigene Wahl bleibt


def test_einstellungen_speichern_branche(tmp_path):
    from pkpc.core import SettingsStore
    st = SettingsStore(tmp_path)
    assert st.value.branche == "ALLGEMEIN" and st.value.subareas == []
    st.update(branche="SOZIAL", subareas=["JUGENDHILFE"])
    again = SettingsStore(tmp_path)
    assert again.value.branche == "SOZIAL" and again.value.subareas == ["JUGENDHILFE"]


def test_name_nach_anrede_wird_kein_fachbegriff():
    from pkpc import vocabulary
    d = b.terms("MITBESTIMMUNG", [])
    assert vocabulary.correct("Einstellung von Frau Gmav als Fachkraft.", [], d) == "Einstellung von Frau Gmav als Fachkraft."
    assert vocabulary.correct("Einstellung von Frau G-Maf als Fachkraft.", [], d) == "Einstellung von Frau G-Maf als Fachkraft."
    assert vocabulary.correct("Die G-Maf hat getagt.", [], d) == "Die GMAV hat getagt."
    # auch wenn der Fachbegriff im eigenen Wörterbuch steht; ein eigener Name wird weiter eingesetzt
    t = "Einstellung von Frau Graf als Fachkraft."
    assert vocabulary.correct(t, d, d) == t
    assert vocabulary.correct(t, ["GMAV"], []) == t
    assert vocabulary.correct("Einstellung von Frau Graaf als Fachkraft.", ["Graf"], d) == t
