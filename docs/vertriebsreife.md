# Vertriebsreife-Prüfung (vor jeder fertigen Version)

Regel des Eigentümers: Bevor eine Version (Android, iPhone, PC, Hausserver) fertig gemacht wird, prüft eine
**Vertriebsreife-Prüfung** gezielt Dinge, die der automatische Abnahmetest ([abnahmetest.md](abnahmetest.md))
**nicht** abdeckt: Texte, Laien-Bedienbarkeit, Randfälle, Tempo/Ressourcen, Recht/Vertrauen. Zielgruppe sind
Laien in Pflege, Sozialer Arbeit, Praxis, Betriebsrat, Verein, Behörde – es darf keine Reklamationen geben.

Diese Datei ist zugleich **Prüfliste** (jede Runde wiederholen) und **Protokoll** der letzten Runde.
Neue Funde, die sich automatisieren lassen, wandern als Test in die CI (Spalte „Automatisch seit“). Was
schon automatisch läuft und was Urteil bleibt: [testbibliothek.md](testbibliothek.md) Abschnitt 5
(`scripts/tests/vertriebsreife_check.py`, läuft in `schnell.yml`).

Letzte Runde: 12.12.2026 (Abschlussprüfung mit unabhängigem Code-Check, Abschnitt 5); davor 05.12.2026, Branch
`vertriebsreife` (von `integration` c10d4c9). Alle Tests und Regressionsfälle: [testbibliothek.md](testbibliothek.md).

## 1. Ablauf

1. `docs/abnahmetest.md` lesen: was ist schon automatisch abgedeckt?
2. Prüfliste unten Punkt für Punkt durchgehen, **mit frischem Blick wie ein Kunde** – besonders neue Funktionen
   seit der letzten Runde (Git-Log seit der letzten Freigabe: `git log --oneline <letzte-freigabe>..HEAD`).
3. Funde einordnen: **A** = Reklamation/Recht/Datenverlust, **B** = Laie scheitert oder ist verunsichert,
   **C** = Schönheitsfehler. A und B vor der Version beheben, C sammeln.
4. Eindeutige, risikoarme Funde direkt beheben (Texte, Barrierefreiheit, Dateinamen, Randfall-Absicherung,
   Lizenzliste) – mit Test, wo sinnvoll. Größere Umbauten hier unter „Offen“ eintragen.
5. Textänderungen: Schlüssel ist der deutsche Text → **alle Übersetzungstabellen** (En/Tr/Pl/Ru/Uk/Ar)
   mitziehen, sonst schlägt `TextsTest` fehl. Neue Texte am einfachsten in `i18n/VertriebTexts.kt`
   (eine Zeile je Text, alle sieben Sprachen).
6. CI: `build.yml` (Unit-Tests inkl. TextsTest), `design-shots.yml` (Bilder prüfen, siehe 2.3), `pc.yml`,
   `ios.yml`, bei Bedarf `e2e.yml` (gefiltert).

## 2. Prüfliste

### 2.1 Texte (Android `tr("…")`, PC `index.html`, iPhone `ios/App/Sources/UI`)

