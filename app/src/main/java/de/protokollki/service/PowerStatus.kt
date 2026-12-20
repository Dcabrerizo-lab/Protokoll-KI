package de.protokollki.service

import de.protokollki.i18n.trf
import de.protokollki.i18n.tr
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager

/**
 * Akku- und Energiesparstatus für Hinweise vor bzw. während der Verarbeitung. Gelesen wird der
 * Systemstatus (ACTION_BATTERY_CHANGED), damit auch `adb shell dumpsys battery set …` in den
 * Tests wirkt.
 */
object PowerStatus {
    /** Unter diesem Akkustand (ohne Ladegerät) warnt die App vor der langen Verarbeitung. */
    const val LOW_BATTERY_PERCENT = 15

    data class Battery(val percent: Int, val plugged: Boolean, val temperatureC: Float?)

    fun battery(context: Context): Battery? = try {
        val i: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (i == null) null else {
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { it > 0 } ?: 100
            val temp = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (level < 0) null
            else Battery(
                percent = level * 100 / scale,
                plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
                temperatureC = if (temp == Int.MIN_VALUE) null else temp / 10f,
            )
        }
    } catch (e: Exception) {
        null
    }

    fun powerSaveMode(context: Context): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true
    }.getOrDefault(false)

    /** Ab dieser Aufnahmelänge (Sekunden) dauert die Verarbeitung so lange, dass der Akku-Hinweis sich lohnt. */
    const val LONG_MEETING_SEC = 15 * 60f

    /**
     * Darf Android die App im Hintergrund einschränken? true, wenn sie nicht von der Akku-Optimierung
     * ausgenommen ist oder der Nutzer sie in den Einstellungen eingeschränkt hat. Hersteller wie Samsung
     * („Apps im Tiefschlaf“) beenden dann auch lange Verarbeitungen.
     */
    fun mayBeStoppedInBackground(context: Context): Boolean = runCatching {
        val pm = context.getSystemService(PowerManager::class.java)
        val am = context.getSystemService(android.app.ActivityManager::class.java)
        am?.isBackgroundRestricted == true || pm?.isIgnoringBatteryOptimizations(context.packageName) != true
    }.getOrDefault(false)

    /** Hinweis bei langen Verarbeitungen ausgeblendet („Nicht mehr anzeigen“). */
    fun backgroundHintOff(context: Context): Boolean =
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean(KEY_BACKGROUND_HINT_OFF, false)

    fun setBackgroundHintOff(context: Context) {
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean(KEY_BACKGROUND_HINT_OFF, true).apply()
    }

    /** Öffnet die App-Seite der Systemeinstellungen (dort „Akku“ → „Nicht eingeschränkt“, auf allen Herstellern vorhanden). */
    fun openAppSettings(context: Context) {
        runCatching {
            context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(android.net.Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private const val KEY_BACKGROUND_HINT_OFF = "background_hint_off"

    /** Kurzer Hinweis oder null, wenn alles in Ordnung ist. */
    fun warning(context: Context): String? {
        val b = battery(context)
        if (b != null && !b.plugged && b.percent < LOW_BATTERY_PERCENT) {
            return trf("Akku bei {0} % ohne Ladegerät: Die Verarbeitung braucht viel Strom und kann abbrechen, wenn sich das Handy ausschaltet. Bitte Ladegerät anschließen.", b.percent)
        }
        if (powerSaveMode(context)) {
            return tr("Energiesparmodus ist an: Die Verarbeitung dauert länger. Mit Ladegerät geht es schneller.")
        }
        return null
    }
}
