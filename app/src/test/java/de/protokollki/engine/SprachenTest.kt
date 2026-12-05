package de.protokollki.engine

import de.protokollki.data.Meeting
import de.protokollki.data.Segment
import de.protokollki.data.Speaker
import de.protokollki.data.TaskItem
import de.protokollki.data.TaskTracker
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Weitere Besprechungssprachen: Sprachwahl, Spracherkennung am Text, Protokollsprache, Prompts. */
class SprachenTest {

    private class FakeModel(val answer: String) : TextModel {
        override val contextSize: Int = 16384
        val prompts = mutableListOf<String>()
        val systems = mutableListOf<String>()
        override fun countTokens(text: String) = (text.length * 0.3).toInt() + 1
        override fun complete(system: String, user: String, maxTokens: Int, temperature: Float,
                              grammar: String?, progress: LlmProgress?): String {
            prompts += user; systems += system
            return answer
        }
    }

    private val monday = 1795431600000L // Montag, 23.11.2026
    private val polish = listOf(
        Segment(0, 0f, 4f, "Dzień dobry, pani Nowak, krótko o grafiku dyżurów na grudzień."),
        Segment(1, 4.5f, 8f, "W drugim tygodniu brakuje mi jeszcze dwóch nocnych dyżurów."),
        Segment(0, 8.5f, 12f, "Czy może pani dokończyć grafik i wywiesić go do środy?"),
        Segment(1, 12.5f, 15f, "Tak, do środy będzie wywieszony."),
    )
    private val speakers = listOf(Speaker(0, "Person 1"), Speaker(1, "Frau Nowak"))

    @Test
    fun languagesAndPack() {
        assertEquals(Lang.TR, Lang.of("tr"))
        assertEquals(Lang.DE, Lang.of("auto"))
        assertNull(Lang.known("auto"))
        assertNull(Lang.known("xx"))
        assertEquals(Lang.PT, Lang.known("pt-BR"))
        assertNull(Lang.onPhone("da"))                          // nur PC
        assertEquals(Lang.DA, Lang.known("da"))
        assertFalse(Lang.DA in Lang.meetingLanguages)
        assertTrue(Lang.needsPack("tr") && Lang.needsPack("ar") && Lang.needsPack("id") && Lang.needsPack("zh-CN") && Lang.needsPack("vi"))
        assertFalse(Lang.needsPack("pl") || Lang.needsPack("ru") || Lang.needsPack("auto") || Lang.needsPack("de"))
        assertEquals(listOf("de", "en", "tr", "ar", "ru", "uk", "pl"), Lang.uiLanguages.map { it.code })
        assertTrue(Lang.AR.rtl)
        assertFalse(Lang.entries.any { it != Lang.AR && it.rtl })
    }

    @Test
    fun protocolLanguageDecision() {
        assertEquals("", ProtocolLanguage.decide(Lang.DE, original = true))
        assertEquals("", ProtocolLanguage.decide(Lang.EN, original = false))
        assertEquals("de", ProtocolLanguage.decide(Lang.TR, original = false))
        assertEquals("tr", ProtocolLanguage.decide(Lang.TR, original = true))
        assertEquals(Lang.DE, ProtocolLanguage.output("pl", "de"))
        assertEquals(Lang.PL, ProtocolLanguage.output("pl", "pl"))
        assertEquals(Lang.EN, ProtocolLanguage.output("en", ""))
        // alte Besprechungen ohne Protokollsprache: wie die Besprechungssprache
        assertEquals(Lang.DE, ProtocolLanguage.output("de", ""))
    }

    @Test
    fun meetingJsonKeepsProtocolLanguage() {
        val m = Meeting(id = "m1", title = "T", createdAt = monday, audioFile = "/a.wav", language = "tr", protocolLanguage = "de")
        val back = meetingFromJson(m.toJson())
        assertEquals("tr", back.language)
        assertEquals("de", back.protocolLanguage)
        assertEquals(Lang.DE, back.lang)
        assertEquals(Lang.TR, back.spokenLang)
        // ohne Feld (ältere Daten): leer, Protokoll in der Besprechungssprache
        val old = meetingFromJson(Meeting(id = "m2", title = "T", createdAt = monday, audioFile = "/a.wav", language = "en").toJson())
        assertEquals("", old.protocolLanguage)
        assertFalse(old.toJson().has("protocolLanguage"))
        assertEquals(Lang.EN, old.lang)
    }

