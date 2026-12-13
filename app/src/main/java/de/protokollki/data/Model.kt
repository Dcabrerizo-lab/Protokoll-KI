package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject

/** Art des Protokolls. */
enum class ProtocolMode(val label: String) {
    ERGEBNIS("Ergebnisprotokoll"),
    WORT("Wortprotokoll"),
}

/** Protokollvorlage: steuert Gliederung, Formulierungen und das Unterschriftsfeld im Export. */
enum class ProtocolTemplate(
    val label: String,
    val description: String,
    val documentTitle: String,
    val signatures: List<String>,
) {
    ALLGEMEIN("Allgemein", "Für jede Art von Besprechung", "Ergebnisprotokoll", emptyList()),
    DIENSTBESPRECHUNG("Dienstbesprechung", "Team, Organisation, Termine", "Protokoll der Dienstbesprechung",
        listOf("Protokollführung", "Leitung")),
    FALLBESPRECHUNG("Fallbesprechung", "Je Fall: Lage, Einschätzung, Maßnahmen", "Protokoll der Fallbesprechung",
        listOf("Protokollführung", "Fallverantwortliche Fachkraft")),
    UEBERGABE("Übergabe", "Schicht- oder Dienstübergabe je Person", "Übergabeprotokoll",
        listOf("Übergebende Fachkraft", "Übernehmende Fachkraft")),
    VEREINSSITZUNG("Vereinssitzung", "TOPs, Abstimmungen, Beschlussfähigkeit", "Sitzungsprotokoll",
        listOf("Sitzungsleitung", "Protokollführung")),
    GREMIENSITZUNG("Betriebsrats-/MAV-Sitzung", "Beschlüsse mit Abstimmung, Mitbestimmung", "Sitzungsniederschrift",
        listOf("Vorsitz", "Protokollführung")),
    HILFEPLANGESPRAECH("Hilfeplangespräch", "Ziele, Hilfen, Zuständigkeiten (§ 36 SGB VIII)", "Protokoll des Hilfeplangesprächs",
        listOf("Fallführende Fachkraft", "Protokollführung")),
    TEAMSITZUNG("Teamsitzung", "Themen, Absprachen, Aufgaben im Team", "Protokoll der Teamsitzung",
        listOf("Moderation", "Protokollführung")),
    ELTERNGESPRAECH("Elterngespräch", "Anlass, Sichtweisen, Vereinbarungen", "Protokoll des Elterngesprächs",
        listOf("Gesprächsführung", "Protokollführung")),
    SUPERVISION("Supervision", "Fall- oder Teamsupervision, anonymisiert", "Protokoll der Supervision",
        listOf("Supervisionsleitung", "Protokollführung")),
    TELEFONAT("Telefonat / Gesprächsnotiz", "Zwei Gesprächspartner: Anliegen, Absprachen, Rückruf", "Gesprächsnotiz",
        emptyList());

    /** Hier wird über Klienten gesprochen: angesprochene Personen und Gesundheitsangaben gelten als sensibel. */
    val concernsClients: Boolean
        get() = this == FALLBESPRECHUNG || this == UEBERGABE || this == HILFEPLANGESPRAECH || this == SUPERVISION

    companion object {
        fun of(name: String?): ProtocolTemplate =
            entries.firstOrNull { it.name == name } ?: ALLGEMEIN
    }
}

enum class MeetingStatus {
    RECORDING,      // Aufnahme läuft
    RECORDED,       // Audio vorhanden, noch nicht verarbeitet
    QUEUED,         // wartet auf Verarbeitung
    TRANSCRIBING,   // Sprechererkennung + Transkription
    SUMMARIZING,    // Sprachmodell schreibt Protokoll/Aufgaben
    DONE,
    ERROR,
}

/** Ein Redebeitrag. */
data class Segment(
    val speakerId: Int,
    val start: Float,   // Sekunden
    val end: Float,
    val text: String,
    val edited: Boolean = false,   // Text von Hand geändert (Bearbeiten, Ersetzen, Teilen, Zusammenführen)
)

data class Speaker(
    val id: Int,
    val name: String,   // "Person 1" oder vom Nutzer umbenannt
    val profileId: String? = null,   // per Stimmprofil automatisch erkannt
)

data class TaskItem(
    val text: String,
    val owner: String = "offen",
    val due: String = "offen",
    val done: Boolean = false,
    val id: String = java.util.UUID.randomUUID().toString(),
    val ref: Int = -1,                  // Index des Belegsegments in Meeting.segments, -1 = keiner
    val doneNote: String? = null,       // z. B. "Erledigt laut Besprechung vom 30.11.2026"
    val edited: Boolean = false,        // von Hand angelegt oder geändert: bleibt bei „Neu erstellen“ erhalten
    val doneAt: Long = 0L,              // Zeitpunkt des Abhakens (Epoch-Millis), 0 = unbekannt bzw. offen (Wochenübersicht)
)

