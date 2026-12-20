# Abnahmetest Protokoll KI (Handy, PC, Hausserver)

Ziel: Vor jeder Auslieferung belegen, dass alles funktioniert, was ein Kunde benutzt – und dass die
typischen Reklamationsgründe (Datenverlust, Absturz, hängende Verarbeitung, falsche Namen/Aufgaben,
kaputter Export, Löschfrist löscht falsch, Freigabe/Schwärzen gibt Daten preis) automatisch geprüft sind.

Stand: Branch `abnahme` (von `integration` a6b1250), 05.12.2026.

Ergänzend vor jeder fertigen Version: die **Vertriebsreife-Prüfung** ([vertriebsreife.md](vertriebsreife.md)) für
alles, was hier nicht automatisch geprüft wird (Texte, Laien-Bedienbarkeit, Randfälle, Recht/Lizenzen).

## 1. Ablauf einer Abnahme

| Schritt | Was | Wie starten | Dauer | Muss grün sein |
|---|---|---|---|---|
| 1 | Unit-Tests App (JVM) + Release-APK + Modell-Links | `build.yml` (bei PR/Push automatisch) | ~25 min | ja (Modell-Links: nur 404/403/410/401 rot, 429/5xx Warnung) |
| 2 | Emulator-Ende-zu-Ende, alle Läufe | `e2e.yml` per Dispatch ohne `nur` | ~2 h | ja, außer „Stress-Szenarien“ (Messung, `continue-on-error`) |
| 3 | PC-Programm Windows + Linux: pytest, Bauen, E2E mit echten Modellen, Smoke-Test | `pc.yml` | ~60 min | ja |
| 4 | Hausserver + Mietserver: pytest, E2E Koppeln/Senden/Abholen/Löschen, Mandantentrennung | `hausserver.yml` | ~40 min | ja |
| 5 | Protokollqualität (Host-Bewertung) | `quality-eval.yml` | ~60 min | Vergleich mit letzter Freigabe |
| 6 | Echte Handys (Firebase Test Lab) | `real-devices.yml`, siehe Abschnitt 5 | ~45 min je Gerät | ja |
| 7 | Handprüfung auf einem echten Handy | Abschnitt 6 | ~45 min | ja |

Lokal (PC): `cd pc && PK_BOT_CHROMIUM=<chromium> python3 -m pytest -q` (05.12.: 459 bestanden, 7 übersprungen
– die übersprungenen brauchen echte Modelle oder Windows und laufen in `pc.yml`).

## 2. Abdeckungsmatrix

Legende: **A** automatisch in der CI · **T** teilweise · **H** nur Handprüfung · **–** Lücke.
Abkürzungen: *Unit* = `app/src/test` (JVM, in build.yml) · *Gerät* = `app/src/androidTest` (Emulator, e2e.yml
„Gerätetests“) · *E2E* = `scripts/e2e/*.sh` (e2e.yml) · *PC* = `pc/tests` (pc.yml) · *HS* = hausserver.yml ·
*FTL* = Firebase Test Lab (real-devices.yml).

