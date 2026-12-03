# Datenschutz in der PC-Version

Ergänzung zur Datenschutzerklärung (`app/src/main/assets/legal/datenschutz.md`) für Protokoll KI
am PC (`pc/`) und den Hausserver. Alles läuft lokal; diese Seite beschreibt, wie Daten wieder
verschwinden und wie man ein Protokoll ohne Personenbezug weitergibt.

## Löschfristen

Einstellungen → **Löschfristen**:

| Einstellung | Werte | Was passiert |
|---|---|---|
| Aufnahmen löschen nach | aus, 7, 30, 90, 365 Tage | Tondateien fertig ausgewerteter Besprechungen werden gelöscht. Transkript, Protokoll und Aufgaben bleiben; die Besprechung zeigt „Aufnahme per Löschfrist entfernt“. |
| Ganze Besprechung löschen nach | aus, 90 Tage, 1 Jahr, 10 Jahre | Die Besprechung wird vollständig gelöscht, dazu die Dateien, die Protokoll KI selbst in den Ergebnisordner geschrieben hat. |

- Gezählt wird ab dem Tag der Besprechung (wie in der App, `privacy/RetentionRules.kt`:
  Zeitstempel in der Zukunft gelten nie als abgelaufen).
- Geprüft wird beim Start und danach stündlich (`pkpc/core.py`, Klasse `Retention`). Wer eine Frist
  verkürzt, sieht vorher, wie viele Besprechungen bzw. Aufnahmen sofort gelöscht würden.
- **Nur Dateien der App:** Im Ergebnisordner werden ausschließlich die Dateien gelöscht, die in der
  Bibliothek als Ausgabedateien der Besprechung vermerkt sind (Word, PDF, Markdown, Aufgaben-CSV,
  Kalender, Mindmap, Untertitel, weitere Fassungen, geschwärzte Fassung, „(fürs Handy).protokoll“).
  Eigene Dateien im selben Ordner bleiben; der Ordner wird nur entfernt, wenn er danach leer ist.
  Die ursprünglich importierte Datei (z. B. im Download-Ordner) wird nie angerührt.
- **Ausgenommen:** Besprechungen mit dem Haken **„Nicht automatisch löschen“** (in der Besprechung
  unter dem Abspielfeld) sowie alles, was gerade aufgenommen oder ausgewertet wird. Aufnahmen werden
  wie in der App erst gelöscht, wenn die Besprechung fertig ausgewertet ist.
- **Freigegebene Protokolle** werden nie automatisch ganz gelöscht, weil sie die verbindliche Fassung
  sind. Ihre Aufnahme fällt aber weiter unter die Frist für Aufnahmen.
- Die Datei „(fürs Handy).protokoll“ enthält die Aufnahme. Beim Löschen der Aufnahme wird sie
  überschrieben und ohne Aufnahme neu geschrieben.
- Die Handy-App hat eine eigene Einstellung „Audio löschen nach“ (`audioRetentionDays`); die
  PC-Einstellung „Aufnahmen löschen nach“ entspricht ihr (`audio_retention_days`).

### Löschprotokoll

Einstellungen → Löschfristen → **Löschprotokoll**: Nachweis für Datenschutzbeauftragte, was wann
gelöscht wurde. Gespeichert werden nur Datum, Kennung der Besprechung (zufällige ID), was gelöscht
wurde („Aufnahme“, „Besprechung und 5 Ausgabedateien“) und der Grund („Frist 30 Tage“,
„von Hand gelöscht“), **keine Titel, Namen oder Dateinamen**. Ablage: `loeschprotokoll.jsonl` im
Datenordner; „Als CSV speichern“ legt `Löschprotokoll.csv` (Semikolon, für Excel) im Ergebnisordner ab.

### Überschreiben vor dem Löschen – und seine Grenzen

Tondateien (und die Datei fürs Handy) werden vor dem Löschen einmal mit Nullen überschrieben. Das ist
„nach bestem Bemühen“:

- **SSDs** verteilen Schreibvorgänge intern (Wear-Leveling); der alte Inhalt kann in Speicherzellen
  liegen bleiben, die das Betriebssystem nicht mehr sieht. Dasselbe gilt für Dateisysteme mit Kopie
  beim Schreiben (Btrfs, ZFS, APFS).
