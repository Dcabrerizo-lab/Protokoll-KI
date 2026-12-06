package de.protokollki.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/*
 * Eigene Protokollvorlagen: von Nutzerinnen und Nutzern angelegt (Einstellungen → Vorlagen), lokal als
 * JSON gespeichert und in Besprechungen per stabiler ID referenziert. Keine android.*-Abhängigkeiten
 * (per JVM-Unit-Test prüfbar). Gleiches JSON-Format wie pc/pkpc/templates.py.
 */

/** Ein Abschnitt einer eigenen Vorlage: Überschrift und optional, was hinein soll. */
data class TemplateSection(val title: String, val hint: String = "")

/**
 * Eigene Vorlage. [signatures] leer = kein Unterschriftsfeld; [base] ist die eingebaute Vorlage, aus der
 * dupliziert wurde (steuert nur regelbasierte Nacharbeit wie das Erkennen von Gesundheitsdaten).
 */
data class CustomTemplate(
    val id: String = newId(),
    val name: String,
    val description: String = "",
    val documentTitle: String = "",
    val sections: List<TemplateSection> = emptyList(),
    val signatures: List<String> = emptyList(),
    val showParticipants: Boolean = true,
    val branche: Branche? = null,
    val keywords: List<String> = emptyList(),
    val base: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN,
    // Vorlagen der Einrichtung (vom Hausserver verteilt). Standardwerte werden beim Schreiben weggelassen.
    /** "user" (eigene Vorlage) oder "org" (Vorlage der Einrichtung vom Hausserver). */
    val origin: String = ORIGIN_USER,
    /** Auf dem Gerät nicht änderbar (Vorlagen der Einrichtung). */
    val locked: Boolean = false,
    /** Stand der Vorlage in Millisekunden (vom Hausserver), 0 = unbekannt. */
    val updatedAt: Long = 0L,
    /** Name des Hausservers bzw. der Einrichtung, von der die Vorlage stammt. */
    val orgName: String = "",
) {
    /** Vorlage der Einrichtung (vom Hausserver), keine eigene. */
    val isOrg: Boolean get() = origin == ORIGIN_ORG

    /** Abschnitte mit Überschrift (leere Zeilen aus dem Editor fallen weg). */
    val usedSections: List<TemplateSection>
        get() = sections.map { TemplateSection(cleanTitle(it.title), cleanHint(it.hint)) }.filter { it.title.isNotEmpty() }

    /** Kurzbeschreibung für Listen: eigene Beschreibung oder die ersten Abschnitte. */
    val summaryLine: String
        get() = description.trim().ifEmpty {
            usedSections.joinToString(", ") { it.title }.ifEmpty { "Eigene Vorlage" }
        }

    companion object {
        const val ID_PREFIX = "eigen-"
        const val ORIGIN_USER = "user"
        const val ORIGIN_ORG = "org"
        fun newId(): String = ID_PREFIX + UUID.randomUUID().toString()

        /**
         * Überschrift für Protokoll und Grammatik: ohne Anführungszeichen, Backslash und Steuerzeichen
         * (die Überschrift steht wörtlich in der JSON-Grammatik), höchstens 80 Zeichen.
         */
        fun cleanTitle(raw: String): String = raw.replace('"', '\'').replace('\\', '/')
            .replace(Regex("[\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().take(80).trim().trimEnd(':').trim()

        fun cleanHint(raw: String): String = raw.replace(Regex("[\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ").trim().take(300)

        /** Abschnitte, mit denen eine eingebaute Vorlage beim Duplizieren startet. */
        fun sectionsOf(t: ProtocolTemplate): List<TemplateSection> = when (t) {
            ProtocolTemplate.ALLGEMEIN -> listOf(
                TemplateSection("Besprochene Themen", "Je Thema die wesentlichen Ergebnisse"),
            )
            ProtocolTemplate.DIENSTBESPRECHUNG -> listOf(
                TemplateSection("Informationen", "Mitteilungen der Leitung und aus dem Team"),
                TemplateSection("Organisation und Dienstplan", "Dienste, Vertretungen, Abläufe"),
                TemplateSection("Termine", "Je Termin mit Datum bzw. Zeitangabe"),
                TemplateSection("Sonstiges"),
            )
            ProtocolTemplate.FALLBESPRECHUNG -> listOf(
                TemplateSection("Fälle", "Je Fall (Name oder Kürzel): Ausgangslage, Einschätzung, vereinbarte Maßnahmen, nächste Überprüfung"),
                TemplateSection("Allgemeines"),
            )
            ProtocolTemplate.UEBERGABE -> listOf(
                TemplateSection("Bewohner und Klienten", "Je Person: Befinden, Besonderheiten, Pflege/Medikation, für den nächsten Dienst"),
                TemplateSection("Allgemein", "Informationen für das ganze Team"),
            )
            ProtocolTemplate.VEREINSSITZUNG -> listOf(
                TemplateSection("Eröffnung und Formalien", "Begrüßung, Beschlussfähigkeit, Genehmigung der Tagesordnung und des letzten Protokolls"),
                TemplateSection("Berichte"),
                TemplateSection("Verschiedenes"),
            )
            ProtocolTemplate.GREMIENSITZUNG -> listOf(
                TemplateSection("Eröffnung und Formalien", "Ordnungsgemäße Ladung, Anwesenheit, Beschlussfähigkeit, Genehmigung der Tagesordnung und der letzten Niederschrift"),
                TemplateSection("Beteiligungspflichtige Maßnahmen", "Je Maßnahme: Zustimmung, Zustimmungsverweigerung mit Grund oder Einwendungen"),
                TemplateSection("Verschiedenes"),
            )
            ProtocolTemplate.HILFEPLANGESPRAECH -> listOf(
                TemplateSection("Ausgangslage und Verlauf"),
                TemplateSection("Sichtweisen der Beteiligten"),
                TemplateSection("Ziele", "Konkret und überprüfbar"),
                TemplateSection("Vereinbarte Hilfen", "Art und Umfang"),
                TemplateSection("Zuständigkeiten", "Name oder Stelle"),
                TemplateSection("Nächster Termin", "Mit Datum bzw. Zeitangabe"),
            )
            ProtocolTemplate.TEAMSITZUNG -> listOf(
                TemplateSection("Besprochene Punkte", "Je Punkt die wesentlichen Ergebnisse"),
                TemplateSection("Absprachen"),
                TemplateSection("Termine", "Je Termin mit Datum bzw. Zeitangabe"),
            )
            ProtocolTemplate.ELTERNGESPRAECH -> listOf(
                TemplateSection("Anlass"),
                TemplateSection("Sichtweise der Fachkräfte"),
                TemplateSection("Sichtweise der Eltern"),
                TemplateSection("Vereinbarungen"),
                TemplateSection("Nächster Termin", "Mit Datum bzw. Zeitangabe"),
            )
            ProtocolTemplate.TELEFONAT -> listOf(
                TemplateSection("Anlass und Anliegen"),
                TemplateSection("Besprochene Punkte"),
                TemplateSection("Absprachen", "Wer hat was zugesagt"),
                TemplateSection("Rückruf und nächste Schritte", "Mit Datum bzw. Zeitangabe"),
            )
            ProtocolTemplate.SUPERVISION -> listOf(
                TemplateSection("Fälle und Anliegen", "Je Fall (nur Kürzel) oder Anliegen: Fragestellung, Erkenntnisse, nächste Schritte"),
            )
        }

        /** Kopie einer eingebauten Vorlage als Ausgangspunkt für eine eigene. */
        fun fromBuiltin(t: ProtocolTemplate): CustomTemplate = CustomTemplate(
            name = "${t.label} (eigene)",
            description = t.description,
            documentTitle = t.documentTitle,
            sections = sectionsOf(t),
            signatures = t.signatures,
            base = t,
        )
    }
}

/**
 * Gewählte Vorlage einer Besprechung oder der Einstellungen: eingebaut oder eigen (per ID). Ist die eigene
 * Vorlage nicht (mehr) vorhanden, gilt die eingebaute – bei eigenen Vorlagen ist das „Allgemein“.
 */
data class TemplateChoice(
    val builtin: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN,
    val customId: String? = null,
) {
    /** Eigene Vorlage, falls gewählt und vorhanden. */
    val custom: CustomTemplate? get() = customId?.let { TemplateStore.find(it) ?: de.protokollki.engine.NoteDoc.builtin(it) }

    val label: String get() = custom?.name ?: builtin.label
    val description: String get() = custom?.summaryLine ?: builtin.description
    val documentTitle: String get() = custom?.let { c -> c.documentTitle.trim().ifEmpty { c.name } } ?: builtin.documentTitle
    val signatures: List<String> get() = custom?.signatures?.map { it.trim() }?.filter { it.isNotEmpty() } ?: builtin.signatures

    /** Formale Vorlagen erhalten Kopfblock (Einrichtung, Ort, Leitung …); „Allgemein“ nicht. */
    val isFormal: Boolean get() = custom != null || builtin != ProtocolTemplate.ALLGEMEIN
    val showParticipants: Boolean get() = custom?.showParticipants ?: true

    /** Eingebaute Vorlage, nach der sich die regelbasierte Nacharbeit richtet. */
    val base: ProtocolTemplate get() = custom?.base ?: builtin

    companion object {
        fun of(t: CustomTemplate) = TemplateChoice(ProtocolTemplate.ALLGEMEIN, t.id)
    }
}

// ---------------------------------------------------------------- JSON

fun CustomTemplate.toJson(): JSONObject = JSONObject().apply {
    put("id", id); put("name", name); put("description", description); put("documentTitle", documentTitle)
    put("sections", JSONArray().also { a ->
        sections.forEach { a.put(JSONObject().put("title", it.title).put("hint", it.hint)) }
    })
    put("signatures", JSONArray(signatures))
    put("showParticipants", showParticipants)
    put("branche", branche?.name)
    put("keywords", JSONArray(keywords))
    put("base", base.name)
    // neue Felder nur, wenn sie vom Standard abweichen (ältere Dateien bleiben gleich, wie templates.py)
    if (origin != CustomTemplate.ORIGIN_USER) put("origin", origin)
    if (locked) put("locked", true)
    if (updatedAt != 0L) put("updatedAt", updatedAt)
    if (orgName.isNotEmpty()) put("orgName", orgName)
}

private fun JSONArray?.texts(): List<String> =
    if (this == null) emptyList() else (0 until length()).map { optString(it).trim() }.filter { it.isNotEmpty() }

/** null bei unbrauchbaren Einträgen (ohne ID oder Namen). */
fun customTemplateFromJson(o: JSONObject): CustomTemplate? {
    val id = o.optString("id").trim()
    val name = o.optString("name").trim()
    if (id.isEmpty() || name.isEmpty()) return null
    val secs = o.optJSONArray("sections") ?: JSONArray()
    return CustomTemplate(
        id = id,
        name = name,
        description = o.optString("description"),
        documentTitle = o.optString("documentTitle"),
        sections = (0 until secs.length()).mapNotNull { i ->
            val s = secs.optJSONObject(i) ?: return@mapNotNull null
            TemplateSection(s.optString("title"), s.optString("hint"))
        },
        signatures = o.optJSONArray("signatures").texts(),
        showParticipants = o.optBoolean("showParticipants", true),
        branche = if (o.isNull("branche")) null else Branche.entries.firstOrNull { it.name == o.optString("branche") },
        keywords = o.optJSONArray("keywords").texts(),
        base = ProtocolTemplate.of(o.optString("base")),
        origin = if (o.optString("origin") == CustomTemplate.ORIGIN_ORG) CustomTemplate.ORIGIN_ORG else CustomTemplate.ORIGIN_USER,
        locked = o.opt("locked") == true,
        updatedAt = o.optLong("updatedAt", 0L).coerceAtLeast(0L),
        orgName = o.optString("orgName").take(60),
    )
}

fun customTemplatesToJson(list: List<CustomTemplate>): JSONObject = JSONObject()
    .put("version", 1)
    .put("templates", JSONArray().also { a -> list.forEach { a.put(it.toJson()) } })

fun customTemplatesFromJson(o: JSONObject): List<CustomTemplate> {
    val a = o.optJSONArray("templates") ?: return emptyList()
    return (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { customTemplateFromJson(it) } }
        .distinctBy { it.id }
}

// ---------------------------------------------------------------- Speicher

/**
 * Eigene Vorlagen in filesDir/templates.json (Reihenfolge = Anzeigereihenfolge). Speichert atomar
 * (Hilfsdatei, dann umbenennen) wie [MeetingRepository]. Nichts verlässt das Gerät.
 */
object TemplateStore {
    private var file: File? = null
    private val _templates = MutableStateFlow<List<CustomTemplate>>(emptyList())
    val templates: StateFlow<List<CustomTemplate>> = _templates.asStateFlow()

    @Synchronized
    fun init(dir: File) {
        val f = File(dir, "templates.json")
        file = f
        val tmp = File(dir, "templates.json.tmp")
        _templates.value = runCatching { customTemplatesFromJson(JSONObject(f.readText())) }
            .recoverCatching {
                // Absturz zwischen Schreiben und Umbenennen: vollständige Hilfsdatei übernehmen
                customTemplatesFromJson(JSONObject(tmp.readText())).also { tmp.renameTo(f) }
            }.getOrDefault(emptyList())
    }

    fun find(id: String?): CustomTemplate? = if (id == null) null else _templates.value.firstOrNull { it.id == id }

    /** Neu anlegen oder (gleiche ID) ersetzen; neue Vorlagen kommen ans Ende. */
    @Synchronized
    fun save(t: CustomTemplate) {
        val list = _templates.value
        val i = list.indexOfFirst { it.id == t.id }
        write(if (i >= 0) list.toMutableList().also { it[i] = t } else list + t)
    }

    /** Übernimmt Vorlagen (z. B. aus einer PC-Datei), deren ID noch unbekannt ist. Vorhandene bleiben unverändert. */
    @Synchronized
    fun addMissing(list: List<CustomTemplate>) {
        val known = _templates.value.map { it.id }.toSet()
        // eingebaute Notiz-Vorlagen („notiz-…“) nie als eigene Vorlage übernehmen
        val add = list.filter { it.id !in known && !de.protokollki.engine.NoteDoc.isBuiltin(it.id) }
        if (add.isNotEmpty()) write(_templates.value + add)
    }

    @Synchronized
    fun delete(id: String) = write(_templates.value.filterNot { it.id == id })

    /** Kopie mit neuer ID direkt hinter dem Original. */
    @Synchronized
    fun duplicate(id: String): CustomTemplate? {
        val list = _templates.value
        val i = list.indexOfFirst { it.id == id }
        if (i < 0) return null
        // Kopie einer Vorlage der Einrichtung ist eine eigene, änderbare Vorlage
        val copy = list[i].copy(id = CustomTemplate.newId(), name = "${list[i].name} (Kopie)",
            origin = CustomTemplate.ORIGIN_USER, locked = false, updatedAt = 0L, orgName = "")
        write(list.toMutableList().also { it.add(i + 1, copy) })
        return copy
    }

    /**
     * Verschiebt um einen Platz (−1 = nach oben) innerhalb der eigenen bzw. der Vorlagen der Einrichtung:
     * angezeigt werden die der Einrichtung zuerst ([orgFirst]), Verschieben springt über die jeweils anderen.
     */
    @Synchronized
    fun move(id: String, delta: Int) {
        val list = _templates.value.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        if (i < 0 || delta == 0) return
        val step = if (delta < 0) -1 else 1
        var j = i + step
        while (j in list.indices && list[j].isOrg != list[i].isOrg) j += step
        if (j !in list.indices) return
        val t = list[i]
        list[i] = list[j]
        list[j] = t
        write(list)
    }

    /** Abgleich mit den Vorlagen der Einrichtung vom Hausserver (siehe [mergeOrgTemplates]). true = geändert. */
    @Synchronized
    fun applyOrgTemplates(server: List<CustomTemplate>): Boolean {
        val merged = mergeOrgTemplates(_templates.value, server)
        if (merged == _templates.value) return false
        write(merged)
        _orgUpdatedAt.value = System.currentTimeMillis()
        return true
    }

    private val _orgUpdatedAt = MutableStateFlow(0L)

    /** Zeitpunkt, zu dem der Hausserver die Vorlagen der Einrichtung zuletzt geändert hat (0 = seit App-Start nicht). */
    val orgUpdatedAt: StateFlow<Long> = _orgUpdatedAt.asStateFlow()

    /** Entfernt alle Vorlagen der Einrichtung (beim Entkoppeln vom Hausserver). Eigene bleiben. */
    @Synchronized
    fun removeOrgTemplates() {
        val list = _templates.value
        if (list.any { it.isOrg }) write(list.filterNot { it.isOrg })
    }

    private fun write(list: List<CustomTemplate>) {
        _templates.value = list
        val f = file ?: return
        try {
            val tmp = File(f.parentFile, "templates.json.tmp")
            tmp.writeText(customTemplatesToJson(list).toString(1))
            if (!tmp.renameTo(f)) {
                f.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (e: Exception) {
            System.err.println("Vorlagen konnten nicht gespeichert werden: ${e.message}")
        }
    }
}

// ---------------------------------------------------------------- Vorlagen der Einrichtung

/**
 * Gleicht die lokalen Vorlagen mit der Liste des Hausservers ab (reine Funktion, JVM-testbar):
 * - Vorlagen der Einrichtung werden per ID ersetzt (an ihrem Platz) bzw. neu ans Ende gestellt,
 * - Vorlagen der Einrichtung, die der Server nicht mehr hat, fallen weg,
 * - eigene Vorlagen bleiben unverändert; eine Server-Vorlage mit der ID einer eigenen wird übergangen.
 * Alles vom Server gilt als origin = "org" und locked = true, egal was er schickt.
 */
fun mergeOrgTemplates(local: List<CustomTemplate>, server: List<CustomTemplate>): List<CustomTemplate> {
    val userIds = local.filterNot { it.isOrg }.map { it.id }.toSet()
    val incoming = server.asSequence()
        .filter { it.id !in userIds }
        .map { it.copy(origin = CustomTemplate.ORIGIN_ORG, locked = true) }
        .distinctBy { it.id }
        .associateBy { it.id }
    val out = local.mapNotNull { t -> if (t.isOrg) incoming[t.id] else t }
    val known = out.map { it.id }.toSet()
    return out + incoming.values.filter { it.id !in known }
}

/** Anzeigereihenfolge: Vorlagen der Einrichtung zuerst, danach die eigenen (jeweils in gespeicherter Reihenfolge). */
fun orgFirst(list: List<CustomTemplate>): List<CustomTemplate> = list.filter { it.isOrg } + list.filterNot { it.isOrg }

/** Antwort von GET /api/v1/templates: {"templates": [...], "updatedAt": n, "orgName": "…"}. */
fun orgTemplatesFromJson(o: JSONObject): List<CustomTemplate> {
    val orgName = o.optString("orgName")
    return customTemplatesFromJson(o).map {
        it.copy(origin = CustomTemplate.ORIGIN_ORG, locked = true, orgName = it.orgName.ifEmpty { orgName.take(60) })
    }
}