| Funktion | Handy | PC | Abdeckung durch | Stand |
|---|---|---|---|---|
| Aufnahme (Start/Stopp, Hintergrund, Bildschirm aus, Anruf, Speicherdruck) | A | T | E2E stress.sh A; Gerät PlatformTest `recorder_testSource_recordsFileExactly…`; PC test_core | Anruf nur simuliert (`am`), echter Anruf: H |
| Aufnahme nach Abschuss (kill -9) erhalten, WAV-Kopf repariert | A | A | E2E stress.sh A, edge.sh; Gerät `meetingRepository_initRepairsInterruptedRecording`; PC test_core | |
| Live-Mitschrift, Live-Sprecher, Untertitel | A | T | E2E edge.sh „Live“, live_long.sh (30 min); Gerät LiveTranscriptUiTest, `liveTranscript_duringRecording_reusedWindows…`; Unit LiveWordsTest, LiveSpeakersTest | |
| Live-Fenster nach Abschuss weiterverwenden | A | – | E2E edge.sh „Live/Abschuss“ | stabilisiert (s. 4.2) |
| Transkript (Deutsch, Parakeet) | A | A | E2E scenarios.sh (Stichwörter, Reihenfolge, keine Dopplungen); Gerät ModelPipelineTest; PC test_parakeet | |
| Sprecher erkennen, zuordnen, Stimmprofile | A | A | E2E check.py (Sprecherzahl); Unit SpeakerNamingTest, SpeakerNamingParityTest (PC: test_sprechernamen.py), SpeakerLinkerTest, VoiceMathTest; Gerät `voiceProfiles_*` | |
| Protokollarten (Wort-/Ergebnisprotokoll, Vorlagen Verein/Fall/Übergabe …) | A | A | E2E scenarios A/B (je Vorlage); Unit ProtocolGeneratorTest, TemplatePacksTest, CustomTemplatesTest; Gerät UiFlowTest `meeting_templateChip…`, `settings_customTemplate…`; PC test_templates, test_org_templates | |
| Aufgaben (Verantwortliche, Fristen, Folgesitzung erledigt) | A | A | E2E check.py („Aufgabe für X zugeordnet“, erledigte Aufgaben aus Vorsitzung); Unit DateResolverTest, KomfortLogicTest; Gerät UiFlowTest `tasks_*`; PC test_context | |
| Fachbegriffe, „Fachbegriffe genauer“ | A | A | E2E „Fachbegriffe · Lange Besprechung“; Gerät `processingService_fachbegriffeGenauer…`; Unit Fach*Test, VocabularyTest; PC test_fach*, `pc.yml` E2E mit Zusatzpaket | |
| Branchen-Fassungen / weitere Fassungen | A | A | Unit VersionsTest, BranchenarbeitTest; Gerät UiFlowTest `meeting_branchDeadlines…`; PC test_versions, test_branchenarbeit | |
| Assistent, Wochenübersicht, Vorlagenpakete | A | A | Unit AssistentParityTest, AgendaCoverageTest; Gerät UiFlowTest `assistant_briefingAndWeekly…`; PC test_assistent | |
| Fragen an Besprechungen (Suche/Antwort mit Quellen) | A | T | Gerät `askEngine_*` (beide Klassen); Unit AskPromptTest, MeetingSearchTest | |
| Belege je Satz | A | A | Unit BelegeTest, EvidenceExportTest; Gerät UiFlowTest `meeting_evidenceMarkPerSentence…`; PC test_belege | |
| Schwärzen (Export, Vorschau) | A | A | Unit RedactorTest (29), **RedactionLeakTest (neu: jedes Textfeld)**; Gerät UiFlowTest `meeting_consentCheckedShowsChip_redactedExportIsShared`; PC test_datenschutz | |
| „Beim Speichern schwärzen“ | A | A | Unit SaveRedactionTest, **RedactionLeakTest**; Gerät `settings_redactOnSave…`; PC test_saveredact (Parität) | |
| Freigabe, Unterschrift, Sperre, Verlauf | A | A | Unit FreigabeTest, HistoryTest, ContentHashTest, ApprovalExportTest; Gerät `approval_signAndApprove…`; PC test_freigabe | |
| Einwilligung / Aufnahme-Hinweis | A | A | Unit ConsentNoteTest; Gerät KomfortUiTest `consentNotice_*`, UiFlowTest `meeting_consentChecked…`; PC test_datenschutz | |
| Löschfristen (Audio / ganze Besprechung, ausgenommen: Freigabe, „behalten“, laufend) | A | A | Unit RetentionTest (Grenzen, Zukunftsdatum, Überlauf); Gerät PlatformTest `retention_*` (3); PC test_datenschutz_paritaet (gleiche Regeln, inkl. Importe) | Importe zählen ab Importdatum (7.1, behoben) |
| Export TXT/MD/DOCX/PDF(-A), Untertitel, Kalender, Mindmap, Audio | A | A | Unit ExportContentTest, Subtitles/CalendarIcs/MindmapTest; Gerät PlatformTest `exporter_everyFormat…` (normal + geschwärzt), `audioExport_*`, `privacyReport_isValidPdf` | |
| Import Audio/Video | A | A | Gerät `audioImporter_*`; E2E alle Szenarien (Import-Weg), long.sh (2 h); PC test_compressed_audio | |
| Import alter Protokolle (PDF/DOCX/TXT) | A | T | E2E docs.sh; Gerät `importer_*`, `importedDocx_processesToDone…`; Unit DocumentTextTest | |
| Austausch Handy ↔ PC (.protokoll) | A | A | Unit PcPackageTest; PC test_parity | |
| Sprachen (Oberfläche + Besprechung): de, en, pl, tr, ru, uk, ar … | A | A | E2E „Englisch“, „Weitere Sprachen“ (pl, tr); Gerät UiFlowTest `englishUi_*`, `otherUiLanguages_*` (tr, ar RTL); Unit SprachenTest, TextsTest, EnglishProtocolTest; PC test_sprachen, test_english | ru/uk/ar/fr/… nur Unit/PC, kein Audio-E2E |
| Sprachwechsel innerhalb einer Besprechung | T | A | Unit SprachenTest; PC test_sprachen | **Lücke**: kein Audio-E2E auf dem Handy (Branch `sprachen`) |
| Meeting-Bot / Online-Besprechung | – | A | PC/HS test_meetingbot (echter Chromium), test_online, test_online_echt | Handy: nicht vorgesehen |
| Anbindungen (Fachsysteme, Kalender, Hausserver-Anbindungen) | A | A | Unit FachsystemTest, CalendarPrefillTest; Gerät UiFlowTest `fachsystem_*`; PC test_anbindungen, test_pc_anbindungen; HS test_hausserver_anbindungen | |
| PC-Programm (Bauen, Installieren, Start) | – | A | pc.yml: PyInstaller/Inno Setup, .deb, AppImage, Smoke-Test, E2E Testbesprechung | Signatur nur mit Secrets |
| Hausserver, Gremienmodus, Mietserver (Mandanten) | A | A | HS test_hausserver (27), E2E Server-Prozess, mietserver-Job (Mandantentrennung, ohne Internet) | |
| Ordner/Schlagworte (Filter), Team | A | T | Gerät KomfortUiTest `listFilter_byTag…` | kein eigenes Team-Modul |
| Erinnerungen, Kachel, Widget | A | – | Gerät KomfortUiTest | |
| Fehlbedienung / Zufallsklicks | A | – | E2E monkey.sh (Android 9 + 14, je 1500 Aktionen); UiFlowTest `regenerate_warnsAboutManualEdits`, Drehen | |
| Speicher voll (Aufnahme, Import, laufende Aufnahme, Download) | A | T | E2E stress.sh D; Unit DiskSpaceTest; Download: Code-Prüfung `MIN_FREE_DURING_DOWNLOAD` | stabilisiert (s. 4.1) |
| Akku leer / Energiesparmodus | A | – | E2E stress.sh C; Gerät `powerStatus_*` | |
| Abbruch / Neustart / Absturz in jeder Phase | A | A | E2E edge.sh, stress.sh B; Gerät `processingService_cancelDuringTranscription…`, `transcriber_diarizationCancel…` | stabilisiert (s. 4.3) |
| Lange Aufnahmen | A | T | E2E long.sh (2 h Import, Heap < 400 MB), live_long.sh (30 min live), „Lange Besprechung“; FTL step3 | 4-h-Aufnahme: nur FTL-dauerN |
| Update von älterer Version (Daten, Einstellungen, Modelle bleiben; neue Version verarbeitet mit vorhandenen Modellen) | A | – | E2E update.sh (e2e.yml „Update von älterer Version“, baut die ältere Version aus `update_von`, Standard Demo-Stand 06.12.) | PC/iPhone: nur Handprüfung |
| Android 9, 10, 11, 12, 13, 14, 15, 16 | A | – | E2E je Version ein Szenario (**10, 12 und 16 neu**, Android 16 = API 36), Android 9 + 14 auch Härtetest/Klicktest | |
| Echte Geräte (Samsung, Pixel, Galaxy A, Xiaomi/Oppo/OnePlus) | A | – | FTL RealDeviceTest step1–5 (`auswahl=streng`: Hersteller mit strengem Akkusparen) | Kontingent 5/Tag, s. Abschnitt 5 |
| Modell-Download (Abbruch, Fortsetzen, Überlastung) | A | T | Unit **DownloadPolicyTest**, **HttpDownloadTest** (lokaler Testserver: Verbindung reißt mitten im Download ab, mehrfach, Server ohne Range, 429 mit Retry-After, 503, 401/403/404, Netz dauerhaft weg, 416); FTL step1 (echter Download) | |
| Modell-Links erreichbar | A | – | build.yml „Modell-Links prüfen“ (**jetzt mit Wiederholung bei 429/5xx**) | |
| Stress-Akustik (Hall, Fernmikrofon, Café, Straße, Durcheinander, 8 Sprecher) | Messung | – | e2e.yml „Stress-Szenarien“ (färbt nicht rot) | Fernmikrofon+Hall+Lärm: physikalische Grenze, s. 7.3 |