    @Test
    fun detectsLanguagesFromText() {
        assertEquals(Lang.TR, LanguageDetect.detect("Günaydın Yılmaz Bey, bu hafta için nöbet planına bakalım. Evet, çarşambaya kadar asarım ve sonra herkesi davet ederiz, teşekkürler."))
        assertEquals(Lang.PL, LanguageDetect.detect(polish.joinToString(" ") { it.text } + " Dziękuję, to jest wszystko na dziś."))
        assertEquals(Lang.RU, LanguageDetect.detect("Добрый день, Анна Петровна, коротко о графике дежурств на декабрь. Эти смены я возьму на себя."))
        assertEquals(Lang.UK, LanguageDetect.detect("Добрий день, пані Коваленко, коротко про графік чергувань на грудень. Ці зміни я візьму на себе."))
        assertEquals(Lang.AR, LanguageDetect.detect("صباح الخير يا أستاذ خالد، دعنا نراجع جدول المناوبات لشهر ديسمبر باختصار قبل يوم الأربعاء."))
        assertEquals(Lang.FR, LanguageDetect.detect("Bonjour Madame Martin, un petit point sur le planning des gardes de décembre. Oui, il sera affiché mercredi et nous vous remercions."))
        assertEquals(Lang.ES, LanguageDetect.detect("Buenos días, señora García, repasemos el cuadrante de guardias. Sí, estará colgado el miércoles, gracias por todo y vamos con lo siguiente."))
        assertEquals(Lang.IT, LanguageDetect.detect("Buongiorno signora Rossi, facciamo il punto sui turni di dicembre. Sì, sarà appeso entro mercoledì, grazie e allora per il resto va bene."))
        assertEquals(Lang.CS, LanguageDetect.detect("Dobrý den, paní Nováková, krátce k rozpisu služeb na prosinec. Samozřejmě. Ve druhém týdnu mi ještě chybějí dvě noční služby. Ty služby si vezmu sám. Můžete rozpis dokončit a vyvěsit do středy? Ano, do středy bude vyvěšený. Děkuji."))
        assertEquals(Lang.SK, LanguageDetect.detect("Dobrý deň, pani Horváthová, stručne k rozpisu služieb na december. Samozrejme. V druhom týždni mi ešte chýbajú dve nočné služby. Môžete rozpis dokončiť a vyvesiť do stredy? Áno, do stredy bude vyvesený. Ďakujem."))
        assertEquals(Lang.NL, LanguageDetect.detect("Goedemorgen mevrouw de Vries, even kort over het dienstrooster voor december. In de tweede week mis ik nog twee nachtdiensten. Kunt u het rooster afmaken en voor woensdag ophangen? Dank u wel."))
        assertEquals(Lang.PT, LanguageDetect.detect("Bom dia, senhora Silva, vamos ver rapidamente a escala de plantões de dezembro. Na segunda semana ainda faltam dois plantões noturnos. A senhora pode terminar a escala até quarta-feira? Ótimo, muito obrigado."))
        assertEquals(Lang.SV, LanguageDetect.detect("God morgon fru Andersson, kort om schemat för jourerna i december. Andra veckan saknas fortfarande två nattpass. De passen tar jag själv. Kan du göra klart schemat och sätta upp det till onsdag? Tack."))
        // Deutsch und Englisch wie bisher
        assertEquals(Lang.DE, LanguageDetect.detect("Guten Morgen zusammen, danke dass ihr da seid. Wir fangen mit dem ersten Punkt an und dann schauen wir uns den Haushalt an."))
        assertEquals(Lang.EN, LanguageDetect.detect("Good morning everyone, thanks for coming. Let's start with the first item on the agenda and then we will look at the budget."))
    }

    @Test
    fun speechPiecesForLanguageId() {
        assertEquals(listOf(0f to 10f, 12f to 32f), LanguageId.speechPieces(listOf(12f to 40f, 0f to 10f), 30f))
        assertEquals(listOf(1f to 2f), LanguageId.speechPieces(listOf(0f to 0.1f, 1f to 2f), 30f))
        assertTrue(LanguageId.speechPieces(emptyList(), 30f).isEmpty())
    }

