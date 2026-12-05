"""Erzeugt app/src/test/resources/gaeste_paritaet.json: Kurzfassung für Gäste (gaeste.py) – Sprachen der Gäste,
Prompt, Pflichtangaben, Bereinigung, Prüfung und angehängte Aufgabenliste.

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
    # vollständig
    "## Ana noktalar\n- Aralık nöbet planı konuşuldu. [1]\n- Noel kutlaması 18.12. tarihinde.\n## Kararlar\n- Kutlama "
    "toplantı salonunda.\n## Görevler\n- Planı tamamla ve as – sorumlu: Yılmaz Bey, son tarih: 02.12.2026\n- 2 gece nöbeti "
    "al – sorumlu: Anna Becker, son tarih: açık\n- Herkesi davet et – sorumlu: Person 1, son tarih: açık",
    # Name fehlt, erfundene Zahl
    "```\n## Ana noktalar\n- Plan konuşuldu.\n- 45 kişi gelecek.\n## Görevler\n- Planı as – sorumlu: Anna, son tarih: "
    "Çarşamba\n```",
    # leer
    "   ",
]


def golden() -> dict:
    m = meeting()
    langs = []
    for c in LANG_CASES:
        x = m.copy(language=c["language"], protocol_language=c["protocolLanguage"], spoken_languages=c["spokenLanguages"])
        langs.append({**c, "result": G.languages(x)})
    prompts = []
    for lang in ("tr", "en", "ar"):
        system, user = G.prompt(m, lang, DATE)
        prompts.append({"lang": lang, "system": system, "user": user})
    from pkpc import versions as V
    source = V.protocol_text(m, DATE)
    req = G.required(m)
    answers = []
    for raw in ANSWERS:
        body = G.clean(raw, source)
        answers.append({"raw": raw, "clean": body, "missing": G.missing(body, req),
                        "withTasks": G.with_task_list(body, m, "tr"), "composed": G.compose(m, "tr", body)})
    return {"meeting": meeting_to_json(m), "date": DATE, "languages": langs, "prompts": prompts, "required": req,
            "answers": answers, "headings": {k: G.heading(k) for k in ("tr", "en", "zh")},
            "offered": [c for c in ("en", "tr", "ar", "zh", "hu", "fa", "de") if G.offered(c)]}


if __name__ == "__main__":
    OUT.write_text(json.dumps(golden(), ensure_ascii=False, indent=1) + "\n", "utf-8")
    print("geschrieben:", OUT)
