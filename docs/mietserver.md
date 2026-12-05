# Mietserver (DSGVO, Rechenzentrum in Deutschland)

Dieselbe Software wie der Hausserver, aber auf einem gemieteten Server, auf Wunsch für mehrere Kunden
(Mandanten). Offline am Handy bzw. PC bleibt der Standard. Ist ein Mietserver gekoppelt und erreichbar,
schickt die App die Aufnahme dorthin, genau wie beim Hausserver; sonst wertet sie selbst aus.

Stand: 03.12.2026. Technisch vorbereitet und in GitHub Actions geprüft (Ablauf „Hausserver“, Teil
„mietserver“). Angemietet oder angeboten ist noch nichts.

## Aufbau

```
                 Internet (HTTPS, eigenes Zertifikat, Fingerabdruck im Kopplungs-QR-Code)
                       │                         │
              Port 8443│                Port 8444│        … je Mandant ein Port
        ┌──────────────┴───────┐  ┌──────────────┴───────┐
        │ Mandant „kunde-a“     │  │ Mandant „kunde-b“     │   je ein Container:
        │ eigene Daten, eigener │  │ eigene Daten, eigener │   eigener Linux-Benutzer, eigener Ordner (0700),
        │ Schlüssel, Geräte     │  │ Schlüssel, Geräte     │   Arbeitsdateien nur im RAM, Rest schreibgeschützt
        └──────────┬───────────┘  └──────────┬───────────┘
                   └──────── internes Netz ───┘  (kein Weg nach außen)
                         ┌──────┴──────┐
                         │ Sprachmodell │  gemeinsam (llama.cpp auf der GPU), hält nichts auf der Platte,
                         │ (llm)        │  nur mit Schlüssel, keine Statusseite mit Texten (--no-slots)
                         └─────────────┘
```

- **Mandantentrennung:** Jeder Mandant hat seinen eigenen Container mit eigener Datenablage
  (`/srv/protokoll-ki/mandanten/<name>`), eigenem Zertifikat, eigenem Verwaltungsschlüssel, eigenen
  gekoppelten Geräten, eigenen Anbindungen und eigenem Logbuch. Ein Gerät von Mandant A wird bei
  Mandant B abgewiesen. Der Test prüft das bei jedem Lauf.
- **Gemeinsam ist nur das Sprachmodell.** Es bekommt den Text einer Besprechung, gibt das Protokoll zurück
  und behält nichts. Die Spracherkennung läuft im Container des Mandanten.
- **Nichts auf der Platte:** Aufnahmen und Zwischenstände liegen im Arbeitsspeicher (`/dev/shm`) und werden
  nach dem Abholen gelöscht, spätestens nach der Löschfrist. Gremien (geschützter Modus) bekommen ihr
  Ergebnis verschlüsselt mit einem Schlüssel, den nur ihr Gerät kennt.

## Empfehlung: Anbieter und Server

**Hetzner Online GmbH**, Rechenzentrum **Falkenstein (Sachsen)**. Deutsches Unternehmen, Rechenzentren in
Deutschland, Auftragsverarbeitungsvertrag (AVV) direkt im Kundenkonto abschließbar, ISO 27001.

| Ausbau | Server | GPU | Preis (netto, laut Hetzner-Seite am 03.12.2026) | passt für |
|---|---|---|---|---|
| Start | **GEX44** | RTX 4000 SFF Ada, 20 GB | ca. **232 € / Monat** + 114 € einmalig | Modellpaket „haus-mittel“; Richtwert 3 bis 5 Einrichtungen mit normaler Last |
| Groß | GEX131 | RTX PRO 6000, 96 GB | ca. 1.200 bis 1.500 € / Monat (Angaben widersprüchlich) | Modellpaket „haus-gross“, viele Mandanten, parallele Auswertungen |

Bitte die Preise direkt vor der Bestellung auf hetzner.com prüfen; sie haben sich 2026 mehrmals geändert.
Die Zahl der Mandanten je Server ist ein Richtwert. Vor dem Verkauf mit echter Last messen (siehe unten).

Andere deutsche Anbieter mit GPU (z. B. IONOS) gehen ebenfalls. Die Software braucht nur Ubuntu 24.04,
Docker und eine NVIDIA-Grafikkarte.

## Schritt für Schritt: anmieten und einrichten

Dauer etwa 1 bis 2 Stunden, davon das meiste Warten (Bereitstellung, Modelle laden).

### 1. Konto und AVV bei Hetzner
1. Auf hetzner.com ein Konto anlegen (als Firma, mit Rechnungsadresse).
2. Im Kundenbereich (Hetzner Accounts → „Auftragsverarbeitung“) den **AVV mit Hetzner** abschließen.
   Das ist der Vertrag zwischen Ihnen und Hetzner (Unterauftragsverarbeiter).