## 3. Lücken und Umgang damit

Nach Reklamationsrisiko geordnet:

1. **Sprachwechsel am Tisch (zwei Sprachen in einer Besprechung) auf dem Handy**: nur Unit-/PC-Tests, kein
   Audio-Szenario. Gehört zum Branch `sprachen`; dort ein gemischtes Szenario (z. B. de/tr) in
   `scenarios_ml.py` ergänzen und in e2e.yml „Weitere Sprachen“ aufnehmen.
2. **Echter Telefonanruf / Bluetooth-Headset während der Aufnahme**: im Emulator nur simuliert → Handprüfung.
3. ~~Modell-Download bei schlechtem Netz~~: geschlossen – `HttpDownloadTest` kappt die Verbindung gegen einen
   lokalen Testserver und prüft Fortsetzen per Range, 429/503 und endgültige Fehler.
4. ~~Android 16~~: geschlossen – Emulator-Lauf „Android 16“ (API 36) in e2e.yml; echte Geräte weiter per FTL.
5. **Weitere Besprechungssprachen (ru, uk, ar, fr, es, it …)** nur über Unit-/PC-Tests und Oberflächen-Test;
   Audio-E2E nur für de, en, pl, tr.
6. **4-h-Aufnahme live**: nur über FTL `live=dauer240` (Akku-Langtest) abgedeckt.

