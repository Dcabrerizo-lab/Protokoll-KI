"""Store-Texte von Protokoll KI (Google Play und App Store), mit Längenprüfung.
Aufruf: python3 scripts/store/texte.py <Ausgabeordner>  → texte-google-play.md, texte-app-store.md, texte.json
Zählt Unicode-Zeichen inklusive Zeilenumbrüche, wie Play Console und App Store Connect."""
import json, pathlib, re, sys

PLAY_NAME = "Protokoll KI – Besprechungen"
PLAY_KURZ = "Besprechungen und Diktate offline protokollieren: Sprecher, Aufgaben, Ordner."

GEMEINSAM_ANFANG = """Protokoll KI schreibt Ihre Besprechungen und Diktate mit, vollständig auf Ihrem {geraet}. Keine Cloud, kein Konto, keine Daten verlassen das Gerät. Gemacht für soziale Einrichtungen, Pflege, Praxen, Kanzleien, Behörden, Betriebsräte, Mitarbeitervertretungen und Vereine.

✓ Spracherkennung, Sprechererkennung und Protokoll-KI auf dem Gerät
✓ Ergebnis- oder Wortprotokoll mit Aufgaben: wer macht was bis wann
✓ Sprachnotizen direkt in die richtige Akte

So funktioniert's
• Besprechung aufnehmen oder Audiodatei importieren
• Die KI erkennt, wer wann spricht
• Sie erhalten ein Ergebnisprotokoll mit Themen, Beschlüssen und offenen Punkten oder ein Wortprotokoll
• Aufgaben werden automatisch erkannt, mit Zuständigen und Frist

Sprachnotizen und Dokumentation
Diktieren Sie eine Notiz nach dem Gespräch, dem Hausbesuch oder der Visite. Legen Sie eigene Ordner an, je Klient/in, Patient/in, Gremium oder Projekt. Sagen Sie „Notiz für Frau Meier“, schlägt die App den passenden Ordner selbst vor.

Teamarbeit über den eigenen Server
Mit dem Hausserver Ihrer Einrichtung teilen Sie Aufgabenlisten und Protokolle im Team, auf Android, iPhone, PC und im Browser. Alles ist Ende-zu-Ende verschlüsselt, der Server sieht keine Inhalte. Ein Team-Postfach für kurze Nachrichten lässt sich ein- und ausschalten. Ohne Hausserver funktioniert die App ganz normal allein.
"""

PLAY_FUNKTIONEN = """
Funktionen
• Einstellbar für Ihre Branche: Medizin und Praxis, Pflege, Wohlfahrtspflege und Soziale Arbeit, Recht, Behörde, Betriebsrat und MAV, Verein
• Formale Vorlagen: Dienst- und Fallbesprechung, Teamsitzung, Übergabe, Hilfeplangespräch, Supervision, Vereinssitzung mit Abstimmungen
• Tagesordnung vorab eingeben, das Protokoll folgt den TOPs
• Klare Erkennung auch bei Lärm: Störgeräusche werden auf dem Handy herausgefiltert
• Fachbegriffe genauer: Zusatzpaket für Handys ab 8 GB Arbeitsspeicher
• Über 20 Sprachen, auch gemischt in einer Besprechung; Protokoll auf Deutsch, auf Wunsch mit Kurzfassung für Gäste in ihrer Sprache
• Protokoll-Vorschau schon während des Schreibens
• Jeder Protokollpunkt springt zur passenden Stelle in der Aufnahme
• Fragen an alle Besprechungen stellen, mit Quellen
• Stimmprofile: bekannte Stimmen automatisch mit Namen
• Eigenes Wörterbuch für Namen und Fachbegriffe
• Export als PDF, Word, Markdown oder Text, auf Wunsch geschwärzt
• Datenschutz: App-Sperre, Screenshot-Schutz, Einwilligung erfassen, Löschfristen
• Zusammenarbeit mit dem PC-Programm für Windows und Linux

Datenschutz
Das Internet wird nur einmal für den Download der KI-Modelle (1,5 bis 5,6 GB je nach Handy) benötigt. Danach funktioniert die App auch im Flugmodus. Da wir keinen Zugriff auf Ihre Daten haben, brauchen Sie mit uns keinen Auftragsverarbeitungsvertrag.

Hinweis: Bitte holen Sie vor jeder Aufnahme das Einverständnis aller Anwesenden ein. KI-Protokolle können Fehler enthalten und sollten vor der Weitergabe gelesen werden."""

APPLE_FUNKTIONEN = """
Funktionen
• Einstellbar für Ihre Branche: Medizin und Praxis, Pflege, Wohlfahrtspflege und Soziale Arbeit, Recht, Behörde, Betriebsrat und MAV, Verein
• Protokollarten für Teamsitzung, Fallbesprechung, Übergabe und mehr
• Sprecher benennen, Aufgaben bearbeiten und abhaken
• Aufnahme läuft weiter, wenn der Bildschirm aus ist
• Eigenes Wörterbuch für Namen und Fachbegriffe
• Export als PDF, Markdown oder Text
• Team beitreten per QR-Code, Mitteilungen bei neuen Aufgaben und Nachrichten

Datenschutz
Das Internet wird nur einmal für den Download der KI-Modelle (etwa 1,8 bis 3,1 GB je nach iPhone) benötigt. Danach funktioniert die App auch im Flugmodus. Da wir keinen Zugriff auf Ihre Daten haben, brauchen Sie mit uns keinen Auftragsverarbeitungsvertrag.

Hinweis: Bitte holen Sie vor jeder Aufnahme das Einverständnis aller Anwesenden ein. KI-Protokolle können Fehler enthalten und sollten vor der Weitergabe gelesen werden."""

