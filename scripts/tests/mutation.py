#!/usr/bin/env python3
"""Mutationstest für die Kernlogik (docs/testbibliothek.md, Schicht „Mutation“).

Baut absichtlich kleine Fehler in den Code ein (== ↔ !=, < ↔ <=, and ↔ or, + ↔ -, True ↔ False, Zahl ± 1,
„return x“ → „return None“) und prüft, ob die Tests sie bemerken. Ein Fehler, den kein Test bemerkt
(„überlebt“), zeigt eine Lücke in den Tests – genau dort kann sich später ein echter Fehler verstecken.

Aufruf (aus dem Projektordner):
    python3 scripts/tests/mutation.py                 # alle Ziele unten, je höchstens 40 Mutanten
    python3 scripts/tests/mutation.py dates 200       # nur ein Ziel, mehr Mutanten
Nur Standardbibliothek + pytest. Ändert Dateien nur vorübergehend (wird immer zurückgesetzt).
Läuft nicht bei jeder Änderung (dauert Minuten), sondern vor Freigaben und wenn Kernlogik geändert wurde.
"""
from __future__ import annotations

import ast
import random
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PC = ROOT / "pc"

# Ziel → (Datei[:Funktion,…], Tests, die sie absichern)
ZIELE = {
    "dates": ("pkpc/dates.py", ["tests/test_core.py", "tests/test_ios_parity.py", "tests/test_fuzz.py::test_fuzz_fristen",
              "tests/test_mutation_luecken.py"]),
    "termin": ("pkpc/termin.py", ["tests/test_termin.py", "tests/test_mutation_luecken.py"]),
    "transkriptregeln": ("pkpc/transkriptregeln.py", ["tests/test_aufgaben.py", "tests/test_ios_parity.py",
                                                  "tests/test_mutation_luecken.py"]),
    # nur die Logik der Ausgabe (Word/PDF-Layout-Zahlen sind kein sinnvolles Ziel)
    "export": ("pkpc/export.py:sanitize_file_name,format_date,format_duration,format_timestamp,participants,"
               "build_blocks,_build_blocks,_vermerke,render_markdown,_md,shorten,mindmap_tree", ["tests/test_vertriebsreife.py", "tests/test_fuzz.py::test_fuzz_dateinamen",
                                            "tests/test_regression.py", "tests/test_golden.py"]),
    "redact": ("pkpc/redact.py", ["tests/test_datenschutz.py", "tests/test_regression.py", "tests/test_saveredact.py",
                                  "tests/test_golden.py", "tests/test_fuzz.py::test_fuzz_schwaerzen",
                                  "tests/test_mutation_luecken.py", "tests/test_schwaerzen_luecken.py"]),
    "package": ("pkpc/package.py", ["tests/test_regression.py", "tests/test_fuzz.py::test_fuzz_paket_vom_handy",
                                    "tests/test_core.py", "tests/test_mutation_luecken.py"]),
}

SWAP_CMP = {ast.Eq: ast.NotEq, ast.NotEq: ast.Eq, ast.Lt: ast.LtE, ast.LtE: ast.Lt, ast.Gt: ast.GtE, ast.GtE: ast.Gt,
            ast.In: ast.NotIn, ast.NotIn: ast.In, ast.Is: ast.IsNot, ast.IsNot: ast.Is}
SWAP_BIN = {ast.Add: ast.Sub, ast.Sub: ast.Add, ast.Mult: ast.FloorDiv, ast.FloorDiv: ast.Mult}


def _knoten(tree: ast.AST, nur: set[str] | None):
    if not nur:
        yield from ast.walk(tree)
        return
    for f in ast.walk(tree):
        if isinstance(f, ast.FunctionDef) and f.name in nur:
            yield from ast.walk(f)