## 4. Untersuchte rote Prüfungen (Integration, 04.12.)

### 4.1 Härtetest Android 14: „[Speicher voll] Import: App weg oder Besprechung trotzdem angelegt“ (Run 47255191516)
Befund: Der Speicher wurde auf 29 MB frei gefüllt, der 57-MB-Import gelang aber **vollständig** (30 Min.,
„Bereit zur Verarbeitung“), App lief. Ein halber Import ist ausgeschlossen (die Besprechung wird erst nach
erfolgreichem Dekodieren angelegt). Ursache: Android gibt bei Speichermangel selbst Zwischenspeicher anderer
Apps frei (Play-Dienste u. a.), danach war wieder genug Platz. In allen anderen Läufen (z. B. 47164336860,
47186157234) kam die Meldung „Zu wenig Speicherplatz“. → **Test war flaky, App richtig.**
Behebung: `fill_disk` leert vorher alle Zwischenspeicher (`pm trim-caches`); gelingt der Import trotzdem
vollständig, wird das geprüft (Status RECORDED, volle Länge), die Besprechung entfernt und der Abbruch bei
vollem Speicher wiederholt.

### 4.2 Randfälle: „[Live/Abschuss] Live-Fenster nicht übernommen (wiederverwendet 0 von 3)“ (Run 47237592672)
Befund: Die Live-Fenster wurden mit Verstärkung 0,794 erkannt, die Verarbeitung der durch den Abschuss bei
54 s endenden Aufnahme bestimmte 1,0 (gerastert, eine Stufe daneben). Fenster werden absichtlich nur bei
exakt gleicher Verstärkung übernommen (`LiveWords.gainMatches`: sonst ändern sich einzelne Wörter), also
richtig neu erkannt; das Protokoll war fertig (9 Beiträge). Ob die Stufe kippt, hängt vom Abschusszeitpunkt
ab. → **Test war flaky, App richtig** (nur Rechenzeit, kein Datenverlust).
Behebung: Der Test akzeptiert Neuerkennung, wenn die Verstärkung nach dem Abschuss nachweislich eine andere
ist als die der Live-Fenster; bei gleicher Verstärkung muss weiterhin übernommen werden.

