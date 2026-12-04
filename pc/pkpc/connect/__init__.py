"""Anbindungen des Hausservers an Outlook/Exchange, Microsoft To Do, Planner, Teams, Notion, Slack,
E-Mail (SMTP) und eine allgemeine Webhook-Schnittstelle.

Grundsätze (Offline-Garantie bleibt erhalten):

* Standardmäßig ist alles aus. Erst die Verwaltung schaltet „Anbindungen erlauben“ und einzelne Ziele ein.
* Gesendet wird nur, wenn ein Mensch es am Gerät ausdrücklich auslöst („Teilen an …“) – nie automatisch.
  Das Gerät schickt dabei genau die Fassung, die der Mensch geprüft hat, und wählt den Umfang
  (nur Aufgaben, Ergebnisprotokoll, mit Wortprotokoll). Mehr als die Verwaltung je Ziel erlaubt, geht nicht.
* Geräte von Gremien (geschützter Modus) dürfen nur an Ziele senden, die die Verwaltung dafür freigibt.
* Der Server behält keine Inhalte: Nach dem Senden bleibt nur der Status (ohne Text) bis zu einer Stunde,
  und für Aufgaben eine Zuordnung Aufgaben-Kennung → Kennung beim Zieldienst (gegen Doppelte, für „erledigt“).
* Das Logbuch nennt nur Ziel, Anzahl und Ergebnis, nie Inhalte.
"""
from __future__ import annotations

LEVELS = ("aufgaben", "ergebnis", "wort")          # Umfang, aufsteigend
LEVEL_LABELS = {"aufgaben": "Nur Aufgaben", "ergebnis": "Ergebnisprotokoll mit Aufgaben",
                "wort": "Ergebnisprotokoll mit Wortprotokoll"}


def level_rank(level: str) -> int:
    try:
        return LEVELS.index(level)
    except ValueError:
        return -1
