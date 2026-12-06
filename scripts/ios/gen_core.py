"""Erzeugt die Daten der iPhone-App aus dem PC-Programm (das selbst wortgleich mit der Android-App ist):

- ios/Core/Sources/ProtokollCore/Generated/Prompts.swift   Prompts und Grammatiken (pkpc/generator.py)
- ios/Core/Sources/ProtokollCore/Resources/branchen.json   Branchen, Unterbereiche, Fachwortschatz, geschützte Wörter

Aufruf: python scripts/ios/gen_core.py            (schreibt die Dateien)
        python scripts/ios/gen_core.py --check    (Fehler, wenn sie veraltet sind; läuft in pc/tests/test_ios_parity.py)
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "pc"))

from pkpc import branchen, gaeste, generator as g, versions  # noqa: E402

PROMPTS = ROOT / "ios/Core/Sources/ProtokollCore/Generated/Prompts.swift"
BRANCHEN = ROOT / "ios/Core/Sources/ProtokollCore/Resources/branchen.json"


def swift_str(s: str) -> str:
    out = []
    for c in s:
        if c == "\\":
            out.append("\\\\")
        elif c == '"':
            out.append('\\"')
        elif c == "\n":
            out.append("\\n")
        elif c == "\t":
            out.append("\\t")
        elif ord(c) < 32:
            out.append("\\u{%x}" % ord(c))
        else:
            out.append(c)
    return '"' + "".join(out) + '"'


def prompts_swift() -> str:
    names = ["SYSTEM", "NOTES_PROMPT", "CITE_RULE", "TASK_RULES", "AGENDA_RULE", "MARK", "HIGHLIGHT_RULE",
             "HIGHLIGHT_NOTES_RULE", "FOLLOWUP_RULE", "SUMMARY_PROMPT", "TASKS_PROMPT", "JSON_STRING",
             "SUMMARY_GRAMMAR", "TASKS_GRAMMAR", "CUSTOM_RULE_HEAD", "CUSTOM_RULE_TAIL", "NO_ENTRY", "LANGUAGE_RULE"]
    lines = ["// Automatisch erzeugt von scripts/ios/gen_core.py aus pc/pkpc/generator.py. Nicht von Hand ändern.",
             "// Wortgleich mit der Android-App (engine/ProtocolGenerator.kt) und dem PC-Programm.",
             "// swiftlint:disable all", "", "public enum Prompts {"]
    for n in names:
        lines.append(f"    public static let {n} = {swift_str(getattr(g, n))}")
    lines.append("    public static let TEMPLATE_RULES: [String: String] = [")
    for k, v in g.TEMPLATE_RULES.items():
        lines.append(f"        {swift_str(k)}: {swift_str(v)},")
    lines.append("    ]")
    # Übersetzung und Kurzfassung für Gäste (pkpc/versions.py, pkpc/gaeste.py)
    lines.append(f"    public static let CROSS_LANGUAGE_RULE = {swift_str(g.CROSS_LANGUAGE_RULE)}")
    lines.append(f"    public static let CROSS_LANGUAGES_RULE = {swift_str(g.CROSS_LANGUAGES_RULE)}")
    lines.append(f"    public static let TRANSLATE_SYSTEM = {swift_str(versions.TRANSLATE_SYSTEM)}")
    lines.append(f"    public static let TRANSLATE_PROMPT = {swift_str(versions.TRANSLATE_PROMPT)}")
    lines.append("    public static let LANGUAGE_NAMES: [String: String] = [")
    for k, v in versions.LANGUAGE_NAMES.items():
        lines.append(f"        {swift_str(k)}: {swift_str(v)},")
    lines.append("    ]")
    lines.append(f"    public static let GUEST_RELIABLE: [String] = [{', '.join(swift_str(x) for x in gaeste.RELIABLE)}]")
    lines.append(f"    public static let GUEST_LESS_ACCURATE: [String] = [{', '.join(swift_str(x) for x in gaeste.LESS_ACCURATE)}]")
    lines.append(f"    public static let GUEST_NOTICE_DE = {swift_str(gaeste.NOTICE_DE)}")
    lines.append("    /// Titel, Kernpunkte, Beschlüsse, Aufgaben, verantwortlich, Frist, offen, Sprachname, Hinweis")
    lines.append("    public static let GUEST_WORDS: [String: [String]] = [")
    for k, w in gaeste.WORDS.items():
        vals = [w.title, w.key_points, w.decisions, w.tasks, w.owner, w.due, w.open, w.native, w.notice]
        lines.append(f"        {swift_str(k)}: [{', '.join(swift_str(x) for x in vals)}],")
    lines.append("    ]")
    lines.append("}")
    return "\n".join(lines) + "\n"


def branchen_json() -> str:
    data = {
        "branchen": [{"name": b.name, "label": b.label, "description": b.description, "template": b.template,
                      "terms": branchen.words(branchen._LISTS[b.name]) if b.name in branchen._LISTS else []}
                     for b in branchen.BRANCHEN.values()],
        "subareas": [{"name": u.name, "label": u.label, "branche": u.branche,
                      "terms": branchen.words(branchen._LISTS[u.name])} for u in branchen.UNTERBEREICHE.values()],
        "protected": sorted(branchen.protected_norms()),
    }
    return json.dumps(data, ensure_ascii=False, separators=(",", ":")) + "\n"


def main() -> int:
    want = {PROMPTS: prompts_swift(), BRANCHEN: branchen_json()}
    if "--check" in sys.argv:
        bad = [str(p.relative_to(ROOT)) for p, t in want.items() if not p.exists() or p.read_text("utf-8") != t]
        if bad:
            print("Veraltet (python scripts/ios/gen_core.py ausführen):", ", ".join(bad))
            return 1
        return 0
    for p, t in want.items():
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(t, "utf-8")
        print("geschrieben:", p.relative_to(ROOT))
    return 0


if __name__ == "__main__":
    sys.exit(main())
