# Testbibliothek Protokoll KI

Ein Ort, an dem steht, **welche Tests es gibt, was sie absichern, wie man sie startet und wohin ein neuer Test
gehört**. Ergänzt [abnahmetest.md](abnahmetest.md) (Abdeckung je Funktion) und
[vertriebsreife.md](vertriebsreife.md) (Prüfliste für alles, was sich nicht automatisch prüfen lässt).

Schnellstart: `scripts/tests/testbibliothek.sh` (ohne Angabe: Übersicht). Stufen:

| Befehl | Was läuft | Dauer | Wo |
|---|---|---|---|
| `scripts/tests/testbibliothek.sh vertrieb` | automatischer Teil der Vertriebsreife-Prüfung (Abschnitt 5) | Sekunden | lokal, `build.yml` |
| `scripts/tests/testbibliothek.sh regression` | nur die Regressionstests des PC-Kerns | Sekunden | lokal |
| `scripts/tests/testbibliothek.sh pc` | alle PC-/Hausserver-Tests (pytest) | ~3 min | lokal |
| `scripts/tests/testbibliothek.sh android` | JVM-Tests der App (`./gradlew testDebugUnitTest`) | ~10 min | lokal mit Android-SDK, sonst `build.yml` |
| `scripts/tests/testbibliothek.sh ios` | Kern der iPhone-App (`swift test` in `ios/Core`) | ~2 min | Mac, sonst `ios.yml` |
| `scripts/tests/testbibliothek.sh liste` | zählt die Tests je Schicht | Sekunden | lokal |

## 1. Schichten (von schnell nach teuer)

| # | Schicht | Ort | Läuft in | Sichert ab |
|---|---|---|---|---|
| 1 | **Regression** | `pc/tests/test_regression.py`, `app/src/test/java/de/protokollki/regression/`, `ios/Core/Tests/ProtokollCoreTests/RegressionTests.swift`, gemeinsame Fälle in `app/src/test/resources/regression_paritaet.json` | build.yml, pc.yml, hausserver.yml, ios.yml | jeder einmal gefundene Fehler bleibt behoben |
| 2 | **Logik je Plattform** | `app/src/test` (JVM, 114 Dateien), `pc/tests` (pytest, 60 Dateien), `ios/Core/Tests` | build.yml, pc.yml, ios.yml | Protokollregeln, Fristen, Schwärzen, Löschfristen, Export, Team-Verschlüsselung |
| 3 | **Parität** Handy = PC = iPhone | gemeinsame JSON-Dateien: `app/src/test/resources/*_paritaet.json`, `ios/Core/Tests/ProtokollCoreTests/Fixtures/*.json` (erzeugt mit `scripts/ios/gen_fixtures.py`) | wie 2 | dieselbe Eingabe ergibt auf allen Geräten dasselbe Protokoll |
| 4 | **Gerätetests** (Emulator) | `app/src/androidTest` (UiFlowTest, PlatformTest, KomfortUiTest …) | e2e.yml „Gerätetests“ | Oberfläche, Dateien, Dienste auf echtem Android |
| 5 | **Ende-zu-Ende mit Ton** | `scripts/e2e/*.sh` + `scenarios/` (Szenarien, Randfälle, Härtetest, 2-h-Aufnahme, Zufallsklicks) | e2e.yml (Android 9–16) | ganze Kette Aufnahme → Protokoll, Abschuss, Speicher voll |
| 6 | **PC/Hausserver Ende-zu-Ende** | `pc/tests/test_*_echt.py`, Jobs in pc.yml und hausserver.yml | pc.yml, hausserver.yml | Installer, echte Modelle, Koppeln/Senden/Abholen, Mandantentrennung |
| 7 | **Qualität (Messung, nicht rot/grün)** | `scripts/quality`, `scripts/bench`, `scripts/vergleich` + `pc/selbsttest` (Musterlösung) | quality-eval.yml, bench.yml, vergleich.yml | Punkte gegen die Musterlösung, Fachbegriffe, Sprecher |
| 8 | **Echte Handys** | `RealDeviceTest`, `scripts/firebase` | real-devices.yml (Firebase, 5 Läufe/Tag) | Tempo, Wärme, Speicher auf S23, Pixel, Galaxy A |
| 9 | **Bilder** | `app/src/test/.../screenshots`, design-shots.yml, `scripts/store` | design-shots.yml | abgeschnittene Texte, große Schrift, Dunkelmodus, Englisch |
| 10 | **Handprüfung** | abnahmetest.md Abschnitt 6, vertriebsreife.md | Mensch | echter Anruf, Bluetooth, Installation |