| # | Prüfung | Wie | Befund 05.12. | Behoben | Automatisch seit |
|---|---|---|---|---|---|
| T1 | Jeder sichtbare Text übersetzbar (kein fest eingetragenes Deutsch) | `TextsTest.noHardcodedGermanUiTexts`; zusätzlich Skript, das alle String-Literale mit Umlauten/deutschen Wörtern außerhalb von `tr()` listet | **A**: Team-Bereich (42 Texte), Hausserver-Einstellungen (15), App-Sperre-Dialog, Benachrichtigungskanäle, Mindmap, „Fachbegriffe genauer“, Download-Fortschritt, „Speicher voll“, Fehlertexte von Team/Hausserver standen fest auf Deutsch → englische/türkische … Oberfläche teilweise deutsch | ja (119 + 25 Texte in 6 Sprachen) | 05.12. (Test) |
| T2 | Jeder `tr()`-Text hat alle Übersetzungen, gleiche Platzhalter | `TextsTest` (bestehend) | ok | – | vorher |
| T3 | Einheitliche Anrede „Sie“ | `grep -E '\b(du|dein|kannst|tippe|wähle)\b'` in Oberflächen-Texten | **B**: iPhone-App und PC-Oberfläche duzten teilweise („Wie heißt du?“, „Nimm etwas auf …“), Android siezt | ja | 12.12. (vertriebsreife_check.py) |
| T4 | Einheitliche Begriffe | Liste aller Texte lesen | **C**: „Zusammenfassung erstellen“ im leeren Protokoll (sonst überall „Protokoll“), „Nochmal versuchen“ neben „Erneut versuchen“, „Branche“ neben „Arbeitsfeld“ | ja (Protokoll, Erneut versuchen; Fachbegriff-Hinweis sagt jetzt „Arbeitsfeld“) | – |
| T5 | Fehlermeldungen ohne Technik, mit Handlungsanweisung | Fehlerpfade lesen (`e.message` in der Oberfläche) | **A/B**: Modell-Download zeigte „Unable to resolve host …“; Verarbeitung „Verarbeitung fehlgeschlagen: java.io…“ doppelt unter gleicher Überschrift; Export bei vollem Speicher „ENOSPC“; PC-Oberfläche „not found“, „forbidden“, bei beendetem Programm „Failed to fetch“; „Aufnahme zu kurz“/„keine Sprache erkannt“ ohne Hinweis | ja (`DownloadPolicy.userMessage`, `friendlyProcessingError`, `exportFailedText`, `SERVER_ERRORS` im PC) | 05.12. (DownloadPolicyTest, FriendlyErrorTest, test_vertriebsreife.py) |
| T6 | Fachjargon/Englisch | Liste lesen: JSON, Token, Modell-Stufe, Bot, PDF/A, GDT, SHA-256 | **C**: „Aus Datei importieren (.json)“, „Meeting-Bot“, „SHA-256“, „GDT-Ordner“ bleiben (Fachbegriffe der jeweiligen Zielgruppe bzw. Dateityp) | nein (bewusst) | – |
| T7 | Gendern einheitlich | „Kolleg:innen“, „Kolleg/innen“ | **C**: gemischt → „Kolleginnen und Kollegen“ in Team-Texten (Android/iPhone) | ja | – |

### 2.2 Laien-Bedienbarkeit

| # | Prüfung | Befund 05.12. | Behoben |
|---|---|---|---|
| L1 | Erststart/Modell-Download: Größe, WLAN-Hinweis, Abbruch/Fortsetzen verständlich | Größe und „WLAN empfohlen“ stehen da, Fortsetzen funktioniert (HttpDownloadTest). **A**: Über mobile Daten startete der Download (2–5 GB) ohne Rückfrage → Datenvolumen/Kosten | ja: Rückfrage „Kein WLAN … Trotzdem laden / Später im WLAN“ (`rememberWifiGuard`) für Modellpaket, „Fachbegriffe genauer“ und Sprachpaket |
| L2 | Leere Zustände (keine Besprechungen, Ordner, Aufgaben, Team) | vorhanden und mit Handlungsanweisung; Team-Leerzustände jetzt übersetzt | – |
| L3 | Bestätigung vor Unumkehrbarem | Löschen überall mit Rückfrage; **B**: „Hausserver entkoppeln“ ohne Rückfrage (neu koppeln braucht neuen QR-Code der Verwaltung) | ja (Rückfrage) |
| L4 | Große Schrift (fontScale 1,3–2,0) | **B**: Knöpfe mit fester Höhe (Download, Onboarding „Weiter“, Stimmprofil, Am PC auswerten, Verarbeiten) schneiden zweizeilige Texte ab | ja (`heightIn(min = …)`); Bilder: design-shots `8-schrift-200-schmal`, `9-schrift-150-dunkel` |
| L5 | Dunkelmodus, Querformat, Tablet, schmales Gerät (320 dp) | design-shots ergänzt um `11-querformat`, `8-schrift-200-schmal`; Bilder vor jeder Version durchsehen | Prüfung über Bilder |
| L6 | Bedienhilfe (TalkBack): Icons mit Beschreibung | Klickbare Icons haben Beschreibungen; Mindmap-Knöpfe und Markierung waren nur deutsch | ja (übersetzt) |
| L7 | Touch-Ziele ≥ 48 dp | Einige `IconButton` mit 36 dp (Notizen, Tagesordnung bearbeiten); Compose vergrößert den Trefferbereich automatisch auf 48 dp | nein (unkritisch) |

