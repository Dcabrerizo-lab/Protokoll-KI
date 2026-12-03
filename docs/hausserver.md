# Hausserver (optional)

Zusatz zur Offline-Auswertung: Ein eigener Server im Haus (z. B. Puckenhof) wertet Aufnahmen mit großen
Modellen aus. Handy und PC werten weiter selbst aus, wenn kein Server gekoppelt oder erreichbar ist.
Die Daten verlassen das Haus nicht.

Hardware-Empfehlung und Architektur: siehe Dokument „Hausserver Puckenhof: Hardware-Empfehlung“.

## Einrichten (Ubuntu 24.04)

```bash
sudo apt install python3-venv openssl libvulkan1
git clone https://github.com/Dcabrerizo-lab/Protokoll-KI && cd Protokoll-KI/pc
python3 -m venv .venv && . .venv/bin/activate
pip install -r requirements.txt -r requirements-hausserver.txt
python tools/get_llama.py build/llama linux
PK_LLAMA_SERVER=$PWD/build/llama/llama-server python -m pkpc.hausserver --port 8443
```

Beim ersten Start lädt der Server einmalig die Modelle (Paket nach Arbeitsspeicher: ab 60 GB
„haus-gross“, ab 28 GB „haus-mittel“; erzwingen mit `PK_MODEL_SET`). Danach braucht er kein Internet.
Die Konsole zeigt die Adresse der Verwaltungsseite mit Schlüssel und den Kopplungscode.

## Schnittstelle

Siehe Kopf von `pc/pkpc/hausserver.py`. Gegenstück für Geräte: `pc/pkpc/hausclient.py`
(Zertifikatsprüfung über den Fingerabdruck aus dem QR-Code `protokollki://pair?u=…&f=…&c=…&n=…`).
Getestet in `.github/workflows/hausserver.yml` (Unit-Tests und Ende-zu-Ende mit echter KI).

## Datenschutz

- Nur gekoppelte Geräte, jedes einzeln sperrbar; Schlüssel werden nur als Hash gespeichert.
- Aufträge werden nach Abholung, spätestens nach der Löschfrist (Standard 24 h), vollständig gelöscht;
  nach einem Neustart sind keine Reste mehr da.
- Kein Abgleich mit Besprechungen anderer Geräte; offene Aufgaben kommen nur vom sendenden Gerät.
- Das Logbuch enthält keine Inhalte, nur Zeitpunkt, Gerät und Dauer.

## Unterwegs (4G/5G)

Der Hausserver wird **nicht** ins Internet geöffnet. Unterwegs verbindet sich das Handy per VPN ins
Hausnetz, danach findet die App den Server wie im WLAN.

1. **Mit FritzBox (empfohlen, ohne Zusatzsoftware am Server):** FritzBox-Oberfläche → Internet →
   Freigaben → VPN (WireGuard) → „VPN-Verbindung hinzufügen“ → „Einzelnes Gerät“. Den angezeigten
   QR-Code mit der App „WireGuard“ auf dem Handy scannen. Fertig: Die App erreicht den Server unter
   seiner Hausnetz-Adresse.
2. **Ohne FritzBox:** WireGuard auf dem Server einrichten (`sudo apt install wireguard`), einen
   UDP-Port am Router weiterleiten (WireGuard antwortet Fremden nicht, der Port wirkt nach außen
   geschlossen) und die VPN-Adresse des Servers eintragen, damit sie im Kopplungslink steht:
   in `hausserver.json` `"extraAddresses": ["10.8.0.1"]` oder `PK_EXTRA_ADDRESSES=10.8.0.1`.

Die App probiert alle Adressen aus dem Kopplungslink der Reihe nach (zuletzt erfolgreiche zuerst).
Sie weicht automatisch auf die Auswertung am Handy aus, wenn

- kein VPN aktiv ist bzw. der Server nicht antwortet (Prüfung höchstens 3 s je Adresse),
- das Senden voraussichtlich länger als 8 Minuten dauert (Hochrechnung nach 15 s),
- die Verbindung nach dem Senden länger als 10 Minuten weg ist (kürzere Funklöcher und der Wechsel
  WLAN ↔ Mobilfunk werden überbrückt, der Server rechnet so lange weiter),
- in den Einstellungen „Auch unterwegs über 4G/5G“ ausgeschaltet ist und das Handy im Mobilfunk ist.

Datenvolumen: Die App komprimiert die Aufnahme vor dem Senden (AAC-LC, 32 kbit/s, mono 16 kHz in
`audio.m4a`): rund 0,25 MB je Minute bzw. **15 MB je Stunde** statt 115 MB als WAV. Eine Stunde ist
damit über 4G/5G in ein bis zwei Minuten gesendet. Die Spracherkennung leidet nicht messbar: Mit
Parakeet weicht das Transkript der komprimierten Aufnahme um 3,6 % der Wörter vom WAV-Transkript ab,
leises Rauschen (−50 dBFS) am WAV allein ergibt schon 3,1 % (`pc/tests/test_compressed_audio.py`).
Der Server macht daraus wieder 16-kHz-WAV. Klappt das Komprimieren auf einem Gerät nicht, geht wie
bisher die WAV-Datei. „An PC senden“ (Quick Share, USB) bleibt unkomprimiert.

