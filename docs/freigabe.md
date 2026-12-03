# Einwilligung, Freigabe und Verlauf

Gemeinsames Format von App (`data/Model.kt`, `data/ContentHash.kt`) und PC (`pc/pkpc/model.py`,
`pc/pkpc/approval.py`). Alle drei Felder stehen am Ende des Besprechungs-JSON (nach `versions`) und
werden nur geschrieben, wenn sie gesetzt bzw. nicht leer sind. Ältere Dateien bleiben dadurch Byte für Byte gleich.
Unbekannte Felder in diesen Objekten liest der PC mit und schreibt sie unverändert zurück.

## JSON

```jsonc
"consent": {                       // fehlt = keine Einwilligung erfasst
  "method": "gesprochen" | "abgehakt",
  "at": 1796302800000,             // Epoch-Millis
  "participants": ["Anna", "Ben"], // bei "abgehakt": bestätigte Namen
  "text": "…",                     // z. B. erkannter Wortlaut der Einwilligung
  "audioStart": 0.0,               // Sekunden in der Aufnahme (bei "gesprochen")
  "audioEnd": 12.0
},
"approval": {                      // fehlt = nie freigegeben
  "status": "entwurf" | "zur_freigabe" | "freigegeben",
  "by": "Anna Schmidt",
  "at": 1796306400000,
  "contentHash": "<64 Hex-Zeichen>", // Prüfsumme des freigegebenen Inhalts (siehe unten)
  "signature": "<Base64-PNG>",       // leer "" = ohne Unterschrift
  "signatures": [                    // optional (App: mehrere Unterzeichnende), fehlt = keine
    {"by": "Ben Kurz", "at": 1796306500000, "signature": "<Base64-PNG>"}
  ]
},
"history": [                       // fehlt = leer
  {"at": 1796306400000, "by": "Anna Schmidt", "action": "freigegeben", "contentHash": "…", "note": ""},
  {"at": 1796310000000, "by": "PC", "action": "geändert", "contentHash": "<Hash der bisherigen Freigabe>",
   "note": "nach Freigabe geändert", "snapshot": "<gzip+Base64>"}
]
```

- `signature`: reines Base64 (ohne `data:image/png;base64,`), Inhalt ein PNG.
- `snapshot`: optional, fehlt bzw. `""` = keiner. Inhalt: Base64 (Standardalphabet, mit `=`) eines
  gzip-komprimierten UTF-8-JSON `{"title", "summary": {overview, topics[{title, points, refs}], decisions,
  openPoints, decisionRefs, openPointRefs}, "tasks": [{text, owner, due, done, id}]}`.
- Aktionen des PC: `freigegeben` (bei jeder Freigabe), `geändert` (Inhalt nach Freigabe geändert, Notiz
  `nach Freigabe geändert`, oder neu erstellt, Notiz `nach Freigabe neu erstellt`). Der Eintrag `geändert`
  trägt Hash und Snapshot des bis dahin freigegebenen Stands, so bleibt jede frühere Freigabe nachvollziehbar.

## Prüfsumme (contentHash)

SHA-256, als 64 Kleinbuchstaben-Hex, über die UTF-8-Bytes der kanonischen JSON-Darstellung von

```json
{"createdAt":<Meeting.createdAt als ganze Zahl>,
 "segments":[<segments[i].text>, …],
 "summary":{"decisions":[…],"openPoints":[…],"overview":"…",
            "topics":[{"points":[…],"title":"…"}, …]},
 "tasks":[{"due":"…","owner":"…","text":"…"}, …],
 "title":"…"}
```