    @Test
    fun germanMinutesFromPolishTranscript() {
        val model = FakeModel("""{"zusammenfassung": "Dienstplan Dezember besprochen.", "themen": [{"titel": "Dienstplan", "punkte": ["Zwei Nachtdienste fehlen noch. [1]"]}],
            "beschluesse": [], "offene_punkte": [], "aufgaben": [{"aufgabe": "Dienstplan fertigstellen und aushängen [2]", "verantwortlich": "Frau Nowak", "frist": "Mittwoch"}],
            "erledigte_aufgaben": [], "sensible_daten": []}""")
        val r = ProtocolGenerator(model, language = Lang.DE, spoken = Lang.PL)
            .generate("Dienstplan", monday, polish, speakers, wantSummary = true) { _, _ -> true }
        assertTrue(model.prompts[0].contains(ProtocolGenerator.crossLingualRule(Lang.PL)))
        assertTrue(model.systems[0].contains("Deutsch"))
        // Frist steht nicht wörtlich im polnischen Transkript: die Angabe des Modells gilt (als Datum)
        assertEquals("Mi., 25.11.2026", r.tasks[0].due)
        assertEquals("Frau Nowak", r.tasks[0].owner)
        assertEquals(2, r.tasks[0].ref)
    }

    @Test
    fun germanPromptUnchangedForGermanMeetings() {
        val a = FakeModel("""{"zusammenfassung": "", "themen": [], "beschluesse": [], "offene_punkte": [], "aufgaben": [], "erledigte_aufgaben": [], "sensible_daten": []}""")
        ProtocolGenerator(a).generate("T", monday, polish, speakers, wantSummary = true) { _, _ -> true }
        assertFalse(a.prompts[0].contains("Sprache des Transkripts"))
    }

    @Test
    fun originalLanguageMinutesUseEnglishPromptsWithLanguageRule() {
        val model = FakeModel("""{"summary": "Omówiono grafik dyżurów.", "topics": [{"title": "Grafik", "points": ["Brakuje dwóch dyżurów nocnych. [1]"]}],
            "decisions": [], "open_points": [], "tasks": [{"task": "Dokończyć i wywiesić grafik [2]", "owner": "pani Nowak", "due": "do środy"}],
            "completed_tasks": [], "sensitive_data": []}""")
        val r = ProtocolGenerator(model, language = Lang.PL, spoken = Lang.PL)
            .generate("Grafik", monday, polish, speakers, wantSummary = true) { _, _ -> true }
        assertTrue(model.prompts[0].contains(EnglishProtocol.languageRule(Lang.PL)!!))
        assertTrue(model.systems[0].contains("correct Polish"))
        assertEquals("Omówiono grafik dyżurów.", r.summary.overview)
        assertEquals("do środy", r.tasks[0].due)
        // Englisch unverändert
        assertNull(EnglishProtocol.languageRule(Lang.EN))
        assertEquals(EnglishProtocol.SYSTEM, EnglishProtocol.systemFor(Lang.EN))
    }

    @Test
    fun languageMixPerSpeakerAndInterpreter() {
        val t = { a: Float, b: Float, s: Int -> LanguageMix.Turn(a, b, s) }
        // Fachkraft (0) Deutsch, Familie (1) Türkisch, Dolmetscherin (2) mit viel Redezeit in beiden Sprachen
        val turns = listOf(t(0f, 10f, 0), t(10f, 20f, 1), t(20f, 60f, 2), t(60f, 70f, 0), t(70f, 110f, 2), t(110f, 111f, 2))
        val samples = LanguageMix.samples(turns)
        assertEquals(1, samples[0]!!.size)
        assertEquals(2, samples[2]!!.size)                       // 81 s Redezeit: Anfang und Ende geprüft
        assertEquals(listOf(81f to 110f, 110f to 111f), samples[2]!![1])
        val plan = LanguageMix.plan(turns, mapOf(0 to listOf("de"), 1 to listOf("tr"), 2 to listOf("tr", "de")))
        assertTrue(plan.mixed)
        assertEquals(setOf(2), plan.twoLanguages)
        assertEquals("tr", plan.dominant)                          // Dolmetscherin zählt mit ihrer ersten Sprache
        assertEquals(listOf(2, 4), LanguageMix.needsCheck(turns, plan))   // 1-s-Abschnitt wird nicht geprüft
        val langs = LanguageMix.chunkLanguages(turns, plan) { i -> if (i == 4) "de" else if (i == 2) "tr" else null }
        assertEquals(listOf("de", "tr", "tr", "de", "de", "de"), langs)  // kurzer Abschnitt erbt die Sprache davor
        // eine Sprache: kein Wechsel; Unbekanntes zählt nicht
        val one = LanguageMix.plan(turns, mapOf(0 to listOf("pl"), 1 to listOf("xx"), 2 to listOf("pl")))
        assertFalse(one.mixed)
        assertEquals(listOf("pl", "pl", "pl", "pl", "pl", "pl"), LanguageMix.chunkLanguages(turns, one))
    }

