# Hausserver: Anbindungen und Meeting-Bot

Zwei Zusatzfunktionen des Hausservers (`python -m pkpc.hausserver`). **Beide sind ab Werk ausgeschaltet.**
Die Offline-Garantie bleibt: Ohne ausdrückliches Einschalten durch die Verwaltung und ohne Tippen am Gerät
verlässt nichts das Haus.

| | Meeting-Bot | Anbindungen |
|---|---|---|
| Was | tritt Teams-, Zoom- und Meet-Besprechungen bei und schreibt mit | sendet Protokoll/Aufgaben an Outlook, To Do, Planner, Teams, Notion, Slack, E-Mail, Webhook |
| Wo wird verarbeitet | nur auf dem Hausserver | auf dem Hausserver, dann beim Zieldienst |
| Verlässt das Haus | nichts (außer der Besprechung selbst, die ohnehin beim Anbieter läuft) | ja, genau der gewählte Umfang an das gewählte Ziel |
| Einschalten | Verwaltungsseite → „Meeting-Bot einschalten“ | Verwaltungsseite → „Anbindungen erlauben“ + Ziel einrichten |
| Auslösen | App: Einstellungen → Hausserver-Zusatzfunktionen → „Bot schicken“, oder Verwaltungsseite, oder markierter Outlook-Termin | App/PC: Besprechung → Teilen → „Teilen an …“, mit Häkchen „geprüft und darf teilen“ |

In der App sind beide Einträge zusätzlich standardmäßig ausgeblendet (Einstellungen → Hausserver-Zusatzfunktionen).

---

## 1. Meeting-Bot

### Einrichten (einmal, auf dem Server)

```bash
cd protokoll-ki/pc
python -m pip install -r requirements.txt -r requirements-hausserver.txt
python -m playwright install --with-deps chromium     # Browser für den Bot (~150 MB)
```

Danach auf der Verwaltungsseite im Abschnitt **Meeting-Bot**: einschalten, Namen (Standard „Protokoll KI
(Mitschrift)“) und Chat-Hinweis prüfen.

### So arbeitet er

1. Ein Gerät (oder die Verwaltung für ein Gerät) gibt den Einladungslink an, sofort oder mit Startzeit.
2. Zur Startzeit öffnet der Server einen unsichtbaren Chromium, tritt als **Gast mit erkennbarem Namen**
   bei, schaltet Mikrofon und Kamera aus und schreibt (wenn eingestellt) einen Hinweis in den Chat.
3. Er nimmt auf, was ein Mensch hören würde (WebRTC-Ton der Teilnehmenden und Web-Audio der Seite;
   stummgeschaltete Elemente nicht, damit nichts doppelt ist), und merkt sich, wer laut Oberfläche spricht.
4. Ende: Besprechung beendet, Bot entfernt, 15 min Stille, Höchstdauer (4 h) oder „Stoppen“ am Gerät.
5. Die Aufnahme geht direkt in die normale Auswertung des Servers. Vor der Zusammenfassung werden die
   Stimmen mit den Namen aus der Oberfläche benannt (nur wenn eindeutig). Das Gerät holt das Protokoll
   ab wie einen eigenen Auftrag; danach löscht der Server alles.
6. Gremien-Geräte (geschützter Modus) können den Bot auch schicken: Ergebnis verschlüsselt, geplante
   Besuche werden nicht auf die Platte geschrieben.

**Automatisch aus dem Outlook-Kalender** (optional, braucht die Microsoft-Anbindung): Nur Termine mit der
Kategorie „Protokoll KI“ (änderbar) oder „#protokoll“ im Betreff werden besucht, nie alle Termine.

### Grenzen (ehrlich)

- **Einwilligung:** Das heimliche Aufnehmen des nichtöffentlich gesprochenen Wortes ist strafbar
  (§ 201 StGB). Der Bot ist immer sichtbar und kündigt sich an; die Einladenden müssen trotzdem alle vorher
  informieren und die Einwilligung einholen (wie bei der Aufnahme am Handy).
- **Gäste müssen zugelassen sein.** Teams: anonymer Beitritt muss in der Organisation erlaubt sein, sonst
  bleibt der Bot im Warteraum oder wird abgewiesen. Meet: die Organisation muss den Gast einlassen; manche
  Google-Workspace-Einstellungen lassen nur angemeldete Konten zu (dann `profileDir` mit angemeldetem
  Google-Konto nutzen). Zoom: Beitritt über den Webclient; verlangt Zoom eine Sicherheitsprüfung
  (Captcha), meldet der Bot das als Fehler.
- **Oberflächen ändern sich.** Alle Bedienschritte stehen als Daten in `pc/pkpc/meetingbot/platforms.py`
  und lassen sich ohne neue Programmversion über `meetingbot-profile.json` im Serverordner anpassen.
  Getestet wird der Ablauf automatisch gegen eine nachgebaute Besprechungsseite im echten Browser; ein
  Lauf mit echten Teams-/Zoom-/Meet-Besprechungen ist vor dem Vertrieb einmal von Hand nötig.