- **Schattenkopien, Sicherungen und Cloud-Synchronisierung** (Windows-Dateiversionsverlauf,
  Time Machine, OneDrive-Ordner) können Kopien enthalten, die Protokoll KI nicht erreicht.
- Wirksam schützt nur eine **verschlüsselte Festplatte** (BitLocker, FileVault, LUKS). Für Daten mit
  Schweigepflicht ist sie Voraussetzung; das Überschreiben ist eine zusätzliche Maßnahme.

## Geschwärzt exportieren

In einer fertigen Besprechung: **„Geschwärzt exportieren“**. Ergebnis im Ergebnisordner:
`<Titel> (geschwärzt).docx`, `.pdf` und `.md` sowie die weiteren Fassungen als
`… (geschwärzt).md`. Der Titel im Dateinamen ist ebenfalls geschwärzt.

- Geschwärzt wird mit `pkpc/redact.py`, einem Port von `privacy/Redactor.kt` der App, gleiche
  Regeln: Namen werden in allen Teilen einheitlich zu „Person A“, „Person B“ … (Anrede wird
  mitersetzt, aus „Anna Müller“ werden auch „Anna“ und „Müller“ erkannt, Genitiv-s), andere Begriffe
  zu „[geschwärzt]“. Telefonnummern, E-Mail-Adressen, IBAN, Geburtsdaten und Adressen werden immer
  ersetzt.
- Erfasst werden Titel, Tagesordnung, Ort, Leitung, Protokollführung, Teilnehmende/Sprecher,
  Zusammenfassung, Themen, Beschlüsse, offene Punkte, Aufgaben, Stand früherer Aufgaben, Transkript
  und alle weiteren Fassungen.
- **Vorschau vor dem Export:** Liste der Begriffe mit Haken – vorgeschlagen werden die erkannten
  sensiblen Angaben und die Namen der Teilnehmenden (allgemeine Namen wie „Person 2“ nicht).
  Haken entfernen = Begriff bleibt stehen; „Begriff hinzufügen“ für Weiteres (z. B. Einrichtung,
  Diagnose). Darunter jede Fundstelle einmal mit ihrem Ersatz; ein entfernter Haken lässt genau diese
  Fundstelle stehen (z. B. die Telefonnummer der eigenen Einrichtung).
- Unterschied zur App: Dort bleiben Teilnehmernamen stehen, wenn sie nicht selbst in der Liste
  stehen. Beim geschwärzten Export am PC sind sie vorausgewählt; ohne Haken verhält er sich wie die App.

### Grenzen

Die Schwärzung arbeitet mit Begriffslisten und Mustern, nicht mit Verständnis. Sie erkennt keine
Namen, die nirgends erfasst sind, keine Umschreibungen („die Tochter der Leiterin“), keine falsch
transkribierten Schreibweisen und keine Angaben, die erst im Zusammenhang eine Person erkennbar machen.
**Das Ergebnis vor der Weitergabe immer lesen.** Die geschwärzte Fassung ist pseudonymisiert, nicht
anonym im Sinne der DSGVO, solange das Original existiert.

## Hausserver

- Aufträge werden nach Abholung, spätestens nach der Löschfrist (Standard 24 h, geschützte Aufträge
  höchstens 2 h) gelöscht; Aufnahmen und Zwischenstände liegen nur im Arbeitsspeicher (`/dev/shm`).
- Stündliches Aufräumen entfernt zusätzlich Reste ohne Auftrag: Besprechungen im Arbeitsordner,
  mitgeschickte Vorlagen von Geräten (auch weitere Vorlagen aus einem Paket) und liegen gebliebene
  temporäre Dateien.
- **Logbuch aufbewahren (Tage)** auf der Verwaltungsseite (Standard 30, 1 bis 3650): ältere Einträge
  in `hausserver.log` werden beim Start, beim Speichern der Einstellung und danach stündlich entfernt.
  Das Logbuch enthält keine Inhalte, nur Zeitpunkt, Gerät und Dauer.