/** Stand einer offenen Aufgabe aus einer früheren Besprechung, erkannt in dieser Besprechung. */
data class FollowUp(
    val taskId: String,
    val meetingId: String,              // Besprechung, aus der die Aufgabe stammt
    val text: String,
    val owner: String,
    val done: Boolean,                  // laut dieser Besprechung erledigt
    val ref: Int = -1,
)

/** Ein Abschnitt des Ergebnisprotokolls (Thema mit Ergebnis-Stichpunkten). */
data class Topic(
    val title: String,
    val points: List<String>,
    val refs: List<Int> = emptyList(),  // je Punkt Index des Belegsegments, -1 = keiner
    val edited: Boolean = false,        // Titel oder Punkte von Hand geändert
) {
    fun refAt(i: Int): Int = refs.getOrElse(i) { -1 }
}

/**
 * Notiz oder Foto der Nutzerin/des Nutzers zu einer Stelle der Besprechung (während oder nach der Aufnahme).
 * [image]: Dateiname im Ordner der Besprechung (z. B. "notes/<id>.jpg"), null = reine Textnotiz.
 * [ocr]: auf dem Gerät erkannter Text des Fotos (Tafel, Flipchart, Dokument). Notiz und erkannter Text
 * fließen als Kontext ins Protokoll ein ([de.protokollki.engine.MeetingContext]).
 */
data class MeetingNote(
    val id: String = java.util.UUID.randomUUID().toString(),
    val atSec: Float = 0f,                  // Sekunden ab Aufnahmebeginn
    val text: String = "",
    val image: String? = null,
    val ocr: String = "",
    val createdAt: Long = 0L,
) {
    val isPhoto get() = image != null
}

data class Summary(
    val overview: String = "",              // 3-5 Sätze
    val topics: List<Topic> = emptyList(),
    val decisions: List<String> = emptyList(),
    val openPoints: List<String> = emptyList(),
    val decisionRefs: List<Int> = emptyList(),
    val openPointRefs: List<Int> = emptyList(),
    val overviewEdited: Boolean = false,    // von Hand geänderte Teile (siehe ManualEdit.keepEdited)
    val decisionsEdited: Boolean = false,
    val openPointsEdited: Boolean = false,
) {
    val isEmpty get() = overview.isBlank() && topics.isEmpty()

    /** Irgendein Teil des Protokolls wurde von Hand geändert. */
    val hasEdits get() = overviewEdited || decisionsEdited || openPointsEdited || topics.any { it.edited }
}

