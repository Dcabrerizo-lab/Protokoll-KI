"""Kurzfassung für Gäste in ihrer Sprache (wie GuestSummary.kt der App).

Bei Besprechungen mit deutschem Protokoll, in denen (auch) eine andere Sprache gesprochen wurde, entsteht aus
dem fertigen deutschen Ergebnisprotokoll (nicht aus dem Transkript) eine kurze Fassung je Sprache der Gäste:
Kernpunkte, Beschlüsse, Aufgaben mit Verantwortlichen und Fristen. Gespeichert als weitere Fassung
(versions.py, Art KIND). Alle Namen, Daten und Zahlen aus den Aufgaben müssen vorkommen; sonst wird einmal
nachgefasst und dann die Aufgabenliste regelbasiert angehängt. Wortgleich mit der App geprüft über
app/src/test/resources/gaeste_paritaet.json (tools/make_gaeste_golden.py).
"""
from __future__ import annotations

import re
import time
import uuid
from dataclasses import dataclass

from .model import Meeting, MeetingVersion

KIND = "gaeste"
MAX_TOKENS = 600
RELIABLE = ("en", "fr", "es", "it", "nl", "pt", "pl", "tr")        # schreibt das Sprachmodell zuverlässig
LESS_ACCURATE = ("ru", "uk", "cs", "ro", "ar", "id", "vi", "zh")   # angeboten, als „ungenauer“ gekennzeichnet


def offered(code: str) -> bool:
    return code in RELIABLE or code in LESS_ACCURATE


def accurate(code: str) -> bool:
    return code in RELIABLE


@dataclass(frozen=True)
class Words:
    title: str
    key_points: str
    decisions: str
    tasks: str
    owner: str
    due: str
    open: str
    native: str


WORDS = {
    "en": Words("Summary", "Key points", "Decisions", "Tasks", "responsible", "due", "open", "English"),
    "fr": Words("Résumé", "Points clés", "Décisions", "Tâches", "responsable", "échéance", "ouvert", "Français"),
    "es": Words("Resumen", "Puntos clave", "Decisiones", "Tareas", "responsable", "plazo", "abierto", "Español"),
    "it": Words("Sintesi", "Punti chiave", "Decisioni", "Compiti", "responsabile", "scadenza", "aperto", "Italiano"),
    "nl": Words("Samenvatting", "Kernpunten", "Besluiten", "Taken", "verantwoordelijk", "termijn", "open", "Nederlands"),
    "pt": Words("Resumo", "Pontos principais", "Decisões", "Tarefas", "responsável", "prazo", "em aberto", "Português"),
    "pl": Words("Podsumowanie", "Najważniejsze punkty", "Decyzje", "Zadania", "odpowiedzialny", "termin", "otwarte", "Polski"),
    "tr": Words("Özet", "Ana noktalar", "Kararlar", "Görevler", "sorumlu", "son tarih", "açık", "Türkçe"),
    "ru": Words("Краткое изложение", "Основные пункты", "Решения", "Задачи", "ответственный", "срок", "открыто", "Русский"),
    "uk": Words("Короткий виклад", "Основні пункти", "Рішення", "Завдання", "відповідальний", "строк", "відкрито", "Українська"),
    "cs": Words("Shrnutí", "Hlavní body", "Rozhodnutí", "Úkoly", "odpovídá", "termín", "otevřeno", "Čeština"),
    "ro": Words("Rezumat", "Puncte principale", "Decizii", "Sarcini", "responsabil", "termen", "deschis", "Română"),
    "ar": Words("ملخص", "النقاط الرئيسية", "القرارات", "المهام", "المسؤول", "الموعد النهائي", "مفتوح", "العربية"),
    "id": Words("Ringkasan", "Poin utama", "Keputusan", "Tugas", "penanggung jawab", "tenggat", "terbuka", "Bahasa Indonesia"),
    "vi": Words("Tóm tắt", "Điểm chính", "Quyết định", "Nhiệm vụ", "người phụ trách", "hạn", "chưa xác định", "Tiếng Việt"),
    "zh": Words("摘要", "要点", "决定", "任务", "负责人", "期限", "待定", "中文"),
}


def _code(c: str | None) -> str:
    return (c or "").lower().replace("_", "-").split("-")[0]


def languages(m: Meeting) -> list[str]:
    """Sprachen der Gäste: Protokoll auf Deutsch, gesprochen (auch) in anderen angebotenen Sprachen."""
    lang = _code(m.language) or "de"
    german = m.protocol_language == "de" or (not m.protocol_language and lang in ("de", "auto"))
    if not german:
        return []
    out = []
    for c in list(m.spoken_languages) + [m.language]:
        c = _code(c)
        if c and c != "de" and offered(c) and c not in out:
            out.append(c)
    return out


def missing_languages(m: Meeting) -> list[str]:
    return [lang for lang in languages(m) if not any(v.kind == KIND and v.lang == lang for v in m.versions)]