PLAY_BESCHREIBUNG = GEMEINSAM_ANFANG.format(geraet="Handy") + PLAY_FUNKTIONEN
APPLE_BESCHREIBUNG = GEMEINSAM_ANFANG.format(geraet="iPhone") + APPLE_FUNKTIONEN

PLAY_NEU = ("Erste Version im Play Store: Besprechungen und Sprachnotizen offline protokollieren, mit Sprechern, Aufgaben "
            "und Ordnern je Klient/in. Genaue Fachbegriffe, klare Erkennung bei Lärm, über 20 Sprachen mit Kurzfassung für "
            "Gäste und eine Vorschau des Protokolls schon während des Schreibens.")
APPLE_NAME = "Protokoll KI"
APPLE_UNTERTITEL = "Besprechung & Diktat offline"
APPLE_KEYWORDS = "Transkription,Sitzung,Teamsitzung,Sprachnotiz,Aufnahme,Pflege,Praxis,MAV,Betriebsrat,Verein,Meeting"
APPLE_WERBETEXT = ("Besprechungen und Diktate auf dem iPhone protokollieren: Sprecher, Beschlüsse, Aufgaben und Ordner je Akte. "
                   "Ohne Cloud, ohne Konto, auch im Flugmodus.")
APPLE_NEU = "Erste Version für das iPhone."

GRENZEN = [
    ("Play: App-Name", PLAY_NAME, 30), ("Play: Kurzbeschreibung", PLAY_KURZ, 80),
    ("Play: Beschreibung", PLAY_BESCHREIBUNG, 4000), ("Play: Neuigkeiten", PLAY_NEU, 500),
    ("Apple: Name", APPLE_NAME, 30), ("Apple: Untertitel", APPLE_UNTERTITEL, 30),
    ("Apple: Schlüsselwörter", APPLE_KEYWORDS, 100), ("Apple: Werbetext", APPLE_WERBETEXT, 170),
    ("Apple: Beschreibung", APPLE_BESCHREIBUNG, 4000), ("Apple: Neu in dieser Version", APPLE_NEU, 4000),
]
VERBOTEN = [r"\bPlaud\b", r"100\s?%", r"DSGVO-konform", r"garantiert", r"Bürgergeld"]


def pruefen():
    fehler = []
    for name, text, n in GRENZEN:
        if len(text) > n: fehler.append(f"{name}: {len(text)} > {n}")
        for v in VERBOTEN:
            if re.search(v, text): fehler.append(f"{name}: verbotene Aussage {v}")
    kw = APPLE_KEYWORDS.split(",")
    if any(k != k.strip() or not k for k in kw) or len(set(map(str.lower, kw))) != len(kw): fehler.append("Schlüsselwörter: Leerzeichen/Doppel")
    namen = (APPLE_NAME + " " + APPLE_UNTERTITEL).lower()
    for k in kw:
        if k.lower() in namen.split(): fehler.append(f"Schlüsselwort {k} steht schon im Namen/Untertitel")
    return fehler


def block(titel, text, n):
    return f"### {titel} (max. {n})\n\n```\n{text}\n```\n({len(text)} Zeichen)\n"


def main(out):
    f = pruefen()
    if f: sys.exit("\n".join(f))
    out = pathlib.Path(out); out.mkdir(parents=True, exist_ok=True)
    play = ["# Google Play: Store-Eintrag (Deutsch)\n", block("App-Name", PLAY_NAME, 30), block("Kurzbeschreibung", PLAY_KURZ, 80),
            block("Vollständige Beschreibung", PLAY_BESCHREIBUNG, 4000), block("Neuigkeiten", PLAY_NEU, 500)]
    apple = ["# App Store: Store-Eintrag (Deutsch)\n", block("Name", APPLE_NAME, 30), block("Untertitel", APPLE_UNTERTITEL, 30),
             block("Werbetext", APPLE_WERBETEXT, 170), block("Schlüsselwörter (kommagetrennt, ohne Leerzeichen)", APPLE_KEYWORDS, 100),
             block("Beschreibung", APPLE_BESCHREIBUNG, 4000), block("Neu in dieser Version", APPLE_NEU, 4000)]
    (out / "texte-google-play.md").write_text("\n".join(play))
    (out / "texte-app-store.md").write_text("\n".join(apple))
    (out / "texte.json").write_text(json.dumps({k: v for k, v, _ in GRENZEN}, ensure_ascii=False, indent=1))
    for name, text, n in GRENZEN: print(f"{len(text):5d}/{n:<5d} {name}")


if __name__ == "__main__":
    main(sys.argv[1] if len(sys.argv) > 1 else "store-out")
