"""Kurzfassung für Gäste in ihrer Sprache (wie GuestSummary.kt der App).

Bei Besprechungen mit deutschem Protokoll, in denen (auch) eine andere Sprache gesprochen wurde, entsteht aus
dem fertigen deutschen Ergebnisprotokoll (nicht aus dem Transkript) eine kurze Fassung je Sprache der Gäste:
Kernpunkte, Beschlüsse, Aufgaben mit Verantwortlichen und Fristen. Das Sprachmodell übersetzt dazu Zeile für
Zeile (Kennungen wie bei der Fassung „Übersetzung“); jede Zeile wird geprüft (Zahlen und Daten vollständig, keine
neuen Namen oder Zahlen, nicht auf Deutsch geblieben), Fehlendes einmal nachgefragt. Verantwortliche und Fristen
kommen unverändert aus dem Protokoll, so stehen alle Namen und Daten der Aufgaben sicher in der Kurzfassung.
Gespeichert als weitere Fassung (versions.py, Art KIND). Wortgleich mit der App geprüft über
app/src/test/resources/gaeste_paritaet.json (tools/make_gaeste_golden.py).
"""
from __future__ import annotations

import re
import time
import uuid
from dataclasses import dataclass

from .model import Meeting, MeetingVersion

KIND = "gaeste"
# Stufen nach Messung mit Standard/Premium (.github/workflows/gaeste-mess.yml): en, fr, es, pt sinngetreu;
# it, nl, pl, tr mit Sinnfehlern. Mit dem Paket „kompakt“ sind alle Sprachen „ungenauer“ (accurate(..., compact)).
RELIABLE = ("en", "fr", "es", "pt")                                  # schreibt das Sprachmodell zuverlässig
LESS_ACCURATE = ("it", "nl", "pl", "tr", "ru", "uk", "cs", "ro", "ar", "id", "vi", "zh")   # als „ungenauer“ gekennzeichnet


def offered(code: str) -> bool:
    return code in RELIABLE or code in LESS_ACCURATE


def accurate(code: str, compact: bool = False) -> bool:
    return not compact and code in RELIABLE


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
    notice: str


NOTICE_DE = "Maschinell übersetzt – vor Weitergabe bitte prüfen."   # Hinweis zusätzlich zur Zielsprache
COMPACT_SET = "kompakt"   # Modellpaket „kompakt“: nur auf Knopfdruck, alle Sprachen „ungenauer“


def compact_model(model_name: str) -> bool:
    """Mit dem Sprachmodell des Pakets „kompakt“ erstellt (Dateiname wie in beiden Modellkatalogen)?"""
    return "qwen2.5-1.5b" in (model_name or "").lower()


def auto_allowed(set_id: str) -> bool:
    """Nach der Verarbeitung automatisch erstellen (Einstellung an und nicht das kompakte Paket)?"""
    return set_id != COMPACT_SET