    @Test
    fun mixedTranscriptGetsCrossLingualRule() {
        assertEquals("Sprachen des Transkripts: Deutsch und Türkisch. Schreibe das gesamte Protokoll auf Deutsch; Namen bleiben, wie sie im Gespräch genannt werden.",
            ProtocolGenerator.crossLingualRule(Lang.DE, listOf(Lang.TR)))
        val model = FakeModel("""{"zusammenfassung": "", "themen": [], "beschluesse": [], "offene_punkte": [], "aufgaben": [], "erledigte_aufgaben": [], "sensible_daten": []}""")
        ProtocolGenerator(model, language = Lang.DE, spoken = Lang.DE, alsoSpoken = listOf(Lang.TR))
            .generate("T", monday, polish, speakers, wantSummary = true) { _, _ -> true }
        assertTrue(model.prompts[0].contains("Sprachen des Transkripts: Deutsch und Türkisch"))
        val m = Meeting(id = "m3", title = "T", createdAt = monday, audioFile = "/a.wav", language = "de", spokenLanguages = listOf("de", "tr"))
        val back = meetingFromJson(m.toJson())
        assertEquals(listOf(Lang.TR), back.otherSpokenLangs)
        assertFalse(meetingFromJson(Meeting(id = "m4", title = "T", createdAt = monday, audioFile = "/a.wav").toJson()).toJson().has("spokenLanguages"))
    }

    // ------------------------------------------------------------ Fremdsprachige Namen, abgeschriebene Aufgaben

    private val turkishOneSpeaker = listOf(
        Segment(0, 0f, 24f, "Günaydın Yılmaz Bey, Aralık ayının nöbet planına kısaca bakalım. O nöbetleri ben alırım. " +
            "Planı tamamlayıp Çarşamba'ya kadar panoya asabilir misiniz? Evet, Çarşamba'ya kadar asarım."),
    )

    @Test
    fun foreignAddressGivesSpeakerNames() {
        val pl = listOf(
            Segment(0, 0f, 4f, "Dzień dobry, Pani Nowak, krótko o grafiku dyżurów na grudzień."),
            Segment(1, 4.5f, 8f, "Oczywiście, w drugim tygodniu brakuje mi jeszcze dwóch nocnych dyżurów."),
            Segment(0, 8.5f, 12f, "Czy może Pani dokończyć grafik i wywiesić go do środy?"),
        )
        assertEquals(mapOf(1 to "Pani Nowak"), ForeignNames.speakerNames(pl))
        assertEquals(listOf("Yılmaz Bey"), ForeignNames.addressedAll(turkishOneSpeaker))
        assertEquals(listOf("Mrs Brown"), ForeignNames.addressed("Thank you, Mrs Brown."))
        assertEquals("Yılmaz", ForeignNames.surname("Yılmaz Bey"))
        // kleingeschriebene Höflichkeitsform ist kein Name
        assertTrue(ForeignNames.addressed("Czy może pani dokończyć grafik?").isEmpty())
        // Sprecherbezeichnung mit bekanntem Namen; Bezeichnung ohne Sprecher -> einziger angeredeter Name
        assertEquals("Pani Nowak", ForeignNames.owner("Person 2", "Grafik fertigstellen", pl, mapOf(1 to "Pani Nowak")))
        assertEquals("Yılmaz Bey", ForeignNames.owner("Person 2", "Plan aushängen", turkishOneSpeaker, emptyMap()))
        assertEquals("Person 1", ForeignNames.owner("Person 1", "Nachtdienste übernehmen", turkishOneSpeaker, emptyMap()))
        assertEquals("Yılmaz Bey", ForeignNames.owner("offen", "Yılmaz hängt den Plan aus", turkishOneSpeaker, emptyMap()))
        // Sprecher zusammengelegt: Frage im Beleg geht an die angeredete Person
        assertEquals("Yılmaz Bey", ForeignNames.owner("Person 1", "Planı tamamlayıp Çarşamba'ya kadar panoya as",
            turkishOneSpeaker, emptyMap(), 0))
        assertEquals("Person 1", ForeignNames.owner("Person 1", "O nöbetleri ben alırım", turkishOneSpeaker, emptyMap(), 0))
    }

