# Protokoll KI für Windows und Linux

Das eigenständige PC-Programm zur Handy-App. Gleiche Vorlagen, gleiche KI-Anweisungen, komplett offline.

**Installieren** (alles unter [pc-latest](../../../releases/tag/pc-latest)):
- **Windows 10/11:** `ProtokollKI-PC-Setup.exe` herunterladen und öffnen. Keine Administratorrechte nötig.
- **Ubuntu, Linux Mint, Debian:** `protokoll-ki_….deb` herunterladen und doppelklicken (oder `sudo apt install ./protokoll-ki_*.deb`).
  Danach im Startmenü „Protokoll KI“.
- **Andere Linux-Systeme:** `ProtokollKI-x86_64.AppImage` herunterladen, Rechtsklick → Eigenschaften →
  „Als Programm ausführen“ erlauben, doppelklicken. Unter Linux öffnet sich das Programm als Fenster von
  Chrome/Chromium (falls vorhanden) oder im Standardbrowser; beenden über Einstellungen → „Programm beenden“.

Beim ersten Start erkennt das Programm Arbeitsspeicher, Prozessor und Grafikkarte und wählt selbst die schnellste
Einstellung bei bester Qualität: mit eigener Grafikkarte (ab 8 GB) das große Modell auf der Grafikkarte, sonst das
etwas kleinere, auf dem Prozessor doppelt so schnelle Modell. Dann lädt es einmalig die KI (2,5 bis 6 GB).
Danach braucht es kein Internet mehr.

## Drei Wege
1. **Nur Handy**: wie bisher in der App.
2. **Nur PC**: im Programm auf „Aufnehmen“ klicken (PC-Mikrofon) oder eine Audio-/Videodatei hineinziehen.
3. **Handy aufnehmen, PC auswerten**: in der App „Am PC auswerten“ tippen und die `.protokoll`-Datei per Quick Share
   oder USB-Kabel an den PC schicken. Das Programm findet sie im Download-Ordner von selbst. Das fertige Protokoll
   kann als `… (fürs Handy).protokoll` zurück in die App.

**Online-Besprechungen ohne Bot** (Teams, Zoom, Google Meet, Webex, Telefonate über ein Softphone): Knopf
„Online-Besprechung“. Das Programm nimmt Mikrofon und Systemton (was aus Lautsprecher oder Headset kommt) als
getrennte Spuren auf – niemand in der Besprechung sieht etwas davon. Die Mikrofonspur ist „Ich“ (eigener Name aus
den Einstellungen), nur die Systemtonspur wird nach Sprechern getrennt. Lautsprecher-Echo im Mikrofon wird erkannt
und entfernt, mit Kopfhörern entfällt es. Beim Start erinnert ein Hinweis an die Einwilligung der Teilnehmenden
(optional als Zeile im Protokollkopf). Nutzt Teams/Zoom/Webex/ein Softphone gerade das Mikrofon, schlägt die
Startseite die Aufnahme vor. Nach dem Stopp beginnt die Auswertung sofort.

Ergebnisse (Word, PDF, Markdown, Kalenderdatei `.ics` mit Aufgaben und nächstem Termin, Aufgabenliste `.csv`)
liegen in `Dokumente/Protokoll KI`. Anbindung an Kalender, Planner/Notion und KI-Assistenten (lokaler MCP-Server,
`ProtokollKI --mcp`) ohne Cloud: siehe [docs/anbindungen.md](../docs/anbindungen.md).

## Technik
Python, [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Parakeet-Spracherkennung wie die App, pyannote, Sprecher-Embeddings) und
`llama-server` aus [llama.cpp](https://github.com/ggml-org/llama.cpp), der nur auf `127.0.0.1` lauscht. Oberfläche als
lokale Webseite im eigenen Fenster (pywebview / WebView2). `pkpc/generator.py` ist ein Port von
`ProtocolGenerator.kt`; `tests/test_parity.py` stellt sicher, dass Prompts und Grammatiken wortgleich bleiben.

**Fachbegriffe genauer (nur PC, optional, +1 GB):** In den Einstellungen lässt sich ein Zusatzpaket laden
(Whisper turbo int8 aus den sherpa-onnx-Releases bzw. unserem Spiegel `models-v1`, dazu Silero-VAD). Ist es da und ein
Arbeitsfeld gewählt, gehen Sätze mit möglichen, aber nicht exakt erkannten Fachbegriffen ein zweites Mal durch Whisper,
mit den Kandidaten-Fachbegriffen als Prompt; die Whisper-Fassung zählt nur, wenn sie mehr Fachbegriffe exakt enthält
(`pkpc/fach_zweitdurchgang.py`, `pkpc/whisper_prompt.py`; Messung: `scripts/bench/fach_pc_mess.py`,
`.github/workflows/fach-pc-mess.yml`). Die Handy-App hat diesen Schritt nicht; die Paritätstests betreffen ihn nicht.
Ohne Paket läuft alles wie bisher.

**Online-Besprechung (`pkpc/online.py`, `pkpc/zweispur.py`):** Aufnahme über [soundcard](https://github.com/bastibe/SoundCard)
(BSD-3, reines Python über cffi): Windows WASAPI-Loopback, Linux Monitorquelle von PulseAudio/PipeWire. Nach dem Stopp:
Versatz je 30-s-Block per GCC-PHAT, Echo-Kopplung je Frequenzband, eigene Sprache = Mikrofonenergie über dem geschätzten
Echo (auch beim Doppelsprechen), Echo-Dämpfung, Mischung für Wiedergabe/Handy-Paket. Erkannt werden beide Spuren getrennt
(`Processor._online_transcribe`). Tests: `tests/test_online.py` (synthetische Zwei-Spur-Aufnahmen: Echo, Kopfhörer,
Doppelsprechen, Versatz), `tests/test_online_echt.py` (echte Modelle), in CI zusätzlich echte Aufnahme über einen
PulseAudio-Null-Sink (`PK_LOOPBACK_TEST=1`).

Entwickeln: `pip install -r requirements.txt`, dann `python run.py` (Fenster) oder `python run.py --cli datei.wav`.
Gebaut wird per GitHub Actions (`.github/workflows/pc.yml`) auf Windows und Linux (`tools/build_linux.sh`),
jeweils mit Ende-zu-Ende-Test einer Testbesprechung.
