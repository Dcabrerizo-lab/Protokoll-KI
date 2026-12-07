// Automatisch erzeugt von scripts/ios/gen_core.py aus pc/pkpc/generator.py. Nicht von Hand ändern.
// Wortgleich mit der Android-App (engine/ProtocolGenerator.kt) und dem PC-Programm.
// swiftlint:disable all

public enum Prompts {
    public static let SYSTEM = "Du bist ein erfahrener, sorgfältiger Protokollführer in deutschen Unternehmen und Einrichtungen. Du schreibst sachlich, präzise und in korrektem Deutsch. Du hältst dich strikt an das Transkript und erfindest nichts. Erkennbare Fehler der automatischen Spracherkennung korrigierst du stillschweigend sinngemäß."
    public static let NOTES_PROMPT = "%s\n\nHier ist Teil %d von %d des Transkripts. Notiere knapp in Stichpunkten:\n- besprochene Themen mit den wesentlichen Aussagen (wer vertritt welche Position),\n- Entscheidungen und Beschlüsse,\n- offene Fragen,\n- vereinbarte Aufgaben (wer, was, bis wann),\n- Aussagen, dass frühere Aufgaben erledigt sind,\n- Namen von Klienten, Patienten oder Bewohnern sowie Adressen und Diagnosen.\nBehalte hinter jedem Stichpunkt die Zeilennummer aus dem Transkript in eckigen Klammern bei, z. B. [12]. Keine Einleitung.\n\nTranskript:\n%s"
    public static let CITE_RULE = "Quellenangabe: Setze an das Ende JEDES Punkts, Beschlusses, offenen Punkts und jeder Aufgabe die Nummer der Transkriptzeile, die ihn belegt, in eckigen Klammern, Muster: \"<Aussage>. [8]\"."
    public static let TASK_RULES = "Regeln für \"aufgaben\" (alles, was jemand erledigen soll oder zugesagt hat):\n- \"aufgabe\": kurz und konkret, mit dem Verb am Ende, Muster: \"<Gegenstand> <Verb> [Zeilennummer]\".\n- \"verantwortlich\": Name der Person, die die Aufgabe übernimmt, wie er im Gespräch fällt. Wird jemand mit \"Frau …\" oder \"Herr …\" angesprochen oder genannt, diesen Namen verwenden. Sagt jemand \"mache ich\", \"übernehme ich\" oder \"ich kümmere mich\" oder kündigt an, etwas selbst zu erledigen (\"Ich rufe sie zurück\", \"Die Rede übernehme ich\"), ist es die sprechende Person (Name vor dem Doppelpunkt). Bittet jemand eine andere Person um etwas und diese sagt zu, ist es die zusagende Person. Personen, über die nur gesprochen wird (Klienten, Patienten, Bewohner), sind nicht verantwortlich. Unklar: \"offen\".\n- \"frist\": die Zeitangabe GENAU so, wie sie im Gespräch genannt wurde (z. B. \"Freitag\", \"Ende Januar\", \"15. Januar\", \"nächste Sitzung\"). NICHT selbst in ein Datum umrechnen. Keine Angabe: \"offen\".\n- Nur echte Aufgaben, nichts erfinden.\nRegeln für \"sensible_daten\": Namen von Klienten, Patienten, Bewohnern oder anderen Personen, über die gesprochen wird (NICHT die Teilnehmenden), sowie Adressen, Telefonnummern, Geburtsdaten und Diagnosen, jeweils genau so geschrieben wie im Transkript. Leere Liste, wenn keine."
    public static let AGENDA_RULE = "Tagesordnung: Gliedere \"themen\" nach der Tagesordnung, Titel jeweils \"TOP 1: …\", \"TOP 2: …\". Nicht besprochene TOPs trotzdem aufführen mit dem einzigen Punkt \"Nicht besprochen.\". Zusätzliche Themen danach unter \"Sonstiges\"."
    public static let MARK = "[MARKIERT] "
    public static let HIGHLIGHT_RULE = "Markierte Stellen: Mit \"[MARKIERT]\" gekennzeichnete Stellen hat die Nutzerin oder der Nutzer während der Aufnahme als besonders wichtig markiert. Ihr Inhalt muss im Protokoll berücksichtigt werden, ohne etwas hinzuzuerfinden."
    public static let HIGHLIGHT_NOTES_RULE = "Mit \"[MARKIERT]\" gekennzeichnete Zeilen wurden als besonders wichtig markiert: Beginne Stichpunkte, die darauf beruhen, ebenfalls mit \"[MARKIERT]\"."
    public static let FOLLOWUP_RULE = "Regeln für \"erledigte_aufgaben\": Kennungen (z. B. \"A2 [14]\") der offenen Aufgaben aus früheren Besprechungen, von denen im Gespräch gesagt wird, dass sie erledigt sind, jeweils mit der belegenden Zeilennummer. Nur bei klarer Aussage. Leere Liste, wenn keine."
    public static let SUMMARY_PROMPT = "Erstelle aus dem Material am Ende ein professionelles Ergebnisprotokoll als JSON:\n- \"zusammenfassung\": 3 bis 5 Sätze, worum es ging und was herauskam (ohne Quellenangabe).\n- \"themen\": die besprochenen Themen in zeitlicher Reihenfolge. Je Thema ein kurzer \"titel\" und 2 bis 6 \"punkte\" mit Ergebnissen, Argumenten und Zahlen (vollständige, knappe Sätze).\n- \"beschluesse\": Entscheidungen, die die Runde getroffen hat, und jede Abstimmung mit ihrem Ergebnis (angenommen/abgelehnt). Auch Entscheidungen gegen etwas (\"führen wir derzeit nicht ein\", \"keine neuen Laptops\") sind Beschlüsse. Reine Aufgabenverteilungen gehören NICHT hierher, sondern zu \"aufgaben\". Leere Liste, wenn keine.\n- \"offene_punkte\": ungeklärte Fragen und vertagte Themen. Leere Liste, wenn keine.\n- \"aufgaben\", \"erledigte_aufgaben\", \"sensible_daten\": siehe Regeln.\n\n%s\n\n%s\n\n%s"
    public static let TASKS_PROMPT = "Extrahiere alle Aufgaben, die im Gespräch am Ende vereinbart, zugesagt oder jemandem zugewiesen wurden, als JSON. Keine Aufgaben: \"aufgaben\": []\n\n%s\n\n%s\n\nTranskript:\n%s"
    public static let JSON_STRING = "string ::= \"\\\"\" ( [^\"\\\\\\x7F\\x00-\\x1F] | \"\\\\\" ([\"\\\\/bfnrt] | \"u\" [0-9a-fA-F]{4}) )* \"\\\"\"\nstrlist ::= \"[]\" | \"[\\n    \" string (\",\\n    \" string)* \"\\n  ]\"\npunktliste ::= \"[]\" | \"[\\n        \" string (\",\\n        \" string)* \"\\n      ]\"\ntasks ::= \"[]\" | \"[\\n    \" task (\",\\n    \" task)* \"\\n  ]\"\ntask ::= \"{\\n      \\\"aufgabe\\\": \" string \",\\n      \\\"verantwortlich\\\": \" string \",\\n      \\\"frist\\\": \" string \"\\n    }\"\ntail ::= \",\\n  \\\"erledigte_aufgaben\\\": \" strlist \",\\n  \\\"sensible_daten\\\": \" strlist"
    public static let SUMMARY_GRAMMAR = "root ::= \"{\\n  \\\"zusammenfassung\\\": \" string \",\\n  \\\"themen\\\": \" themen \",\\n  \\\"beschluesse\\\": \" strlist \",\\n  \\\"offene_punkte\\\": \" strlist \",\\n  \\\"aufgaben\\\": \" tasks tail \"\\n}\"\nthemen ::= \"[\\n    \" thema (\",\\n    \" thema)* \"\\n  ]\"\nthema ::= \"{\\n      \\\"titel\\\": \" string \",\\n      \\\"punkte\\\": \" punktliste \"\\n    }\"\nstring ::= \"\\\"\" ( [^\"\\\\\\x7F\\x00-\\x1F] | \"\\\\\" ([\"\\\\/bfnrt] | \"u\" [0-9a-fA-F]{4}) )* \"\\\"\"\nstrlist ::= \"[]\" | \"[\\n    \" string (\",\\n    \" string)* \"\\n  ]\"\npunktliste ::= \"[]\" | \"[\\n        \" string (\",\\n        \" string)* \"\\n      ]\"\ntasks ::= \"[]\" | \"[\\n    \" task (\",\\n    \" task)* \"\\n  ]\"\ntask ::= \"{\\n      \\\"aufgabe\\\": \" string \",\\n      \\\"verantwortlich\\\": \" string \",\\n      \\\"frist\\\": \" string \"\\n    }\"\ntail ::= \",\\n  \\\"erledigte_aufgaben\\\": \" strlist \",\\n  \\\"sensible_daten\\\": \" strlist"
    public static let TASKS_GRAMMAR = "root ::= \"{\\n  \\\"aufgaben\\\": \" tasks tail \"\\n}\"\nstring ::= \"\\\"\" ( [^\"\\\\\\x7F\\x00-\\x1F] | \"\\\\\" ([\"\\\\/bfnrt] | \"u\" [0-9a-fA-F]{4}) )* \"\\\"\"\nstrlist ::= \"[]\" | \"[\\n    \" string (\",\\n    \" string)* \"\\n  ]\"\npunktliste ::= \"[]\" | \"[\\n        \" string (\",\\n        \" string)* \"\\n      ]\"\ntasks ::= \"[]\" | \"[\\n    \" task (\",\\n    \" task)* \"\\n  ]\"\ntask ::= \"{\\n      \\\"aufgabe\\\": \" string \",\\n      \\\"verantwortlich\\\": \" string \",\\n      \\\"frist\\\": \" string \"\\n    }\"\ntail ::= \",\\n  \\\"erledigte_aufgaben\\\": \" strlist \",\\n  \\\"sensible_daten\\\": \" strlist"
    public static let CUSTOM_RULE_HEAD = "Gliedere \"themen\" genau in diese Abschnitte, in dieser Reihenfolge und mit genau diesen Titeln:"
    public static let CUSTOM_RULE_TAIL = "Je Abschnitt alle passenden Punkte aus dem Gespräch als vollständige, knappe Sätze. Wurde zu einem Abschnitt nichts gesagt: \"punkte\": []. Was in keinen Abschnitt passt, danach als weiteres Thema mit eigenem Titel."
    public static let NO_ENTRY = "Keine Angaben."
    public static let LANGUAGE_RULE = "Sprache: Das Gespräch wurde auf %s geführt. Schreibe alle Texte im JSON (\"zusammenfassung\", \"titel\", \"punkte\", \"beschluesse\", \"offene_punkte\", \"aufgabe\") auf %s. Namen, Zahlen und Zeitangaben unverändert übernehmen."
    public static let TEMPLATE_RULES: [String: String] = [
        "DIENSTBESPRECHUNG": "Vorlage Dienstbesprechung: Gliedere \"themen\" nach Bereichen wie \"Informationen\", \"Organisation und Dienstplan\", \"Termine\", \"Sonstiges\" (nur Bereiche, die vorkamen; passende eigene Titel erlaubt). Termine immer mit Datum bzw. Zeitangabe nennen.",
        "FALLBESPRECHUNG": "Vorlage Fallbesprechung: Je besprochenem Fall (Klient, Patient, Bewohner) ein Thema mit dem Titel \"Fall: <Name oder Kürzel wie im Gespräch>\". Punkte, soweit besprochen, in dieser Reihenfolge und mit diesen Anfängen: \"Ausgangslage: …\", \"Einschätzung: …\", \"Vereinbarte Maßnahmen: …\", \"Nächste Überprüfung: …\". Fachlich und wertschätzend formulieren, keine Vermutungen.",
        "UEBERGABE": "Vorlage Übergabe: Je Person (Klient, Patient, Bewohner) ein Thema mit dem Namen als Titel. Punkte, soweit genannt: \"Befinden: …\", \"Besonderheiten: …\", \"Pflege/Medikation: …\", \"Für den nächsten Dienst: …\". Allgemeine Informationen unter dem Titel \"Allgemein\". Kurz und eindeutig.",
        "VEREINSSITZUNG": "Vorlage Vereinssitzung: Formales Sitzungsprotokoll. Erstes Thema \"Eröffnung und Formalien\" (Begrüßung, Beschlussfähigkeit, Genehmigung der Tagesordnung und des letzten Protokolls), soweit erwähnt. Jede Abstimmung gehört in \"beschluesse\" im Format \"<Beschlusstext> – Abstimmung: X Ja, Y Nein, Z Enthaltungen, angenommen.\" bzw. \"… einstimmig angenommen.\" oder \"… abgelehnt.\". Zahlen nur, wenn sie genannt wurden.",
        "GREMIENSITZUNG": "Vorlage Betriebsrats-/MAV-Sitzung: Formale Sitzungsniederschrift. Erstes Thema \"Eröffnung und Formalien\" (ordnungsgemäße Ladung, Anwesenheit, Beschlussfähigkeit, Genehmigung der Tagesordnung und der letzten Niederschrift), soweit erwähnt. Danach je Tagesordnungspunkt ein Thema. Jeder Beschluss gehört in \"beschluesse\" im Format \"<Beschlusstext> – Abstimmung: X Ja, Y Nein, Z Enthaltungen, angenommen.\" bzw. \"… einstimmig angenommen.\" oder \"… abgelehnt.\". Bei beteiligungspflichtigen Maßnahmen (z. B. Einstellung, Versetzung, Kündigung, Betriebs- oder Dienstvereinbarung) die Entscheidung des Gremiums nennen: Zustimmung, Zustimmungsverweigerung mit Grund oder Einwendungen. Zahlen und Gründe nur, wenn sie genannt wurden.",
        "HILFEPLANGESPRAECH": "Vorlage Hilfeplangespräch (§ 36 SGB VIII): Themen mit diesen Titeln, soweit besprochen: \"Ausgangslage und Verlauf\", \"Sichtweisen der Beteiligten\", \"Ziele\", \"Vereinbarte Hilfen\", \"Zuständigkeiten\", \"Nächster Termin\". Ziele konkret und überprüfbar, Hilfen mit Art und Umfang, Zuständigkeiten mit Name oder Stelle, den nächsten Termin mit Datum bzw. Zeitangabe. Das Kind bzw. die jugendliche Person nur mit Vornamen oder Kürzel wie im Gespräch nennen. Fachlich und wertschätzend formulieren, keine Vermutungen.",
        "TEAMSITZUNG": "Vorlage Teamsitzung: Ein Thema je besprochenem Punkt, in zeitlicher Reihenfolge, mit kurzem sachlichem Titel. Absprachen, die für alle gelten, gehören in \"beschluesse\". Termine immer mit Datum bzw. Zeitangabe nennen.",
        "ELTERNGESPRAECH": "Vorlage Elterngespräch: Themen mit diesen Titeln, soweit besprochen: \"Anlass\", \"Sichtweise der Fachkräfte\", \"Sichtweise der Eltern\", \"Vereinbarungen\", \"Nächster Termin\". Sichtweisen getrennt und neutral wiedergeben. Jede Vereinbarung auch in \"beschluesse\". Wertschätzend formulieren, keine Bewertung von Eltern oder Kind.",
        "TELEFONAT": "Vorlage Telefonat/Gesprächsnotiz: Gespräch zwischen zwei Personen. Themen mit diesen Titeln, soweit besprochen: \"Anlass und Anliegen\", \"Besprochene Punkte\", \"Absprachen\", \"Rückruf und nächste Schritte\". Bei jeder Aussage und Zusage klar angeben, welche der beiden Personen sie macht. Telefonnummern, Termine und Fristen genau so übernehmen, wie sie genannt wurden.",
        "SUPERVISION": "Vorlage Supervision: Je Fall oder Anliegen ein Thema mit dem Titel \"Fall: <Kürzel>\" bzw. \"Anliegen: <kurzer Titel>\". Punkte, soweit besprochen: \"Fragestellung: …\", \"Erkenntnisse: …\", \"Nächste Schritte: …\". Klienten, Patienten und Bewohner nie mit vollem Namen, nur mit Kürzel (z. B. \"Frau M.\"). Persönliches aus dem Team nur sinngemäß und ohne Wertung.",
    ]
    public static let CROSS_LANGUAGE_RULE = "Sprache des Transkripts: %s. Schreibe das gesamte Protokoll auf Deutsch; Namen bleiben, wie sie im Gespräch genannt werden."
    public static let CROSS_LANGUAGES_RULE = "Sprachen des Transkripts: %s. Schreibe das gesamte Protokoll auf Deutsch; Namen bleiben, wie sie im Gespräch genannt werden."
    public static let TRANSLATE_SYSTEM = "Du bist ein professioneller Übersetzer für Besprechungsprotokolle. Du übersetzt genau und vollständig und fügst nichts hinzu."
    public static let TRANSLATE_PROMPT = "Übersetze jede Zeile. Ausgangssprache: %s. Zielsprache: %s.\n- Jede Zeile beginnt mit einer Kennung wie \"T1.2:\". Gib jede Kennung genau einmal und unverändert zurück, danach die Übersetzung, eine Zeile je Kennung.\n- Namen von Personen, Orten und Einrichtungen, Zahlen, Datumsangaben und Abkürzungen unverändert übernehmen.\n- Nichts hinzufügen, nichts weglassen, keine Erklärungen.\n\nZeilen:\n%s"
    public static let LANGUAGE_NAMES: [String: String] = [
        "de": "Deutsch",
        "en": "Englisch",
        "fr": "Französisch",
        "es": "Spanisch",
        "it": "Italienisch",
        "pt": "Portugiesisch",
        "nl": "Niederländisch",
        "pl": "Polnisch",
        "cs": "Tschechisch",
        "sk": "Slowakisch",
        "sl": "Slowenisch",
        "hr": "Kroatisch",
        "sr": "Serbisch",
        "bs": "Bosnisch",
        "bg": "Bulgarisch",
        "ro": "Rumänisch",
        "hu": "Ungarisch",
        "el": "Griechisch",
        "da": "Dänisch",
        "sv": "Schwedisch",
        "no": "Norwegisch",
        "fi": "Finnisch",
        "et": "Estnisch",
        "lv": "Lettisch",
        "lt": "Litauisch",
        "mt": "Maltesisch",
        "ru": "Russisch",
        "uk": "Ukrainisch",
        "tr": "Türkisch",
        "ar": "Arabisch",
        "fa": "Persisch",
        "ku": "Kurdisch",
        "sq": "Albanisch",
        "zh": "Chinesisch",
        "ja": "Japanisch",
        "ko": "Koreanisch",
        "vi": "Vietnamesisch",
        "hi": "Hindi",
        "ur": "Urdu",
        "he": "Hebräisch",
        "id": "Indonesisch",
        "ka": "Georgisch",
        "kk": "Kasachisch",
        "sw": "Suaheli",
        "ne": "Nepalesisch",
    ]
    public static let GUEST_RELIABLE: [String] = ["en", "fr", "es", "pt"]
    public static let GUEST_LESS_ACCURATE: [String] = ["it", "nl", "pl", "tr", "ru", "uk", "cs", "ro", "ar", "id", "vi", "zh"]
    public static let GUEST_NOTICE_DE = "Maschinell übersetzt – vor Weitergabe bitte prüfen."
    /// Titel, Kernpunkte, Beschlüsse, Aufgaben, verantwortlich, Frist, offen, Sprachname, Hinweis
    public static let GUEST_WORDS: [String: [String]] = [
        "en": ["Summary", "Key points", "Decisions", "Tasks", "responsible", "due", "open", "English", "Machine-translated – please check before passing it on."],
        "fr": ["Résumé", "Points clés", "Décisions", "Tâches", "responsable", "échéance", "ouvert", "Français", "Traduction automatique – à vérifier avant toute diffusion."],
        "es": ["Resumen", "Puntos clave", "Decisiones", "Tareas", "responsable", "plazo", "abierto", "Español", "Traducción automática – revísela antes de compartirla."],
        "it": ["Sintesi", "Punti chiave", "Decisioni", "Compiti", "responsabile", "scadenza", "aperto", "Italiano", "Traduzione automatica – verificare prima di inoltrarla."],
        "nl": ["Samenvatting", "Kernpunten", "Besluiten", "Taken", "verantwoordelijk", "termijn", "open", "Nederlands", "Machinaal vertaald – controleer dit vóór het doorsturen."],
        "pt": ["Resumo", "Pontos principais", "Decisões", "Tarefas", "responsável", "prazo", "em aberto", "Português", "Tradução automática – verifique antes de partilhar."],
        "pl": ["Podsumowanie", "Najważniejsze punkty", "Decyzje", "Zadania", "odpowiedzialny", "termin", "otwarte", "Polski", "Tłumaczenie maszynowe – sprawdź przed przekazaniem."],
        "tr": ["Özet", "Ana noktalar", "Kararlar", "Görevler", "sorumlu", "son tarih", "açık", "Türkçe", "Makine çevirisidir – paylaşmadan önce lütfen kontrol edin."],
        "ru": ["Краткое изложение", "Основные пункты", "Решения", "Задачи", "ответственный", "срок", "открыто", "Русский", "Машинный перевод – проверьте перед передачей."],
        "uk": ["Короткий виклад", "Основні пункти", "Рішення", "Завдання", "відповідальний", "строк", "відкрито", "Українська", "Машинний переклад – перевірте перед передаванням."],
        "cs": ["Shrnutí", "Hlavní body", "Rozhodnutí", "Úkoly", "odpovídá", "termín", "otevřeno", "Čeština", "Strojový překlad – před předáním zkontrolujte."],
        "ro": ["Rezumat", "Puncte principale", "Decizii", "Sarcini", "responsabil", "termen", "deschis", "Română", "Traducere automată – verificați înainte de transmitere."],
        "ar": ["ملخص", "النقاط الرئيسية", "القرارات", "المهام", "المسؤول", "الموعد النهائي", "مفتوح", "العربية", "ترجمة آلية – يرجى المراجعة قبل المشاركة."],
        "id": ["Ringkasan", "Poin utama", "Keputusan", "Tugas", "penanggung jawab", "tenggat", "terbuka", "Bahasa Indonesia", "Terjemahan mesin – periksa sebelum dibagikan."],
        "vi": ["Tóm tắt", "Điểm chính", "Quyết định", "Nhiệm vụ", "người phụ trách", "hạn", "chưa xác định", "Tiếng Việt", "Bản dịch máy – vui lòng kiểm tra trước khi chia sẻ."],
        "zh": ["摘要", "要点", "决定", "任务", "负责人", "期限", "待定", "中文", "机器翻译 – 转发前请核对。"],
    ]
}
