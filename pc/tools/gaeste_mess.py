"""Messung der Kurzfassung für Gäste (gaeste.py) mit einem echten Sprachmodell: drei deutsche Protokolle,
Zielsprachen tr, pl, en, fr (oder die übergebenen). Gibt je Fall Dauer, übernommene Zeilen (Kernpunkte,
Beschlüsse, Aufgaben) und den fertigen Text aus; die Bewertung der Bedeutung erfolgt anhand der Ausgabe.

    python tools/gaeste_mess.py <modell.gguf> [tr,pl,en,fr]
(llama-server über PK_LLAMA_SERVER, wie im Programm)
"""
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import gaeste as G  # noqa: E402
from pkpc.llm import LocalLlm  # noqa: E402
from pkpc.model import Meeting, Summary, TaskItem, Topic  # noqa: E402


def meetings() -> list[Meeting]:
    def m(mid, title, overview, points, decisions, tasks):
        return Meeting(id=mid, title=title, created_at=1795431600000, segments=[], speakers=[],
                       summary=Summary(overview, [Topic("Thema", points, [])], decisions, [], [], []),
                       tasks=[TaskItem(t, o, d, id=f"t{i}") for i, (t, o, d) in enumerate(tasks)],
                       language="de", spoken_languages=["de", "tr"])
    return [
        m("dienstplan", "Dienstplan Dezember", "Der Dienstplan für Dezember wurde besprochen.",
          ["Zwei Nachtdienste in der zweiten Woche sind offen.", "Weihnachtsfeier am 18.12."],
          ["Die Weihnachtsfeier findet im Konferenzraum statt."],
          [("Dienstplan fertigstellen und aushängen", "Yılmaz Bey", "Mi., 02.12.2026"),
           ("2 Nachtdienste übernehmen", "Anna Becker", "offen")]),
        m("elternabend", "Elternabend Kita Sonnenblume",
          "Beim Elternabend wurden Sommerfest und Schließzeiten besprochen.",
          ["Das Sommerfest findet am 27.06.2026 von 14 bis 18 Uhr statt.", "Die Kita schließt vom 03.08. bis 21.08.2026.",
           "Für die Tombola werden noch 15 Preise gesucht."],
          ["Der Beitrag für Ausflüge steigt auf 12 Euro im Monat."],
          [("Kuchenliste für das Sommerfest erstellen", "Frau Kowalski", "Fr., 12.06.2026"),
           ("Einladungen an alle Familien verschicken", "Herr Demir", "Mo., 08.06.2026"),
           ("Sponsoren für 15 Tombolapreise anfragen", "Elternbeirat", "offen")]),
        m("fall", "Fallbesprechung", "In der Fallbesprechung ging es um Sturzrisiko und Blutdruck von Herrn Petrović.",
          ["Herr Petrović ist in der Nacht zweimal gestürzt.", "Der Blutdruck liegt seit einer Woche bei 160 zu 95.",
           "Die Tochter wünscht ein Gespräch mit dem Hausarzt."],
          ["Ab Montag wird eine Sensormatte vor dem Bett eingesetzt."],
          [("Hausarzt wegen der Blutdruckmedikation anrufen", "Schwester Aylin", "Di., 09.06.2026"),
           ("Sensormatte beim Sanitätshaus bestellen", "Herr Novak", "Mo., 08.06.2026")]),
    ]


class Counting:
    """Zählt die Aufrufe (1 = alles im ersten Versuch übernommen)."""
    def __init__(self, llm):
        self.llm, self.calls, self.context_size = llm, 0, llm.context_size

    def complete(self, *a, **k):
        self.calls += 1
        return self.llm.complete(*a, **k)


def main() -> None:
    model = Path(sys.argv[1])
    langs = (sys.argv[2] if len(sys.argv) > 2 else "tr,pl,en,fr").split(",")
    llm = LocalLlm(model, 8192)
    total = {}
    try:
        for lang in langs:
            ok = n = 0
            for m in meetings():
                c = Counting(llm)
                t0 = time.time()
                v = G.generate(m, lang, c, model.name)
                secs = time.time() - t0
                lines = G.lines(m)
                # übernommene Zeilen: Kernpunkte/Beschlüsse stehen nur übersetzt im Text, Aufgaben notfalls deutsch
                text = v.text if v else ""
                kb = sum(1 for k, _ in lines if k[0] in "KB")
                body = text.split("\n")
                kb_in = sum(1 for x in body if x.startswith("- ") and " – " not in x)
                task_de = sum(1 for t in m.tasks if f"- {t.text.strip()} – " in text)
                print(f"\n=== {model.name} · {lang} · {m.id}: {secs:.1f} s, Aufrufe {c.calls}, "
                      f"Kernpunkte/Beschlüsse {kb_in}/{kb}, Aufgaben unübersetzt {task_de}/{len(m.tasks)}, "
                      f"Pflichtangaben fehlen: {G.missing(text, G.required(m))}")
                print(text)
                ok += kb_in + (len(m.tasks) - task_de)
                n += kb + len(m.tasks)
            total[lang] = (ok, n)
    finally:
        llm.close()
    print("\n=== Übernommene Zeilen je Sprache (Prüfung bestanden) ===")
    for lang, (ok, n) in total.items():
        print(f"{model.name} {lang}: {ok}/{n} = {100 * ok / max(1, n):.0f} %")


if __name__ == "__main__":
    main()
