#!/usr/bin/env python3
"""Prüfpyramide: welche teuren Prüfungen braucht DIESE Änderung? (docs/testbibliothek.md Abschnitt 1)

Aufruf: python3 scripts/tests/auswahl.py [Basis, Standard origin/main]
Ausgabe: Markdown mit den Stufen, die von selbst laufen, und dem fertigen Befehl für den Emulator-Lauf
(e2e.yml mit Filter „nur“) – statt immer alle 31 Emulator-Läufe (~80 min) zu starten.
Stufe 1 (schnell.yml) läuft immer; vor einer ausgelieferten Version läuft ohnehin alles (Abschnitt 2).
"""
from __future__ import annotations

import fnmatch
import subprocess
import sys

# Datei-Muster → (Stufe/Workflow, Emulator-Läufe aus e2e.yml, die betroffen sind)
REGELN: list[tuple[list[str], str, list[str]]] = [
    (["app/src/main/java/de/protokollki/audio/*", "app/src/main/java/de/protokollki/service/*"],
     "App bauen", ["Randfälle", "Härtetest", "Lange Aufnahme", "Szenarien A", "Live-Mitschrift"]),
    (["app/src/main/java/de/protokollki/engine/*", "app/src/main/cpp/*"],
     "App bauen", ["Szenarien A", "Szenarien B", "Englisch", "Weitere Sprachen", "Fachbegriffe", "Modell Standard"]),
    (["app/src/main/java/de/protokollki/ui/*", "app/src/main/res/*"],
     "App bauen", ["Gerätetests (schnell)", "Zufalls-Klicktest · Android 14", "Store-Bilder"]),
    (["app/src/main/java/de/protokollki/data/*", "app/src/main/java/de/protokollki/privacy/*"],
     "App bauen", ["Gerätetests (schnell)", "Randfälle", "Härtetest · Unterbrechungen · Ressourcen · Android 14", "Update"]),
    (["app/src/main/java/de/protokollki/importdoc/*"], "App bauen", ["Import alter Protokolle"]),
    (["app/src/main/java/de/protokollki/transfer/*", "app/src/main/java/de/protokollki/team/*"],
     "App bauen", ["Gerätetests (schnell)", "Update"]),
    (["app/src/main/AndroidManifest.xml", "app/build.gradle.kts", "gradle/*"],
     "App bauen", ["Android 9", "Android 16", "Gerätetests (schnell)", "Update"]),
    (["app/*"], "App bauen", []),
    (["pc/*"], "PC-Programm, Hausserver", []),
    (["deploy/*"], "Hausserver", []),
    (["ios/*"], "iPhone-App", []),
    (["scripts/e2e/*", "scenarios/*"], "Ende-zu-Ende (geänderte Skripte selbst)", ["*"]),
]
QUALITAET = ["app/src/main/java/de/protokollki/engine/ProtocolGenerator.kt", "app/src/main/java/de/protokollki/engine/Vocabulary.kt",
             "pc/pkpc/generator.py", "pc/pkpc/vocabulary.py", "pc/pkpc/transkriptregeln.py", "pc/pkpc/sprechernamen.py"]


def auswahl(dateien: list[str]) -> tuple[list[str], list[str], bool]:
    stufen, e2e = [], []
    for d in dateien:
        for muster, stufe, laeufe in REGELN:
            if any(fnmatch.fnmatch(d, m) or d.startswith(m.rstrip("*")) for m in muster):
                if stufe not in stufen:
                    stufen.append(stufe)
                e2e += [x for x in laeufe if x not in e2e]
                break
    return stufen, e2e, any(d in QUALITAET for d in dateien)


def main() -> int:
    base = sys.argv[1] if len(sys.argv) > 1 else "origin/main"
    out = subprocess.run(["git", "diff", "--name-only", f"{base}...HEAD"], capture_output=True, text=True)
    if out.returncode != 0:
        out = subprocess.run(["git", "diff", "--name-only", base], capture_output=True, text=True, check=True)
    dateien = [d for d in out.stdout.splitlines() if d]
    stufen, e2e, qual = auswahl(dateien)
    print(f"## Prüfauswahl für {len(dateien)} geänderte Dateien\n")
    print("- Stufe 1 (Schnellprüfung): läuft immer")
    for s in stufen:
        print(f"- {s}: startet von selbst (Dateien betroffen)")
    if "*" in e2e:
        print("- Emulator: geänderte Testskripte → ganzer Lauf: `gh api -X POST repos/{owner}/{repo}/actions/workflows/"
              "e2e.yml/dispatches -f ref=<Zweig>`")
    elif e2e:
        print(f"- Emulator vor dem Zusammenführen, nur betroffene Läufe ({len(e2e)} statt 31): "
              f"`-f 'inputs[nur]={','.join(e2e)}'`")
    else:
        print("- Emulator: nicht nötig für diese Änderung")
    if qual:
        print("- Qualität: Protokoll-Regeln geändert → vergleich.yml (mit/ohne Teilnehmerliste) gegen letzte Messung")
    return 0


if __name__ == "__main__":
    sys.exit(main())
