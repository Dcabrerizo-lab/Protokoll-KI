package de.protokollki.quick

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import de.protokollki.R
import de.protokollki.audio.Recorder
import de.protokollki.i18n.tr

/**
 * Schnelleinstellungs-Kachel „Aufnahme“: startet eine Aufnahme (öffnet dazu den Aufnahmebildschirm, denn
 * Android erlaubt den Mikrofon-Zugriff nur aus der sichtbaren App; Einwilligungs-Hinweis und Berechtigung
 * laufen dort) oder beendet eine laufende Aufnahme direkt.
 */
class RecordTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        if (Recorder.state.value.active) {
            runCatching { Recorder.stop(applicationContext) }
            refresh()
            return
        }
        if (isLocked) unlockAndRun { openRecording() } else openRecording()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openRecording() {
        val intent = QuickStart.intent(this, QuickStart.ACTION_RECORD)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 7, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val active = Recorder.state.value.active
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = tr("Aufnahme")
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (active) tr("Läuft – tippen zum Beenden") else tr("Tippen zum Starten")
        }
        tile.contentDescription = if (active) tr("Aufnahme beenden") else tr("Aufnahme starten")
        tile.icon = Icon.createWithResource(this, R.drawable.ic_notification)
        tile.updateTile()
    }

    companion object {
        /** Kachel neu zeichnen lassen (z. B. wenn eine Aufnahme startet oder endet). */
        fun requestRefresh(context: Context) {
            runCatching { TileService.requestListeningState(context, ComponentName(context, RecordTileService::class.java)) }
        }
    }
}