### 2.3 Bilder prüfen (design-shots.yml)

`gh api -X POST repos/Dcabrerizo-lab/Protokoll-KI/actions/workflows/design-shots.yml/dispatches -f ref=<branch> -f 'inputs[label]=<name>'`
→ Release `design-shots-<name>` (ZIP, per `curl -L` ladbar). Je Gerät prüfen: abgeschnittene Texte, überlappende
Elemente, Kontrast im Dunkelmodus, englische Oberfläche (`10-englisch`) ohne deutsche Reste.
Geräte: klein/S23+/Tablet hell+dunkel, Schrift 130 %, **200 % auf 320 dp**, **150 % dunkel**, **Englisch**,
**Querformat**; Bildschirme u. a. Einführung, Start, Aufnahme, Protokoll, Einstellungen, **Team**, **Hausserver**.

Befunde der ersten Bilderrunde (Lauf 47507119753) und Behebung:

- Aufnahme bei 200 % auf 320 dp: Titel „Neue Aufnahme“ ein Buchstabe pro Zeile, Uhr und **„Fertig“ außerhalb des
  Bildes** → Etikett „Nur auf diesem Gerät“ ab 150 % nur als Schloss, Uhr wächst höchstens bis 130 %,
  „Markieren/Notiz/Foto“ brechen um (behoben).
- Aufnahme im Querformat: Uhr lag halb unter „Markieren/Notiz/Foto“ → kleinere Uhr und Abstände bei niedriger Höhe (behoben).
- Start bei 200 %: „Keine Besprechungen“ silbenweise neben „Offline · privat“ → bricht als Ganzes um (behoben).
- Einführung bei 200 %: Untertitel unter „Los geht's“ angeschnitten, aber scrollbar (in Ordnung).
- Englisch, Team, Hausserver, Dunkel: keine deutschen Reste, kein Abschneiden gefunden.

### 2.4 Randfälle

| # | Prüfung | Befund 05.12. | Behoben |
|---|---|---|---|
| R1 | Sehr kurze Aufnahme (< 1 s), nur Stille | Verarbeitung meldet „zu kurz“/„keine Sprache erkannt“ – jetzt mit Handlungsanweisung | ja |
| R2 | Dateinamen beim Export: Umlaute, Doppelpunkt, Windows-ungültige Zeichen, reservierte Namen (CON, NUL, COM1), Punkt am Ende, Emoji an der 80-Zeichen-Grenze | **B**: Titel „CON“ / „Ende…“ ergab unter Windows nicht speicherbare Dateien; Emoji konnte halbiert werden | ja (App + PC + iPhone, ExportContentTest, test_vertriebsreife.py) |
| R3 | Export bei vollem Speicher | verständliche Meldung statt ENOSPC | ja |
| R4 | Modell-Download ohne Netz / Netz weg | Fortsetzen getestet; Meldung jetzt „Keine Internetverbindung …“ | ja |
| R5 | PC: Programm beendet, Seite noch offen; Port belegt; zweite Instanz | Seite zeigt jetzt „Keine Verbindung zu Protokoll KI …“; zweite Instanz leitet an die laufende weiter (run.py), Port wird frei gewählt | ja / vorher ok |
| R6 | PC: Upload-Antwort ohne JSON (Fehlerseite) | Oberfläche hing ohne Meldung | ja |
| R7 | Hausserver: falscher Kopplungscode, Server weg, Zertifikat falsch | Meldungen deutsch und verständlich, jetzt übersetzt; Server weg → Handy rechnet selbst | – |
| R8 | Doppelter Import derselben Datei | legt eine zweite Besprechung an (kein Datenverlust) | nein (offen C) |
| R9 | Sommerzeit/Zeitzonen, Datumsformate | DateResolverTest/RetentionTest decken Grenzen ab | – |
| R10 | Sonderzeichen/Emojis/lange Titel | Dateiname s. R2; Anzeige mit Auslassungspunkten | – |

### 2.5 Tempo und Ressourcen

