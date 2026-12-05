# Teambereich und Web-Ansicht

Gemeinsame Aufgabenliste und geteilte Protokolle für mehrere Geräte (Android, iPhone, Browser), **Ende-zu-Ende
verschlüsselt**. Läuft auf dem eigenen Hausserver; die Daten verlassen das Haus nicht, und selbst der Server kann
sie nicht lesen. Ohne Hausserver geht alles wie bisher, nur eben ohne Team.

## Einrichten

- **Mit Hausserver** (Puckenhof): nichts zu tun, der Teambereich ist eingebaut.
- **Ohne KI-Server**, nur für den Teambereich: auf einem beliebigen, dauerhaft laufenden Rechner im Haus (alter PC,
  NAS, Raspberry Pi) `ProtokollKI --hausserver --nur-team` bzw. `python -m pkpc.hausserver --nur-team`.
  Es werden keine Modelle geladen; Handys werten weiter selbst aus.
- Für unterwegs wie beim Hausserver per VPN (siehe `docs/hausserver.md`).

## Ablauf

1. Gerät mit dem Hausserver koppeln (wie bisher).
2. In der App: Einstellungen → **Teambereich** → „Team anlegen“ (Name eingeben).
3. „Einladen“: QR-Code für Handys mit der App oder **Link für den Browser** (Web-Ansicht). Rolle wählen:
   *Bearbeiten*, *Nur lesen* (z. B. für die Leitung) oder *Verwalten*. Jede Einladung gilt einmal und 3 Tage.
4. In einer Besprechung: Mehr → **Ins Team geben**. Protokoll und Aufgaben erscheinen bei allen.
   Wer eine Aufgabe abhakt (App, iPhone oder Browser), hakt sie für alle ab, auch in der ursprünglichen Besprechung.

Web-Ansicht: `https://<Hausserver>:8443/team/`. Zugang per Einladung „Für den Browser“ (in der App unter Mitglieder → Einladen,
oder in der Web-Ansicht selbst). Der Browser warnt einmal vor dem eigenen Zertifikat des Servers
(„Erweitert → Weiter“); danach merkt er sich den Zugang. Funktioniert auf PC, Mac, iPhone (Safari) und Android.
Aufgaben: suchen, filtern (offen, meine, überfällig, erledigt), nach Person/Frist/Besprechung gruppieren, abhaken,
anlegen, bearbeiten, drucken/PDF. Protokolle: lesen, suchen, drucken. Mitglieder: Rollen, entfernen, einladen.

## Sicherheit

| Was | Wie |
|---|---|
| Inhalte | AES-256-GCM, Schlüssel nur auf den Geräten der Mitglieder. Der Server speichert nur Geheimtext. |
| Schlüssel | 32 Zufallsbytes je Team, erzeugt auf dem Gerät, das das Team anlegt. Steht nur im Einladungslink (im Browser-Link hinter `#`, wird nie an den Server geschickt). |
| Zugang | Jedes Mitglied hat einen eigenen Zugangsschlüssel (Server speichert nur den Hash). Entfernen beendet den Zugang sofort. |
| Einladung | Code einmalig, befristet; 10 Fehlversuche je Stunde und Team, dann Pause. Code allein reicht nicht zum Lesen, Schlüssel allein nicht zum Abrufen. |
| Vertauschen | Jeder Eintrag ist an Team und Kennung gebunden (AAD); manipulierte oder vertauschte Einträge werden verworfen. |
| Web-Ansicht | Strenge Content-Security-Policy (nur eigene Skripte, keine fremden Verbindungen, nicht einbettbar), kein `innerHTML`. |
| Verwaltungsseite | Sieht nur Team-Kennung, Zahl der Mitglieder, Größe und letzte Änderung; kann ein Team löschen. |

**Ehrliche Grenze:** Wer einmal Mitglied war, hat die bis dahin gesehenen Inhalte auf seinem Gerät. Wer den
Einladungslink abfängt, bevor er eingelöst ist, kann beitreten; deshalb Links nur persönlich oder über einen
sicheren Weg weitergeben und die Mitgliederliste im Blick behalten.

## Format (für App, iPhone, PC, Web gleich)

- Inhaltsschlüssel: `HKDF-SHA256(ikm = K, salt = "protokollki-team", info = "enc:" + teamId, 32 Byte)`.
- Eintrag: `base64( nonce[12] || AES-256-GCM(key, nonce, JSON, aad = teamId + "/" + recordId) )`.
- Prüfwerte (alle Umsetzungen testen sie): K = Bytes 0…31, teamId `0123456789abcdef` →
  Inhaltsschlüssel `fcd55e08d45f758569fba709ea094176ba2e71512a3d9daf5ef7a716ce880c01`;
  Eintrag `t-1` = `ZGVmZ2hpamtsbW5vwrwGAH7u8BOyswOsg1toQWRoZVLtuCJxO2OglWN6uCyoJg7Di3nqgClhTF4WrE//1mytjbV0`
  → `{"kind":"task","text":"Äpfel kaufen"}`.
- Einladung App: `protokollki://team?u=<Adresse>&u=…&f=<Fingerabdruck>&t=<teamId>&c=<Code>&k=<K base64url>&n=<Name>`;
  Browser: `https://<Server>/team/#t=…&c=…&k=…&n=…`.
- Einträge (JSON, immer mit `v`, `updatedAt` (ms), `updatedBy` (Mitglieds-Kennung), `createdAt`):

| Kennung | Inhalt |
|---|---|
| `team` | `kind: "team"`, `name` |
| `m-<Mitglied>` | `kind: "member"`, `name`, `device` (nur das Mitglied selbst oder die Verwaltung darf schreiben) |
| `t-…` | `kind: "task"`, `text`, `owner`, `due` (`JJJJ-MM-TT` oder Freitext/`offen`), `done`, `doneAt`, `doneBy`, `note`, `meetingTitle`, `meetingDate`, `source: {meetingId, taskId}`, `createdBy`, `deleted` |
| `p-…` | `kind: "protocol"`, `title`, `date`, `template`, `participants`, `overview`, `topics: [{title, points}]`, `decisions`, `openPoints`, `taskIds`, `sharedBy`, `source: {meetingId}`, `deleted` |

- Ändern: Gerät merkt die Änderung (nur geänderte Felder) vor, holt `GET sync?since=<seq>`, wendet sie auf den
  neuesten Stand an und schickt `PUT records/<id>` mit `base` = seq dieses Stands. Bei `409` kommt der neue Stand
  zurück, die Änderung wird darauf angewendet und erneut geschickt. So gehen gleichzeitige Änderungen
  verschiedener Felder nie verloren. Löschen = `deleted: true`.

Schnittstelle im Kopf von `pc/pkpc/team.py`; Tests: `pc/tests/test_team.py`, Browser: `pc/tests/test_team_web.py`.