### 4.3 Gerätetests: `processingService_cancelDuringTranscription_isNotStuck_andRestartsCleanly` (Run 47255191516)
Befund: „meeting.json weicht vom Speicherstand ab“ – Speicher RECORDED (Abbruch), Platte noch TRANSCRIBING.
`MeetingRepository.save()` zeigt den neuen Stand zuerst im Speicher und schreibt danach unter derselben
Sperre; der Test las genau dazwischen. → **Wettlauf im Test.** Kunde: Ein Abschuss genau in diesen
Millisekunden führt beim Start zur Meldung „unterbrochen“ mit „Erneut versuchen“ (geprüft in stress.sh B),
kein Datenverlust.
Behebung: Vergleich unter `synchronized(MeetingRepository)`.

### 4.4 Modell-Links (build.yml) rot wegen HTTP 429 von huggingface
Behebung: `scripts/check_model_urls.sh` – nur 404/403/410/401 sind „kaputt“; 429/5xx/keine Verbindung werden
bis zu 6-mal mit wachsender Wartezeit (Retry-After beachtet, max. 60 s) wiederholt und bleiben sonst eine
Warnung. Selbsttest ohne Netz über `CHECK_CURL=<Ersatzprogramm>`.
Dabei gefunden und in der App behoben (`ModelManager.download`, `DownloadPolicy`):
- 401/403/410 wurden wie Netzfehler 4-mal wiederholt (~18 s je Datei); der Spiegel `models-v1` liegt im
  **nicht öffentlichen** Repo und antwortet 401 → jetzt sofort Ausweichen auf das Archiv.
- 429/503: Retry-After wird beachtet (max. 60 s) statt fester 3/6/9 s.
- Eine ohne Fehler vorzeitig beendete Verbindung galt als fertiger Download (abgeschnittenes Modell) → jetzt
  Fortsetzen per Range.

Der letzte Integrationslauf auf a6b1250 (Run 47483602261) war grün; die drei Fälle oben sind Zufallstreffer
und mit den Änderungen deterministisch.

## 5. Nötige Läufe auf echten Geräten (Firebase Test Lab, nicht automatisch gestartet)

Kontingent: 5 Geräte-Tests pro Tag (Spark-Tarif). Für die Abnahme an zwei Tagen:

| Tag | `auswahl` / `geraete` | `live` | `npu` | Zweck |
|---|---|---|---|---|
| 1 | `auswahl=standard` (Galaxy S23, Pixel, Galaxy A – wie im Workflow hinterlegt) | `lang` | `an` | Download echt, zwei Besprechungen bis Protokoll + Export, Live 4,7 min, NNAPI |
| 1 | `geraete=<Pixel mit Android 15>:35:standard` | `kurz` | `aus` | Android 15 (Vordergrunddienst-Zeitlimit) |
| 1 | `geraete=<Pixel mit Android 16>:36:standard` (falls im Katalog) | `kurz` | `aus` | neueste Android-Version |
| 2 | `geraete=dm1q:34:premium` | `dauer60` | `aus` | Akku/Wärme bei 60 min Live-Aufnahme |
| 2 | `geraete=<Gerät mit 4 GB RAM, Android 9–11>:28-30:kompakt` | `kurz` | `aus` | Untergrenze Speicher/alte Version |

Die genauen Modellkennungen liefert der Job „Handys auswählen“ (`gcloud firebase test android models list`).
Eingaben je Lauf: Workflow „Echte Handys (Firebase Test Lab)“ → Run workflow → Branch → Felder wie oben.
Grün heißt: RealDeviceTest step1–5 bestanden, Bericht im Artefakt `firebase-<modell>-<n>`.