| # | Prüfung | Befund 05.12. |
|---|---|---|
| P1 | Große Dateien synchron auf dem Hauptthread | nur kleine Assets (Rechtstexte, Vorlagenpakete, < 100 kB) – ok |
| P2 | App-Größe | Release-APK 33 MB (ohne Modelle) – ok |
| P3 | Speicher bei langen Aufnahmen | long.sh / live_long.sh (Abnahmetest) |

### 2.6 Recht und Vertrauen

| # | Prüfung | Befund 05.12. | Behoben |
|---|---|---|---|
| J1 | Lizenzhinweise vollständig (jedes Modell, jede mitgelieferte Bibliothek) | **A**: fehlten 3D-Speaker CAM++ (Apache-2.0), DPDFNet (Apache-2.0), Whisper als genutztes Zusatzpaket („derzeit ungenutzt“ war falsch), Silero VAD, RapidFuzz, cryptography, segno, Playwright/Chromium | ja; `test_lizenzliste_nennt_alle_modelle_und_bibliotheken` prüft gegen Katalog und requirements |
| J2 | Lizenzhinweise in jeder ausgelieferten App | **A**: iPhone-App hatte weder Lizenzen noch Datenschutz noch Impressum | ja (Einstellungen → Über die App, gleiche Dateien) |
| J3 | Datenschutzerklärung beschreibt alle Datenflüsse | **A**: Teamarbeit (Hausserver, Ende-zu-Ende) und „Teilen an …“ fehlten | ja (Abschnitt „Optionale Teamarbeit“) – **vom Eigentümer bzw. Datenschutzberatung gegenlesen** |
| J4 | Impressum/Datenschutz-Platzhalter | 7 Platzhalter in `impressum.md`, 1 in `datenschutz.md` („[BITTE AUSFÜLLEN …]“). Die Apps blenden diese Zeilen aus → ein leeres Impressum fiele nicht auf. Sperre: `store.yml` und `pc.yml` brechen bei Platzhaltern ab | nein (Eigentümer füllt aus) |
| J5 | Support-Adresse für Absturzberichte | `CrashReporter.SUPPORT_EMAIL = ""` → E-Mail ohne Empfänger, Laie weiß nicht wohin | nein (Eigentümer; store.yml warnt) |
| J6 | Einwilligungs-/Aufnahmehinweis (§ 201 StGB, DSGVO) | vorhanden (Abnahmetest) | – |
| J7 | Piper (Sprachsynthese) nur in Tests | nicht in App/PC enthalten, keine Lizenzangabe nötig | – |

## 3. Offen (nicht in dieser Runde behoben)

| Schwere | Befund | Vorschlag |
|---|---|---|
| A | Impressum- und Datenschutz-Platzhalter, `SUPPORT_EMAIL` leer | vor Verkauf ausfüllen (J4/J5) |
| A | Datenschutz-Abschnitt Teamarbeit neu | rechtlich gegenlesen lassen (J3) |
| B | Fehlertext der Verarbeitung wird beim Speichern in der damaligen Sprache abgelegt; Sprachwechsel danach zeigt ihn teils deutsch | Fehlercodes statt Texte speichern (Umbau ProcessingService, Branch tempo2 berühren) |

### Nachträglich behoben (zweite Runde)

- Meldungen des lokalen Sprachmodells (`LocalLlm`: Laden fehlgeschlagen, Text zu lang) in allen Oberflächensprachen
  (07.12., `VertriebTexts`).

- Doppelter Import derselben Audiodatei: Fingerabdruck (Größe + Anfang der Datei) wird gespeichert; beim zweiten
  Import Rückfrage „Schon vorhanden – trotzdem importieren?“ mit „Vorhandene öffnen“ (Test `DuplicateImportTest`).
- Einheitlich „Handy“ statt „Smartphone“ (Übersetzungsschlüssel mitgezogen).
- Startseite bei 200 % auf 320 dp: untere Leiste zeigt nur das Symbol, wenn die Beschriftung nicht passt;
  Notiz-Karte stellt „Ordner“ unter den Text, Titel und Erklärung brechen um.
- Aufnahme: Beschriftungen „Verwerfen/Fertig/Pause“ wachsen höchstens bis 130 % (kein „Paus/e“ mehr).
- Team-Einladungsknöpfe brechen bei großer Schrift untereinander um.
- PC: Datum, Uhrzeit und Dauer im Format der Oberflächensprache (`loc()`), Test in `test_vertriebsreife.py`.