    @Test
    fun polishTranscriptOwnerFromAddress() {
        val pl = listOf(
            Segment(0, 0f, 4f, "Dzień dobry, Pani Nowak, krótko o grafiku dyżurów na grudzień."),
            Segment(1, 4.5f, 8f, "Oczywiście, w drugim tygodniu brakuje mi jeszcze dwóch nocnych dyżurów."),
            Segment(0, 8.5f, 12f, "Czy może Pani dokończyć grafik i wywiesić go do środy?"),
            Segment(1, 12.5f, 15f, "Tak, do środy będzie wywieszony."),
        )
        val model = FakeModel("""{"zusammenfassung": "", "themen": [], "beschluesse": [], "offene_punkte": [],
            "aufgaben": [{"aufgabe": "Grafik fertigstellen und aushängen [2]", "verantwortlich": "Person 2", "frist": "Mittwoch"}],
            "erledigte_aufgaben": [], "sensible_daten": []}""")
        val r = ProtocolGenerator(model, language = Lang.DE, spoken = Lang.PL)
            .generate("Dienstplan", monday, pl, listOf(Speaker(0, "Person 1"), Speaker(1, "Person 2")), wantSummary = true) { _, _ -> true }
        // im Prompt steht der Name statt der Bezeichnung, die Aufgabe bekommt ihn
        assertTrue(model.prompts[0].contains("Pani Nowak: Oczywiście"))
        assertEquals("Pani Nowak", r.tasks.single().owner)
    }

    @Test
    fun copiedOpenTasksOfOtherMeetingAreDropped() {
        // Modell schreibt die offenen Aufgaben einer früheren (polnischen) Besprechung ab, auch beim Nachfassen
        val copied = """{"zusammenfassung": "Nöbetplanung.", "themen": [{"titel": "Nöbetplanung", "punkte": ["Plan bis Mittwoch. [0]"]}],
            "beschluesse": [], "offene_punkte": [],
            "aufgaben": [{"aufgabe": "Erledigen der Grafik und Aushängen am Freitagnachmittag [0]", "verantwortlich": "Person 2", "frist": "Freitag"},
                         {"aufgabe": "Organisieren des Späthandlings am 8. Grudnia", "verantwortlich": "Person 2", "frist": "offen"}],
            "erledigte_aufgaben": [], "sensible_daten": []}"""
        val open = listOf(
            ProtocolGenerator.OpenTask("A1", "t1", "pl", "Erledigen der Grafik und Aushängen am Freitagnachmittag", "Person 2"),
            ProtocolGenerator.OpenTask("A2", "t2", "pl", "Organisieren des Späthandlings am 8. Grudnia", "Person 2"),
        )
        val model = FakeModel(copied)
        val r = ProtocolGenerator(model, language = Lang.DE, spoken = Lang.TR)
            .generate("Nöbet", monday, turkishOneSpeaker, listOf(Speaker(0, "Person 1")), wantSummary = true,
                openTasks = open) { _, _ -> true }
        assertTrue(r.tasks.joinToString { it.text }, r.tasks.none { it.text.contains("Grafik") || it.text.contains("Grudnia") })
        assertTrue(model.prompts.size >= 2)   // gezielt nachgefasst, Abschriften auch dort verworfen
        // Deutsche Folgesitzung: dieselbe Aufgabe mit Beleg im Gespräch bleibt
        val de = listOf(Segment(0, 0f, 5f, "Frau Kurz, erledigen Sie bitte die Grafik und das Aushängen bis Freitagnachmittag?"))
        val kept = TaskItem("Erledigen der Grafik und Aushängen am Freitagnachmittag", ref = 0)
        assertFalse(ProtocolGenerator.isCopiedOpenTask(kept, open, de))
        assertTrue(ProtocolGenerator.isCopiedOpenTask(kept, open, turkishOneSpeaker))
    }

    @Test
    fun openTaskCandidatesOnlyFromSameLanguage() {
        val pl = Meeting(id = "a", title = "A", createdAt = monday, audioFile = "/a.wav", language = "pl")
        val tr = Meeting(id = "b", title = "B", createdAt = monday + 1, audioFile = "/b.wav", language = "tr")
        val de = Meeting(id = "c", title = "C", createdAt = monday + 2, audioFile = "/c.wav", language = "de")
        val auto = Meeting(id = "d", title = "D", createdAt = monday + 3, audioFile = "/d.wav", language = "auto")
        assertFalse(TaskTracker.sameLanguage(pl, tr))
        assertTrue(TaskTracker.sameLanguage(de, auto))
        assertTrue(TaskTracker.sameLanguage(tr, tr.copy(id = "e")))
    }
}
