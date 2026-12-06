# Vertrag zur Auftragsverarbeitung (Art. 28 DSGVO): ENTWURF

> **Entwurf, keine Rechtsberatung. Vor Verwendung anwaltlich prüfen lassen.** Platzhalter in [eckigen
> Klammern]. Gilt für den Betrieb von Protokoll KI auf einem gemieteten Server (siehe `docs/mietserver.md`).
> Nicht nötig, wenn die Einrichtung nur offline am Handy/PC oder mit eigenem Hausserver arbeitet.

zwischen

**[Name der Einrichtung, Anschrift]**: „Verantwortlicher“

und

**[Firma des Anbieters, Anschrift, vertreten durch …]**: „Auftragsverarbeiter“

## § 1 Gegenstand und Dauer

1. Der Auftragsverarbeiter betreibt für den Verantwortlichen einen eigenen Mandanten des Dienstes
   „Protokoll KI Server“. Dieser wertet Besprechungsaufnahmen aus, die der Verantwortliche aktiv von
   seinen Geräten sendet (Transkript, Ergebnis- und Wortprotokoll, Aufgaben), und schickt das Ergebnis zurück.
2. Optional und nur nach Einschalten durch den Verantwortlichen: Weitergabe von Protokollen oder Aufgaben an
   vom Verantwortlichen eingerichtete Dienste („Anbindungen“) und Teilnahme eines Mitschreib-Bots an
   Online-Besprechungen.
3. Der Vertrag läuft so lange wie der Hauptvertrag vom [Datum].

## § 2 Art der Daten, Betroffene, Zweck

| | |
|---|---|
| Daten | Tonaufnahmen von Besprechungen, daraus erstellte Texte (Transkript, Protokolle, Aufgaben), Namen von Sprechern und Teilnehmern, ggf. besondere Kategorien nach Art. 9 DSGVO (z. B. Gesundheitsdaten in Fallbesprechungen) |
| Betroffene | Teilnehmende der Besprechungen, in Besprechungen erwähnte Personen (z. B. Klientinnen und Klienten, Patientinnen und Patienten), Beschäftigte des Verantwortlichen |
| Zweck | Erstellung von Besprechungsprotokollen im Auftrag des Verantwortlichen |
| Speicherdauer | Aufnahmen und Ergebnisse bis zur Abholung durch das Gerät, höchstens [24 Stunden] (einstellbar). Keine dauerhafte Speicherung von Inhalten beim Auftragsverarbeiter |

## § 3 Weisungen

1. Der Auftragsverarbeiter verarbeitet die Daten nur auf dokumentierte Weisung des Verantwortlichen. Als
   Weisung gelten die Einstellungen auf der Verwaltungsseite des Mandanten (Löschfrist, Anbindungen,
   Meeting-Bot, Geräte).
2. Hält der Auftragsverarbeiter eine Weisung für rechtswidrig, teilt er dies unverzüglich mit.

## § 4 Pflichten des Auftragsverarbeiters

1. Vertraulichkeit: Alle Personen mit Zugang sind zur Vertraulichkeit verpflichtet (bei Berufsgeheimnisträgern
   des Verantwortlichen zusätzlich nach § 203 Abs. 4 StGB belehrt).
2. Technische und organisatorische Maßnahmen nach Art. 32 DSGVO gemäß **Anlage 1 (TOM)**.
3. Unterstützung bei Betroffenenrechten (Art. 12–23 DSGVO), bei Meldungen von Datenpannen und bei
   Datenschutz-Folgenabschätzungen (Art. 33–36 DSGVO).
4. Meldung von Verletzungen des Schutzes personenbezogener Daten unverzüglich, möglichst innerhalb von
   [24 Stunden] nach Kenntnis.
5. Kein Zugriff auf Inhalte zu eigenen Zwecken, insbesondere kein Training von KI-Modellen mit Daten des
   Verantwortlichen.

## § 5 Unterauftragsverarbeiter

1. Der Verantwortliche genehmigt: **Hetzner Online GmbH**, Industriestr. 25, 91710 Gunzenhausen
   (Rechenzentrumsbetrieb, Standort [Falkenstein], Deutschland).
2. Weitere oder geänderte Unterauftragsverarbeiter kündigt der Auftragsverarbeiter [4 Wochen] vorher an;
   der Verantwortliche kann widersprechen.
3. Dienste, die der Verantwortliche selbst als Anbindung einrichtet (z. B. Microsoft 365, Slack, Notion),
   sind keine Unterauftragsverarbeiter des Auftragsverarbeiters. Für sie ist der Verantwortliche selbst
   verantwortlich (eigener Vertrag mit dem jeweiligen Dienst).

## § 6 Ort der Verarbeitung

Ausschließlich in Rechenzentren in Deutschland. Keine Übermittlung in Drittländer durch den
Auftragsverarbeiter.

## § 7 Kontrollrechte

Der Verantwortliche darf die Einhaltung prüfen, nach Absprache auch vor Ort beim Auftragsverarbeiter
(nicht im Rechenzentrum des Unterauftragsverarbeiters; dafür genügen dessen Zertifikate, z. B. ISO 27001).

## § 8 Ende des Auftrags

Nach Vertragsende löscht der Auftragsverarbeiter den Mandanten vollständig (Befehl `mandant.sh loeschen`,
der alle Daten des Mandanten entfernt) und bestätigt das in Textform. Inhalte von Besprechungen liegen
ohnehin nicht dauerhaft vor.

## § 9 Haftung, Schlussbestimmungen

[Vom Anwalt zu ergänzen: Haftung nach Art. 82 DSGVO, Vorrang dieses Vertrags vor dem Hauptvertrag in
Datenschutzfragen, Schriftform/Textform, Gerichtsstand.]

---

Anlage 1: Technische und organisatorische Maßnahmen ([tom-entwurf.md](tom-entwurf.md))

[Ort, Datum, Unterschriften]