data class Meeting(
    val id: String,
    val title: String,
    val createdAt: Long,                    // Epoch-Millis
    val durationSec: Float = 0f,
    val audioFile: String,                  // absoluter Pfad, WAV 16 kHz mono
    val status: MeetingStatus = MeetingStatus.RECORDED,
    val progress: Float = 0f,               // 0..1 der aktuellen Phase
    val progressText: String = "",
    val mode: ProtocolMode = ProtocolMode.ERGEBNIS,
    val expectedSpeakers: Int = 0,          // 0 = automatisch
    val segments: List<Segment> = emptyList(),
    val speakers: List<Speaker> = emptyList(),
    val summary: Summary = Summary(),
    val tasks: List<TaskItem> = emptyList(),
    val error: String? = null,
    val agenda: List<String> = emptyList(),         // Tagesordnung (vorab eingegeben)
    val participants: List<String> = emptyList(),   // Namen der Teilnehmenden (vorab, optional)
    val followUps: List<FollowUp> = emptyList(),    // Stand offener Aufgaben aus früheren Sitzungen
    val sensitiveTerms: List<String> = emptyList(), // zu schwärzende Begriffe (Klientennamen usw.)
    val audioDeleted: Boolean = false,              // Audio per Löschfrist entfernt
    val template: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN,
    val location: String = "",                      // Ort (für formale Protokolle)
    val chair: String = "",                         // Sitzungsleitung / Leitung
    val minuteTaker: String = "",                   // Protokollführung
    val importedFrom: String? = null,               // Dateiname, wenn aus altem Protokoll (PDF/Word/Text) importiert
    val importedAt: Long = 0L,                      // Zeitpunkt des Imports (Epoch-Millis, nur bei Importen): Beginn der Löschfrist
    val customTemplateId: String? = null,           // eigene Vorlage (TemplateStore); unbekannt = [template]
    val templateChosen: Boolean = false,            // Vorlage ausdrücklich gewählt (keine automatische Wahl)
    val templateAuto: Boolean = false,              // Vorlage nach der Texterkennung automatisch gewählt
    val language: String = "de",                    // Besprechungssprache ("de", "en", "tr" …; "auto" bis zur Texterkennung)
    val protocolLanguage: String = "",              // Protokollsprache fremdsprachiger Besprechungen ("" = wie [language])
    val spokenLanguages: List<String> = emptyList(), // Sprachwechsel: alle erkannten Sprachen (Redezeit absteigend), sonst leer
    val highlights: List<Float> = emptyList(),      // während der Aufnahme markierte Stellen (Sekunden ab Beginn)
    val notes: List<MeetingNote> = emptyList(),     // Notizen und Fotos zu Stellen der Besprechung
    val phoneCall: Boolean = false,                 // Telefonat (Lautsprecher-Aufnahme oder importierte Anrufaufnahme)
    val sourceKey: String = "",                     // Fingerabdruck der importierten Datei (doppelter Import, AudioImporter)
    val versions: List<MeetingVersion> = emptyList(),   // weitere Fassungen (engine/Versions.kt)
    val approval: Approval = Approval(),            // Freigabe und Unterschriften (data/Approval.kt)
    val history: List<HistoryEntry> = emptyList(),  // Versionsverlauf (data/History.kt)
    val consent: MeetingConsent? = null,            // Einwilligung der Anwesenden, null = keine erfasst
    val decisionStates: List<DecisionState> = emptyList(), // Stand der Beschlüsse (DecisionRegister)
    val keep: Boolean = false,                      // „Nicht automatisch löschen“: von Löschfristen ausgenommen
    val tags: List<String> = emptyList(),           // Schlagworte/Ordner für die Liste (Filter)
    val consentNoted: Boolean = false,              // Aufnahme-Hinweis bestätigt: Vermerk „Alle Anwesenden wurden … informiert“
    /** Meeting-Bot des Hausservers: Chat-Hinweis [BOT_NOTICE_SENT]/[BOT_NOTICE_MISSING], "" = kein Bot (M3, wie pkpc). */
    val botNotice: String = "",
    val redacted: Boolean = false,                  // beim Speichern geschwärzt (privacy/SaveRedaction.kt)
    val evidence: Evidence? = null,                 // Belege je Satz (engine/Belege.kt), null = nicht berechnet
    val kind: String = KIND_MEETING,                // "meeting" oder "note" (Sprachnotiz, data/Folders.kt)
    val folderId: String = "",                      // Ordner (Klient, Patient, Gremium, Projekt), "" = keiner
) {
    /** Sprachnotiz (ein Sprecher, Dokumentationsvermerk statt Protokoll). */
    val isNote get() = kind == KIND_NOTE

    /** Freigegeben: Inhalt gesperrt, bis die Freigabe ausdrücklich zurückgenommen wird. */
    val isLocked get() = approval.status == ApprovalStatus.FREIGEGEBEN

    /**
     * Sprache für Protokoll und Export ("auto" vor der Erkennung: Deutsch). Fremdsprachige Besprechungen:
     * [protocolLanguage] (Deutsch oder Originalsprache, [de.protokollki.engine.ProtocolLanguage]).
     */
    val lang: de.protokollki.engine.Lang get() = de.protokollki.engine.ProtocolLanguage.output(language, protocolLanguage)

    /** Gesprochene Sprache (Spracherkennung, Transkript). */
    val spokenLang: de.protokollki.engine.Lang get() = de.protokollki.engine.Lang.of(language)

    /** Bei Sprachwechsel die übrigen gesprochenen Sprachen (ohne [spokenLang]), sonst leer. */
    val otherSpokenLangs: List<de.protokollki.engine.Lang>
        get() = spokenLanguages.mapNotNull { de.protokollki.engine.Lang.known(it) }.filter { it != spokenLang }.distinct()

    /** Wirksame Vorlage (eigene, falls vorhanden, sonst eingebaute). */
    val templateChoice: TemplateChoice get() = TemplateChoice(template, customTemplateId)

    companion object {
        const val KIND_MEETING = "meeting"
        const val KIND_NOTE = "note"
        /** Meeting-Bot: Hinweis auf die Mitschrift im Chat gesendet bzw. nicht gesendet (M3). */
        const val BOT_NOTICE_SENT = "gesendet"
        const val BOT_NOTICE_MISSING = "fehlt"
    }

    fun speakerName(id: Int): String =
        speakers.firstOrNull { it.id == id }?.name ?: "Person ${id + 1}"

    val isBusy get() = status == MeetingStatus.QUEUED ||
        status == MeetingStatus.TRANSCRIBING || status == MeetingStatus.SUMMARIZING

    /** Protokoll oder Aufgaben enthalten Handänderungen („Neu erstellen“ warnt dann). */
    val hasProtocolEdits get() = summary.hasEdits || tasks.any { it.edited }

    /** Transkript enthält Handänderungen („Neu transkribieren“ warnt dann). */
    val hasTranscriptEdits get() = segments.any { it.edited }

    /** Indizes der Redebeiträge mit einer markierten Stelle, siehe [highlightedSegments]. */
    fun highlightedSegmentIndices(): Set<Int> = highlightedSegments(segments, highlights)
}

