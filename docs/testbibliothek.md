# Testbibliothek Protokoll KI

Ein Ort, an dem steht, **welche Tests es gibt, was sie absichern, wie man sie startet und wohin ein neuer Test
gehört**. Ergänzt [abnahmetest.md](abnahmetest.md) (Abdeckung je Funktion) und
[vertriebsreife.md](vertriebsreife.md) (Prüfliste für alles, was sich nicht automatisch prüfen lässt).

Schnellstart: `scripts/tests/testbibliothek.sh` (ohne Angabe: Übersicht). Stufen:

| Befehl | Was läuft | Dauer | Wo |
|---|---|---|---|
| `scripts/tests/testbibliothek.sh schnell` | Stufe 1: Vertriebsreife automatisch, Regression, Parität, Zufall, Golden | ~1 min | lokal, `schnell.yml` |
| `scripts/tests/testbibliothek.sh vertrieb` | automatischer Teil der Vertriebsreife-Prüfung (Abschnitt 5) | Sekunden | lokal, `schnell.yml` |
| `scripts/tests/testbibliothek.sh auswahl` | welche teuren Prüfungen diese Änderung braucht | Sekunden | lokal, `schnell.yml` |
| `scripts/tests/testbibliothek.sh fuzz` | Zufallstests mit 5000 Durchläufen | ~8 min | lokal, vor Version |
| `scripts/tests/testbibliothek.sh mutation [ziel]` | Mutationstest der Kernlogik | ~5–10 min | lokal, vor Version |
| `scripts/tests/testbibliothek.sh regression` | nur die Regressionstests des PC-Kerns | Sekunden | lokal |
| `scripts/tests/testbibliothek.sh pc` | alle PC-/Hausserver-Tests (pytest) | ~3 min | lokal |
| `scripts/tests/testbibliothek.sh android` | JVM-Tests der App (`./gradlew testDebugUnitTest`) | ~10 min | lokal mit Android-SDK, sonst `build.yml` |
| `scripts/tests/testbibliothek.sh ios` | Kern der iPhone-App (`swift test` in `ios/Core`) | ~2 min | Mac, sonst `ios.yml` |
| `scripts/tests/testbibliothek.sh liste` | zählt die Tests je Schicht | Sekunden | lokal |

## 1. Prüfpyramide (unten billig und oft, oben teuer und selten)

```
                 ▲  Stufe 5  Schlussprüfung: Mensch + unabhängiger Code-Check (Fable) – nur vor Vertrieb
                ▲▲  Stufe 4  Echte Handys, Qualitätsmessung, Bilder, Handprüfung – gebündelt vor einer Version
               ▲▲▲  Stufe 3  Emulator Ende-zu-Ende – nur die von der Änderung betroffenen Läufe (auswahl.py)
              ▲▲▲▲  Stufe 2  Bauen + Tests je Plattform – nur wenn deren Dateien geändert sind
             ▲▲▲▲▲  Stufe 1  Schnellprüfung – bei JEDER Änderung, ~3 min
```

| Stufe | Was | Werkzeug / Ort | Läuft | Findet |
|---|---|---|---|---|
| **1 Schnell** | Vertriebsreife automatisch (Abschnitt 5) | `scripts/tests/vertriebsreife_check.py` | schnell.yml, jede Änderung | Anrede, Gendern, Werbeaussagen, Kontrast, Rohfehler, Logbuch, Rechtstexte |
| | Regression | `pc/tests/test_regression.py`, `RegressionTest.kt`, `RegressionTests.swift`, `regression_paritaet.json` | schnell.yml (+ Stufe 2) | einmal gefundene Fehler kommen nicht zurück |
| | Parität Handy = PC = iPhone | `*_paritaet.json`, iPhone-Fixtures (`gen_fixtures.py --check`) | schnell.yml | Abweichungen zwischen den Geräten |
| | **Zufallstests (Fuzzing)** | `pc/tests/test_fuzz.py`, `PcPackageFuzzTest.kt` | schnell.yml (150 Durchläufe), vor Freigabe `PK_FUZZ_N=5000` | Abstürze und Reste bei fremden Dateien/Anfragen |
| | **Golden-Files** | `pc/tests/test_golden.py` + `pc/tests/golden/*.md`, iPhone-Fixtures, `*_paritaet.json` | schnell.yml | jede ungewollte Änderung der Protokollausgabe |
| **2 Plattform** | Logik + Bauen Android | `app/src/test` (JVM), `./gradlew testDebugUnitTest` | build.yml, nur bei App-Dateien | Protokollregeln, Fristen, Schwärzen, Texte, Export |
| | PC/Hausserver | `pc/tests` (pytest), Windows-Job, echte Modelle | pc.yml, hausserver.yml, nur bei `pc/**` | Installer, Koppeln/Senden/Abholen, Mandantentrennung |
| | iPhone | `ios/Core/Tests`, App kompilieren (Mac, teuer) | ios.yml, nur bei `ios/**` | Kern und Oberfläche iPhone |
| **3 Emulator** | Ende-zu-Ende mit Ton, Gerätetests, Zufallsklicks | `scripts/e2e/*.sh`, `app/src/androidTest`, e2e.yml | vor dem Zusammenführen: nur betroffene Läufe (`auswahl.py` nennt den Filter); auf main: alle | ganze Kette Aufnahme → Protokoll, Abschuss, Speicher voll |
| **4 Vor Version** | Qualität gegen Musterlösung | vergleich.yml, quality-eval.yml | wenn Protokoll-Regeln geändert, sonst vor Version | Punkte, Fachbegriffe, Sprecher |
| | **Mutationstests** | `scripts/tests/mutation.py` | vor Version und nach Änderungen an Kernlogik | Testlücken (Fehler, die kein Test bemerkt) |
| | Echte Handys | `RealDeviceTest`, real-devices.yml (Firebase, 5/Tag) | vor Version, mindestens ein Gerät | Tempo, Wärme, Speicher |
| | Bilder | design-shots.yml | vor Version | abgeschnittene Texte, große Schrift, Dunkelmodus |
| | Handprüfung | abnahmetest.md Abschnitt 6 | vor Version | echter Anruf, Bluetooth, Installation |
| **5 Schluss** | Urteil | vertriebsreife.md (Urteilsteil), Code-Check durch Fable | nur vor Vertrieb | Design, Laienbedienung, Angriffe, Datenreste |

