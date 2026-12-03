"""Prompts und Grammatiken des PC-Programms müssen wortgleich mit der Android-App sein."""
import re
from pathlib import Path

from pkpc import generator as g

KT = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/engine/ProtocolGenerator.kt").read_text("utf-8")


def _unescape(s: str) -> str:
    out, i = [], 0
    while i < len(s):
        c = s[i]
        if c == "\\":
            n = s[i + 1]
            out.append({"n": "\n", "t": "\t", "\\": "\\", '"': '"', "$": "$", "'": "'"}[n])
            i += 2
        else:
            out.append(c)
            i += 1
    return "".join(out)


def _expr(src: str) -> str:
    """Wertet einen Kotlin-Ausdruck aus String-Literalen, + und .trimIndent() aus."""
    parts, i = [], 0
    while i < len(src):
        if src.startswith('"""', i):
            j = src.index('"""', i + 3)
            raw = src[i + 3:j]
            i = j + 3
            if src.startswith(".trimIndent()", i):
                lines = raw.split("\n")
                if lines and not lines[0].strip():
                    lines = lines[1:]
                if lines and not lines[-1].strip():
                    lines = lines[:-1]
                raw = "\n".join(lines)
                i += len(".trimIndent()")
            parts.append(raw)
        elif src[i] == '"':
            j = i + 1
            while src[j] != '"':
                j += 2 if src[j] == "\\" else 1
            parts.append(_unescape(src[i + 1:j]))
            i = j + 1
        elif src.startswith("JSON_STRING", i):
            parts.append(_const("JSON_STRING"))
            i += len("JSON_STRING")
        else:
            i += 1
    return "".join(parts)


def _const(name: str) -> str:
    m = re.search(rf"val {name} =(.*?)(?=\n\s*(?:private |internal )?(?:const )?(?:val|fun) |\n\s*private val ADDRESS)", KT, re.S)
    assert m, name
    return _expr(m.group(1))


def test_prompts_identical():
    for name in ["SYSTEM", "NOTES_PROMPT", "CITE_RULE", "TASK_RULES", "AGENDA_RULE", "FOLLOWUP_RULE",
                 "SUMMARY_PROMPT", "TASKS_PROMPT", "MARK", "HIGHLIGHT_RULE", "HIGHLIGHT_NOTES_RULE"]:
        assert getattr(g, name) == _const(name), name


def test_grammars_identical():
    assert g.JSON_STRING == _const("JSON_STRING")
    assert g.SUMMARY_GRAMMAR == _const("SUMMARY_GRAMMAR")
    assert g.TASKS_GRAMMAR == _const("TASKS_GRAMMAR")


def test_template_rules_identical():
    for name, rule in g.TEMPLATE_RULES.items():
        m = re.search(rf"ProtocolTemplate\.{name} -> (\"\"\".*?\"\"\")", KT, re.S)
        assert m, name
        assert rule == _expr(m.group(1)), name
    # jede Vorlage außer Allgemein hat eine Regel auch auf dem PC
    names = re.findall(r"ProtocolTemplate\.(\w+) -> \"\"\"", KT)
    assert set(names) == set(g.TEMPLATE_RULES)


# ------------------------------------------------------------------ Branchen-Wortschatz und Korrektur

APP = Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki"
BW = (APP / "engine/Branchenwortschatz.kt").read_text("utf-8")
BR = (APP / "data/Branche.kt").read_text("utf-8")
VOC = (APP / "engine/Vocabulary.kt").read_text("utf-8")
MODEL = (APP / "data/Model.kt").read_text("utf-8")


def test_branchen_wortschatz_identisch():
    from pkpc import branchen
    blocks = dict(re.findall(r'private const val (\w+) = """(.*?)"""', BW, re.S))
    assert set(blocks) == set(branchen._LISTS) | {"GESCHUETZT"}
    for name, body in blocks.items():
        assert branchen.words(body) == branchen.words(getattr(branchen, name)), name


def test_branchen_und_unterbereiche_identisch():
    from pkpc import branchen
    kt = re.findall(r'^\s+(\w+)\("([^"]+)", "([^"]+)", ProtocolTemplate\.(\w+)\)', BR, re.M)
    assert kt == [(b.name, b.label, b.description, b.template) for b in branchen.BRANCHEN.values()]
    subs = re.findall(r'^\s+(\w+)\("([^"]+)", Branche\.(\w+)\)', BR, re.M)
    assert subs == [(u.name, u.label, u.branche) for u in branchen.UNTERBEREICHE.values()]


def _kt_list(name: str) -> list[str]:
    m = re.search(rf"val {name} = (?:setOf|listOf)\((.*?)\)\n", VOC, re.S)
    assert m, name
    return re.findall(r'"([^"]*)"', m.group(1))


def test_korrektur_konstanten_identisch():
    from pkpc import vocabulary as v
    assert set(_kt_list("PROTECTED")) == v.PROTECTED
    assert set(_kt_list("NO_JOIN")) == v.NO_JOIN
    assert _kt_list("INFLECTION") == v.INFLECTION
    assert _kt_list("NUMBER_WORDS") == v.NUMBER_WORDS
    assert _kt_list("ROMAN") == v.ROMAN


def test_vorlagen_identisch():
    from pkpc.model import TEMPLATES
    kt = re.findall(r'^\s+(\w+)\("([^"]+)", "([^"]+)", "([^"]+)",\s*(emptyList\(\)|listOf\([^)]*\))', MODEL, re.M)
    assert [k[0] for k in kt] == list(TEMPLATES)
    for name, label, desc, title, sig in kt:
        t = TEMPLATES[name]
        assert (t.label, t.description, t.document_title) == (label, desc, title), name
        assert list(t.signatures) == re.findall(r'"([^"]*)"', sig), name



def test_templates_identical():
    """Vorlagen (Name, Beschriftung, Titel, Unterschriften, Klientenbezug) wie in data/Model.kt."""
    from pkpc.model import TEMPLATES
    model = (Path(__file__).resolve().parents[2] / "app/src/main/java/de/protokollki/data/Model.kt").read_text("utf-8")
    body = re.search(r"enum class ProtocolTemplate\(.*?\) \{(.*?);", model, re.S).group(1)
    kt = {}
    for m in re.finditer(r"(\w+)\(\"(.*?)\", \"(.*?)\", \"(.*?)\",\s*(?:emptyList\(\)|listOf\((.*?)\))\)", body, re.S):
        kt[m.group(1)] = (m.group(2), m.group(3), m.group(4), tuple(re.findall(r'"(.*?)"', m.group(5) or "")))
    assert list(kt) == list(TEMPLATES)
    for name, t in TEMPLATES.items():
        assert kt[name] == (t.label, t.description, t.document_title, t.signatures), name
    clients = re.search(r"val concernsClients: Boolean\s*get\(\) = (.*?)\n", model).group(1)
    assert set(re.findall(r"\b([A-Z_]{4,})\b", clients)) == {n for n, t in TEMPLATES.items() if t.concerns_clients}