## Gremien mit geschütztem Bereich (MAV, Betriebsrat)

Ein Server für die ganze Einrichtung, trotzdem bleiben Gremien-Protokolle für alle anderen unlesbar,
auch für die Verwaltung des Servers. Option, Standard bleibt wie oben.

- Verwaltungsseite → „Gremium anlegen“: Jedes Gremium bekommt einen eigenen Einmal-Kopplungscode.
  Damit gekoppelte Handys senden **immer** geschützt; andere Handys können den Modus in der App
  einzeln einschalten.
- Ablauf geschützt: Das Handy erzeugt je Auftrag einen zufälligen Schlüssel (256 Bit) und schickt
  ihn mit. Aufnahme und Zwischenstände liegen nur im Arbeitsspeicher (`/dev/shm`, nie auf der Platte;
  das gilt inzwischen für alle Aufträge). Sobald das Protokoll fertig ist, verschlüsselt der Server
  es mit diesem Schlüssel (AES-256-GCM), vergisst den Schlüssel und löscht alle Klartextdaten, noch
  bevor das Handy abholt. Abholen kann nur dieses Handy, lesen auch.
- Gespeichert wird das Protokoll nur auf den Geräten des Gremiums.
- Verwaltung und Logbuch zeigen geschützte Aufträge nur als „geschützt“, ohne Gerät und Gremium.
- Nicht abgeholte geschützte Aufträge verfallen nach spätestens 2 Stunden.

**Ehrliche Grenze:** Während der Auswertung (Minuten) liegen Aufnahme und Text im Klartext im
Arbeitsspeicher des Servers, sonst könnte die KI nicht rechnen. Wer in diesem Moment volle
Administratorrechte am laufenden Server hat, könnte theoretisch mitlesen. Dagegen helfen
organisatorische Maßnahmen: Server abgeschlossen, Administratorzugang nach Vier-Augen-Prinzip,
Auslagerungsspeicher (Swap) aus oder verschlüsselt, Festplattenverschlüsselung. Wer diese Grenze nicht
akzeptiert, nutzt für das Gremium den Offline-Modus am Handy (Daten verlassen das Gerät nie).

## Vorlagen der Einrichtung

Die Einrichtung pflegt Protokollvorlagen zentral auf der Verwaltungsseite (Abschnitt „Vorlagen der
Einrichtung“: anlegen, bearbeiten, löschen; Name, Beschreibung, Ausgangsvorlage, Überschrift des
Protokolls, Abschnitte mit Hinweis, Unterschriftsfelder, Teilnehmende ja/nein). Alle gekoppelten Geräte,
auch die der Gremien, erhalten sie automatisch.

- Format: dasselbe JSON wie die eigenen Vorlagen (`data/CustomTemplates.kt`, `pc/pkpc/templates.py`),
  ergänzt um vier Felder, die nur geschrieben werden, wenn sie vom Standard abweichen (ältere Dateien
  bleiben lesbar und unverändert):
  `origin` (`"user"` | `"org"`, Standard `"user"`), `locked` (Standard `false`),
  `updatedAt` (Millisekunden, Standard `0`), `orgName` (Name des Servers, Standard `""`).
  Vorlagen der Einrichtung haben IDs `org-…`, `origin: "org"`, `locked: true`.
- Gespeichert in `hausserver.json` unter `"templates"` (Stand der Liste: `"templatesUpdatedAt"`),
  geprüft und bereinigt wie eigene Vorlagen (Überschriften ohne Anführungszeichen/Steuerzeichen, höchstens
  80 Zeichen, Hinweise höchstens 300; mindestens ein und höchstens 30 Abschnitte, höchstens 6 Unterschriften).
- Schnittstelle: `GET /api/v1/templates` (Anmeldung wie die übrigen Geräteaufrufe) →
  `{"templates": [...], "updatedAt": <ms>, "orgName": "<Name>"}`; PC: `HausClient.templates()`.
- App: holt die Liste nach dem Koppeln und bei der Bereitschaftsprüfung (höchstens alle 10 Minuten) und
  gleicht sie mit den eigenen Vorlagen ab: Vorlagen der Einrichtung werden per ID eingefügt bzw.
  ersetzt, nicht mehr vorhandene entfernt; Vorlagen des Nutzers werden nie verändert. Beim Entkoppeln
  werden die Vorlagen der Einrichtung vom Gerät entfernt (sie gehören zu diesem Server; Besprechungen,
  die eine davon nutzen, fallen dann auf „Allgemein“ zurück, fertige Protokolle bleiben unverändert).
  Wer eine Vorlage der Einrichtung behalten will, dupliziert sie vorher (die Kopie ist eine eigene Vorlage).
- Aufträge: Verweist eine Besprechung auf eine Vorlage der Einrichtung, wertet der Server immer mit
  seiner aktuellen Fassung aus, auch wenn das Gerät eine ältere oder keine mitschickt. Eigene Vorlagen
  des Geräts gelten in der mitgeschickten Fassung und werden mit dem letzten Auftrag wieder gelöscht.