**KI-Durchsicht:** bei jeder PR nur der Diff (`/code-review` auf die Änderung), nicht der ganze Code. Eine
Gesamtdurchsicht mit Fable nur einmal als Schlussprüfung vor Vertrieb.

### Mutationstest: Testlücken vorher/nachher (12.12.2026, je 40 zufällige Mutanten, `mutation.py`)

| Ziel | vorher erkannt | nachher erkannt |
|---|---|---|
| Fristen (`dates.py`) | 82 % (u. a. „Juli“–„Dezember“, Zahlwörter ungetestet) | 98 % |
| Nächster Termin (`termin.py`) | 78 % | 88 % |
| Aufgaben-Nachbearbeitung (`transkriptregeln.py`) | 65 % | 82 % |
| Schwärzen (`redact.py`) | 58 % | 70 % (20.12., alle 229 Mutanten: 72 % → **94 %**, `test_schwaerzen_luecken.py`) |
| Pakete (`package.py`) | 30 % | 80 % |
| Ausgabe (`export.py`, nur Logik) | – | 52 % (Rest: Darstellung, durch Golden-Files abgedeckt) |
| **Gesamt** | **55 %** | **78 %** |

Neue Tests dafür: `pc/tests/test_mutation_luecken.py`. Überlebende Mutanten sind zum Teil gleichwertig (ändern
das Ergebnis nicht); die übrigen sind die nächsten Kandidaten für Tests.

## 2. Wann läuft was

| Anlass | Pflicht |
|---|---|
| jede Änderung (PR) | Stufe 1 (schnell.yml) immer; Stufe 2 startet von selbst nur für die geänderte Plattform. Zweige werden über ihre PR geprüft (kein doppelter push-Lauf mehr) |
| vor dem Zusammenführen | die Emulator-Läufe, die `python3 scripts/tests/auswahl.py` für die Änderung nennt (steht auch in der Zusammenfassung von schnell.yml) |
| nach Änderung an Kernlogik (Fristen, Aufgaben, Schwärzen, Pakete) | `python3 scripts/tests/mutation.py <ziel>`; überlebende Mutanten → Test ergänzen |
| vor jeder ausgelieferten Version | Stufen 1–4 komplett: alle Emulator-Läufe, `PK_FUZZ_N=5000`, Mutationstest aller Ziele, Qualität gegen letzte Freigabe, ein echtes Handy, Bilder, Handprüfung; dann Stufe 5 |

### Kosten vorher/nachher (gemessen 12.12.2026, Job-Minuten je Push auf einen PR-Zweig)