def prompt(m: Meeting, lang: str, date: str) -> tuple[str, str]:
    from . import versions as V
    w = WORDS[lang]
    name = V.language_name(lang)
    rules = (f"Schreibe eine kurze Fassung dieses Protokolls auf {name} für Teilnehmende, die kein Deutsch sprechen.\n"
             "Aufbau, Überschriften wörtlich übernehmen:\n"
             f"## {w.key_points}\n"
             '3 bis 5 Stichpunkte mit "- ": die wichtigsten Ergebnisse.\n'
             f"## {w.decisions}\n"
             "je Beschluss ein Stichpunkt; ohne Beschlüsse den Abschnitt weglassen.\n"
             f"## {w.tasks}\n"
             f"je Aufgabe ein Stichpunkt: Aufgabe – {w.owner}: Name, {w.due}: Frist.\n"
             "Namen von Personen, Zahlen und Datumsangaben unverändert aus dem Protokoll übernehmen.\n"
             f"Höchstens 200 Wörter, alles auf {name}.\n"
             f"{V.GROUND_RULE}")
    return V.SYSTEM, V.protocol_text(m, date) + "\n\n" + rules


_LETTERS = re.compile(r"[^\W\d_]+")
_NUMBER = re.compile(r"[0-9]+")
_DATE = re.compile(r"[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{4}")
_NOT_NAME = {"frau", "herr", "herrn", "pani", "pan", "pana", "bey", "hanım", "hanim", "mr", "mrs", "ms", "dr", "prof",
             "offen", "person", "alle", "team", "gemeinsam", "all", "everyone", "sprecher", "sprecherin", "unklar",
             "unbekannt", "niemand"}


def required(m: Meeting) -> list[str]:
    """Namen der Verantwortlichen, Daten der Fristen und Zahlen der Aufgaben (Reihenfolge, ohne Doppelte)."""
    out: list[str] = []

    def add(x: str) -> None:
        if x not in out:
            out.append(x)
    for t in m.tasks:
        for w in _LETTERS.findall(t.owner):
            if len(w) >= 3 and w.lower() not in _NOT_NAME:
                add(w)
        for d in _DATE.findall(t.due):
            add(d)
        for n in _NUMBER.findall(t.text):
            add(n)
    return out


def missing(text: str, req: list[str]) -> list[str]:
    low = text.lower()
    out = []
    for r in req:
        if r.isdigit():
            if not re.search(rf"(?<![0-9]){r}(?![0-9])", text):
                out.append(r)
        elif r.lower() not in low:
            out.append(r)
    return out


def clean(raw: str, source: str) -> str:
    """Antwort bereinigen; Zeilen mit Zahlen, die nicht im Protokoll stehen (außer 1 bis 12), fallen weg."""
    from . import versions as V
    _, nums = V.source_index(source)
    keep = [line for line in V.clean_output(raw).split("\n")
            if all(int(n) in nums or int(n) <= 12 for n in _NUMBER.findall(line) if len(n) <= 9)]
    return re.sub(r"\n{3,}", "\n\n", "\n".join(keep)).strip()


def with_task_list(body: str, m: Meeting, lang: str) -> str:
    """Aufgabenabschnitt des Modells durch die Aufgabenliste aus dem Protokoll ersetzen."""
    w = WORDS[lang]
    kept, skip = [], False
    for line in body.split("\n"):
        t = line.strip()
        if t.startswith("#"):
            skip = t.lstrip("#").strip().lower() == w.tasks.lower()
        if not skip:
            kept.append(line)
    base = "\n".join(kept).strip()
    if not m.tasks:
        return base

    def v(s: str) -> str:
        return w.open if not s.strip() or s.strip().lower() == "offen" else s.strip()
    lst = "\n".join(f"- {t.text.strip()} – {w.owner}: {v(t.owner)}, {w.due}: {v(t.due)}" for t in m.tasks)
    return (base + "\n\n" if base else "") + f"## {w.tasks}\n" + lst


def compose(m: Meeting, lang: str, body: str) -> str:
    return f"# {WORDS[lang].title}: {m.title.strip() or 'Besprechung'}\n\n" + body.strip()


def generate(m: Meeting, lang: str, llm, model_name: str = "", date: str | None = None, progress=None) -> MeetingVersion | None:
    from . import versions as V
    if not offered(lang):
        return None
    date = date or V.date_text(m.created_at)
    system, user = prompt(m, lang, date)
    source = V.protocol_text(m, date)
    req = required(m)
    best, best_missing = None, 10 ** 9
    for temp in (0.2, 0.0):
        body = clean(llm.complete(system, user, MAX_TOKENS, temp, None, progress), source)
        if not body.strip():
            continue
        miss = len(missing(body, req))
        if miss == 0:
            return _version(lang, compose(m, lang, body), model_name)
        if miss < best_missing:
            best, best_missing = body, miss
    if best is None:
        if not m.tasks:
            return None
        best = ""
    return _version(lang, compose(m, lang, with_task_list(best, m, lang)), model_name)


def _version(lang: str, text: str, model: str) -> MeetingVersion:
    return MeetingVersion(str(uuid.uuid4()), KIND, "", lang, text, int(time.time() * 1000), model)


def heading(lang: str) -> str:
    w = WORDS.get(lang)
    return f"{w.title} · {w.native}" if w else lang
