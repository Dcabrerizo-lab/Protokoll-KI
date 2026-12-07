from pkpc import vocabulary as v


def test_gemerkte_hoerfehler():
    terms = ["Vitalzeichen", "Digitalzeichen → Vitalzeichen", "Deutsch Abend -> heute Abend", "ab → xy"]
    assert v.fixes(terms) == [("Digitalzeichen", "Vitalzeichen"), ("Deutsch Abend", "heute Abend")]
    # nur die richtige Schreibweise zählt als eigener Begriff
    assert v.clean_terms(terms) == ["Vitalzeichen", "heute Abend", "xy"]
    fx = v.fixes(terms)
    assert v.apply_fixes("Bitte digitalzeichen und Digitalzeichenkontrolle prüfen.", fx) == \
        "Bitte Vitalzeichen und Digitalzeichenkontrolle prüfen."
    assert v.apply_fixes("Deutsch Abend kontrollieren", fx) == "heute Abend kontrollieren"