def mutanten(tree: ast.AST, nur: set[str] | None = None) -> list[tuple[int, str, callable]]:
    """(Zeile, Beschreibung, Änderung) für jeden möglichen Mutanten (nur in den Funktionen ``nur``, falls gesetzt)."""
    out = []
    for node in _knoten(tree, nur):
        if isinstance(node, ast.Compare):
            for i, op in enumerate(node.ops):
                if type(op) in SWAP_CMP:
                    def f(n=node, i=i, op=op): n.ops[i] = SWAP_CMP[type(op)]()
                    out.append((node.lineno, f"{type(op).__name__} → {SWAP_CMP[type(op)].__name__}", f))
        elif isinstance(node, ast.BoolOp):
            def f(n=node): n.op = ast.Or() if isinstance(n.op, ast.And) else ast.And()
            out.append((node.lineno, "and ↔ or", f))
        elif isinstance(node, ast.BinOp) and type(node.op) in SWAP_BIN:
            def f(n=node): n.op = SWAP_BIN[type(n.op)]()
            out.append((node.lineno, f"{type(node.op).__name__} → {SWAP_BIN[type(node.op)].__name__}", f))
        elif isinstance(node, ast.Constant) and isinstance(node.value, bool):
            def f(n=node): n.value = not n.value
            out.append((node.lineno, f"{node.value} → {not node.value}", f))
        elif isinstance(node, ast.Constant) and type(node.value) is int and node.value not in (0,):
            def f(n=node): n.value = n.value + 1
            out.append((node.lineno, f"{node.value} → {node.value + 1}", f))
        elif isinstance(node, ast.UnaryOp) and isinstance(node.op, ast.Not):
            out.append((node.lineno, "not entfernt", ("not", node)))
        elif isinstance(node, ast.Return) and node.value is not None and not (
                isinstance(node.value, ast.Constant) and node.value.value is None):
            def f(n=node): n.value = ast.Constant(None)
            out.append((node.lineno, "return … → return None", f))
    return out


class _DropNot(ast.NodeTransformer):
    def __init__(self, target):
        self.target = target

    def visit_UnaryOp(self, node):  # noqa: N802
        self.generic_visit(node)
        return node.operand if node is self.target else node


def lauf(ziel: str, max_n: int, seed: int = 1) -> tuple[int, int, list[str]]:
    datei, tests = ZIELE[ziel]
    datei, _, funktionen = datei.partition(":")
    nur = set(funktionen.split(",")) if funktionen else None
    path = PC / datei
    original = path.read_text("utf-8")
    alle = mutanten(ast.parse(original), nur)
    rnd = random.Random(seed)
    auswahl = sorted(rnd.sample(range(len(alle)), min(max_n, len(alle))))
    getoetet, ueberlebt = 0, []
    try:
        for idx in auswahl:
            tree = ast.parse(original)
            line, desc, change = mutanten(tree, nur)[idx]
            if isinstance(change, tuple):
                tree = _DropNot(change[1]).visit(tree)
            else:
                change()
            ast.fix_missing_locations(tree)
            path.write_text(ast.unparse(tree), "utf-8")
            try:
                r = subprocess.run([sys.executable, "-m", "pytest", "-x", "-q", "-p", "no:cacheprovider", *tests],
                                   cwd=PC, capture_output=True, text=True, timeout=180)
            except subprocess.TimeoutExpired:
                # Endlosschleife durch den Mutanten: die Tests bemerken ihn (sie werden nicht fertig)
                getoetet += 1
                continue
            if r.returncode == 0:
                ueberlebt.append(f"{datei}:{line}: {desc}")
            else:
                getoetet += 1
    finally:
        path.write_text(original, "utf-8")
    return getoetet, len(auswahl), ueberlebt


def main() -> int:
    ziele = [sys.argv[1]] if len(sys.argv) > 1 else list(ZIELE)
    max_n = int(sys.argv[2]) if len(sys.argv) > 2 else 40
    gesamt_t = gesamt_n = 0
    for z in ziele:
        t0 = time.time()
        t, n, ue = lauf(z, max_n)
        gesamt_t += t
        gesamt_n += n
        print(f"{z}: {t}/{n} Mutanten erkannt ({100 * t / max(n, 1):.0f} %), {time.time() - t0:.0f} s")
        for u in ue:
            print("   überlebt:", u)
    print(f"Gesamt: {gesamt_t}/{gesamt_n} erkannt ({100 * gesamt_t / max(gesamt_n, 1):.0f} %)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