- **Zoom Meeting SDK** (offizieller Bot-Weg) ist bewusst nicht genutzt: Seit 02.03.2026 brauchen solche
  Bots für fremde Besprechungen ein OBF-Token eines anwesenden, angemeldeten Zoom-Nutzers und eine
  App-Prüfung durch Zoom. Falls nötig, später als eigener Weg ergänzbar (App-Registrierung im Zoom
  Marketplace, Scope `user:read:token`).

---

## 2. Anbindungen

### Grundregeln

- Hauptschalter „Anbindungen erlauben“ (aus) und je Ziel „eingeschaltet“ (aus).
- Je Ziel ein **Höchstumfang**: nur Aufgaben / Ergebnisprotokoll / mit Wortprotokoll. Aufgaben-Ziele
  (To Do, Planner) erhalten immer nur Aufgaben.
- **Gremien** (geschützter Bereich) sehen nur Ziele mit Häkchen „auch für Gremien“.
- **E-Mail nur an erlaubte Domänen** (z. B. `puckenhof.de`), wenn eingetragen.
- Das Gerät schickt genau die geprüfte Fassung; der Server sendet sie und vergisst sie. Übrig bleibt nur
  eine Zuordnung Aufgaben-Kennung → Kennung beim Zieldienst (gegen Doppelte, und damit „erledigt“ später
  beim Zieldienst abgehakt werden kann), ohne Text, höchstens gut ein Jahr.
- Logbuch: nur Ziel, Umfang, Anzahl und Ergebnis – keine Inhalte.
- Geheimnisse (Token, Passwörter, Webhook-Adressen) liegen in `anbindungen.json` (nur für den Serverdienst
  lesbar) und werden nie an Geräte oder die Verwaltungsseite zurückgegeben.
- „Probe“ auf der Verwaltungsseite sendet einen Beispielinhalt ohne echte Daten.

### Microsoft 365 (Outlook-Mail, Outlook-Aufgaben/To Do, Planner, Teams-Kanal, Kalender)

Einmalige App-Registrierung (ca. 10 min, braucht ein Konto mit Recht zur App-Registrierung):

1. <https://entra.microsoft.com> → **Anwendungen → App-Registrierungen → Neue Registrierung**.
   Name „Protokoll KI Hausserver“, Kontotyp „Nur Konten in diesem Organisationsverzeichnis“.
   Keine Umleitungs-URI.
2. **Authentifizierung → Erweiterte Einstellungen → „Öffentliche Clientflows zulassen“: Ja** (für die
   Anmeldung per Gerätecode, ohne offenen Port am Server).
3. **API-Berechtigungen → Berechtigung hinzufügen → Microsoft Graph → Delegierte Berechtigungen**:
   `offline_access`, `User.Read`, `User.ReadBasic.All`, `Mail.Send`, `Tasks.ReadWrite`,
   `Team.ReadBasic.All`, `Channel.ReadBasic.All`, `ChannelMessage.Send`, `Calendars.Read`.
   Danach „Administratorzustimmung erteilen“ (falls die Organisation das verlangt).
4. **Übersicht**: „Anwendungs-ID (Client)“ und „Verzeichnis-ID (Mandant)“ kopieren.
5. Verwaltungsseite → Anbindungen → Microsoft 365: beide eintragen, **Mit Microsoft anmelden**, Link
   öffnen, Code eingeben, mit dem Konto anmelden, in dessen Namen gesendet werden soll (z. B. ein
   Funktionspostfach „protokoll@…“).
6. Ziele anlegen; Listen, Pläne, Buckets, Teams und Kanäle lassen sich per „Auswählen …“ wählen.

Planner weist Aufgaben nur zu, wenn der Name aus dem Protokoll genau **eine** Person im Verzeichnis
trifft; sonst steht der Name in der Beschreibung (lieber nicht zuweisen als falsch).

Exchange im Haus (ohne Microsoft 365): Ziel **E-Mail über eigenen Mailserver (SMTP)** nutzen.

### Microsoft Teams ohne Microsoft-Konto (Workflows-Webhook)

In Teams im Kanal: **… → Workflows → „Bei Empfang einer Webhookanforderung in einem Kanal posten“**,
Adresse kopieren und als Ziel „Microsoft Teams (Workflows-Webhook)“ eintragen. Gesendet wird eine
Adaptive Card (unter 28 KB, lange Protokolle gekürzt mit Hinweis).

### Notion

1. <https://www.notion.so/profile/integrations> → **Neue Integration** (intern), Token kopieren.
2. Datenbank für Protokolle (Titelspalte, optional Datumsspalte „Datum“) und/oder für Aufgaben (Titel,
   optional Datum „Frist“, Kontrollkästchen „Erledigt“, Text „Verantwortlich“, Text „Besprechung“) anlegen.