/**
 * Redebeiträge, in die eine während der Aufnahme markierte Stelle ([highlights], Sekunden) fällt.
 * Liegt die Markierung in einer Sprechpause, zählt der Beitrag direkt davor (bis 10 s zurück: man
 * markiert meist, nachdem etwas Wichtiges gesagt wurde), sonst der direkt danach (bis 3 s).
 * Gleiche Regel wie pc/pkpc/model.py (highlighted_segments).
 */
fun highlightedSegments(segments: List<Segment>, highlights: List<Float>): Set<Int> {
    if (highlights.isEmpty() || segments.isEmpty()) return emptySet()
    val out = sortedSetOf<Int>()
    for (h in highlights) {
        val inside = segments.indices.filter { segments[it].start <= h && h <= segments[it].end }
        if (inside.isNotEmpty()) {
            out.addAll(inside)
            continue
        }
        val before = segments.indices.filter { segments[it].end <= h }.maxByOrNull { segments[it].end }
        if (before != null && h - segments[before].end <= 10f) {
            out.add(before)
            continue
        }
        val after = segments.indices.filter { segments[it].start >= h }.minByOrNull { segments[it].start }
        if (after != null && segments[after].start - h <= 3f) out.add(after)
    }
    return out
}

// ---------------------------------------------------------------- JSON

private fun List<String>.toJson() = JSONArray().also { a -> forEach { a.put(it) } }
private fun List<Int>.intsToJson() = JSONArray().also { a -> forEach { a.put(it) } }
private fun JSONArray?.ints(): List<Int> =
    if (this == null) emptyList() else (0 until length()).map { optInt(it, -1) }
private fun JSONArray?.strings(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it) }

