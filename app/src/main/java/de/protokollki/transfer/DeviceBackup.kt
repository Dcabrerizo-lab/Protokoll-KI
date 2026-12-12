package de.protokollki.transfer

import android.content.Context
import android.content.SharedPreferences
import de.protokollki.data.AppSettings
import de.protokollki.data.FolderStore
import de.protokollki.data.TemplateStore
import de.protokollki.data.customTemplatesFromJson
import de.protokollki.data.customTemplatesToJson
import de.protokollki.data.foldersFromJson
import de.protokollki.data.toJson
import de.protokollki.engine.VoiceProfiles
import org.json.JSONArray
import org.json.JSONObject

/**
 * Handywechsel (P2026-12-51): Neben den Besprechungen gehört zur Sicherung, was man sonst neu einrichten müsste:
 * Einstellungen (Arbeitsfeld, Einrichtung, eigenes Wörterbuch mit gemerkten Hörfehlern, Löschfristen …),
 * Stimmprofile, eigene Vorlagen (auch unbenutzte) und Ordner (auch leere). Nicht dabei, weil an das Gerät oder
 * an Schlüssel gebunden: Kopplung mit dem Hausserver, Team-Mitgliedschaften, App-Sperre, gewählte KI-Stufe.
 */
object DeviceBackup {
    const val FILE_NAME = "Protokoll-KI-Einstellungen.json"
    private const val FORMAT = "protokoll-ki-einstellungen"

    /** Einstellungsdateien, die mitkommen; je Datei Schlüssel, die am neuen Handy nicht passen. */
    internal val PREFS: Map<String, Set<String>> = mapOf(
        "settings" to setOf("modelSetId", "onboardingDone", "phoneConsentShown", "appLock"),
        "speichern" to emptySet(),
        "komfort" to emptySet(),
        "fassungen" to emptySet(),
        "untertitel" to emptySet(),
        "assistent" to emptySet(),
        "fachsystem" to setOf("gdtTree"),   // Ordnerfreigabe gilt nur auf diesem Gerät
    )

    fun export(context: Context): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        put("version", 1)
        put("prefs", JSONObject().also { all ->
            PREFS.forEach { (name, skip) ->
                all.put(name, prefsToJson(context.getSharedPreferences(name, Context.MODE_PRIVATE), skip))
            }
        })
        put("voices", JSONArray(VoiceProfiles.exportJson()))
        put("templates", customTemplatesToJson(TemplateStore.templates.value))
        put("folders", JSONArray().also { a -> FolderStore.folders.value.forEach { a.put(it.toJson()) } })
    }

    /** Übernimmt eine Sicherung; vorhandene Stimmen, Vorlagen und Ordner bleiben, Einstellungen werden ersetzt. */
    fun import(context: Context, o: JSONObject) {
        require(o.optString("format") == FORMAT) { "Keine Einstellungs-Sicherung von Protokoll KI." }
        o.optJSONObject("prefs")?.let { all ->
            PREFS.forEach { (name, skip) ->
                all.optJSONObject(name)?.let { jsonToPrefs(it, context.getSharedPreferences(name, Context.MODE_PRIVATE), skip) }
            }
        }
        o.optJSONArray("voices")?.let { VoiceProfiles.importJson(it.toString()) }
        o.optJSONObject("templates")?.let { runCatching { TemplateStore.addMissing(customTemplatesFromJson(it)) } }
        foldersFromJson(o.optJSONArray("folders")).forEach { runCatching { FolderStore.ensure(it) } }
        // Einstellungen neu einlesen (gelten sofort)
        AppSettings.init(context)
        de.protokollki.data.SaveOptions.init(context)
        de.protokollki.data.ComfortSettings.init(context)
        de.protokollki.assistent.AssistantSettings.init(context)
        de.protokollki.data.VersionDefaults.reload(context)
    }

    internal fun prefsToJson(p: SharedPreferences, skip: Set<String>): JSONObject = JSONObject().also { o ->
        p.all.forEach { (k, v) ->
            if (k in skip || v == null) return@forEach
            val t = when (v) {
                is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; is Set<*> -> "set"
                else -> return@forEach
            }
            o.put(k, JSONObject().put("t", t).put("v", if (v is Set<*>) JSONArray(v.map { it.toString() }) else v))
        }
    }

    internal fun jsonToPrefs(o: JSONObject, p: SharedPreferences, skip: Set<String>) {
        val e = p.edit()
        o.keys().forEach { k ->
            if (k in skip) return@forEach
            val x = o.optJSONObject(k) ?: return@forEach
            when (x.optString("t")) {
                "b" -> e.putBoolean(k, x.optBoolean("v"))
                "i" -> e.putInt(k, x.optInt("v"))
                "l" -> e.putLong(k, x.optLong("v"))
                "f" -> e.putFloat(k, x.optDouble("v").toFloat())
                "s" -> e.putString(k, x.optString("v"))
                "set" -> e.putStringSet(k, x.optJSONArray("v")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() } ?: emptySet())
            }
        }
        e.commit()
    }
}