Kanonisch:
1. Schlüssel aufsteigend nach Unicode-Codepunkten sortiert (genau die Reihenfolge oben), Listen in ihrer Reihenfolge.
2. Keine Leerzeichen oder Zeilenumbrüche: Trenner `,` und `:`.
3. Zeichenketten unverändert, kein Trimmen, keine Unicode-Normalisierung.
4. Maskiert werden nur `"` → `\"`, `\` → `\\`, `\b \f \n \r \t` als Kurzform und die übrigen Steuerzeichen
   U+0000–U+001F als `\u00xx` (Hex klein). Alle anderen Zeichen, auch Umlaute, Emoji, `/`, U+2028 und U+007F,
   stehen unmaskiert im UTF-8.
5. `createdAt` als ganze Zahl ohne Exponent.

Nicht enthalten sind der Erledigt-Haken der Aufgaben (die Aufgabenverfolgung soll ein freigegebenes Protokoll
nicht ungültig machen), Belege (`refs`), Sprecherliste, Kennungen und die Merker für Handänderungen. Eine
Umbenennung von Personen zählt nur, wenn sie Text im Protokoll oder in den Aufgaben ändert.

Python: `json.dumps(d, ensure_ascii=False, sort_keys=True, separators=(",", ":"))`. Kotlin: eigener Writer in
`ContentHash.canonical` (org.json maskiert anders). Paritätstest:
`app/src/test/resources/inhalt_pruefsumme.json` (Besprechung, erwartete kanonische Form und Hash), geprüft von
`pc/tests/test_freigabe.py` und `app/src/test/java/de/protokollki/data/ContentHashTest.kt`.

## Verhalten

- Gültig freigegeben = `approval.status == "freigegeben"` und `approval.contentHash` gleich der aktuellen Prüfsumme.
- `"zur_freigabe"` (von der App vorgelegt) sperrt nichts; der Hausserver wertet weiter aus. Unbekannte Werte gelten als Entwurf. Unterschriften können zusätzlich `place` tragen, Verlaufsstände der App weitere Felder (mode, location, chair, minuteTaker, agenda, segments, speakers); beides bleibt beim Lesen erhalten.
- PC-Weboberfläche: „Freigeben“ (Name vorbelegt mit „Mein Name“ aus den Einstellungen, optional Unterschrift auf
  einer Zeichenfläche), Statusanzeige, Reiter „Verlauf“. API: `POST /api/meeting/<id>/approve {by, signature}`;
  `GET /api/meeting/<id>` liefert zusätzlich `contentHash` und `approvalValid`.
- Jede Änderung über `/api/meeting/<id>/update`, die die Prüfsumme ändert, setzt eine gültige Freigabe auf
  `entwurf` und schreibt einen Verlaufseintrag; „Neu erstellen“ (`/api/process`) ebenso.
- Export (Word, PDF, Markdown) am Ende vor dem KI-Hinweis:
  - `Einwilligung der Anwesenden eingeholt am TT.MM.JJJJ HH:MM (gesprochen, 0:00–0:12)` bzw. `(abgehakt: Namen)`
    (auch im App-Export, `ExportContent.consentNote`);
  - `Freigegeben von X am TT.MM.JJJJ HH:MM · Prüfsumme <erste 12 Hex>` mit Unterschriftsbildern (Word, PDF) und
    `Unterschrieben von …` für weitere Unterzeichnende; passt die Prüfsumme nicht mehr oder war das Protokoll
    früher freigegeben: `Entwurf (geändert nach Freigabe)`.
- Hausserver: reicht `consent`, `approval` und `history` unverändert durch. Ein Paket mit
  `approval.status == "freigegeben"` lehnt er mit 409 `{"error": "Protokoll ist freigegeben. …", "code": "freigegeben"}`
  ab; `hausclient` meldet das als `ProtocolApprovedError` und sendet ein freigegebenes Paket in `run()` gar nicht erst.

## App (Handy)

- Logik: `data/Freigabe.kt` (Status, Sperre), `data/History.kt` (Verlauf, Vergleich), Oberfläche
  `ui/screens/FreigabeScreen.kt` und `HistoryScreen.kt`. Prüfsumme immer über `ContentHash`.
- Unterschriften je Rolle der Vorlage (ohne Unterschriftsfeld: „Protokollführung“) stehen alle in
  `approval.signatures` als `{by, at, signature, role, place}`; `approval.signature` bleibt leer (die PC-Version
  zeigt es zusätzlich). Unterschriften vom PC ohne `role` erscheinen im Export als „Unterschrift“.
- Status: Die erste Unterschrift legt das Protokoll vor (`zur_freigabe`); freigeben erst, wenn alle Rollen
  unterschrieben haben. Freigegeben verwirft `MeetingRepository.save` jede Inhaltsänderung (Erledigt-Haken
  bleiben erlaubt), bis „Freigabe zurücknehmen“ (Eintrag `freigabe_zurueckgenommen` mit Grund).
  Ändert sich der Inhalt während `zur_freigabe`, zurück auf `entwurf` (Eintrag `zurueck_entwurf`).
- Verlaufsaktionen der App: `erstellt`, `neu_erstellt`, `bearbeitet`, `wiederhergestellt`, `ausgangsstand`,
  `fassung`, `zur_freigabe`, `unterschrieben`, `freigegeben`, `freigabe_zurueckgenommen`, `zurueck_entwurf`.
  Höchstens 60 Einträge, Schnappschüsse zusammen höchstens 600 000 Zeichen (ältere verlieren zuerst den Schnappschuss).
