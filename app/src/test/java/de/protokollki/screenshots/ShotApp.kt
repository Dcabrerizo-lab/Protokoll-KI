package de.protokollki.screenshots

import android.app.Application
import de.protokollki.data.AppSettings
import de.protokollki.data.MeetingRepository
import de.protokollki.engine.ModelCatalog
import de.protokollki.engine.ModelManager
import java.io.File

/**
 * Schlanke App für die Design-Screenshots (Robolectric): dieselben Datenspeicher wie [de.protokollki.ProtokollApp],
 * aber ohne Benachrichtigungskanäle, Netzwerkdienste und Absturzbericht. Modelle gelten als installiert
 * (Platzhalterdateien), damit die Startseite wie bei echten Nutzern aussieht.
 */
class ShotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSettings.init(this)
        AppSettings.update { it.copy(onboardingDone = true, uiLanguage = "de", language = "de") }
        runCatching { de.protokollki.data.SaveOptions.init(this) }
        runCatching { de.protokollki.data.TemplateStore.init(filesDir) }
        // Platzhalter-Modelldateien, damit „installiert“ gilt
        val models = File(filesDir, "models").apply { mkdirs() }
        val set = ModelCatalog.byId(AppSettings.state.value.modelSetId) ?: ModelCatalog.recommended(this)
        (ModelCatalog.common + set.whisper + set.llm).forEach { f ->
            if (f.extract.isEmpty()) File(models, f.target).also { it.parentFile?.mkdirs() }.writeText("x")
            else f.extract.values.forEach { t -> File(models, t).also { it.parentFile?.mkdirs() }.writeText("x") }
        }
        MeetingRepository.init(this)
        runCatching { de.protokollki.reminder.Comfort.init(this) }
        runCatching { de.protokollki.assistent.AssistantReminders.init(this) }
        ModelManager.init(this)
        runCatching { de.protokollki.transfer.HouseServer.init(this) }
        runCatching { de.protokollki.transfer.HouseConnect.init(this) }
        runCatching { de.protokollki.engine.VoiceProfiles.init(this) }
        runCatching { de.protokollki.team.TeamRepository.init(this) }
    }
}