### 2. Server bestellen
1. hetzner.com → Dedicated Server → „GPU“ → **GEX44** → Standort **Falkenstein (FSN1)**.
2. Betriebssystem: **Ubuntu 24.04**.
3. SSH-Schlüssel hinterlegen (empfohlen statt Passwort). Unter Windows: `ssh-keygen` in PowerShell,
   Inhalt von `C:\Users\<Name>\.ssh\id_ed25519.pub` einfügen.
4. Bestellen. Hetzner meldet per E-Mail die IP-Adresse, meist innerhalb weniger Stunden.

### 3. Name für den Server (empfohlen)
Beim eigenen Domain-Anbieter einen Eintrag anlegen, z. B. `protokoll.ihre-firma.de` → IP-Adresse des
Servers (A-Eintrag). Ohne Domain geht auch die IP-Adresse.

### 4. Software einrichten
Per SSH anmelden (`ssh root@<IP>`), dann:

```bash
git clone https://github.com/Dcabrerizo-lab/Protokoll-KI /opt/protokoll-ki
cd /opt/protokoll-ki/deploy/mietserver
bash einrichten.sh            # Updates, Docker, Grafiktreiber, Firewall; danach:
reboot
```

Nach dem Neustart wieder anmelden:

```bash
cd /opt/protokoll-ki/deploy/mietserver
bash einrichten.sh --weiter   # legt .env an und hält an
nano .env                     # PK_PUBLIC_HOST=protokoll.ihre-firma.de (oder die IP) eintragen
bash einrichten.sh --weiter   # baut, lädt die Modelle (ca. 20 GB), startet das Sprachmodell
```

### 5. Mandanten anlegen
```bash
bash mandant.sh neu puckenhof        # erster Kunde, bekommt Port 8443
bash mandant.sh neu kita-sonnenhof   # zweiter Kunde, Port 8444
bash mandant.sh zugang puckenhof     # Adresse der Verwaltungsseite mit Schlüssel
```

Die Verwaltungsseite im Browser öffnen (Warnung wegen des eigenen Zertifikats einmal bestätigen). Dort
steht der Kopplungs-QR-Code. In der App: Einstellungen → Hausserver → QR-Code scannen. Fertig: Die App
schickt Aufnahmen automatisch dorthin, wenn der Server erreichbar ist.

Den Verwaltungsschlüssel bekommt nur die Einrichtung selbst. Weitere Befehle: `bash mandant.sh liste`,
`stopp`, `start`, `loeschen` (löscht alle Daten des Mandanten, mit Rückfrage).

### 6. Betrieb
- Sicherheitsupdates spielt Ubuntu automatisch ein (unattended-upgrades). Software-Update:
  `cd /opt/protokoll-ki && git pull && cd deploy/mietserver && docker compose --profile einmalig build && docker compose up -d`.
- Sicherung: nur `/srv/protokoll-ki/mandanten` (Einstellungen, Geräte, Anbindungen; keine Aufnahmen).
  Die Modelle lassen sich jederzeit neu laden.
- Vor dem Verkauf: mit mehreren gleichzeitigen Aufträgen messen, wie viele Mandanten der Server trägt.
  In `.env` lassen sich `LLM_PARALLEL` (gleichzeitige Auswertungen) und `PK_MEM` (Arbeitsspeicher je
  Mandant) anpassen.

## Recht

- Entwürfe: [AVV](vertrieb/avv-entwurf.md) (Vertrag zwischen Ihnen und Ihrem Kunden) und
  [TOM](vertrieb/tom-entwurf.md) (technische und organisatorische Maßnahmen). **Vor Verwendung
  anwaltlich prüfen lassen.**
- Hetzner ist Unterauftragsverarbeiter. Das muss im AVV mit dem Kunden stehen (ist im Entwurf vorgesehen).
- Für Gremien (MAV, Betriebsrat) den geschützten Modus nutzen: dann kann auch der Betreiber des
  Mietservers die Ergebnisse nicht lesen.

## Grenzen (ehrlich)

- Der Mietserver ist aus dem Internet erreichbar, anders als der Hausserver, der nur über VPN erreichbar ist.
  Schutz: TLS mit festem Fingerabdruck, Geräte-Token, Kopplungscode wird nach 5 Fehlversuchen ungültig, Firewall,
  fail2ban für SSH. Wer mehr will, stellt einen WireGuard-Zugang davor (wie beim Hausserver).
- Eine vollständige Plattenverschlüsselung ist auf gemieteter Hardware nur mit Fernentsperrung beim Start
  möglich und daher nicht eingerichtet. Auf der Platte liegen keine Aufnahmen und keine Protokolle, nur
  Einstellungen, Hashes der Geräteschlüssel und ggf. Zugangsdaten für Anbindungen (Dateirechte 0600).
- Die Kapazität (Mandanten je Server) ist geschätzt, nicht gemessen. Gemessen ist der Ablauf mit zwei
  Mandanten und einem kleinen Testmodell auf dem Prozessor.