## 2. Wann läuft was

| Anlass | Pflicht |
|---|---|
| jede Änderung (PR) | Schichten 1–3 (build.yml, pc.yml, hausserver.yml, ios.yml starten von selbst) |
| vor Zusammenführen größerer Änderungen | zusätzlich 4–6 (e2e.yml von Hand, gefiltert mit `nur`) |
| vor jeder ausgelieferten Version | alles 1–6 grün, 7 gegen die letzte Freigabe vergleichen, 8 auf mindestens einem Gerät, 9 durchsehen, 10, dazu die Prüfliste in vertriebsreife.md |

## 3. Was in die Bibliothek gehört

**Hinein** kommt jeder Test, der ein festes Verhalten oder einen gefundenen Fehler prüft – also alles, was bei
jeder künftigen Version wieder stimmen muss. Er läuft dann von selbst mit (Abschnitt 2) und steht in der Schicht,
zu der er gehört (Abschnitt 1).

**Nicht hinein** kommen einmalige Messungen und Versuche (z. B. Modellvergleich, Tempo-A/B, ein Probelauf für eine
verworfene Idee). Sie bleiben in `scripts/bench` bzw. ihrem eigenen Workflow und färben nichts rot. Wird aus einer
Messung eine feste Untergrenze („Fachbegriffe mindestens 95 %“), kommt diese Grenze als Test hinein.

### Neue Fehler

1. Fehler nachstellen, **zuerst den Test schreiben** (er muss ohne die Korrektur rot sein).
2. Ablage: gilt die Regel für Handy und PC gleich → Fall in `regression_paritaet.json` (beide Tests lesen ihn);
   sonst in die Regressionsdatei der Plattform. Lässt sich der Fehler nur auf dem Gerät zeigen → `androidTest`
   bzw. `scripts/e2e`, und hier in der Tabelle eintragen.
3. Name mit Prüfungsnummer `P<Jahr>-<Monat>-<lfd. Nr.>`, in die Tabelle unten eintragen.

## 4. Regressionsfälle

Abschlussprüfung 12.12.2026 (unabhängiger Code-Check aller vier Programme):

