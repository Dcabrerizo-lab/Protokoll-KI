#!/usr/bin/env python3
"""Automatischer Teil der Vertriebsreife-Prüfung (docs/vertriebsreife.md, docs/testbibliothek.md Abschnitt 5).

Prüft bei jeder Änderung, was frühere Prüfrunden von Hand gefunden haben und was sich ohne Urteil prüfen lässt:
Anrede „Sie“, einheitliches Gendern und einheitliche Begriffe, keine überholten Werbeaussagen, Kontrast der
Farbpaletten, keine technischen Rohmeldungen in Hinweisen, Rechtstexte in allen Apps.

Nur Standardbibliothek. Aufruf: python3 scripts/tests/vertriebsreife_check.py  (Ausgabe: Funde, Rückgabe 1 bei Fund)
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "app" / "src" / "main" / "java" / "de" / "protokollki"

LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')


def _oberflaeche() -> list[tuple[Path, int, str]]:
    """(Datei, Zeile, Text) aller Texte, die Kundinnen und Kunden sehen können."""
    out: list[tuple[Path, int, str]] = []
    kotlin = [p for p in APP.rglob("*.kt")
              if "engine" not in p.parts                               # Prompts an das Sprachmodell
              and not re.fullmatch(r"[A-Z][a-z]Texts\.kt", p.name)]    # Übersetzungstabellen (Schlüssel)
    swift = list((ROOT / "ios" / "App" / "Sources").rglob("*.swift"))
    for p in kotlin + swift:
        for i, line in enumerate(p.read_text("utf-8").splitlines(), 1):
            s = line.strip()
            if s.startswith("//") or s.startswith("*") or "Log." in s or "print(" in s:
                continue
            out += [(p, i, t) for t in LITERAL.findall(line)]
    html = [ROOT / "pc" / "pkpc" / "ui" / "index.html", ROOT / "pc" / "pkpc" / "ui" / "team" / "index.html",
            ROOT / "pc" / "pkpc" / "hausserver.py", ROOT / "scripts" / "store" / "texte.py"]
    for p in html:
        for i, line in enumerate(p.read_text("utf-8").splitlines(), 1):
            out.append((p, i, line))
    return out


DU = re.compile(r"(?<![\w-])(du|dich|dir|dein|deine|deinen|deinem|deiner|deines|kannst|musst|willst|bist du|hast du|"
                r"nimm|tippe|wähle|drücke|probier|schau|öffne|speichere)(?![\w-])", re.I)
GENDER = re.compile(r"\b[A-ZÄÖÜ][a-zäöüß]+(?::|\*|/|_)innen\b|\b[A-ZÄÖÜ][a-zäöüß]+Innen\b")
BEGRIFFE = {  # überholt → einheitlich
    "Nochmal versuchen": "Erneut versuchen",
    "Smartphone": "Handy",
    "Zusammenfassung erstellen": "Protokoll erstellen",
}
WERBUNG = re.compile(r"100\s?%\s?offline|verlassen nie|nie das Gerät|kein Abo|offline auf (?:dem|diesem) Gerät verarbeitet", re.I)


def pruefe_texte() -> list[str]:
    funde = []
    for p, i, t in _oberflaeche():
        rel = p.relative_to(ROOT)
        deutsch = re.search(r"[äöüß]|\b(Sie|und|die|der|das|nicht|werden|wird)\b", t)
        if deutsch and DU.search(t) and re.search(r"[a-zäöüß]{3,} [a-zäöüß]", t):
            funde.append(f"{rel}:{i}: Anrede „Sie“ (T3): {t.strip()[:100]}")
        if GENDER.search(t):
            funde.append(f"{rel}:{i}: einheitlich „Kolleginnen und Kollegen“ statt {GENDER.search(t).group(0)} (T7)")
        for alt, neu in BEGRIFFE.items():
            if alt in t:
                funde.append(f"{rel}:{i}: „{alt}“ → „{neu}“ (T4)")
        if WERBUNG.search(t):
            funde.append(f"{rel}:{i}: überholte Aussage „{WERBUNG.search(t).group(0)}“ (Hausserver/Team senden Daten)")
    return funde


def _farben() -> dict[str, int]:
    text = (APP / "ui" / "theme" / "Color.kt").read_text("utf-8")
    farben = {n: int(h, 16) for n, h in re.findall(r"val (\w+) = Color\(0x([0-9A-Fa-f]{8})\)", text)}
    farben.update({"Color.White": 0xFFFFFFFF, "Color.Black": 0xFF000000})
    return farben


def _luminanz(argb: int) -> float:
    def kanal(c: int) -> float:
        c = c / 255
        return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4
    r, g, b = (argb >> 16) & 255, (argb >> 8) & 255, argb & 255
    return 0.2126 * kanal(r) + 0.7152 * kanal(g) + 0.0722 * kanal(b)


def kontrast(a: int, b: int) -> float:
    la, lb = sorted((_luminanz(a), _luminanz(b)), reverse=True)
    return (la + 0.05) / (lb + 0.05)


def pruefe_kontrast() -> list[str]:
    """WCAG AA (4,5 : 1) für Text auf allen Flächen, hell und dunkel; Sprecherfarben mit weißer Schrift."""
    farben = _farben()
    theme = (APP / "ui" / "theme" / "Theme.kt").read_text("utf-8")
    funde = []
    for name in ("LightColors", "DarkColors"):
        block = theme[theme.index(f"val {name}"):]
        block = block[:block.index("\n)")]
        s: dict[str, int] = {}
        for key, val in re.findall(r"(\w+) = (Color\(0x[0-9A-Fa-f]{8}\)|Color\.\w+|\w+)", block):
            m = re.match(r"Color\(0x([0-9A-Fa-f]{8})\)", val)
            if m:
                s[key] = int(m.group(1), 16)
            elif val in farben:
                s[key] = farben[val]
        paare = [(f, "on" + f[0].upper() + f[1:]) for f in
                 ("primary", "secondary", "tertiary", "error", "primaryContainer", "secondaryContainer",
                  "tertiaryContainer", "errorContainer", "background", "surface", "surfaceVariant")]
        paare += [(f, t) for f in s if f.startswith("surfaceContainer") or f in ("surfaceBright", "surfaceDim")
                  for t in ("onSurface", "onSurfaceVariant")]
        paare += [("surface", "primary"), ("surface", "error"), ("inverseSurface", "inverseOnSurface")]
        for hg, vg in paare:
            if hg in s and vg in s and kontrast(s[hg], s[vg]) < 4.5:
                funde.append(f"Theme.kt {name}: {vg} auf {hg} nur {kontrast(s[hg], s[vg]):.2f} : 1 (mind. 4,5)")
    color = (APP / "ui" / "theme" / "Color.kt").read_text("utf-8")
    palette = color[color.index("SpeakerPalette"):]
    palette = palette[:palette.index(")\n\n")]
    for h in re.findall(r"Color\(0x([0-9A-Fa-f]{8})\)", palette):
        if kontrast(int(h, 16), 0xFFFFFFFF) < 4.5:
            funde.append(f"Color.kt Sprecherfarbe {h}: weiße Schrift nur {kontrast(int(h, 16), 0xFFFFFFFF):.2f} : 1")
    return funde


ROH = re.compile(r"makeText\([^,]+,\s*(?:e|it|err|error|t)\.(?:message|localizedMessage)\b")


def pruefe_meldungen() -> list[str]:
    """Kurzhinweise zeigen keine rohe Ausnahmemeldung („ENOSPC“, „java.io…“), sondern einen verständlichen Text."""
    funde = []
    for p in (APP / "ui").rglob("*.kt"):
        for i, line in enumerate(p.read_text("utf-8").splitlines(), 1):
            if ROH.search(line):
                funde.append(f"{p.relative_to(ROOT)}:{i}: rohe Fehlermeldung im Hinweis (T5) – exportFailedText/"
                             f"friendlyProcessingError nutzen")
    return funde


def pruefe_rechtstexte() -> list[str]:
    """Lizenzen, Datenschutz und Impressum liegen einmal vor und sind in Android, iPhone und PC eingebunden (J2)."""
    funde = []
    legal = ROOT / "app" / "src" / "main" / "assets" / "legal"
    for name in ("lizenzen.md", "datenschutz.md", "impressum.md"):
        if not (legal / name).is_file() or len((legal / name).read_text("utf-8").strip()) < 200:
            funde.append(f"{legal.relative_to(ROOT)}/{name} fehlt oder ist leer")
    if "app/src/main/assets/legal" not in (ROOT / "ios" / "App" / "project.yml").read_text("utf-8"):
        funde.append("iPhone-App bindet die Rechtstexte nicht ein (ios/App/project.yml)")
    swift = (ROOT / "ios" / "App" / "Sources" / "UI" / "LegalView.swift").read_text("utf-8")
    for case in ("datenschutz", "lizenzen", "impressum"):
        if case not in swift:
            funde.append(f"iPhone „Über die App“ ohne {case}")
    server = (ROOT / "pc" / "pkpc" / "server.py").read_text("utf-8")
    if "def legal_text" not in server or "legal" not in server:
        funde.append("PC-Programm zeigt die Rechtstexte nicht an (server.legal_text)")
    return funde


LOG_INHALT = re.compile(r"\$\{?[\w.]*(?:title|transcript|owner|speakerName|vocabulary|summary|notes?)\b", re.I)


def pruefe_logs() -> list[str]:
    """Das Logbuch (logcat, Absturzbericht) enthält keine Titel, Namen oder Sätze aus Besprechungen (wie P2026-12-06)."""
    funde = []
    for p in APP.rglob("*.kt"):
        for i, line in enumerate(p.read_text("utf-8").splitlines(), 1):
            if re.search(r"\bLog\.[dwiev]\(", line) and LOG_INHALT.search(line):
                funde.append(f"{p.relative_to(ROOT)}:{i}: Besprechungsinhalt im Logbuch")
    for p in (ROOT / "ios").rglob("*.swift"):
        if "Tests" in p.parts:
            continue
        for i, line in enumerate(p.read_text("utf-8").splitlines(), 1):
            if re.search(r"\b(print|NSLog|os_log)\(", line) and LOG_INHALT.search(line.replace("\\(", "${")):
                funde.append(f"{p.relative_to(ROOT)}:{i}: Besprechungsinhalt im Logbuch")
    return funde


def pruefe_chipreihen() -> list[str]:
    """Etiketten (FilterChip & Co.) mit Text nicht in einer festen Row ohne Scrollen: auf kleinen Handys oder bei großer
    Schrift wird der letzte Chip sonst gequetscht und bricht Buchstabe für Buchstabe um (Fund David 13.12., „Gremium“).
    Mehrere Chips gehören in FlowRow oder eine Row mit horizontalScroll."""
    funde = []
    chip = re.compile(r"\b(FilterChip|AssistChip|SuggestionChip|InputChip)\(")
    for f in APP.rglob("*.kt"):
        z = f.read_text(encoding="utf-8").split("\n")
        for i, line in enumerate(z):
            if not chip.search(line):
                continue
            for j in range(i - 1, max(-1, i - 15), -1):
                m = re.search(r"\b(FlowRow|LazyRow|Row|Column)\b", z[j])
                if m:
                    if m.group(1) == "Row" and "horizontalScroll" not in " ".join(z[j:j + 2]):
                        funde.append(f"{f.relative_to(ROOT)}:{i + 1}: Chip in fester Row (FlowRow verwenden)")
                    break
    return funde


PRUEFUNGEN = {
    "Texte (Anrede, Gendern, Begriffe, Aussagen)": pruefe_texte,
    "Kontrast der Farben": pruefe_kontrast,
    "Verständliche Fehlermeldungen": pruefe_meldungen,
    "Rechtstexte in allen Apps": pruefe_rechtstexte,
    "Keine Besprechungsinhalte im Logbuch": pruefe_logs,
    "Etiketten brechen um statt zu quetschen": pruefe_chipreihen,
}


def main() -> int:
    alle = 0
    for titel, f in PRUEFUNGEN.items():
        funde = f()
        alle += len(funde)
        print(f"{'OK ' if not funde else 'FEHLER'} {titel}" + ("" if not funde else f" ({len(funde)})"))
        for x in funde:
            print("   ", x)
    return 1 if alle else 0


if __name__ == "__main__":
    sys.exit(main())