fun Meeting.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("title", title); put("createdAt", createdAt)
    put("durationSec", durationSec.toDouble()); put("audioFile", audioFile)
    put("status", status.name); put("mode", mode.name)
    put("expectedSpeakers", expectedSpeakers)
    put("error", error)
    put("agenda", agenda.toJson())
    put("participants", participants.toJson())
    put("sensitiveTerms", sensitiveTerms.toJson())
    put("audioDeleted", audioDeleted)
    put("template", template.name)
    put("location", location); put("chair", chair); put("minuteTaker", minuteTaker)
    put("importedFrom", importedFrom)
    if (importedAt > 0L) put("importedAt", importedAt)
    put("customTemplateId", customTemplateId)
    put("templateChosen", templateChosen)
    put("templateAuto", templateAuto)
    put("language", language)
    if (protocolLanguage.isNotEmpty()) put("protocolLanguage", protocolLanguage)
    if (spokenLanguages.isNotEmpty()) put("spokenLanguages", spokenLanguages.toJson())
    put("highlights", JSONArray().also { a -> highlights.forEach { a.put(it.toDouble()) } })
    put("notes", notesToJson(notes))
    put("phoneCall", phoneCall)
    if (sourceKey.isNotEmpty()) put("sourceKey", sourceKey)
    put("followUps", JSONArray().also { a ->
        followUps.forEach {
            a.put(JSONObject().put("taskId", it.taskId).put("meetingId", it.meetingId)
                .put("text", it.text).put("owner", it.owner).put("done", it.done).put("ref", it.ref))
        }
    })
    put("segments", JSONArray().also { a ->
        segments.forEach {
            a.put(JSONObject().put("s", it.speakerId).put("a", it.start.toDouble())
                .put("b", it.end.toDouble()).put("t", it.text).also { o -> if (it.edited) o.put("e", true) })
        }
    })
    put("speakers", JSONArray().also { a ->
        speakers.forEach {
            a.put(JSONObject().put("id", it.id).put("name", it.name).put("profileId", it.profileId))
        }
    })
    put("summary", JSONObject().apply {
        put("overview", summary.overview)
        put("topics", JSONArray().also { a ->
            summary.topics.forEach {
                a.put(JSONObject().put("title", it.title).put("points", it.points.toJson())
                    .put("refs", it.refs.intsToJson()).also { o -> if (it.edited) o.put("edited", true) })
            }
        })
        put("decisions", summary.decisions.toJson())
        put("openPoints", summary.openPoints.toJson())
        put("decisionRefs", summary.decisionRefs.intsToJson())
        put("openPointRefs", summary.openPointRefs.intsToJson())
        // Merker für Handänderungen nur, wenn gesetzt (ältere Versionen ignorieren sie)
        if (summary.overviewEdited) put("overviewEdited", true)
        if (summary.decisionsEdited) put("decisionsEdited", true)
        if (summary.openPointsEdited) put("openPointsEdited", true)
    })
    put("tasks", JSONArray().also { a ->
        tasks.forEach {
            a.put(JSONObject().put("text", it.text).put("owner", it.owner)
                .put("due", it.due).put("done", it.done).put("id", it.id).put("ref", it.ref)
                .put("doneNote", it.doneNote).also { o ->
                    if (it.edited) o.put("edited", true)
                    if (it.doneAt > 0L) o.put("doneAt", it.doneAt)   // nur wenn bekannt (ältere Dateien bleiben gleich)
                })
        }
    })
    // fehlt = keine weiteren Fassungen (ältere Dateien und Ausgaben bleiben unverändert)
    if (versions.isNotEmpty()) put("versions", JSONArray().also { a -> versions.forEach { a.put(it.toJson()) } })
    // Freigabe und Verlauf nur, wenn gesetzt
    if (!approval.isDefault) put("approval", approval.toJson())
    if (history.isNotEmpty()) put("history", JSONArray().also { a -> history.forEach { a.put(it.toJson()) } })
    // fehlt = keine Einwilligung erfasst (ältere Dateien bleiben unverändert)
    consent?.let { put("consent", it.toJson()) }
    // fehlt = Beschlüsse ohne gesetzten Stand (ältere Dateien bleiben unverändert)
    if (decisionStates.isNotEmpty()) put("decisionStates", DecisionRegister.statesToJson(decisionStates))
    // nur wenn gesetzt (wie extra["keep"] am PC); ältere Dateien bleiben unverändert
    if (keep) put("keep", true)
    if (tags.isNotEmpty()) put("tags", tags.toJson())
    if (consentNoted) put("consentNoted", true)
    if (botNotice.isNotEmpty()) put("botNotice", botNotice)
    if (redacted) put("redacted", true)
    // Belege je Satz: neues Feld am Ende, nur wenn vorhanden (ältere Versionen ignorieren es)
    evidence?.let { put("belege", it.toJson()) }
    // Sprachnotiz und Ordner: nur wenn nicht Standard (ältere Dateien und Golden-Dateien bleiben unverändert)
    if (kind != Meeting.KIND_MEETING) put("kind", kind)
    if (folderId.isNotEmpty()) put("folderId", folderId)
}

