"""Erzeugt app/src/test/resources/gaeste_paritaet.json: Kurzfassung für Gäste (gaeste.py) – Sprachen der Gäste,
Zeilen und Prompt der Übersetzung, Prüfung je Zeile, Pflichtangaben und fertiger Text.

Beide Seiten (App-Unit-Test GuestSummaryTest und pc/tests/test_gaeste.py) vergleichen ihre Ausgabe mit dieser
Datei. Nur nach einer gewollten Änderung neu erzeugen:
    cd pc && python3 tools/make_gaeste_golden.py
"""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from pkpc import gaeste as G  # noqa: E402
from pkpc.model import Meeting, Segment, Speaker, Summary, TaskItem, Topic, meeting_to_json  # noqa: E402

OUT = Path(__file__).resolve().parents[2] / "app/src/test/resources/gaeste_paritaet.json"
DATE = "Montag, 23.11.2026"


def meeting() -> Meeting:
    segs = [Segment(0, 0, 6, "Günaydın Yılmaz Bey, Aralık ayının nöbet planına kısaca bakalım."),
            Segment(1, 6, 12, "Gerne, ich übernehme die zwei Nachtdienste."),
            Segment(0, 12, 20, "Planı tamamlayıp 2 Aralık Çarşamba'ya kadar panoya asabilir misiniz?")]
    return Meeting(
        id="gaeste-1", title="Dienstplan Dezember", created_at=1795431600000, segments=segs,
        speakers=[Speaker(0, "Anna Becker"), Speaker(1, "Yılmaz Bey")],
        summary=Summary("Der Dienstplan für Dezember wurde besprochen.",
                        [Topic("Dienstplan", ["Zwei Nachtdienste in der zweiten Woche sind offen.", "Weihnachtsfeier am 18.12."], [1, 2])],
                        ["Die Weihnachtsfeier findet im Konferenzraum statt."], [], [2], []),
        tasks=[TaskItem("Dienstplan fertigstellen und aushängen", "Yılmaz Bey", "Mi., 02.12.2026", id="t1", ref=2),
               TaskItem("2 Nachtdienste übernehmen", "Anna Becker", "offen", id="t2", ref=1),
               TaskItem("Alle zur Feier einladen", "Person 1", "offen", id="t3", ref=2)],
        language="de", spoken_languages=["de", "tr"],
    )


LANG_CASES = [
    {"language": "de", "protocolLanguage": "", "spokenLanguages": ["de", "tr"]},
    {"language": "de", "protocolLanguage": "", "spokenLanguages": ["de", "en", "fa"]},
    {"language": "pl", "protocolLanguage": "de", "spokenLanguages": []},
    {"language": "pl", "protocolLanguage": "pl", "spokenLanguages": []},
    {"language": "en", "protocolLanguage": "", "spokenLanguages": []},
    {"language": "de", "protocolLanguage": "", "spokenLanguages": []},
    {"language": "auto", "protocolLanguage": "", "spokenLanguages": ["de", "pt-BR", "zh"]},
]

ANSWERS = [
    # vollständig übersetzt
    "K1: Aralık nöbet planı konuşuldu.\nK2: İkinci haftada iki gece nöbeti hâlâ boş.\nK3: Noel kutlaması 18.12. tarihinde.\n"
    "B1: Kutlama toplantı salonunda yapılacak.\nA1: Nöbet planını tamamla ve as\nA2: 2 gece nöbetini üstlen\n"
    "A3: Herkesi kutlamaya davet et",
    # auf Deutsch geblieben, erfundene Zahl, Datum und Zahl fehlen, Zeilen fehlen
    "```\nK1: Der Dienstplan für Dezember wurde besprochen.\nK2: İkinci haftada 45 kişi gelecek.\nK3: Noel kutlaması.\n"
    "**A1:** Planı as\nA2: Nachtdienste übernehmen\n```",
    # leer
    "   ",
]

ACCEPT = [
    ("Weihnachtsfeier am 18.12.", "Noel kutlaması 18.12. tarihinde."),
    ("Weihnachtsfeier am 18.12.", "Noel kutlaması."),
    ("Zwei Nachtdienste sind offen.", "Zwei Nachtdienste sind noch offen."),
    ("Zwei Nachtdienste sind offen.", "Two night shifts are still open."),
    ("Dienstplan aushängen", "Dienstplan aushängen"),
    ("Plan bis Mittwoch aushängen", "Plan bis Mittwoch aushängen"),
    ("Alle zur Feier einladen", "Invite Mr Smith to the party"),
    ("Kosten von 300 Euro", "Koszt 300 euro"),
    ("Kosten von 300 Euro", "Koszt 3000 euro"),
    ("Die Feier findet statt.", "De viering vindt plaats, die is in de zaal."),
    # so im Emulator beim freien Schreiben passiert: Überschrift auf Türkisch, Inhalt auf Deutsch
    ("Der Plan wird bis Mittwoch ausgehängt.", "Der Plan wird bis Mittwoch ausgeschlossen."),
    ("In der zweiten Woche fehlen zwei Nachtdienste.", "2 ana noktalar (Nachtdienste) fehlen in der zweiten Woche."),
]


def golden() -> dict:
    m = meeting()
    langs = []
    for c in LANG_CASES:
        x = m.copy(language=c["language"], protocol_language=c["protocolLanguage"], spoken_languages=c["spokenLanguages"])
        langs.append({**c, "result": G.languages(x)})
    prompts = []
    for lang in ("tr", "en", "ar"):
        system, user = G.prompt(m, lang)
        prompts.append({"lang": lang, "system": system, "user": user})
    answers = []
    for raw in ANSWERS:
        got = G.take(raw, G.lines(m))
        body = G.body(m, "tr", got)
        answers.append({"raw": raw, "accepted": got, "body": body, "missing": G.missing(body, G.required(m)),
                        "composed": G.compose(m, "tr", body)})
    return {"meeting": meeting_to_json(m), "date": DATE, "languages": langs, "lines": [list(x) for x in G.lines(m)],
            "prompts": prompts, "required": G.required(m),
            "accept": [{"src": a, "dst": b, "ok": G.accept(a, b), "german": G.german_words(b)} for a, b in ACCEPT],
            "answers": answers, "headings": {k: G.heading(k) for k in ("tr", "en", "zh")},
            "offered": [c for c in ("en", "tr", "ar", "zh", "hu", "fa", "de") if G.offered(c)]}


if __name__ == "__main__":
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print("geschrieben:", OUT)
