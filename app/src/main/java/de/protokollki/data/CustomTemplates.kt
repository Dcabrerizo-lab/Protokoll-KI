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
) {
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
    val custom: CustomTemplate? get() = customId?.let { TemplateStore.find(it) }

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
        val add = list.filter { it.id !in known }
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
        val copy = list[i].copy(id = CustomTemplate.newId(), name = "${list[i].name} (Kopie)")
        write(list.toMutableList().also { it.add(i + 1, copy) })
        return copy
    }

    /** Verschiebt um [delta] Plätze (−1 = nach oben). */
    @Synchronized
    fun move(id: String, delta: Int) {
        val list = _templates.value.toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        list.add(j, list.removeAt(i))
        write(list)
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
