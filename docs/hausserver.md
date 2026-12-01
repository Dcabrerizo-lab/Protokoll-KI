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