WORDS = {
    "en": Words("Summary", "Key points", "Decisions", "Tasks", "responsible", "due", "open", "English", "Machine-translated – please check before passing it on."),
    "fr": Words("Résumé", "Points clés", "Décisions", "Tâches", "responsable", "échéance", "ouvert", "Français", "Traduction automatique – à vérifier avant toute diffusion."),
    "es": Words("Resumen", "Puntos clave", "Decisiones", "Tareas", "responsable", "plazo", "abierto", "Español", "Traducción automática – revísela antes de compartirla."),
    "it": Words("Sintesi", "Punti chiave", "Decisioni", "Compiti", "responsabile", "scadenza", "aperto", "Italiano", "Traduzione automatica – verificare prima di inoltrarla."),
    "nl": Words("Samenvatting", "Kernpunten", "Besluiten", "Taken", "verantwoordelijk", "termijn", "open", "Nederlands", "Machinaal vertaald – controleer dit vóór het doorsturen."),
    "pt": Words("Resumo", "Pontos principais", "Decisões", "Tarefas", "responsável", "prazo", "em aberto", "Português", "Tradução automática – verifique antes de partilhar."),
    "pl": Words("Podsumowanie", "Najważniejsze punkty", "Decyzje", "Zadania", "odpowiedzialny", "termin", "otwarte", "Polski", "Tłumaczenie maszynowe – sprawdź przed przekazaniem."),
    "tr": Words("Özet", "Ana noktalar", "Kararlar", "Görevler", "sorumlu", "son tarih", "açık", "Türkçe", "Makine çevirisidir – paylaşmadan önce lütfen kontrol edin."),
    "ru": Words("Краткое изложение", "Основные пункты", "Решения", "Задачи", "ответственный", "срок", "открыто", "Русский", "Машинный перевод – проверьте перед передачей."),
    "uk": Words("Короткий виклад", "Основні пункти", "Рішення", "Завдання", "відповідальний", "строк", "відкрито", "Українська", "Машинний переклад – перевірте перед передаванням."),
    "cs": Words("Shrnutí", "Hlavní body", "Rozhodnutí", "Úkoly", "odpovídá", "termín", "otevřeno", "Čeština", "Strojový překlad – před předáním zkontrolujte."),
    "ro": Words("Rezumat", "Puncte principale", "Decizii", "Sarcini", "responsabil", "termen", "deschis", "Română", "Traducere automată – verificați înainte de transmitere."),
    "ar": Words("ملخص", "النقاط الرئيسية", "القرارات", "المهام", "المسؤول", "الموعد النهائي", "مفتوح", "العربية", "ترجمة آلية – يرجى المراجعة قبل المشاركة."),
    "id": Words("Ringkasan", "Poin utama", "Keputusan", "Tugas", "penanggung jawab", "tenggat", "terbuka", "Bahasa Indonesia", "Terjemahan mesin – periksa sebelum dibagikan."),
    "vi": Words("Tóm tắt", "Điểm chính", "Quyết định", "Nhiệm vụ", "người phụ trách", "hạn", "chưa xác định", "Tiếng Việt", "Bản dịch máy – vui lòng kiểm tra trước khi chia sẻ."),
    "zh": Words("摘要", "要点", "决定", "任务", "负责人", "期限", "待定", "中文", "机器翻译 – 转发前请核对。"),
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


MAX_KEY_POINTS = 5
MAX_DECISIONS = 5
_SENTENCE = re.compile(r"(?<=[.!?])\s+")


def lines(m: Meeting) -> list[tuple[str, str]]:
    """Deutsche Zeilen zum Übersetzen, aus dem fertigen Protokoll: K = Kernpunkte (Überblick, dann Themenpunkte),
    B = Beschlüsse, A = Aufgaben. Verantwortliche und Fristen werden nicht übersetzt."""
    s = m.summary
    key: list[str] = []
    for x in [p.strip() for p in _SENTENCE.split(s.overview.strip())][:2] + [p.strip() for t in s.topics for p in t.points]:
        if x and x not in key and len(key) < MAX_KEY_POINTS:
            key.append(x)
    out = [(f"K{i + 1}", x) for i, x in enumerate(key)]
    out += [(f"B{i + 1}", d.strip()) for i, d in enumerate([d for d in s.decisions if d.strip()][:MAX_DECISIONS])]
    out += [(f"A{i + 1}", t.text.strip()) for i, t in enumerate(m.tasks)]
    return out


def prompt(m: Meeting, lang: str) -> tuple[str, str]:
    """Zeilenweise Übersetzung mit Kennungen (wie die Fassung „Übersetzung“): kleine Modelle halten so Sprache,
    Aufbau und Namen besser ein als beim freien Schreiben."""
    from . import versions as V
    return V.translate_prompt(lines(m), "de", lang)


_LETTERS = re.compile(r"[^\W\d_]+")
_NUMBER = re.compile(r"[0-9]+")
_DATE = re.compile(r"[0-9]{1,2}\.[0-9]{1,2}\.[0-9]{4}")
# typisch deutsche Wörter, die es in den Zielsprachen nicht gibt (nicht „die“, „den“, „des“, „bis“: nl, fr, id)
_GERMAN = {"und", "der", "das", "ist", "sind", "wird", "werden", "wurde", "wurden", "nicht", "fehlen", "fehlt", "für",
           "mit", "auf", "dem", "eine", "einen", "einer", "sich", "auch", "zum", "zur", "vom", "beim", "über", "soll",
           "sollen", "muss", "bitte", "noch", "aus"}
_NOT_NAME = {"frau", "herr", "herrn", "pani", "pan", "pana", "bey", "hanım", "hanim", "mr", "mrs", "ms", "dr", "prof",
             "offen", "person", "alle", "team", "gemeinsam", "all", "everyone", "sprecher", "sprecherin", "unklar",
             "unbekannt", "niemand"}


def german_words(text: str) -> int:
    return sum(1 for w in _LETTERS.findall(text.lower()) if w in _GERMAN)


def accept(src: str, dst: str) -> bool:
    """Übersetzte Zeile übernehmen? Keine neuen Namen oder Zahlen, alle Zahlen und Daten der Vorlage dabei,
    nicht auf Deutsch geblieben (zwei typisch deutsche Wörter) und nicht unverändert abgeschrieben."""
    from . import versions as V
    d = dst.strip()
    if not d or not V.check_translated_line(src, d):
        return False
    if any(not re.search(rf"(?<![0-9]){n}(?![0-9])", d) for n in _NUMBER.findall(src)):
        return False
    if german_words(d) >= 2:
        return False
    return not (d.lower() == src.strip().lower() and len(_LETTERS.findall(src)) >= 2)


def take(raw: str, todo: list[tuple[str, str]]) -> dict[str, str]:
    """Antwort des Modells → geprüfte Zeilen je Kennung (Hervorhebungen wie „**A1:** …“ entfernt)."""
    from . import versions as V
    src = dict(todo)
    out = {}
    for k, x in V.parse_translation(raw, list(src)).items():
        x = x.strip().strip("*_").strip()
        if accept(src[k], x):
            out[k] = x
    return out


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


def body(m: Meeting, lang: str, tr: dict[str, str]) -> str:
    """Kurzfassung aus den übernommenen Zeilen: Kernpunkte und Beschlüsse nur übersetzt (Deutsch fällt weg),
    Aufgaben vollständig mit Verantwortlichen und Fristen wie im Protokoll (Text notfalls auf Deutsch)."""
    w = WORDS[lang]
    keys = [k for k, _ in lines(m)]
    parts = []
    kp = [tr[k] for k in keys if k.startswith("K") and k in tr]
    if kp:
        parts.append(f"## {w.key_points}\n" + "\n".join(f"- {x}" for x in kp))
    dec = [tr[k] for k in keys if k.startswith("B") and k in tr]
    if dec:
        parts.append(f"## {w.decisions}\n" + "\n".join(f"- {x}" for x in dec))
    if m.tasks:
        def v(s: str) -> str:
            return w.open if not s.strip() or s.strip().lower() == "offen" else s.strip()
        parts.append(f"## {w.tasks}\n" + "\n".join(
            f"- {tr.get(f'A{i + 1}', t.text.strip())} – {w.owner}: {v(t.owner)}, {w.due}: {v(t.due)}"
            for i, t in enumerate(m.tasks)))
    return "\n\n".join(parts)


def compose(m: Meeting, lang: str, text: str) -> str:
    """Titelzeile, Hinweis „Maschinell übersetzt“ in der Sprache der Gäste und auf Deutsch (auch im Export), Inhalt."""
    w = WORDS[lang]
    return f"# {w.title}: {m.title.strip() or 'Besprechung'}\n\n⚠ {w.notice}\n⚠ {NOTICE_DE}\n\n" + text.strip()


def generate(m: Meeting, lang: str, llm, model_name: str = "", date: str | None = None, progress=None) -> MeetingVersion | None:
    """Kurzfassung erzeugen; None, wenn die Sprache nicht angeboten wird oder weder Kernpunkte noch Aufgaben
    entstehen. Zeilen, die die Prüfung nicht bestehen, werden einmal nachgefragt."""
    from . import versions as V
    if not offered(lang):
        return None
    src = dict(lines(m))
    tr: dict[str, str] = {}
    for temp in (0.1, 0.0):
        todo = [(k, v) for k, v in src.items() if k not in tr]
        if not todo:
            break
        system, user = V.translate_prompt(todo, "de", lang)
        chars = sum(len(v) for _, v in todo)
        raw = llm.complete(system, user, min(max(256, llm.context_size // 2), chars // 2 + 300), temp, None, progress)
        tr.update(take(raw, todo))
    if not m.tasks and not any(k.startswith("K") for k in tr):
        return None
    return _version(lang, compose(m, lang, body(m, lang, tr)), model_name)


def _version(lang: str, text: str, model: str) -> MeetingVersion:
    return MeetingVersion(str(uuid.uuid4()), KIND, "", lang, text, int(time.time() * 1000), model)


def heading(lang: str) -> str:
    w = WORDS.get(lang)
    return f"{w.title} · {w.native}" if w else lang