3. In jeder Datenbank: **… → Verbindungen → Integration hinzufügen**.
4. Ziel „Notion“: Token, Link der Protokoll-Datenbank und/oder der Aufgaben-Datenbank eintragen.
   Spalten werden am Typ und Namen erkannt. Notion-API-Version 2025-09-03 (Datenquellen).

### Slack

Einfach: **Incoming Webhook** (Slack-App mit „Incoming Webhooks“, Adresse `https://hooks.slack.com/…`).
Mit Bot: Slack-App mit Berechtigung `chat:write`, Bot-Token `xoxb-…`, Kanal-ID eintragen und den Bot in den
Kanal einladen. Lange Protokolle werden in mehrere Nachrichten (im Thread) aufgeteilt.

### E-Mail (SMTP)

Mailserver, Port, Verschlüsselung (`starttls` 587, `ssl` 465; `none` nur im eigenen Netz), Benutzer,
Passwort, Absender. Mit Word-Datei im Anhang (abschaltbar) und Markdown-Datei.

### Webhook / REST für eigene Systeme

`POST` an Ihre Adresse (https, `http://` nur im eigenen Netz) mit JSON:

```json
{"event": "protokoll.geteilt", "schema": 1, "sentAt": "2026-12-03T21:00:00+00:00", "server": "Puckenhof",
 "sharedBy": "Handy Anna", "content": "ergebnis", "note": "",
 "meeting": {"id": "…", "title": "…", "date": "2026-12-03T10:00+01:00", "durationSec": 3600, "template": "TEAMSITZUNG",
             "location": "…", "participants": ["…"], "chair": "", "minuteTaker": ""},
 "tasks": [{"id": "…", "text": "…", "owner": "…", "due": "Fr., 05.12.2026", "dueDate": "2026-12-05", "done": false}],
 "summary": {"overview": "…", "topics": [{"title": "…", "points": ["…"]}], "decisions": ["…"], "openPoints": ["…"]},
 "markdown": "# …",
 "transcript": [{"speaker": "…", "start": 0.0, "end": 4.2, "text": "…"}]}
```

`summary`, `markdown` und Teilnehmende ab Umfang „ergebnis“, `transcript` nur bei „wort“. Kopfzeilen:
`X-ProtokollKI-Event`, `X-ProtokollKI-Timestamp`, `X-ProtokollKI-Delivery` und – wenn ein Geheimnis
eingetragen ist – `X-ProtokollKI-Signature: sha256=<HMAC-SHA256(Geheimnis, Timestamp + "." + Body)>`.
Prüfen (Python):

```python
import hmac, hashlib, time
def echt(secret: bytes, ts: str, body: bytes, sig: str) -> bool:
    if abs(time.time() - int(ts)) > 300:
        return False
    soll = "sha256=" + hmac.new(secret, ts.encode() + b"." + body, hashlib.sha256).hexdigest()
    return hmac.compare_digest(soll, sig)
```

Wiederholung bei 429/5xx/Netzfehlern bis zu 3 Versuche (Retry-After wird beachtet, höchstens 30 s).

Eingehend (andere Systeme schicken Aufnahmen an den Server) gibt es die REST-Schnittstelle der Geräte:
`POST /api/v1/pair`, `POST /api/v1/jobs` (`.protokoll`-Paket), `GET /api/v1/jobs/{id}`,
`GET /api/v1/jobs/{id}/result`, `DELETE /api/v1/jobs/{id}` – Beispiel-Client: `pc/pkpc/hausclient.py`.

### Schnittstellen für Geräte (Überblick)

| Methode und Pfad | Zweck |
|---|---|
| `GET /api/v1/connectors` | eingeschaltete Ziele (ohne Geheimnisse), Umfänge, erlaubte Mail-Domänen |
| `POST /api/v1/share` | `{"meeting", "targets", "level", "taskIds", "recipients", "note", "confirmed": true}` → 202 |
| `GET /api/v1/share/{id}` | Ergebnis je Ziel (ohne Inhalte) |
| `GET /api/v1/bot` | Bot an/aus, eigene Besuche |
| `POST /api/v1/bot/sessions` | `{"url", "title", "startAt" (ms, optional), "language"}`; Gremien zusätzlich `X-Job-Key` |
| `POST /api/v1/bot/sessions/{id}/stop`, `DELETE /api/v1/bot/sessions/{id}` | stoppen/absagen, entfernen |

## 3. PC ohne Hausserver

Das PC-Programm kann dieselben Anbindungen direkt nutzen: Besprechung → **🔗 Teilen an …** →
„Anbindungen einrichten …“ öffnet die Einrichtungsseite (wie auf dem Server, ohne Meeting-Bot).
Ebenfalls ab Werk aus. Der Meeting-Bot gibt es nur am Hausserver; am PC gibt es die Online-Besprechung
ohne Bot (Systemton mitschneiden, siehe `pc/pkpc/online.py`).