## 4. Wiederholen für iPhone, PC und Hausserver

- **iPhone**: T1 (es gibt noch keine Übersetzung – nur Deutsch, Anrede „Sie“), T3, J2 (Über die App), Dateinamen
  (`Export.safeName`), Modell-Download (Größe, WLAN), `ios.yml` grün.
- **PC**: `index.html` Texte (Anrede, Fehler über `SERVER_ERRORS`), `pytest` lokal, `pc.yml` (Windows-Pfade mit
  Leerzeichen/Umlauten laufen im Windows-Job), Lizenzen im Programm (`legal_text`).
- **Hausserver**: Fehlermeldungen der Verwaltungsseite deutsch und mit Handlungsanweisung, Kopplungscode falsch
  oder abgelaufen, Zertifikat, Platzhalter, `hausserver.yml` grün.

## 5. Abschlussprüfung 12.12.2026 (Stand main a9e43ed)

Neu geprüft, was bisher niemand geprüft hatte: **Angriffe und fremde Dateien** (präparierte `.protokoll`-Datei,
Durchprobieren des Kopplungscodes, Skript in Vorlagennamen), **Datenreste** (Kopien vom Teilen, Logbuch, Notizen
beim Schwärzen), **Abbruch mitten in der Arbeit** (Fehler in der Transkription, wartende Besprechung abbrechen,
App während der Aufnahme beendet) und die **Gleichheit von Handy, PC und iPhone**.

Behoben (mit Regressionstest, Liste in testbibliothek.md Abschnitt 4): P2026-12-01 bis -17. Zusätzlich:
Anrede „Sie“ an fünf Stellen der PC-Oberfläche; Einführung der App sagt nicht mehr „100 % offline – verlassen nie
das Gerät“ (stimmt mit Hausserver/Team nicht), sondern „Auswertung auf diesem Gerät … nichts ohne Ihr Zutun“.

### Offen nach dieser Runde

| Schwere | Befund | Vorschlag |
|---|---|---|
| A | Impressum, Datenschutz-Platzhalter, Support-Adresse (unverändert, Eigentümer) | vor Verkauf ausfüllen |
| B | iPhone hat die Nachbearbeitung der Aufgaben der Android-App nicht (Zusagen aus dem Gespräch, Frist nur wenn im Gespräch genannt, „Person 2:“ am Anfang entfernen, Ein-Wort-Aufgaben verwerfen); der PC hat sie teilweise | `TranscriptRules.kt` nach Swift/Python übertragen, Parität über `parse.json` |
| B | App-Sperre Android: ein offenes Bearbeiten-Blatt liegt über dem Sperrbild; Erinnerungen und Kachel zeigen Aufgabentext trotz Sperre | Blätter beim Sperren schließen; Benachrichtigungen bei Sperre ohne Inhalt |
| B | Android: unlesbare `meeting.json` → Besprechung fehlt in der Liste, Ton bleibt liegen (Speichern jetzt mit fsync, daher unwahrscheinlicher) | aus vorhandener Tondatei wieder anlegen |
| B | Sehr große PDF/Word-Importe laden ganz in den Speicher (jetzt Meldung statt Absturz) | Größe begrenzen |
| C | Modelldateien ohne Prüfsumme (Android prüft „vorhanden“, iPhone „mindestens 85 % der Größe“); iPhone-Download beginnt nach App-Neustart von vorn | Größe/SHA-256 aus dem Katalog prüfen |
| C | „Das Team“/„alle Beteiligten“ gilt nur in Android als „niemand Bestimmtes“ (Dubletten-Erkennung weicht ab) | Muster angleichen |
| C | iPhone-Dateinamen ersetzen Sonderzeichen durch „-“ statt „_“ | `sanitize_file_name` übertragen |
| C | Hausserver: `.protokoll`-Paket wird ohne Größengrenze entpackt | Grenze je Auftrag |
| – | Nicht vertieft geprüft: `online.py`, `pdfa.py`, `connect/microsoft.py`, `meetingbot/browser.py`, Android `team/*`, `Transcriber.kt` | nächste Runde |