| Nr. | Fehler (vorher) | Wo | Test |
|---|---|---|---|
| P2026-12-01 | Kopplungscode des Hausservers ließ sich beliebig oft raten (nach 5 Fehlversuchen nur neuer Code, keine Sperre) | Hausserver | `test_p01_*` |
| P2026-12-02 | Präparierte `.protokoll`-Datei mit Kennung `..` schrieb/löschte außerhalb der Ablage (am Handy: alle Besprechungen und Modelle) | PC, Hausserver, Android | `test_p02_*`, `p02_*` |
| P2026-12-03 | Vorlagenname aus fremder Datei wurde in der PC-Oberfläche als HTML ausgeführt | PC | `test_p03_*` |
| P2026-12-04 | „Geschwärzt exportieren“ und „Beim Speichern schwärzen“ ließen Notizen und Fototext im Klartext | PC | `test_p04_*`, `p04_*` |
| P2026-12-05 | Löschfrist löschte eine frisch importierte alte Aufnahme sofort wieder (zählte ab Dateidatum) | PC | `test_p05_*` |
| P2026-12-06 | Logbuch des Hausservers enthielt Namen und Sätze aus Besprechungen | Hausserver | `test_p06_*` |
| P2026-12-07 | Begriff „Frau Weiß“ schwärzte „Weiss“/„WEISS“ nicht | PC, Android | `test_p07_p08_*`, `p07_p08_*` |
| P2026-12-08 | Adressen mit Č, É … am PC nicht erkannt | PC | wie P07 |
| P2026-12-09 | Titel aus 80 Emojis oder mit Steuerzeichen: keine Word-/PDF-Datei | PC | `test_p09_*`, `p09_*` |
| P2026-12-10 | Erneut geschickte Besprechung blieb am Hausserver für immer unverarbeitet | Hausserver | `test_p10_*` |
| P2026-12-11 | Frist „in 4000000 Tagen“ brach die Auswertung ab | PC | `test_p11_*` |
| P2026-12-12 | Zugangsdatei der PC-Oberfläche für andere Benutzer des Rechners lesbar | PC (Linux) | `test_p12_*` |
| P2026-12-13 | Fehler mitten in der Transkription: „Erneut versuchen“ schrieb ein Protokoll nur aus dem Anfang | Android | `p13_*` |
| P2026-12-14 | „Abbrechen“/„Löschen“ einer wartenden Besprechung brach die gerade laufende andere ab | Android | `p14_*` |
| P2026-12-15 | Frist mit Ziffern anderer Schrift: iPhone-App stürzte bei jedem Start ab | iPhone | `testP15*` |
| P2026-12-16 | iPhone führte abgeschriebene offene Aufgaben erneut als neu | iPhone | `testP16*` |
| P2026-12-17 | iPhone: App während der Aufnahme beendet → Aufnahme galt als leer | iPhone | `testP17*` |
| P2026-12-19 | Beschädigte `meeting.json`: Besprechung verschwand aus der Liste, obwohl die Aufnahme da war | Android | `p19_*` |
| P2026-12-20 | Import riesiger Dateien (z. B. 2-GB-Text) ließ die App abstürzen; Fehlermeldungen nur deutsch und technisch | Android | `p20_*` |
| P2026-12-22 | „Alle Beteiligten“/„das Team“ als Zuständige galt als bestimmte Person | PC, Android, iPhone | `test_p22_*` |
| P2026-12-23 | iPhone-Dateinamen beim Teilen anders bereinigt als am PC (Sonderzeichen, Länge) | iPhone | `testP23*` |
| P2026-12-24 | Präpariertes Paket (Zip-Bombe) füllte am Hausserver Speicher und Platte | PC, Hausserver | `test_p24_*` |
| P2026-12-25 | iPhone und PC hatten die Aufgaben-Nachbearbeitung der Android-App nicht (Zusagen, Fristen, Sprecherpräfix, Ein-Wort-Aufgaben) | PC, iPhone | `test_aufgaben.py`, `TaskRulesParityTest`, `testTaskRules` (Fälle: `aufgaben_paritaet.json`) |

Ohne automatischen Test behoben (nur auf dem Gerät prüfbar, in die Handprüfung aufgenommen): iPhone-Pause bleibt
nach Anruf/Kopfhörerwechsel pausiert; App-Sperre verdeckt Inhalte im App-Wechsler (Android) und schließt offene
Blätter (iPhone); App-Sperre liegt am Android-Handy auch über offenen Blättern/Dialogen (P2026-12-18), Erinnerungen
und Benachrichtigungen zeigen bei aktiver Sperre keine Titel, Namen oder Aufgabentexte; Kopien vom Teilen werden mit der Besprechung gelöscht; „Alles löschen“ wartet auf das Ende der
laufenden Verarbeitung; Speichern mit `fsync`; Demo-Startparameter nur im Simulator.

Fachbegriff-Hinweise (Technik-Runde 12.12.): verhörte Branchenbegriffe gehen als Schreibhilfe in den Prompt, ohne
Fehlhinweise bei Beugungen, anderen Anlauten oder schon gefundenen Begriffen – `test_prompt_nahe_begriffe`,
`VocabularyTest`, iPhone-Fixture `names.json`.

## 5. Vertriebsreife: was automatisch läuft und was Urteil bleibt

