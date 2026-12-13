package de.protokollki.transfer

import de.protokollki.data.CustomTemplate
import de.protokollki.data.Meeting
import de.protokollki.data.MeetingStatus
import de.protokollki.data.customTemplateFromJson
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import de.protokollki.engine.Versions
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Austauschdatei zwischen Handy und PC-Programm: „<Titel>.protokoll“.
 *
 * ZIP mit `protokoll.json` (Besprechung im JSON-Format von Model.kt plus Wörterbuch, Einrichtung
 * und offenen Aufgaben für den Abgleich, ggf. der eigenen Vorlage unter `templates`) und `audio.wav`. Gleiches Format wie pc/pkpc/package.py.
 * An den Hausserver geht statt `audio.wav` die komprimierte `audio.m4a` (AAC, ~15 statt 115 MB je
 * Stunde); ältere Leser übergehen den Eintrag, der Server macht daraus wieder WAV.
 * Fotos der Notizen liegen unter ihrem Namen aus der Besprechung (`notes/<id>.jpg`); ältere Leser übergehen sie.
 * Keine android.*-Abhängigkeiten (per JVM-Unit-Test prüfbar).
 */
object PcPackage {
    const val EXT = ".protokoll"
    const val FORMAT = "protokoll-ki"
    const val VERSION = 1
    const val MIME = "application/octet-stream"
    const val AUDIO_WAV = "audio.wav"
    /** Komprimierte Tonspur (AAC-LC .m4a) für den Hausserver, siehe AudioCompressor. */
    const val AUDIO_M4A = "audio.m4a"

    data class OpenTaskRef(val taskId: String, val meetingId: String, val text: String, val owner: String)

    data class Contents(
        val meeting: Meeting,
        val createdBy: String,
        val language: String = "de",
        val vocabulary: List<String> = emptyList(),
        val organization: String = "",
        val templates: List<CustomTemplate> = emptyList(),
        /** Gewünschte weitere Fassungen (settings.versions), siehe [Versions]. */
        val versions: List<Versions.Request> = emptyList(),
        /** Ordner der Besprechung („folder“: id, name, type), null = keiner. */
        val folder: de.protokollki.data.Folder? = null,
    )