fun meetingFromJson(o: JSONObject): Meeting {
    val seg = o.optJSONArray("segments") ?: JSONArray()
    val spk = o.optJSONArray("speakers") ?: JSONArray()
    val sum = o.optJSONObject("summary") ?: JSONObject()
    val topics = sum.optJSONArray("topics") ?: JSONArray()
    val tasks = o.optJSONArray("tasks") ?: JSONArray()
    var status = runCatching { MeetingStatus.valueOf(o.optString("status")) }
        .getOrDefault(MeetingStatus.RECORDED)
    val id = o.getString("id")
    // Die Kennung ist der Ordnername: ".." aus einer fremden Datei schriebe/löschte außerhalb der Ablage
    require(validMeetingId(id)) { "Ungültige Kennung der Besprechung" }
    return Meeting(
        id = id,
        title = o.optString("title"),
        createdAt = o.optLong("createdAt"),
        durationSec = o.optDouble("durationSec", 0.0).toFloat(),
        audioFile = o.optString("audioFile"),
        status = status,
        mode = runCatching { ProtocolMode.valueOf(o.optString("mode")) }
            .getOrDefault(ProtocolMode.ERGEBNIS),
        expectedSpeakers = o.optInt("expectedSpeakers", 0),
        error = if (o.isNull("error")) null else o.optString("error"),
        segments = (0 until seg.length()).map {
            val s = seg.getJSONObject(it)
            Segment(s.optInt("s"), s.optDouble("a").toFloat(), s.optDouble("b").toFloat(),
                s.optString("t"), edited = s.optBoolean("e", false))
        },
        speakers = (0 until spk.length()).map {
            val s = spk.getJSONObject(it)
            Speaker(s.optInt("id"), s.optString("name"),
                if (s.isNull("profileId")) null else s.optString("profileId"))
        },
        summary = Summary(
            overview = sum.optString("overview"),
            topics = (0 until topics.length()).map {
                val t = topics.getJSONObject(it)
                Topic(t.optString("title"), t.optJSONArray("points").strings(),
                    t.optJSONArray("refs").ints(), edited = t.optBoolean("edited", false))
            },
            decisions = sum.optJSONArray("decisions").strings(),
            openPoints = sum.optJSONArray("openPoints").strings(),
            decisionRefs = sum.optJSONArray("decisionRefs").ints(),
            openPointRefs = sum.optJSONArray("openPointRefs").ints(),
            overviewEdited = sum.optBoolean("overviewEdited", false),
            decisionsEdited = sum.optBoolean("decisionsEdited", false),
            openPointsEdited = sum.optBoolean("openPointsEdited", false),
        ),
        tasks = (0 until tasks.length()).map {
            val t = tasks.getJSONObject(it)
            TaskItem(t.optString("text"), t.optString("owner", "offen"),
                t.optString("due", "offen"), t.optBoolean("done"),
                id = t.optString("id").ifEmpty { "${o.getString("id")}-$it" },
                ref = t.optInt("ref", -1),
                doneNote = if (t.isNull("doneNote")) null else t.optString("doneNote"),
                edited = t.optBoolean("edited", false),
                doneAt = t.optLong("doneAt", 0L).coerceAtLeast(0L))
        },
        agenda = o.optJSONArray("agenda").strings(),
        participants = o.optJSONArray("participants").strings(),
        sensitiveTerms = o.optJSONArray("sensitiveTerms").strings(),
        audioDeleted = o.optBoolean("audioDeleted", false),
        template = ProtocolTemplate.of(o.optString("template", "")),
        location = o.optString("location", ""),
        chair = o.optString("chair", ""),
        minuteTaker = o.optString("minuteTaker", ""),
        importedFrom = if (o.isNull("importedFrom")) null else o.optString("importedFrom"),
        importedAt = o.optLong("importedAt", 0L),
        customTemplateId = if (o.isNull("customTemplateId")) null else o.optString("customTemplateId").ifBlank { null },
        templateChosen = o.optBoolean("templateChosen", false),
        templateAuto = o.optBoolean("templateAuto", false),
        language = o.optString("language", "de").ifBlank { "de" },
        protocolLanguage = o.optString("protocolLanguage", ""),
        spokenLanguages = o.optJSONArray("spokenLanguages").strings(),
        highlights = o.optJSONArray("highlights").let { a ->
            if (a == null) emptyList()
            else (0 until a.length()).map { a.optDouble(it, Double.NaN) }.filterNot { it.isNaN() }.map { it.toFloat() }
        },
        tags = o.optJSONArray("tags").strings().map { it.trim() }.filter { it.isNotEmpty() },
        consentNoted = o.optBoolean("consentNoted", false),
        botNotice = o.optString("botNotice", "").takeIf { it == Meeting.BOT_NOTICE_SENT || it == Meeting.BOT_NOTICE_MISSING } ?: "",
        followUps = (o.optJSONArray("followUps") ?: JSONArray()).let { a ->
            (0 until a.length()).map {
                val f = a.getJSONObject(it)
                FollowUp(f.optString("taskId"), f.optString("meetingId"), f.optString("text"),
                    f.optString("owner"), f.optBoolean("done"), f.optInt("ref", -1))
            }
        },
        notes = notesFromJson(o.optJSONArray("notes")),
        phoneCall = o.optBoolean("phoneCall", false),
        sourceKey = o.optString("sourceKey", ""),
        versions = (o.optJSONArray("versions") ?: JSONArray()).let { a ->
            (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { versionFromJson(it, o.getString("id")) } }
        },
        approval = approvalFromJson(o.optJSONObject("approval")),
        history = historyFromJson(o.optJSONArray("history")),
        consent = o.optJSONObject("consent")?.let { consentFromJson(it) },
        decisionStates = DecisionRegister.statesFromJson(o.optJSONArray("decisionStates")),
        keep = o.optBoolean("keep", false),
        redacted = o.optBoolean("redacted", false),
        evidence = o.optJSONObject("belege")?.let { evidenceFromJson(it) },
        kind = if (o.optString("kind") == Meeting.KIND_NOTE) Meeting.KIND_NOTE else Meeting.KIND_MEETING,
        folderId = o.optString("folderId", "").trim(),
    )
}

// ---------------------------------------------------------------- Belege je Satz

/**
 * Belege je Satz (engine/Belege.kt, pc/pkpc/belege.py). [items]: Schlüssel des Textes („o“, „t0.1“, „d2“, „a0“,
 * „v:<id>“ …) → Belege seiner Sätze.
 */
