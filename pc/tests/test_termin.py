from pkpc import termin
from pkpc.model import Summary, Topic


def test_naechster_termin():
    f = termin.naechster_termin
    assert f(["Die nächste Them Sitzung ist am vierzehnten Dezember."]) == ("Sitzung", 14, 12)
    assert f(["Die nächste Leitungsrunde ist am 11. Januar. Vielen Dank."]) == ("Leitungsrunde", 11, 1)
    assert f(["Die nächsten Sitzung ist auf den 8. Januar festgelegt."]) == ("Sitzung", 8, 1)
    assert f(["Die nächste Fallbesprechung machen wir am Montag, den 21. Dezember."]) == ("Fallbesprechung", 21, 12)
    assert f(["Nächste Woche am 3. März treffen wir uns."]) is None


def test_ergaenze_nur_wenn_es_fehlt():
    s = Summary(overview="Drei Themen.", topics=[Topic("Dienstplan", ["Vier Nachtdienste fehlen."])])
    t = ["Die nächste Teamsitzung ist am vierzehnten Dezember."]
    assert termin.ergaenze(s, t).overview == "Drei Themen. Nächster Termin: Teamsitzung am 14. Dezember."
    s2 = Summary(overview="Nächste Sitzung am 14.12.2026.", topics=s.topics)
    assert termin.ergaenze(s2, t) == s2
    assert termin.ergaenze(Summary(), t) == Summary()