| | vorher | nachher |
|---|---|---|
| PC-Änderung | build 7 + PC 14 + Hausserver 11 + PC-push 16 + Hausserver-push 11 = **59** | schnell ~3 + PC 14 + Hausserver 11 = **~28** |
| iPhone-Änderung | build 7 + iPhone 10 + iPhone-push 10 (Mac) = **27** | schnell ~3 + iPhone 10 = **~13** |
| nur Doku/Skripte | build 7 = **7** | schnell ~3 |
| Emulator vor Zusammenführen | alle 31 Läufe, ~80 min Wartezeit | nur betroffene (z. B. 4–15 Läufe) |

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
| P2026-12-26 | Datei vom Handy/PC mit verdrehten Feldern (Liste statt Zahl, null statt Objekt): Absturz mit technischer Meldung, am PC blieb die entpackte Tonspur als Rest in der Ablage | PC, Hausserver, Android | `test_fuzz_paket_vom_handy`, `PcPackageFuzzTest` |
| P2026-12-27 | Hausserver: Liste statt Objekt, „logRetentionDays“: null, „base“: [] → „Interner Fehler“ (500); Länge −1 → Anfrage hing | Hausserver | `test_fuzz_anfragen_an_den_hausserver` |
| P2026-12-28 | Fußzeile im Protokoll „vollständig offline auf diesem Gerät verarbeitet“ stimmte nicht bei Hausserver/Team | Android, PC | `test_golden.py`, `vertriebsreife_check.py` |
| P2026-12-29 | Folgetermin ohne das Wort „nächste“ („Dann sprechen wir Frau Möller wieder … am einundzwanzigsten Dezember“) fehlte im Protokoll (Vergleichsmessung Nr. 3, Handy) | Android, PC, iPhone | `test_termin.py`, `NextMeetingTest`, `NextMeetingTests` |
| P2026-12-30 | PC, Hausserver und iPhone nahmen als Zuständige die erste Anrede im Beitrag („Danke, Frau Zelig. Herr Brandt, können Sie …“ → Frau Zelig); „Frau Albers, ich habe … eingeholt“ galt auch am Handy als Zuweisung an Frau Albers (Vergleichsmessung Nr. 1) | Android, PC, iPhone | `regression_paritaet.json` „zustaendige“, `test_regression.py`, `RegressionTest`, `RegressionTests` |
| P2026-12-31 | Aus einer Bitte ergänzte Aufgabe stand in Gesprächsform („Mir bitte die beiden Angebote … schicken“) | Android, PC, iPhone | `regression_paritaet.json` „ichbezug“, `test_regression.py`, `RegressionTest`, `RegressionTests` |
| P2026-12-25 | iPhone und PC hatten die Aufgaben-Nachbearbeitung der Android-App nicht (Zusagen, Fristen, Sprecherpräfix, Ein-Wort-Aufgaben) | PC, iPhone | `test_aufgaben.py`, `TaskRulesParityTest`, `testTaskRules` (Fälle: `aufgaben_paritaet.json`) |
| P2026-12-32 | Halluzinationsfilter löschte echte Sätze („Wir haben die ARD angefragt“, „Musiktherapie …“): Teilwort-Treffer auf „ard “, „musik“ (Fable-Schlussprüfung S1) | PC, Android, iPhone | `regression_paritaet.json` „halluzination“, `test_p32_*`, `p32EchteSaetzeSindKeinUntertitelMuell`, `align.json` |
| P2026-12-33 | Android: Team-Speichern parallel zum Abgleich ohne Sperre → Absturz oder leere teams.json; kaputte Datei wurde still überschrieben (S2) | Android, iPhone | `TeamCoreTest.p33SpeichernParallelZumAbgleich` |
| P2026-12-34 | PDF/A: türkische, polnische, tschechische Namen wurden zu „?“ (M1) | PC, Android | `test_p34_*`, `FachsystemTest.p34PdfaNamenOhneFragezeichen` |
| P2026-12-35 | Android-Paket vom PC ohne Größengrenze (Zip-Bombe, riesiges JSON, tausende Fotos) | Android | `PcPackageFuzzTest` „p35 präparierte Pakete“ |
| P2026-12-36 | Anbindungen: Weiterleitung nahm das Token mit auf fremde Hosts, Graph-nextLink ungeprüft, Geheimnisse unter Windows im Klartext, Anhänge ohne Grenze | PC, Hausserver | `test_p36_*` (`test_hausserver_anbindungen.py`) |
| P2026-12-37 | Meeting-Bot: Browserkennung fest „Chrome/131“, Hinweis im Chat ging still verloren, Ende nach kurzer Stille | Hausserver | `test_p37_*` (`test_meetingbot.py`) |
| P2026-12-38 | Modelldateien ohne Prüfsumme; abgebrochener Download am PC galt als vollständig | PC, Android | `test_p38_*`, `ModelCatalog.SHA256` |
| P2026-12-39 | PC-Einstellungen eine lange Liste mit Technikbegriffen und Modellnamen, Speichern nur nach Scrollen | PC | `test_einstellungen_ui.py` |
| P2026-12-40 | PC sagte „verlassen den PC nie“, obwohl Anbindungen eingeschaltet waren | PC | `test_einstellungen_ui.py` |
| P2026-12-41 | Aufgabe aus Bitte „mir … schicken“ ergab „an Herr Brandt“ bzw. Gesprächsform | PC, Android, iPhone | `regression_paritaet.json` „ichbezug“, `RegressionTests` |
| P2026-12-42 | „Wir sehen uns wieder zur Weihnachtsfeier“ wurde als Folgetermin der Besprechung übernommen | PC, Android, iPhone | `regression_paritaet.json` „termin“, `test_p42_*`, `p42FolgeterminNichtBeiAnderemAnlass`, `testP42` |
| P2026-12-43 | PC-Oberfläche: Länge −1 ließ die Anfrage hängen, riesige Länge füllte den Speicher, Liste statt Objekt | PC | `test_p43_*` |
| P2026-12-44 | Verwaltungsschlüssel des Hausservers dauerhaft in der Adresse und bei jedem Start im Logbuch; Schutz-Kopfzeilen fehlten | Hausserver | `test_p44_*`, `test_admin_page_needs_key` |
| P2026-12-45 | Online-Besprechung am PC: „teams“ traf „steamservice“, langsame Spur lief nach „fehlgeschlagen“ weiter, WAV-Kopf blieb bei hängendem Gerät auf 0 | PC | `test_p45_*` |
| P2026-12-46 | Meeting-Bot: jede Seite im Bot-Browser konnte Ton einspeisen | Hausserver | `test_p46_*` |
| P2026-12-47 | PDF/A: Zeit mit Sekundenbruchteilen verlor die Zeitzone, Steuerzeichen im Titel machten XMP ungültig | PC, Android | `test_p47_*`, `FachsystemTest.p47PdfaDatumUndSteuerzeichen` |
| P2026-12-49 | Neuer Schalter „Aufgaben erkennen“ (aus: Grammatik gibt "aufgaben": [] vor, Prompt unverändert; keine Regel-Aufgaben, kein Nachfassen, keine Nachprüfung am Hausserver; Wortprotokoll ohne Modelllauf; Handy schickt den Schalter an den Hausserver) | PC, Hausserver, Android, iPhone | `test_p49_*`, `ProtocolGeneratorTest.p49AufgabenErkennenAus`, `testP49AufgabenErkennenAus` |
| P2026-12-50 | PC: Korrektur der Knopfleiste am Protokoll wirkte nicht, vier Funktionen standen doppelt in index.html (die spätere Fassung gewann) | PC | `test_p50_keine_funktion_doppelt_definiert`, `test_p50_knopfleiste_am_fertigen_protokoll` |
| P2026-12-51 | Android „Alles sichern“ ohne Einstellungen, Wörterbuch, Stimmprofile, Vorlagen, Ordner; kein Hinweis, dass die Sicherung unverschlüsselt ist (Kopplung, Teams, App-Sperre bleiben bewusst draußen) | Android | `DeviceBackupTest` |
| P2026-12-52 | Hausserver-Verwaltung: Cookie fest aus dem Schlüssel, ohne Ablauf/Abmelden, Änderung von fremder Seite per Formular möglich; Umlaute im Schlüssel gaben 400/Abbruch; Anmeldeseite ohne Hinweis für Laien | Hausserver | `test_p52_verwaltung_fremde_seite_umlaute_abmelden` (auch: nach Abmelden Anmeldeseite auf derselben Verbindung statt 501), `test_p44_*` |
| P2026-12-53 | Aufgabe aus Bitte: „Die Liste mir und Frau Kern schicken“ verlor einen Empfänger, „an Thomas vorlegen“ unüblich | PC, Android, iPhone | `regression_paritaet.json` „ichbezug“, `testP31MirInAufgabeAusBitte` |
| P2026-12-54 | Halluzinationsfilter löschte „Die Untertitel von dem Schulungsfilm fehlen noch.“ und kurze Sätze wie „Musik machen.“ | PC, Android, iPhone | `regression_paritaet.json` „halluzination“, Fixture `align.json` |
| P2026-12-55 | „zum Jour fixe“, „zum Team“ galten als anderer Anlass, Folgetermin fehlte | PC, Android, iPhone | `regression_paritaet.json` „termin“, `testP42FolgeterminNichtBeiAnderemAnlass` |
| P2026-12-56 | Team: Verlassen als letzte Teamleitung entfernte das Team still am Handy (Server lehnt ab); defekte Teamdatei mit Schlüsseln blieb für immer; Gelesen-Markierung schrieb auf dem Hauptthread | Android | `RegressionTest.p2026_12_56_defekte_teamdatei_wird_geloescht` (Meldung bei 409: Handprüfung) |
| P2026-12-57 | „Alles sichern“: nach Drehen des Handys war der Knopf wieder frei, zweiter Lauf möglich | Android | Handprüfung (Fortschritt liegt in `PcTransfer.bulkProgress`) |
| P2026-12-58 | PC: „Offene Aufgaben … abgleichen“ bedienbar, obwohl „Aufgaben erkennen“ aus | PC | `test_p58_abgleich_nur_mit_aufgaben_erkennen` |
| P2026-12-59 | Android-Darstellung: Einführung schnitt Sprachen ab (S23+), Aufnahme-Tipp lief aus dem Bild, bei 200 % Schrift ein Wortstück je Zeile, Wolken-Symbol am Hausserver | Android | Design-Bilder `design-shots.yml` (S23+, Schrift 200 % schmal) |
| P2026-12-60 | M5: Sprachmodelle (GGUF) und Stimmen-Modelle ohne Prüfsumme; Hugging-Face-Adressen auf „main“ (spätere Änderung dort hätte jeden neuen Download scheitern lassen). Jetzt SHA-256 für alle Dateien, fester Stand je Ablage, bei falscher Prüfsumme verwerfen, einmal neu laden, dann Laien-Meldung | PC, Hausserver, Android, iPhone | `test_p60_*`, `test_p38_*`, Werte aus `models-pruefsummen.yml` |
| P2026-12-61 | L6: PC-Oberfläche ohne dunkles Design. Folgt jetzt der Systemeinstellung, Kontrast ≥ 4,5 : 1 hell und dunkel, keine fest hellen Flächen ohne dunkle Fassung | PC | `test_p61_*` (Browser, Bilder hell/dunkel) |
| P2026-12-62 | M3: fehlender Chat-Hinweis des Meeting-Bots stand nur im Status, nicht im Protokoll. Jetzt Vermerk im Dokument (gesendet / nicht gesendet), am PC und am Handy gleich | Hausserver, PC, Android | `test_p62_*` |
| P2026-12-63 | Laienprüfung S1: Teilnehmernamen (größter Qualitätshebel) wurden bei „Automatisch verarbeiten“ nie abgefragt. Jetzt Etikett „Wer ist dabei?“ auf dem Aufnahme-Bildschirm mit Vorschlägen (gleiche Vorlage, Stimmprofile, frühere Besprechungen) | Android | `ParticipantsTest`, design-shots (05-aufnahme) |
| P2026-12-64 | Laienprüfung S3: Besprechungskopf nahm den halben Bildschirm ein, bei 200 % Schrift Reiter „Proto… Trans…“. Jetzt „Ort & Leitung“ als Etikett in der Etikettenzeile, Umbenennen-Hinweis nur bei unbenannten Sprechern, Reiter schrumpfen gemeinsam bis Normalgröße | Android | `UiFlowTest.meeting_templateChipAndMenu…` (headerDetails), design-shots (06, 8-schrift-200) |
| P2026-12-65 | Laienprüfung M1: Einführung begann nach Neustart wieder bei Seite 1, solange Modelle fehlten (App sagt „Sie können die App verlassen“). Jetzt gilt sie ab Download-Start bzw. „Später einrichten“ als erledigt, Startseite zeigt den Download-Hinweis | Android | von Hand: Download starten, App schließen, neu öffnen → Startseite |
| P2026-12-66 | Laienprüfung M2: „Notiz einsprechen“ war auffälliger als der unbeschriftete Aufnahme-Knopf (gleiches Symbol). Jetzt Knopf mit „Aufnehmen“, Notiz dezent mit eigenem Symbol | Android | design-shots (02/03) |
| P2026-12-67 | Laienprüfung M3: Teilen-Blatt mit „Anonymisiert“ und „Geschwärzt exportieren“ nebeneinander, Fachformate gleichrangig. Jetzt ein Schalter „Namen schwärzen“ + „Genau auswählen …“, Fachformate (Markdown, Untertitel, SVG) eingeklappt | Android | `UiFlowTest` (shareTechFormats, shareRedacted) |
| P2026-12-63 | Handy (S23+): Verarbeitung schien im vierten Schritt „Aufgaben“ zu hängen. „Schreibe Protokoll und Aufgaben …“ enthielt „Aufgaben“, daher war „Protokoll“ sofort abgehakt; der Balken zählte Tokens gegen die Höchstlänge und blieb bei ~60 % stehen. Jetzt drei echte Schritte, Phase nach Fortschrittswert (auch in anderen Sprachen), zeitproportionaler Balken mit Restzeit | Android | `LlmEtaTest`, `ProtocolGeneratorTest.generatorReportsEtaWhileWriting` |
| P2026-12-68 | Laienprüfung M6: PC-Oberfläche hatte keine Suche über Besprechungen. Jetzt Suchfeld über der Liste (alle Wörter, Groß/klein und Umlaute egal, Titeltreffer zuerst, Fundstelle mit Ausschnitt) | PC | `pc/tests/test_suche.py` (test_p68_*) |
| P2026-12-69 | Laienprüfung L5: Aufgaben-Übersicht zeigte Herkunft als lange Zeile. Jetzt „TT.MM. · Titel“ (fremdes Jahr mit Kurzjahr) | Android | `TaskDateTest` |
| P2026-12-70 | Laienprüfung M4: Mehr-Blatt einer Besprechung war sehr lang. Jetzt nur die häufigen Aktionen sichtbar, Seltenes (Mindmap, Vorlage, Sprache, Ersetzen, Verlauf, neu erstellen …) unter „Weitere Aktionen“ | Android | `UiFlowTest` (moreActions über `expandMoreActionsFor`), design-shots |
| P2026-12-71 | Laienprüfung M5: Handywechsel war in „Datenschutz“ versteckt. Jetzt eigener Einstellungsbereich „Sichern & Handywechsel“ mit Schritten fürs alte und neue Handy | Android | `UiFlowTest` (openSettings(„sichern“), backupAll/restoreAll), design-shots |
| P2026-12-72 | Laienprüfung M7: Einstellungen textlastig. Erklärungen höchstens zwei Zeilen mit „Mehr anzeigen“ (`SettingHint`) | Android | design-shots (Einstellungen, 200 % Schrift) |
| P2026-12-73 | Laienprüfung S2: iPhone schloss die Daten vom Backup aus und hatte kein Sichern → Handywechsel verlor alles. Jetzt „Sichern & Handywechsel“: Ordner mit Besprechungen, Ordnern, Einstellungen sichern (Dateien-App) und übernehmen (fehlende Besprechungen, Server/App-Sperre nicht übernommen) | iPhone | ios.yml (Bauen), von Hand: Sichern → neues Gerät übernehmen |
| P2026-12-74 | Laienprüfung L8: Fehlerkarte bot bei fehlenden Modellen nur „Erneut versuchen“ (sinnlos). Jetzt „KI-Modelle laden“; „Absturzbericht“ heißt überall „Fehlerbericht“ | Android | `FriendlyErrorTest`, von Hand |
| P2026-12-75 | Fund David (S23+, 13.12.): „Neuer Ordner“ bei „Notiz einsprechen“: Ordnerart „Gremium“ wurde in fester Dreierreihe gequetscht und brach Buchstabe für Buchstabe um. Jetzt FlowRow (auch Beschluss-Status, Einwilligung, GDT-Optionen, Ordner-Übersicht); Prüfung verbietet Chips in fester Row | Android | `vertriebsreife_check.py` (Etiketten brechen um), design-shots (17/18) |
| P2026-12-76 | Fund David (13.12.): Suchfeld der Startseite unter der Notiz-Karte übersehen; iPhone-Suche erst nach Herunterziehen sichtbar. Jetzt Suche als erster Eintrag der Startseite, iPhone-Suchfeld immer sichtbar | Android, iPhone | design-shots (03-start-liste), von Hand iPhone |
| P2026-12-77 | Prüfung 20.12. (T4): Update von einer älteren Version nie geprüft – alle Tests installierten frisch | Android | e2e.yml „Update von älterer Version“ (`scripts/e2e/update.sh`: Demo-Stand 06.12. mit Daten → neue Version darüber; Besprechungen, Einstellungen, Dateien, Modelle bleiben; neue Version verarbeitet mit vorhandenen Modellen) |
| P2026-12-78 | Prüfung 20.12. (T11): Mutationstest „Schwärzen“ nur 72 % (229 Mutanten): Grenzwerte bei Namen, abgewählte Fundstellen, Kurz-/Langformen, Sprechernamen, Vorschlagsliste ungetestet | PC (gleiche Regeln wie Android) | `pc/tests/test_schwaerzen_luecken.py` |
| P2026-12-79 | V1: Beendete Android die App mitten in der Verarbeitung, begann alles von vorn und erst nach „Erneut versuchen“. Jetzt Zwischenstand (Sprechererkennung + erkannte Textfenster) und einmal automatisches Fortsetzen beim Öffnen; ein zweiter Abbruch bleibt stehen (keine Endlosschleife) | Android | `ResumeCheckpointTest`, `AutoResumeTest`, e2e Härtetest B („[Fortsetzen] …“) |
| P2026-12-80 | V2: Kein Hinweis auf die Akku-Einschränkung (Samsung „Apps im Tiefschlaf“), die lange Verarbeitungen abbricht. Jetzt Hinweis mit Knopf zu den App-Einstellungen bei langen Besprechungen und nach einem Abbruch | Android | Handprüfung (Systemeinstellung nur auf dem Gerät) |
| P2026-12-81 | V3: Benutzte ein Anruf oder eine andere App das Mikrofon, nahm Android nur Stille auf, ohne Warnung (nur im Telefonat-Modus erkannt). Jetzt rote Meldung auf dem Aufnahme-Bildschirm (`isClientSilenced`) | Android | Handprüfung (echter Anruf, Sprachassistent) |
| P2026-12-82 | K1 (Fable 20.12.): Die iPhone-Sicherung („Alles sichern“) enthielt die Hausserver-Kopplung samt Zugangsschlüssel in Klartext. Jetzt ohne `server` und mit `appLock=false` (`BackupFiles.sanitizedSettings`), kaputte Einstellungen werden nicht roh kopiert | iPhone | `BackupFilesTests.testSettingsWithoutPairingAndLock`, `testBrokenSettingsAreNotCopied` (ios.yml) |
| P2026-12-83 | K3 (Fable 20.12.): Brach „Sicherung übernehmen“ beim Kopieren ab, blieb ein halber Besprechungsordner liegen, der danach für immer als „schon da“ übersprungen wurde. Jetzt Kopie in Zwischenordner + Umbenennen, Reste werden gelöscht | iPhone | `BackupFilesTests.testCopyLandsComplete`, `testFailedCopyLeavesNothing` (ios.yml) |
| P2026-12-84 | K2 (Fable 20.12.): „Sicherung übernehmen“ kopierte im Hauptthread, die App fror bei vielen Aufnahmen ein. Jetzt im Hintergrund, Knopf zeigt „Bitte warten …“ und ist gesperrt | iPhone | Handprüfung (echtes iPhone mit großer Sicherung); Kompilieren in ios.yml |
| P2026-12-85 | K7 (Fable 20.12.): Am PC wurde eine Modelldatei erst umbenannt und dann geprüft. Endete das Programm während der Prüfung, galt eine ungeprüfte Datei für immer als installiert. Jetzt Prüfung der „.part“-Datei (auch beim Entpacken), dann umbenennen | PC | `test_p85_pc_prueft_vor_dem_umbenennen` |
| P2026-12-86 | K8 (Fable 20.12.): Ein beschädigtes Archiv blieb am PC liegen und wurde bei jedem neuen Versuch wieder benutzt. Jetzt gelöscht und neu geladen | PC | `test_p86_pc_kaputtes_archiv_wird_geloescht` |
| P2026-12-87 | K12 (Fable 20.12.): PC-Suche zeigte bei vielen Umlauten oder Leerzeilen vor dem Treffer eine falsche Textstelle. Jetzt Position im Original (Zuordnung beim Umformen), Leerzeilen zusammengezogen, Beginn nicht mitten im Wort | PC | `test_p87_ausschnitt_zeigt_die_richtige_stelle` |
| P2026-12-88 | K13 (Fable 20.12.): PC-Suche zeigte höchstens 50 Treffer ohne Hinweis, Liste wurde nicht erneuert, wenn eine Besprechung fertig wurde. Jetzt Hinweis „Weitere Treffer gefunden …“ und neue Suche bei Änderung der Liste | PC | `test_p88_mehr_treffer_als_angezeigt_wird_gemeldet` |
| P2026-12-89 | K10 (Fable 20.12.): Restzeit am Handy: „gleich fertig“ minutenlang, wenn die Antwort länger wurde als geschätzt; Minuten ohne Obergrenze; nach Paketwechsel Tempo des alten Pakets. Jetzt Schätzung anheben, „gleich fertig“ erst unter 15 s, „noch über 60 Min.“, Tempo je Paket | Android | `LlmEtaTest` |
| P2026-12-90 | K4 (Fable 20.12.): iPhone-Sicherung in iCloud Drive: noch nicht geladene Dateien (Platzhalter) ließen Besprechungen stillschweigend fehlen. Jetzt Download anstoßen und warten, koordiniert lesen; Kopie mit Platzhaltern zählt als „nicht lesbar“ (Hinweis, erneuter Versuch übernimmt nur Fehlendes) | iPhone | `BackupFilesTests.testICloudPlaceholders` (ios.yml), von Hand: echtes iPhone mit iCloud Drive |
| P2026-12-91 | K5/K6 (Fable 20.12.): iPhone-Sichern: unverschlüsselte Kopie blieb nach Abbruch im Zwischenspeicher; Übernehmen ersetzte eigene Wörter ohne Rückfrage und die Kopplung dieses iPhones; Meldung nannte die Listenzahl statt der gesicherten; Hinweis ohne „Teams“. Jetzt aufräumen (Start, vor/nach dem Sichern), Rückfrage, Wörter zusammenführen, eigene Kopplung bleibt, echte Zahl | iPhone | `BackupFilesTests.testWordsAreMerged`, Kompilieren in ios.yml |
| P2026-12-92 | K14/K15 (Fable 20.12.): „Wer ist dabei?“ und „Mehr anzeigen“ ohne Rolle Schaltfläche und unter 48 dp; Tipp auf einen Namen löschte ihn. Bei 200 % Schrift „Besprech…“ im Reiter, „Suchen oder…“, „Wer ist dabei?“ unter dem sichtbaren Bereich, Bild „19-einstellungen-sichern“ zeigte die Übersicht. Jetzt Schaltflächen ≥ 48 dp, Name antippen = ändern, Entfernen nur über ×, Reiter verkleinern sich gemeinsam, Suchtext zweizeilig, „Wer ist dabei?“ als erstes Etikett, kleinere Wellenform bei großer Schrift, Bildtest scrollt | Android | design-shots (03-start-liste, 05-aufnahme, 19-einstellungen-sichern bei 200 %), von Hand |
| P2026-12-93 | K11 (Fable 20.12.): Prüfsummenrechnung (bis 5 GB) nicht abbrechbar; am iPhone blieb nach App-Ende eine „.pruefen“-Datei bis 2,4 GB liegen. Jetzt Abbruch während der Prüfung (Datei bleibt zum Fortsetzen), iPhone räumt beim Start auf | Android, iPhone | `ChecksumCancelTest` |
| P2026-12-94 | K9 (Fable 20.12.): Ein falscher Prüfsummenwert hätte den Download für alle Kunden gesperrt; die Werte wurden nie gegen die festen Stände geprüft, von denen die Apps laden. Jetzt Abgleich mit Hugging Face („X-Linked-Etag“) und GitHub-Releases („digest“) bei jeder Katalogänderung; Handy/iPhone müssen dieselben Stände nutzen wie der PC | alle | models-pruefsummen.yml (`scripts/pruefsummen_abgleich.py`) |

