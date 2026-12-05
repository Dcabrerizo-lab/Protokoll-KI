# Anbindungen: Kalender, Aufgabenlisten und KI-Assistenten – ohne Cloud

Andere Diktier-Apps schicken Protokolle über ihre Cloud an Kalender, Notion, Slack oder Zapier.
Protokoll KI macht es umgekehrt: **Alles bleibt auf dem PC (bzw. im Haus).** Anbindungen sind
Dateien oder ein lokaler Dienst, den nur Programme auf demselben PC erreichen. Daten verlassen das
Haus nur, wenn jemand sie bewusst weitergibt – etwa eine Datei in einen Cloud-Kalender importiert
oder einen Cloud-Assistenten fragt.

Gilt für die PC-Version (`pc/`). Die Android-App exportiert bisher PDF, Word, Markdown und Text.

## 1. Kalender (`.ics`)

Gibt es Aufgaben mit Frist oder einen erkennbaren Folgetermin, legt das Programm neben Word, PDF und
Markdown eine Datei `<Titel>-Termine.ics` in den Ergebnisordner (`Dokumente/Protokoll KI/<Datum Titel>/`).
In der Oberfläche öffnet **📅 Termine** sie mit dem Standard-Kalenderprogramm.

Inhalt (iCalendar nach RFC 5545): je Aufgabe mit Frist ein ganztägiger, nicht blockierender Eintrag
„Frist: …“ (mit Verantwortlicher/m und Wortlaut der Frist), dazu der Folgetermin, wenn das Protokoll
einen nennt (mit Uhrzeit eine Stunde, sonst ganztägig). Feste Kennungen (UID) sorgen dafür, dass ein
erneuter Import vorhandene Einträge aktualisiert statt sie doppelt anzulegen.

So geht der Import:

- **Outlook (klassisch, Windows):** Doppelklick auf die Datei oder *Datei → Öffnen und exportieren →
  Importieren/Exportieren → iCalendar-Datei (.ics)*.
- **Apple Kalender:** Doppelklick.
- **Thunderbird:** *Termine und Aufgaben → Importieren*.
- **Google Kalender:** *Einstellungen → Importieren & Exportieren*.
- **Nextcloud im Haus:** Kalender-App → *Importieren* – eine Lösung ganz ohne fremde Cloud.

> Datenschutz: Importieren Sie in einen Cloud-Kalender (Microsoft 365, Google, iCloud), liegen
> Aufgabentexte, Namen und Fristen danach bei diesem Anbieter. Bei Klienten-Besprechungen vorher
> prüfen, ob das zulässig ist.

## 2. Aufgabenliste (`.csv`) für Excel, Planner, Notion

Bei Protokollen mit Aufgaben ebenfalls im Ergebnisordner: `<Titel> (Aufgaben).csv`, in der Oberfläche **📊 Aufgaben (CSV)**.
UTF-8 mit BOM und Semikolon – deutsches Excel öffnet die Datei per Doppelklick richtig (Umlaute,
Spalten). Spalten: Nr., Aufgabe, Verantwortlich, Frist (Wortlaut), Fällig am (TT.MM.JJJJ),
Fällig (ISO, JJJJ-MM-TT), Erledigt, Besprechung, Datum der Besprechung, Aufgaben-ID.
Zellen, die mit `=`, `+`, `-` oder `@` beginnen, bekommen ein `'` davor, damit Excel nichts als
Formel ausführt.

- **Excel:** Doppelklick. Mehrere Besprechungen: Dateien untereinander kopieren oder über
  *Daten → Aus Ordner* den ganzen Ergebnisordner zusammenführen (Power Query, läuft lokal).
- **Notion:** *Importieren → CSV* legt eine Datenbank an; die Spalte „Fällig (ISO)“ als Datum wählen.
- **Microsoft Planner / To Do:** kein direkter CSV-Import. Über Excel (Tabelle → Planner-Vorlage)
  oder einen lokalen Power-Automate-Desktop-Ablauf.

Auch hier gilt: Notion und Planner sind Cloud-Dienste. Der Import ist eine bewusste Weitergabe.

### Ohne Cloud automatisieren (statt Zapier/Webhook)

Der Ergebnisordner ist die Schnittstelle. Jedes Protokoll ist ein eigener Unterordner mit
`.md`, `.ics`, `.csv`, `.docx`, `.pdf`; bei Änderungen (Namen, Aufgaben abgehakt) werden die
Dateien neu geschrieben. Darauf lässt sich lokal aufbauen:

- **Wissensablage wie Notion, aber lokal:** Den Ordner `Dokumente/Protokoll KI` als
  Obsidian-Tresor (oder in einem anderen Markdown-Programm) öffnen. Die `.md`-Dateien sind
  durchsuchbar, verlinkbar, mit Mindmap (Mermaid).
- **Teamablage im Haus:** Den Ordner auf ein Netzlaufwerk/NAS oder eine Nextcloud im Haus
  synchronisieren. Kalender und Aufgaben dort aus den `.ics`-Dateien importieren.
- **Eigene Skripte:** Ein geplanter Task (Windows-Aufgabenplanung, cron) liest neue
  `*(Aufgaben).csv` und schreibt sie z. B. in eine gemeinsame Excel-Liste auf dem Netzlaufwerk.
- **Handy → PC:** Der PC übernimmt `.protokoll`-Dateien aus dem Download-Ordner von selbst
  (Quick Share/USB); die Ergebnisse landen danach automatisch im Ergebnisordner.

Wer Inhalte aktiv an Dienste senden will (Outlook, To Do, Planner, Teams, Notion, Slack, E-Mail oder ein
eigener Webhook), kann das seit Dezember 2026 als abschaltbare Zusatzfunktion tun – ab Werk aus, nur nach
ausdrücklicher Bestätigung je Besprechung: siehe [hausserver-anbindungen.md](hausserver-anbindungen.md).