data class Evidence(val items: Map<String, ItemEvidence>)

/**
 * [hash]: Anfang der SHA-256 des belegten Textes (passt er nicht mehr, wird neu berechnet). [sentences]: je Satz die
 * Segment-Indizes (bestes zuerst), leer = nicht im Transkript gefunden, null = nichts zu belegen.
 */
data class ItemEvidence(val hash: String, val sentences: List<List<Int>?>)

fun Evidence.toJson(): JSONObject = JSONObject().apply {
    put("v", de.protokollki.engine.Belege.VERSION)
    put("items", JSONObject().also { o ->
        items.forEach { (k, e) ->
            o.put(k, JSONObject().put("h", e.hash).put("s", JSONArray().also { a ->
                e.sentences.forEach { s -> a.put(if (s == null) JSONObject.NULL else s.intsToJson()) }
            }))
        }
    })
}

/** null bei unbekannter Version (neuere App): dann wird bei Bedarf neu berechnet. */
fun evidenceFromJson(o: JSONObject): Evidence? {
    if (o.optInt("v", -1) != de.protokollki.engine.Belege.VERSION) return null
    val items = o.optJSONObject("items") ?: return null
    val out = LinkedHashMap<String, ItemEvidence>()
    items.keys().forEach { k ->
        val e = items.optJSONObject(k) ?: return@forEach
        val arr = e.optJSONArray("s") ?: JSONArray()
        out[k] = ItemEvidence(e.optString("h"), (0 until arr.length()).map { i ->
            if (arr.isNull(i)) null else arr.optJSONArray(i).ints().filter { it >= 0 }
        })
    }
    return Evidence(out)
}

// ---------------------------------------------------------------- Einwilligung

/**
 * Einwilligung der Anwesenden in die Aufnahme (gleiches JSON wie pc/pkpc/model.py, MeetingConsent).
 * [method]: "gesprochen" (zu Beginn ausgesprochen, [audioStart]..[audioEnd] Sekunden der Aufnahme) oder
 * "abgehakt" (Namen in [participants] von Hand bestätigt). [at]: Epoch-Millis.
 */
data class MeetingConsent(
    val method: String = METHOD_CHECKED,
    val at: Long = 0L,
    val participants: List<String> = emptyList(),
    val text: String = "",
    val audioStart: Float = 0f,
    val audioEnd: Float = 0f,
    val total: Int = 0,                 // bei "abgehakt": Zahl der aufgeführten Personen (0 = unbekannt)
) {
    companion object {
        const val METHOD_SPOKEN = "gesprochen"
        const val METHOD_CHECKED = "abgehakt"
    }
}

fun MeetingConsent.toJson(): JSONObject = JSONObject().apply {
    put("method", method); put("at", at); put("participants", participants.toJson()); put("text", text)
    put("audioStart", audioStart.toDouble()); put("audioEnd", audioEnd.toDouble())
    if (total > 0) put("total", total)   // Zusatzfeld der App; der PC reicht es unverändert durch
}

fun consentFromJson(o: JSONObject): MeetingConsent = MeetingConsent(
    method = o.optString("method").ifBlank { MeetingConsent.METHOD_CHECKED },
    at = o.optLong("at", 0L),
    participants = o.optJSONArray("participants").strings(),
    text = o.optString("text"),
    audioStart = o.optDouble("audioStart", 0.0).toFloat(),
    audioEnd = o.optDouble("audioEnd", 0.0).toFloat(),
    total = o.optInt("total", 0).coerceAtLeast(0),
)

// ---------------------------------------------------------------- weitere Fassungen

/**
 * Weitere Fassung derselben Besprechung (engine/Versions.kt, pc/pkpc/versions.py).
 * [kind]: rolle, kurzfassung, email, aktenvermerk, leichte_sprache, meine_aufgaben, uebersetzung.
 * [role]: Zielgruppe (rolle) bzw. Name der Person (meine_aufgaben); [lang]: ISO-Code der Fassung.
 * Nur bei uebersetzung: [summary] und [tasks] übersetzt, mit denselben Quellenbelegen und Kennungen.
 */
data class MeetingVersion(
    val id: String,
    val kind: String,
    val role: String = "",
    val lang: String = "de",
    val text: String = "",
    val createdAt: Long = 0L,
    val model: String = "",
    val summary: Summary? = null,
    val tasks: List<TaskItem> = emptyList(),
)