Ohne automatischen Test behoben (nur auf dem Gerät prüfbar, in die Handprüfung aufgenommen): iPhone-Pause bleibt
nach Anruf/Kopfhörerwechsel pausiert; App-Sperre verdeckt Inhalte im App-Wechsler (Android) und schließt offene
Blätter (iPhone); App-Sperre liegt am Android-Handy auch über offenen Blättern/Dialogen (P2026-12-18), Erinnerungen
und Benachrichtigungen zeigen bei aktiver Sperre keine Titel, Namen oder Aufgabentexte; Kopien vom Teilen werden mit der Besprechung gelöscht; „Alles löschen“ wartet auf das Ende der
laufenden Verarbeitung; Speichern mit `fsync`; Demo-Startparameter nur im Simulator.
Ebenso aus der Fable-Schlussprüfung (12.12.): Handywechsel „Alles sichern“/„Sicherung übernehmen“ in Datenschutz &
Sicherheit (P2026-12-48, Android, Ordnerauswahl nur auf dem Gerät prüfbar); „Erledigt“ in Erinnerungen nur ohne
Sperre; Löschen einer Besprechung mit Markierung (Abbruch mittendrin wird beim nächsten Start zu Ende geführt);
„Team verlassen“ meldet sich auch am Server ab (Android, iPhone); Team-Antworten höchstens 64 MB.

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
| T3 Anrede „Sie“ (Android, iPhone, PC, Hausserver-Seite, Store-Texte) | `vertriebsreife_check.py` | schnell.yml |
| T4 einheitliche Begriffe („Erneut versuchen“, „Handy“, „Protokoll“) | `vertriebsreife_check.py` | schnell.yml |
| T5 Fehlermeldungen ohne Technik (Download, Verarbeitung, Export, PC-Server) | `DownloadPolicyTest`, `FriendlyErrorTest`, `test_vertriebsreife.py`, `vertriebsreife_check.py` (keine rohe Ausnahmemeldung in Hinweisen) | build.yml, pc.yml, schnell.yml |
| T7 einheitlich gendern („Kolleginnen und Kollegen“, kein „:innen“, „/innen“) | `vertriebsreife_check.py` | schnell.yml |
| Keine überholten Aussagen („100 % offline“, „verlassen nie das Gerät“, „kein Abo“) | `vertriebsreife_check.py` | schnell.yml |
| L5 Kontrast hell/dunkel (WCAG AA 4,5 : 1, alle Flächen, Sprecherfarben) | `vertriebsreife_check.py` | schnell.yml |
| R2/R10 Dateinamen (Windows, Emoji, 80 Zeichen) auf Handy, PC, iPhone | `ExportContentTest`, `test_vertriebsreife.py`, `testP23*` | build.yml, pc.yml, ios.yml |
| R8 doppelter Import | `DuplicateImportTest` | build.yml |
| R9 Sommerzeit, Datumsgrenzen | `DateResolverTest`, `RetentionTest` | build.yml |
| J1 Lizenzliste vollständig | `test_lizenzliste_nennt_alle_modelle_und_bibliotheken` | pc.yml |
| J2 Rechtstexte in Android, iPhone und PC | `vertriebsreife_check.py` | schnell.yml |
| J4 Platzhalter im Impressum/Datenschutz | Sperre in `store.yml` und `pc.yml` (bricht ab) | store.yml, pc.yml |
| Löschfristen (App, PC, Hausserver) | `RetentionTest`, `DatenschutzTest`, `test_datenschutz.py`, `DatenschutzParitaetTest` | build.yml, pc.yml |
| Schwärzung vollständig (Notizen, Fotos, Export) | `RedactorTest`, `RedactionLeakTest`, `SaveRedactionTest`, `test_saveredact.py`, P2026-12-04/-07 | build.yml, pc.yml |
| Keine Besprechungsinhalte im Logbuch (App, iPhone, Hausserver) | `vertriebsreife_check.py`, `test_p06_*` | schnell.yml, hausserver.yml |
| Große Schrift, Querformat, Dunkelmodus, Englisch (Bilder) | design-shots.yml erzeugt die Bilder | von Hand ansehen |

**Bleibt Urteil** (Schlussprüfung, Mensch oder unabhängiger Code-Check): Design-Eindruck und Bilder durchsehen,
Laien-Bedienung (L1–L3, L6), verständliche Wortwahl (T6), neue Funktionen seit der letzten Freigabe, Code-Check
auf Angriffe und Datenreste, Rechtstexte inhaltlich (J3), Handprüfung auf dem echten Gerät (abnahmetest.md
Abschnitt 6). Neue automatisierbare Funde kommen als Prüfung in `vertriebsreife_check.py` oder als Regressionstest.