    fun infoJson(
        m: Meeting,
        language: String,
        vocabulary: List<String>,
        organization: String,
        openTasks: List<OpenTaskRef>,
        templates: List<CustomTemplate> = emptyList(),
        versions: List<Versions.Request> = emptyList(),
        folder: de.protokollki.data.Folder? = null,
        branche: String = "",
        subareas: List<String> = emptyList(),
        detectTasks: Boolean = true,
    ): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        put("version", VERSION)
        put("createdBy", "android")
        put("settings", JSONObject().apply {
            put("language", language)
            put("vocabulary", JSONArray(vocabulary))
            put("organization", organization)
            // Weitere Fassungen, die PC/Hausserver gleich mit erzeugen sollen (ältere Versionen ignorieren den Eintrag)
            if (versions.isNotEmpty()) put("versions", Versions.requestsToJson(versions))
            // Arbeitsfeld: Hausserver/PC nutzen denselben Fachwortschatz wie das Handy
            if (branche.isNotEmpty()) { put("branche", branche); put("subareas", JSONArray(subareas)) }
            // „Aufgaben erkennen“ aus: Hausserver/PC schreiben dann auch keine Aufgaben (nur wenn aus, wie package.py)
            if (!detectTasks) put("detectTasks", false)
        })
        put("openTasks", JSONArray().also { a ->
            openTasks.forEach {
                a.put(JSONObject().put("taskId", it.taskId).put("meetingId", it.meetingId)
                    .put("text", it.text).put("owner", it.owner))
            }
        })
        // Eigene Vorlage der Besprechung: der PC kennt sie sonst nicht (älteste Version ignoriert den Eintrag)
        if (templates.isNotEmpty()) put("templates", JSONArray().also { a -> templates.forEach { a.put(it.toJson()) } })
        // Ordner (Klient, Patient …): nur wenn gesetzt; der Empfänger legt ihn an, falls er fehlt
        if (folder != null && folder.id == m.folderId) put("folder", de.protokollki.data.folderRefJson(folder))
        // Pfad auf dem Handy ist für den PC bedeutungslos
        put("meeting", m.copy(audioFile = "audio.wav", progress = 0f, progressText = "").toJson())
    }

    /**
     * Schreibt das Paket. [audio] wird gestreamt (lange Aufnahmen: über 100 MB).
     * [audioName]: [AUDIO_WAV] oder [AUDIO_M4A] (schon komprimiert, wird nur gespeichert).
     */
    fun write(out: OutputStream, info: JSONObject, audio: InputStream?, audioName: String = AUDIO_WAV,
              photos: Map<String, () -> InputStream?> = emptyMap()) {
        ZipOutputStream(out.buffered()).use { z ->
            z.setLevel(1)
            z.putNextEntry(ZipEntry("protokoll.json"))
            z.write(info.toString(1).toByteArray(Charsets.UTF_8))
            z.closeEntry()
            // Fotos (JPEG, schon gepackt) vor der Tonspur: Leser finden sie ohne die große Datei zu überspringen
            for ((name, open) in photos) {
                if (!de.protokollki.data.safeNoteImage(name)) continue
                val inp = open() ?: continue
                z.setLevel(0)
                z.putNextEntry(ZipEntry(name))
                inp.use { it.copyTo(z, 1 shl 16) }
                z.closeEntry()
                z.setLevel(1)
            }
            if (audio != null) {
                if (audioName != AUDIO_WAV) z.setLevel(0)   // AAC lässt sich nicht weiter packen
                z.putNextEntry(ZipEntry(audioName))
                audio.copyTo(z, 1 shl 16)
                z.closeEntry()
            }
        }
    }

    /**
     * Liest das Paket. `audio.wav` wird an [audioSink] übergeben (falls vorhanden), der Rest
     * zurückgegeben. Wirft [IllegalArgumentException] bei fremden oder zu neuen Dateien.
     */
    fun read(input: InputStream, photoSink: (String, InputStream) -> Unit = { _, _ -> },
             audioSink: (InputStream) -> Unit): Contents {
        var info: JSONObject? = null
        // Obergrenzen wie am PC/Hausserver (package.check_sizes, P2026-12-35): eine präparierte Datei (per Teilen von
        // jeder App zustellbar) ließ das Handy vorher abstürzen oder füllte den Speicher
        val budget = Budget(MAX_UNPACKED)
        var photos = 0
        try {
            ZipInputStream(input.buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    when {
                        e.name == "protokoll.json" -> info = try {
                            JSONObject(Limited(z, MAX_JSON, budget).readBytes().toString(Charsets.UTF_8))
                        } catch (x: org.json.JSONException) {
                            throw IllegalArgumentException(DAMAGED, x)
                        }
                        e.name == "audio.wav" -> audioSink(Limited(z, MAX_UNPACKED, budget))
                        // Nur Fotos mit sicherem Namen (kein Pfad außerhalb des Besprechungsordners)
                        de.protokollki.data.safeNoteImage(e.name) -> {
                            if (++photos > MAX_PHOTOS) throw IllegalArgumentException(TOO_BIG)
                            photoSink(e.name, Limited(z, MAX_PHOTO, budget))
                        }
                    }
                    z.closeEntry()
                }
            }
        } catch (_: OutOfMemoryError) {
            throw IllegalArgumentException(TOO_BIG)
        }
        val o = info ?: throw IllegalArgumentException(FOREIGN)
        if (o.optString("format") != FORMAT) throw IllegalArgumentException(FOREIGN)
        if (o.optInt("version", 1) > VERSION) throw IllegalArgumentException(NEWER)
        // Fremde Feldtypen (Liste statt Objekt, null …) → verständliche Meldung statt „JSONObject[…] not found“
        // (Zufallstest PcPackageFuzzTest, P2026-12-26)
        return try {
            val s = o.optJSONObject("settings") ?: JSONObject()
            val vocab = s.optJSONArray("vocabulary")
            Contents(
                meeting = meetingFromJson(o.getJSONObject("meeting")),
                createdBy = o.optString("createdBy"),
                language = s.optString("language", "de"),
                vocabulary = if (vocab == null) emptyList() else (0 until vocab.length()).map { vocab.optString(it) },
                organization = s.optString("organization"),
                templates = (o.optJSONArray("templates") ?: JSONArray()).let { a ->
                    (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { customTemplateFromJson(it) } }
                },
                versions = Versions.requestsFromJson(s.optJSONArray("versions"), s.optString("language", "de")),
                folder = o.optJSONObject("folder")?.let { de.protokollki.data.folderFromJson(it) },
            )
        } catch (e: IllegalArgumentException) {
            throw if (e.message in setOf(FOREIGN, NEWER, DAMAGED, TOO_BIG)) e else IllegalArgumentException(DAMAGED, e)
        } catch (e: RuntimeException) {
            throw IllegalArgumentException(DAMAGED, e)
        }
    }

    const val FOREIGN = "Das ist keine Datei von Protokoll KI."
    const val NEWER = "Diese Datei stammt aus einer neueren Version. Bitte die App aktualisieren."
    const val DAMAGED = "Die Datei ist beschädigt und wurde nicht übernommen."
    const val TOO_BIG = "Die Datei ist zu groß oder beschädigt und wurde nicht übernommen."
    const val MAX_UNPACKED = 4L * 1024 * 1024 * 1024
    const val MAX_JSON = 64L * 1024 * 1024
    const val MAX_PHOTO = 50L * 1024 * 1024
    const val MAX_PHOTOS = 500

    /** Gesamtmenge entpackter Bytes über alle Einträge */
    private class Budget(var left: Long)

    /** Liest höchstens [max] Bytes aus dem aktuellen Eintrag (und aus dem Gesamtbudget), sonst [TOO_BIG]; schließt nicht */
    private class Limited(private val inner: InputStream, private var max: Long, private val budget: Budget) : InputStream() {
        private fun take(n: Int): Int {
            if (n > 0) {
                max -= n; budget.left -= n
                if (max < 0 || budget.left < 0) throw IllegalArgumentException(TOO_BIG)
            }
            return n
        }
        override fun read(): Int = inner.read().also { if (it >= 0) take(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = take(inner.read(b, off, len))
        override fun close() {}
    }

    /**
     * Ergebnis vom PC in eine vorhandene Besprechung übernehmen: Inhalt (Transkript, Sprecher,
     * Protokoll, Aufgaben) vom PC, Erledigt-Häkchen und Löschfrist-Status vom Handy.
     */
    fun merge(local: Meeting, incoming: Meeting): Meeting {
        val doneTexts = local.tasks.filter { it.done }.map { it.text }.toSet()
        val hasContent = incoming.segments.isNotEmpty()
        return local.copy(
            title = incoming.title.ifBlank { local.title },
            durationSec = if (incoming.durationSec > 0f) incoming.durationSec else local.durationSec,
            mode = incoming.mode,
            template = incoming.template,
            customTemplateId = incoming.customTemplateId,
            templateChosen = incoming.templateChosen || local.templateChosen,
            templateAuto = incoming.templateAuto,
            expectedSpeakers = incoming.expectedSpeakers,
            segments = if (hasContent) incoming.segments else local.segments,
            speakers = if (hasContent) incoming.speakers else local.speakers,
            summary = if (incoming.summary.isEmpty) local.summary else incoming.summary,
            tasks = incoming.tasks.map { if (it.text in doneTexts) it.copy(done = true) else it },
            followUps = incoming.followUps,
            agenda = incoming.agenda,
            sensitiveTerms = (local.sensitiveTerms + incoming.sensitiveTerms).distinctBy { it.lowercase() },
            location = incoming.location, chair = incoming.chair, minuteTaker = incoming.minuteTaker,
            // Markierungen entstehen bei der Aufnahme: beide Seiten zusammenführen (ältere PC-Versionen kennen sie nicht)
            highlights = (local.highlights + incoming.highlights).distinct().sorted(),
            notes = mergeNotes(local.notes, incoming.notes),
            phoneCall = local.phoneCall || incoming.phoneCall,
            // Fassungen vom PC/Hausserver ersetzen ältere gleicher Art; nur auf dem Handy erzeugte bleiben
            versions = Versions.merge(local.versions, incoming.versions),
            // Freigabe: eine am PC erteilte gilt, solange auf dem Handy noch nichts vorgelegt ist; Verlauf beider Seiten
            approval = if (local.approval.status == de.protokollki.data.ApprovalStatus.ENTWURF &&
                incoming.approval.status != de.protokollki.data.ApprovalStatus.ENTWURF) incoming.approval else local.approval,
            history = de.protokollki.data.History.mergeLists(local.history, incoming.history),
            // Einwilligung entsteht bei der Aufnahme (meist auf dem Handy): eigene behalten, sonst die vom PC
            consent = local.consent ?: incoming.consent,
            decisionStates = de.protokollki.data.DecisionRegister.mergeStates(local.decisionStates, incoming.decisionStates),
            // Schlagworte von beiden Seiten; Einwilligungs-Vermerk bleibt, wenn eine Seite ihn gesetzt hat
            tags = (local.tags + incoming.tags).distinctBy { it.lowercase() },
            consentNoted = local.consentNoted || incoming.consentNoted,
            // Chat-Hinweis des Meeting-Bots (M3) entsteht nur am Hausserver
            botNotice = incoming.botNotice.ifEmpty { local.botNotice },
            // Sprachnotiz bleibt Sprachnotiz; Ordner vom Handy, sonst der vom PC
            kind = if (local.isNote || incoming.isNote) Meeting.KIND_NOTE else Meeting.KIND_MEETING,
            folderId = local.folderId.ifEmpty { incoming.folderId },
            status = if (hasContent) MeetingStatus.DONE else local.status,
            error = null, progress = 0f, progressText = "",
        )
    }

    /**
     * Notizen beider Seiten zusammenführen: gleiche Id = Text/erkannter Text von der Gegenseite (dort evtl.
     * bearbeitet), Bild bleibt; neue Notizen kommen dazu. Auf einer Seite gelöschte Notizen bleiben erhalten
     * (lieber eine Notiz zu viel als eine verlorene).
     */
    fun mergeNotes(local: List<de.protokollki.data.MeetingNote>, incoming: List<de.protokollki.data.MeetingNote>):
        List<de.protokollki.data.MeetingNote> {
        val byId = incoming.associateBy { it.id }
        val merged = local.map { l ->
            byId[l.id]?.let { i -> l.copy(text = i.text, ocr = i.ocr.ifBlank { l.ocr }, atSec = i.atSec,
                image = l.image ?: i.image) } ?: l
        }
        val known = local.map { it.id }.toSet()
        return (merged + incoming.filter { it.id !in known }).sortedBy { it.atSec }
    }

    /** Neue Besprechung aus dem Paket (z. B. am PC aufgenommen). */
    fun asNew(incoming: Meeting, audioFile: String, hasAudio: Boolean): Meeting = incoming.copy(
        audioFile = audioFile,
        audioDeleted = !hasAudio,
        status = when {
            incoming.segments.isNotEmpty() && (incoming.status == MeetingStatus.DONE || !incoming.summary.isEmpty) ->
                MeetingStatus.DONE
            hasAudio -> MeetingStatus.RECORDED
            incoming.segments.isNotEmpty() -> MeetingStatus.DONE
            else -> MeetingStatus.ERROR
        },
        error = if (!hasAudio && incoming.segments.isEmpty()) "Die Datei enthält weder Aufnahme noch Transkript." else null,
        progress = 0f, progressText = "",
    )

}