Alles, was frühere Vertriebsreife-Prüfungen ([vertriebsreife.md](vertriebsreife.md)) und die Abschlussprüfung
von Hand gefunden haben und was sich ohne Urteil prüfen lässt, läuft jetzt bei jeder Änderung mit. Die
Schlussprüfung vor einer Version muss diese Punkte nicht mehr von Hand durchgehen, sondern nur nachsehen, dass
alles grün ist, und kann sich auf das konzentrieren, was ein Mensch beurteilen muss.

| Prüfpunkt (vertriebsreife.md) | Automatisch durch | Läuft in |
|---|---|---|
| T1/T2 jeder sichtbare Text übersetzt, gleiche Platzhalter | `TextsTest` | build.yml |
| T3 Anrede „Sie“ (Android, iPhone, PC, Hausserver-Seite, Store-Texte) | `vertriebsreife_check.py` | build.yml |
| T4 einheitliche Begriffe („Erneut versuchen“, „Handy“, „Protokoll“) | `vertriebsreife_check.py` | build.yml |
| T5 Fehlermeldungen ohne Technik (Download, Verarbeitung, Export, PC-Server) | `DownloadPolicyTest`, `FriendlyErrorTest`, `test_vertriebsreife.py`, `vertriebsreife_check.py` (keine rohe Ausnahmemeldung in Hinweisen) | build.yml, pc.yml |
| T7 einheitlich gendern („Kolleginnen und Kollegen“, kein „:innen“, „/innen“) | `vertriebsreife_check.py` | build.yml |
| Keine überholten Aussagen („100 % offline“, „verlassen nie das Gerät“, „kein Abo“) | `vertriebsreife_check.py` | build.yml |
| L5 Kontrast hell/dunkel (WCAG AA 4,5 : 1, alle Flächen, Sprecherfarben) | `vertriebsreife_check.py` | build.yml |
| R2/R10 Dateinamen (Windows, Emoji, 80 Zeichen) auf Handy, PC, iPhone | `ExportContentTest`, `test_vertriebsreife.py`, `testP23*` | build.yml, pc.yml, ios.yml |
| R8 doppelter Import | `DuplicateImportTest` | build.yml |
| R9 Sommerzeit, Datumsgrenzen | `DateResolverTest`, `RetentionTest` | build.yml |
| J1 Lizenzliste vollständig | `test_lizenzliste_nennt_alle_modelle_und_bibliotheken` | pc.yml |
| J2 Rechtstexte in Android, iPhone und PC | `vertriebsreife_check.py` | build.yml |
| J4 Platzhalter im Impressum/Datenschutz | Sperre in `store.yml` und `pc.yml` (bricht ab) | store.yml, pc.yml |
| Löschfristen (App, PC, Hausserver) | `RetentionTest`, `DatenschutzTest`, `test_datenschutz.py`, `DatenschutzParitaetTest` | build.yml, pc.yml |
| Schwärzung vollständig (Notizen, Fotos, Export) | `RedactorTest`, `RedactionLeakTest`, `SaveRedactionTest`, `test_saveredact.py`, P2026-12-04/-07 | build.yml, pc.yml |
| Keine Besprechungsinhalte im Logbuch (App, iPhone, Hausserver) | `vertriebsreife_check.py`, `test_p06_*` | build.yml, hausserver.yml |
| Große Schrift, Querformat, Dunkelmodus, Englisch (Bilder) | design-shots.yml erzeugt die Bilder | von Hand ansehen |

**Bleibt Urteil** (Schlussprüfung, Mensch oder unabhängiger Code-Check): Design-Eindruck und Bilder durchsehen,
Laien-Bedienung (L1–L3, L6), verständliche Wortwahl (T6), neue Funktionen seit der letzten Freigabe, Code-Check
auf Angriffe und Datenreste, Rechtstexte inhaltlich (J3), Handprüfung auf dem echten Gerät (abnahmetest.md
Abschnitt 6). Neue automatisierbare Funde kommen als Prüfung in `vertriebsreife_check.py` oder als Regressionstest.
