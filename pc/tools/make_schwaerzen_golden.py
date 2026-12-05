"""Erzeugt app/src/test/resources/schwaerzen_speichern.json: „Beim Speichern schwärzen“ über zwei Sitzungen mit
derselben Zuordnungstabelle (saveredact.py / SaveRedaction.kt). Geprüft von pc/tests/test_saveredact.py und
app/src/test/java/de/protokollki/privacy/SaveRedactionTest.kt. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_schwaerzen_golden.py
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import saveredact as S  # noqa: E402
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic, meeting_to_json  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/schwaerzen_speichern.json"
SALT = "salz-fuer-tests"
ALWAYS = ["Pflegeheim Sonnenschein"]


def flat(m: Meeting) -> list[str]:
    """Gleiche Reihenfolge wie flat() in SaveRedactionTest.kt."""
    out = [m.title, *[s.name for s in m.speakers], m.summary.overview]
    for t in m.summary.topics:
        out += [t.title, *t.points]
    out += m.summary.decisions
    for t in m.tasks:
        out += [t.text, t.owner]
    out += [g.text for g in m.segments]
    out += m.participants
    return out


def meetings() -> list[Meeting]:
    m1 = Meeting(
        id="s1", title="Fallbesprechung Herr Krüger", created_at=1,
        segments=[Segment(0, 0, 4, "Herr Krüger aus dem Pflegeheim Sonnenschein braucht einen Rollator."),
                  Segment(1, 4, 8, "Frau Becker beantragt das bis Freitag, Telefon 0170 1234567.")],
        speakers=[Speaker(0, "Thomas Wagner"), Speaker(1, "Anna Becker")],
        summary=Summary("Herr Krüger braucht einen Rollator. Frau Becker beantragt ihn.",
                        [Topic("Herr Krüger", ["Rollator über das Sanitätshaus, Antrag durch Anna Becker."], [0])],
                        ["Thomas Wagner prüft den Pflegegrad."]),
        tasks=[TaskItem("Rollator beantragen", "Frau Becker", "Freitag", id="a1", ref=1)],
        sensitive_terms=["Herr Krüger"], participants=["Anna Becker", "Thomas Wagner"],
    )
    m2 = Meeting(
        id="s2", title="Folgesitzung", created_at=2,
        segments=[Segment(0, 0, 4, "Frau Becker, ist der Rollator für Herrn Krüger beantragt?"),
                  Segment(1, 4, 8, "Ja. Und Frau Lehmann braucht ab Montag Hilfe beim Duschen.")],
        speakers=[Speaker(0, "Person 1"), Speaker(1, "Becker")],
        summary=Summary("Der Rollator für Herrn Krüger ist beantragt. Frau Lehmann braucht Hilfe beim Duschen."),
        tasks=[TaskItem("Hilfe beim Duschen für Frau Lehmann planen", "Becker", "Montag", id="b1", ref=1)],
        sensitive_terms=["Krüger", "Frau Lehmann", "Person B"],
    )
    return [m1, m2]


def main() -> None:
    table = S.PseudonymTable(SALT)
    cases = []
    for m in meetings():
        out = S.apply(m, ALWAYS, table)
        cases.append({"meeting": meeting_to_json(m), "expect": flat(out), "next": table.next,
                      "redacted": out.redacted})
    golden = {"_info": "„Beim Speichern schwärzen“ über zwei Sitzungen mit derselben Zuordnungstabelle "
                       "(pc/pkpc/saveredact.py / privacy/SaveRedaction.kt). Erzeugt von pc/tools/make_schwaerzen_golden.py.",
              "salt": SALT, "always": ALWAYS, "cases": cases,
              "lookup": {"Becker": table.lookup("Becker"), "Frau Anna Becker": table.lookup("Frau Anna Becker"),
                         "Unbekannt": table.lookup("Unbekannt")}}
    OUT.write_text(json.dumps(golden, ensure_ascii=False, indent=1) + "\n", "utf-8")
    print("geschrieben:", OUT)
    for c in cases:
        print(c["expect"])


if __name__ == "__main__":
    main()