## 6. Handprüfung (ein echtes Handy, ~45 min)

1. Frische Installation aus der Release-APK, Einrichtung, Modell-Download über WLAN; während des Downloads
   WLAN aus und wieder an → Download setzt fort.
2. Echte Besprechung 10 min mit drei Personen am Tisch, Handy in der Mitte; währenddessen einen echten Anruf
   annehmen und ein Bluetooth-Headset verbinden/trennen → Aufnahme läuft weiter. Während des Anrufs (und wenn
   der Sprachassistent startet) erscheint die rote Meldung „Das Mikrofon wird gerade … benutzt“; Android nimmt
   dann nur Stille auf, danach geht es von selbst weiter.
2a. Lange Verarbeitung (Besprechung ≥ 15 min): Hinweis „Damit Android die Verarbeitung nicht abbricht …“ erscheint,
   „App-Einstellungen öffnen“ führt zur App-Seite, nach „Nicht eingeschränkt“ verschwindet der Hinweis. App während
   der Verarbeitung über den App-Wechsler schließen → beim Öffnen läuft sie von selbst weiter (nicht von vorn).
3. Namen umbenennen, Aufgabe ändern, Protokoll freigeben und unterschreiben, geschwärzt als PDF teilen →
   im PDF stehen keine Klientennamen.
4. Sprache der Oberfläche auf Englisch und zurück; eine Besprechung mit zwei Sprachen (Deutsch + Türkisch)
   aufnehmen.
5. Löschfrist „Audio nach 1 Tag“ mit Uhr +2 Tage → nur Audio fertiger Besprechungen weg, Protokolle bleiben.
6. Speicher bis auf < 50 MB füllen → Aufnahme startet nicht, verständliche Meldung.
7. PC: Installer auf Windows 11 ausführen, .protokoll-Datei vom Handy öffnen, Export Word.

## 7. Offene Risiken

### 7.1 Löschfrist und importierte alte Protokolle
**Behoben (Möglichkeit B).** Importierte Protokolle (PDF/Word/Text) behalten das Sitzungsdatum für Liste und
Kopf, die Löschfrist zählt aber ab dem Import: neues Feld `importedAt` (nur bei Importen gespeichert,
rückwärtskompatibel, App und PC gleich: `retentionStart` / `core.retention_start`, Parität über
`datenschutz_paritaet.json`). Ältere Importe ohne Feld erhalten beim App-Start die Zeit der `meeting.json`
(letztes Speichern, also nie vor dem Import – lieber zu spät als zu früh gelöscht); ohne bekannten
Importzeitpunkt wird nie automatisch gelöscht (am PC gilt das für solche Importe dauerhaft). Ist eine
Frist aktiv, zeigt der Import einen Hinweis („… wird X Tage nach dem Import automatisch gelöscht …“).

### 7.2 Modell-Spiegel nicht öffentlich
`ModelCatalog.MIRROR` (Release `models-v1` im privaten Repo) antwortet 401. Die App weicht jetzt sofort auf
die Originalarchive (k2-fsa/GitHub) aus; dort wird auf dem Handy entpackt (langsamer, mehr Speicher). Für die
Auslieferung den Spiegel öffentlich machen (eigenes öffentliches Repo) oder entfernen.

### 7.3 Physikalische Grenze: Fernmikrofon + Hall + Lärm
Stress-Szenario `stress_fern_hall_laerm`: 84–94 % Wortfehler (Messung 03.12.). Nicht behebbar per Software;
in Handbuch und Vertrieb klar sagen: Handy in die Mitte des Tisches, kein Raum mit starkem Nachhall bei
Straßenlärm, bei großen Räumen externes Mikrofon.

### 7.4 Emulator ersetzt keine echten Geräte
Herstelleranpassungen (Samsung-Energiesparen, Xiaomi-Autostart) beenden Hintergrunddienste teils trotz
Vordergrunddienst. Nur über FTL und Handprüfung abgedeckt.