## 3. Lokaler MCP-Server für KI-Assistenten

Das [Model Context Protocol](https://modelcontextprotocol.io) (MCP) erlaubt KI-Programmen, Werkzeuge
aufzurufen. Protokoll KI bringt einen kleinen MCP-Server mit, der die Protokoll-Bibliothek des PCs
**nur lesend** bereitstellt. Er läuft als Unterprozess des KI-Programms und spricht über
stdin/stdout – kein Netzwerk-Port, keine zusätzlichen Pakete.

Werkzeuge:

| Werkzeug | Liefert |
|---|---|
| `list_meetings` | Besprechungen, neueste zuerst: id, Titel, Datum, Vorlage, Status, offene Aufgaben |
| `get_protocol(id, include_transcript?)` | Zusammenfassung, Themen, Beschlüsse, offene Punkte, Aufgaben, ganzes Protokoll als Markdown, auf Wunsch das Transkript |
| `search(query)` | Fundstellen in Titeln, Protokollen, Aufgaben und Transkripten (alle Wörter müssen vorkommen) |
| `open_tasks(owner?)` | alle offenen Aufgaben aller Besprechungen, früheste Frist zuerst, mit „überfällig“ |

Start von Hand (zum Ausprobieren): `ProtokollKI --mcp` bzw. aus dem Quellcode
`cd pc && python -m pkpc.mcp` (gleichbedeutend: `python run.py --mcp`).

### Datenschutz – bitte lesen

**Was ein Werkzeug zurückgibt, sieht das KI-Programm, das es aufruft.** Ist das ein
Cloud-Assistent (Claude Desktop, ChatGPT o. ä.), gehen diese Texte an dessen Anbieter – genau so,
als hätten Sie sie in den Chat kopiert. Der MCP-Server selbst sendet nichts ins Internet.

Deshalb schwärzt der Server standardmäßig, wie der anonymisierte Export der App:

- bei Besprechungen mit erkannten **sensiblen Begriffen** und bei den Klienten-Vorlagen
  (Fallbesprechung, Übergabe, Hilfeplangespräch, Supervision): Namen werden zu „Person A“, „Person B“,
  andere sensible Begriffe zu „[geschwärzt]“;
- dort zusätzlich immer Telefonnummern, E-Mail-Adressen, IBAN, Geburtsdaten und Anschriften.

Die Suche läuft auf dem geschwärzten Text – nach einem geschwärzten Namen zu suchen findet nichts.
Teilnehmende (Sprechernamen) bleiben stehen, wie in der App. Die Schwärzung ist automatisch und
kann etwas übersehen.

Volltext nur bewusst: Umgebungsvariable `PK_MCP_FULL=1` setzen (siehe unten). Empfehlung dafür:
ein **KI-Programm mit lokalem Modell**, das MCP kann (z. B. LM Studio, Jan oder AnythingLLM mit
einem Modell auf dem eigenen PC). Dann verlässt auch der Volltext den PC nicht.

### Claude Desktop einrichten

*Claude Desktop → Einstellungen → Entwickler → Konfiguration bearbeiten* öffnet
`claude_desktop_config.json` (Windows: `%APPDATA%\Claude\`, macOS:
`~/Library/Application Support/Claude/`). Eintragen und Claude Desktop neu starten:

Mit dem installierten Programm (Windows):

```json
{
  "mcpServers": {
    "protokoll-ki": {
      "command": "C:\\Users\\<Name>\\AppData\\Local\\Programs\\Protokoll KI\\ProtokollKI.exe",
      "args": ["--mcp"]
    }
  }
}
```

Aus dem Quellcode (Windows, Linux, macOS):

```json
{
  "mcpServers": {
    "protokoll-ki": {
      "command": "python",
      "args": ["-m", "pkpc.mcp"],
      "env": { "PYTHONPATH": "C:\\Pfad\\zu\\Protokoll-KI\\pc" }
    }
  }
}
```

Volltext ohne Schwärzung (nur mit gutem Grund, siehe oben): unter dem Eintrag zusätzlich
`"env": { "PK_MCP_FULL": "1" }` (bei der Quellcode-Variante in das vorhandene `env`).
Eine andere Bibliothek (z. B. Testdaten) wählt `PK_DATA_DIR`.

Danach z. B. fragen: „Welche Aufgaben aus den Teamsitzungen sind überfällig?“ oder
„Fasse die Beschlüsse der letzten drei Dienstbesprechungen zusammen.“

Andere MCP-Programme (LM Studio, Jan, AnythingLLM, Cursor, VS Code …) verwenden dieselben Angaben
(`command`, `args`, `env`) in ihrer jeweiligen MCP-Einstellung.

ChatGPT bindet derzeit nur MCP-Server an, die über das Internet erreichbar sind. Das passt
bewusst nicht zu Protokoll KI: Die Bibliothek wird nicht ins Netz gestellt.

Hinweis zum Windows-Programm: `ProtokollKI.exe` ist ein Fensterprogramm. Kommt die Verbindung
damit nicht zustande, die Quellcode-Variante mit Python verwenden.

### Technik

`pc/pkpc/mcp.py`: JSON-RPC 2.0, eine Nachricht je Zeile, Protokollversionen 2025-06-18,
2025-03-26 und 2024-11-05; `initialize`, `ping`, `tools/list`, `tools/call`. Die Bibliothek
(`meetings/*/meeting.json` im Datenordner) wird bei jedem Aufruf neu gelesen und nie verändert.
Schwärzung: `pc/pkpc/redact.py` (Port von `privacy/Redactor.kt`). Tests: `pc/tests/test_anbindungen.py`.