private fun Summary.versionJson(): JSONObject = JSONObject().apply {
    put("overview", overview)
    put("topics", JSONArray().also { a ->
        topics.forEach { a.put(JSONObject().put("title", it.title).put("points", it.points.toJson()).put("refs", it.refs.intsToJson())) }
    })
    put("decisions", decisions.toJson())
    put("openPoints", openPoints.toJson())
    put("decisionRefs", decisionRefs.intsToJson())
    put("openPointRefs", openPointRefs.intsToJson())
}

fun MeetingVersion.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("kind", kind); put("role", role); put("lang", lang); put("text", text)
    put("createdAt", createdAt); put("model", model)
    if (summary != null) put("summary", summary.versionJson())
    if (summary != null || tasks.isNotEmpty()) {   // Übersetzung bzw. Fristen als Aufgaben (Branchen-Fassungen)
        put("tasks", JSONArray().also { a ->
            tasks.forEach {
                a.put(JSONObject().put("text", it.text).put("owner", it.owner).put("due", it.due).put("done", it.done)
                    .put("id", it.id).put("ref", it.ref).put("doneNote", it.doneNote ?: JSONObject.NULL))
            }
        })
    }
}

fun versionFromJson(o: JSONObject, meetingId: String = ""): MeetingVersion? {
    val kind = o.optString("kind").trim()
    if (kind.isEmpty()) return null
    val sm = o.optJSONObject("summary")
    val tasks = o.optJSONArray("tasks") ?: JSONArray()
    return MeetingVersion(
        id = o.optString("id").ifEmpty { "$meetingId-$kind" },
        kind = kind,
        role = o.optString("role"),
        lang = o.optString("lang").ifEmpty { "de" },
        text = o.optString("text"),
        createdAt = o.optLong("createdAt", 0L),
        model = o.optString("model"),
        summary = sm?.let { s ->
            val topics = s.optJSONArray("topics") ?: JSONArray()
            Summary(
                overview = s.optString("overview"),
                topics = (0 until topics.length()).mapNotNull { i ->
                    topics.optJSONObject(i)?.let { Topic(it.optString("title"), it.optJSONArray("points").strings(), it.optJSONArray("refs").ints()) }
                },
                decisions = s.optJSONArray("decisions").strings(),
                openPoints = s.optJSONArray("openPoints").strings(),
                decisionRefs = s.optJSONArray("decisionRefs").ints(),
                openPointRefs = s.optJSONArray("openPointRefs").ints(),
            )
        },
        tasks = (0 until tasks.length()).mapNotNull { i ->
            tasks.optJSONObject(i)?.let { t ->
                TaskItem(t.optString("text"), t.optString("owner", "offen"), t.optString("due", "offen"), t.optBoolean("done"),
                    id = t.optString("id").ifEmpty { "$meetingId-$i" }, ref = t.optInt("ref", -1),
                    doneNote = if (t.isNull("doneNote")) null else t.optString("doneNote"))
            }
        },
    )
}

/** Notizen als JSON (gleiches Format wie pc/pkpc/model.py). */
fun notesToJson(notes: List<MeetingNote>): JSONArray = JSONArray().also { a ->
    notes.forEach {
        a.put(JSONObject().put("id", it.id).put("at", it.atSec.toDouble()).put("text", it.text)
            .put("image", it.image ?: JSONObject.NULL).put("ocr", it.ocr).put("createdAt", it.createdAt))
    }
}

fun notesFromJson(a: JSONArray?): List<MeetingNote> {
    if (a == null) return emptyList()
    return (0 until a.length()).mapNotNull { i ->
        val n = a.optJSONObject(i) ?: return@mapNotNull null
        val at = n.optDouble("at", 0.0).let { if (it.isNaN() || it < 0) 0.0 else it }.toFloat()
        // Bildpfad nur als einfacher Dateiname im Unterordner notes/ (kein Pfad nach außen, auch aus Paketen)
        val img = if (n.isNull("image")) null else n.optString("image").takeIf { safeNoteImage(it) }
        MeetingNote(n.optString("id").ifBlank { "note-$i" }, at, n.optString("text"), img,
            n.optString("ocr"), n.optLong("createdAt", 0L))
    }
}

/** Erlaubte Bildnamen: "notes/<name>.jpg|png" ohne Pfadanteile. */
fun safeNoteImage(name: String?): Boolean =
    name != null && Regex("notes/[A-Za-z0-9._-]{1,80}\\.(jpg|jpeg|png)").matches(name) && !name.contains("..")

private val MEETING_ID = Regex("[A-Za-z0-9_-]{1,64}")

/** Kennung taugt als Ordnername (Buchstaben, Ziffern, - und _; keine Pfadanteile), wie valid_meeting_id am PC. */
fun validMeetingId(id: String?): Boolean = id != null && MEETING_ID.matches(id)
