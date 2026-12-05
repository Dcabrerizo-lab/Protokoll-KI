package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject

/*
 * Vorlagenpakete: fertige Vorlagen je Branche (Pflegevisite, Fallkonferenz § 8a SGB VIII, Mandantengespräch …) als
 * Datei im Format der eigenen Vorlagen ([customTemplatesToJson]: {"version": 1, "templates": [...]}), zusätzlich mit
 * "packs" (eingebaute Pakete) bzw. "pack" (Name eines exportierten Pakets). Eingebaut in assets/vorlagenpakete.json
 * (wortgleich mit pc/pkpc/ui/vorlagenpakete.json). Übernommene Vorlagen sind eigene, änderbare Vorlagen.
 * Reine Logik ohne android.* (JVM-Unit-Test); Laden der eingebauten Datei in der Oberfläche.
 */

/** Ein Paket: Name, Branche und die Vorlagen darin. */
data class TemplatePack(
    val id: String,
    val name: String,
    val branche: Branche?,
    val description: String,
    val templates: List<CustomTemplate>,
)

object TemplatePacks {
    /** Dateiname der eingebauten Pakete (assets) und des PC-Gegenstücks (pc/pkpc/ui). */
    const val ASSET = "vorlagenpakete.json"
    const val ID_PREFIX = "paket-"
    /** Höchstens so viele Vorlagen werden aus einer Datei übernommen (Schutz vor unsinnigen Dateien). */
    const val MAX_IMPORT = 100

    /** Eingebaute Pakete aus dem Inhalt von [ASSET]; Pakete ohne gültige Vorlage entfallen. */
    fun parse(text: String): List<TemplatePack> {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val byId = customTemplatesFromJson(o).associateBy { it.id }
        val packs = o.optJSONArray("packs") ?: JSONArray()
        return (0 until packs.length()).mapNotNull { i ->
            val p = packs.optJSONObject(i) ?: return@mapNotNull null
            val ids = p.optJSONArray("templates") ?: JSONArray()
            val list = (0 until ids.length()).mapNotNull { byId[ids.optString(it)] }
            if (list.isEmpty()) null
            else TemplatePack(
                id = p.optString("id").ifBlank { "paket$i" },
                name = p.optString("name").trim().ifBlank { list.first().name },
                branche = Branche.entries.firstOrNull { it.name == p.optString("branche") },
                description = p.optString("description").trim(),
                templates = list,
            )
        }
    }

    /** Pakete in Anzeigereihenfolge: das der eigenen Branche zuerst, „Allgemein“ danach, dann der Rest. */
    fun ordered(packs: List<TemplatePack>, own: Branche): List<TemplatePack> =
        packs.sortedBy { p ->
            when (p.branche) {
                own -> 0
                Branche.ALLGEMEIN -> 1
                else -> 2
            }
        }

    /**
     * Vorlagen aus einer importierten Datei (eigene Vorlagen, Paketdatei oder Antwort des Hausservers): alle gelten als
     * eigene, änderbare Vorlagen (eine Datei kann keine gesperrten Vorlagen der Einrichtung anlegen). Ungültige Einträge
     * und Vorlagen ohne Abschnitt entfallen. Wirft [IllegalArgumentException], wenn die Datei keine Vorlagen enthält.
     */
    fun fromFile(text: String): List<CustomTemplate> {
        val o = try {
            JSONObject(text.trimStart('﻿'))
        } catch (e: Exception) {
            throw IllegalArgumentException("Die Datei ist keine Vorlagendatei (JSON).")
        }
        val list = customTemplatesFromJson(o)
            .map { it.copy(origin = CustomTemplate.ORIGIN_USER, locked = false, updatedAt = 0L, orgName = "") }
            .filter { it.usedSections.isNotEmpty() }
            .take(MAX_IMPORT)
        if (list.isEmpty()) throw IllegalArgumentException("Die Datei enthält keine Vorlagen.")
        return list
    }

    /**
     * Was beim Übernehmen in [local] passiert: neue Vorlagen (unbekannte ID) und schon vorhandene. Eine Vorlage mit der ID
     * einer Vorlage der Einrichtung bekommt eine neue ID (die Kopie bleibt eine eigene Vorlage).
     */
    data class Merge(val added: List<CustomTemplate>, val known: List<CustomTemplate>)

    fun merge(local: List<CustomTemplate>, incoming: List<CustomTemplate>): Merge {
        val byId = local.associateBy { it.id }
        val added = mutableListOf<CustomTemplate>()
        val known = mutableListOf<CustomTemplate>()
        for (t in incoming.distinctBy { it.id }) {
            val have = byId[t.id]
            when {
                have == null -> added += t
                have.isOrg -> added += t.copy(id = CustomTemplate.newId())
                else -> known += t
            }
        }
        return Merge(added, known)
    }

    /** Datei zum Weitergeben: eigene Vorlagen als Paket mit Namen (ohne Herkunftsangaben der Einrichtung). */
    fun toFile(name: String, templates: List<CustomTemplate>): String =
        customTemplatesToJson(templates.map { it.copy(origin = CustomTemplate.ORIGIN_USER, locked = false, updatedAt = 0L, orgName = "") })
            .put("pack", JSONObject().put("name", name.trim().take(80)))
            .toString(1)
}
