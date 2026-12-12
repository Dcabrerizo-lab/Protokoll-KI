package de.protokollki.transfer

import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P2026-12-51: „Alles sichern“ nimmt Einstellungen mit (typgetreu), aber nichts Geräte-/Schlüsselgebundenes. */
class DeviceBackupTest {

    private class FakePrefs(val map: MutableMap<String, Any?> = linkedMapOf()) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(k: String?, d: String?) = map[k] as String? ?: d
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(k: String?, d: MutableSet<String>?) = map[k] as MutableSet<String>? ?: d
        override fun getInt(k: String?, d: Int) = map[k] as Int? ?: d
        override fun getLong(k: String?, d: Long) = map[k] as Long? ?: d
        override fun getFloat(k: String?, d: Float) = map[k] as Float? ?: d
        override fun getBoolean(k: String?, d: Boolean) = map[k] as Boolean? ?: d
        override fun contains(k: String?) = map.containsKey(k)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            val pending = linkedMapOf<String, Any?>()
            override fun putString(k: String, v: String?): SharedPreferences.Editor { pending[k] = v; return this }
            override fun putStringSet(k: String, v: MutableSet<String>?): SharedPreferences.Editor { pending[k] = v; return this }
            override fun putInt(k: String, v: Int): SharedPreferences.Editor { pending[k] = v; return this }
            override fun putLong(k: String, v: Long): SharedPreferences.Editor { pending[k] = v; return this }
            override fun putFloat(k: String, v: Float): SharedPreferences.Editor { pending[k] = v; return this }
            override fun putBoolean(k: String, v: Boolean): SharedPreferences.Editor { pending[k] = v; return this }
            override fun remove(k: String): SharedPreferences.Editor { pending[k] = null; return this }
            override fun clear(): SharedPreferences.Editor { map.clear(); return this }
            override fun commit(): Boolean { flush(); return true }
            override fun apply() = flush()
            fun flush() { pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v } }
        }
    }

    @Test
    fun p2026_12_51_einstellungen_typgetreu_ohne_geraetebindung() {
        val src = FakePrefs(linkedMapOf(
            "vocabulary" to "Hilfeplangespräch\nFrau Celik",
            "retentionDays" to 30,
            "importedAt" to 1_765_000_000_000L,
            "speed" to 1.25f,
            "detectTasks" to false,
            "subareas" to mutableSetOf("jugendhilfe", "eingliederung"),
            "appLock" to true,            // gerätegebunden (Biometrie) → nicht mitnehmen
            "modelSetId" to "premium",   // KI-Stufe hängt vom neuen Handy ab
        ))
        val skip = DeviceBackup.PREFS.getValue("settings")
        // wie in der Datei: als Text geschrieben und wieder gelesen
        val json = JSONObject(DeviceBackup.prefsToJson(src, skip).toString(1))
        val dst = FakePrefs(linkedMapOf("appLock" to false))
        DeviceBackup.jsonToPrefs(json, dst, skip)

        assertEquals("Hilfeplangespräch\nFrau Celik", dst.map["vocabulary"])
        assertEquals(30, dst.map["retentionDays"])
        assertEquals(1_765_000_000_000L, dst.map["importedAt"])
        assertEquals(1.25f, dst.map["speed"])
        assertEquals(false, dst.map["detectTasks"])
        assertEquals(setOf("jugendhilfe", "eingliederung"), dst.map["subareas"])
        assertEquals("App-Sperre des neuen Handys bleibt", false, dst.map["appLock"])
        assertFalse(dst.map.containsKey("modelSetId"))
        assertFalse(json.has("appLock"))
    }

    @Test
    fun p2026_12_51_hausserver_und_teams_nicht_in_der_sicherung() {
        // Kopplungsschlüssel und Team-Zugänge dürfen nie unverschlüsselt in den Sicherungsordner
        assertFalse(DeviceBackup.PREFS.containsKey("hausserver"))
        assertFalse(DeviceBackup.PREFS.containsKey("hausserver_extras"))
        assertFalse(DeviceBackup.PREFS.containsKey("team"))
        assertFalse(DeviceBackup.PREFS.containsKey("freigabe"))   // Signaturschlüssel
        assertTrue(DeviceBackup.PREFS.containsKey("settings"))
    }
}
