# Technische und organisatorische Maßnahmen (Art. 32 DSGVO): ENTWURF

> **Entwurf, keine Rechtsberatung. Vor Verwendung anwaltlich prüfen lassen.** Anlage 1 zum
> [AVV-Entwurf](avv-entwurf.md). Beschreibt den Mietserver aus `deploy/mietserver` (Stand 03.12.2026).
> Maßnahmen mit „(Software)“ setzt das Programm selbst um und prüft sie in automatischen Tests.

## 1. Vertraulichkeit

**Zutritt (Rechenzentrum):** Rechenzentrum der Hetzner Online GmbH in Deutschland: Zutrittskontrolle,
Videoüberwachung, ISO 27001 (Nachweis des Unterauftragsverarbeiters).

**Zugang (Systeme):**
- Anmeldung am Server nur per SSH-Schlüssel; fail2ban sperrt wiederholte Fehlversuche.
- Firewall (ufw): offen sind nur SSH und die Ports der Mandanten.
- Verwaltungsseite je Mandant nur mit eigenem, zufälligem Verwaltungsschlüssel (Software).
- Geräte koppeln nur mit einem Code, der 10 Minuten gilt; nach 5 Fehlversuchen wird der Code ungültig und ein neuer erzeugt (Software).

**Zugriff (Daten):**
- Jedes Gerät hat ein eigenes Token; gespeichert wird nur ein Hash. Jedes Gerät sieht nur eigene Aufträge;
  Geräte lassen sich einzeln sperren (Software).
- Gremienmodus (z. B. MAV, Betriebsrat): Ergebnis mit AES-256-GCM verschlüsselt, Schlüssel nur auf dem Gerät,
  Verarbeitung nur im Arbeitsspeicher (Software).

**Trennung (Mandanten):**
- Je Mandant ein eigener Container mit eigenem Linux-Benutzer, eigenem Datenordner (Rechte 0700), eigenem
  TLS-Zertifikat, eigenem Verwaltungsschlüssel, eigenen Geräten, Anbindungen und Logbuch.
- Container mit schreibgeschütztem Dateisystem, ohne Zusatzrechte (`cap_drop: ALL`, `no-new-privileges`).
- Gemeinsam genutzt wird nur das Sprachmodell: in einem internen Netz ohne Internetzugang, nur mit Schlüssel,
  ohne Speicherung und ohne Statusseite mit Inhalten.
- Automatischer Test bei jeder Änderung: Ein Gerät und ein Verwaltungsschlüssel von Mandant A werden bei
  Mandant B abgewiesen.

**Pseudonymisierung/Datensparsamkeit:** Das Logbuch enthält keine Inhalte (keine Titel, Namen, Texte), nur
Zeitpunkt, Gerät und Dauer; Aufbewahrung einstellbar, Standard 30 Tage (Software).

## 2. Integrität

- Übertragung nur per TLS (mindestens 1.2). Die App prüft den Fingerabdruck des Server-Zertifikats, der beim
  Koppeln fest gespeichert wird (Schutz gegen untergeschobene Server) (Software).
- Weitergabe an Anbindungen nur nach ausdrücklicher Bestätigung im Einzelfall, mit Höchstumfang je Ziel;
  Webhooks mit HMAC-Signatur (Software).

## 3. Verfügbarkeit und Belastbarkeit

- Fällt der Server aus oder ist er nicht erreichbar, werten Handy und PC selbst aus. Es gehen keine
  Aufnahmen verloren (Software).
- Container starten nach Neustart oder Absturz automatisch (`restart: unless-stopped`).
- Automatische Sicherheitsupdates des Betriebssystems (unattended-upgrades).
- Sicherung der Mandanten-Einstellungen: [Verfahren und Intervall eintragen, z. B. täglich verschlüsselt
  auf Hetzner Storage Box]. Inhalte von Besprechungen werden nicht gesichert, weil sie nicht dauerhaft vorliegen.

## 4. Löschung

- Aufnahmen und Zwischenstände nur im Arbeitsspeicher (`/dev/shm`), nicht auf der Platte (Software).
- Löschung sofort nach Abholung durch das Gerät, spätestens nach der Löschfrist (Standard 24 Stunden);
  nach einem Neustart sind keine Reste vorhanden; stündliches Aufräumen (Software, automatischer Test).
- Vertragsende: vollständige Löschung des Mandanten (`mandant.sh loeschen`).

## 5. Verfahren zur Überprüfung

- Automatische Tests bei jeder Softwareänderung (GitHub Actions), u. a. Ende-zu-Ende mit zwei Mandanten:
  Trennung, vollständige Löschung, keine Inhalte im Logbuch, kein Internetzugang des Sprachmodells.
- [Regelmäßige Überprüfung dieser Maßnahmen, z. B. jährlich, durch … eintragen.]
- [Datenschutzbeauftragter des Auftragsverarbeiters: Name/Kontakt eintragen.]

## Nicht umgesetzt (Hinweis für die Prüfung)

- Keine vollständige Plattenverschlüsselung (auf Mietservern nur mit Fernentsperrung beim Start). Auf der
  Platte liegen keine Besprechungsinhalte; Zugangsdaten für Anbindungen liegen mit Dateirechten 0600 im
  Ordner des Mandanten.
- Der Server ist aus dem Internet erreichbar (anders als der Hausserver). Optional lässt sich ein
  WireGuard-VPN davorschalten.
