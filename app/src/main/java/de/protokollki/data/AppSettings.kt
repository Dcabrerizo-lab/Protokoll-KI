package de.protokollki.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live-Sprecher standardmäßig an? Nur wenn die Messung (scripts/bench/live_speaker_bench.py) zuverlässig ist,
 * sonst als „experimentell“ in den Einstellungen.
 */
const val LIVE_SPEAKERS_DEFAULT = false

data class SettingsState(
    val defaultMode: ProtocolMode = ProtocolMode.ERGEBNIS,
    val autoProcess: Boolean = true,        // nach Aufnahme automatisch verarbeiten
    val language: String = "de",            // Standard-Besprechungssprache: Sprachcode (engine/Language.kt) oder "auto"
    val uiLanguage: String = "de",          // Sprache der Oberfläche ("de", "en", "tr", "ar", "ru", "uk", "pl")
    val protocolOriginal: Boolean = false,  // fremdsprachige Besprechungen: Protokoll in der Originalsprache statt Deutsch
    val guestSummary: Boolean = true,       // mehrsprachige Besprechungen: Kurzfassung für Gäste in ihrer Sprache
    val modelSetId: String? = null,          // null = automatisch nach Gerät
    val onboardingDone: Boolean = false,
    val phoneConsentShown: Boolean = false,     // Hinweis zur Einwilligung (§ 201 StGB) beim ersten Telefonat gezeigt
    // Datenschutz
    val appLock: Boolean = false,            // Sperre per Fingerabdruck/Geräte-PIN
    val blockScreenshots: Boolean = false,   // FLAG_SECURE: keine Screenshots, verdeckt in "Zuletzt"
    val audioRetentionDays: Int = 0,         // 0 = Audio behalten, sonst nach X Tagen löschen
    val meetingRetentionDays: Int = 0,       // 0 = Besprechungen behalten, sonst ganz löschen (PC: meeting_retention_days)
    val askConsent: Boolean = false,         // Einwilligung vor jeder Aufnahme abfragen
    val customTerms: List<String> = emptyList(), // eigene Begriffe, die immer geschwärzt werden
    val trackTasks: Boolean = true,          // offene Aufgaben in Folgebesprechungen abgleichen
    val detectTasks: Boolean = true,         // Aufgaben erkennen (aus = kein Aufgabenteil, Protokoll schneller fertig)
    val defaultTemplate: ProtocolTemplate = ProtocolTemplate.ALLGEMEIN,
    val vocabulary: List<String> = emptyList(), // eigene Fachbegriffe/Namen für bessere Erkennung
    val organization: String = "",           // Name der Einrichtung (Kopfzeile formaler Protokolle)
    val branche: Branche = Branche.ALLGEMEIN, // Arbeitsfeld: Fachwortschatz und vorgeschlagene Vorlage
    val subareas: Set<Unterbereich> = emptySet(), // angekreuzte Unterbereiche der Branche
    val liveTranscript: Boolean = true,      // Live-Mitschrift während der Aufnahme (wo das Gerät es kann)
    val liveSpeakers: Boolean = LIVE_SPEAKERS_DEFAULT, // Sprecher schon in der Live-Mitschrift anzeigen
    val defaultCustomTemplateId: String? = null, // eigene Standardvorlage (statt [defaultTemplate])
    val autoTemplate: Boolean = true,        // Vorlage nach der Texterkennung automatisch wählen
    val fachGenauer: Boolean = true,         // Fachbegriffe akustisch nachprüfen (nur mit Zusatzpaket, Branche, Deutsch)
) {
    /** Standardvorlage für neue Besprechungen (eigene, falls gewählt). */
    val defaultChoice: TemplateChoice get() = TemplateChoice(defaultTemplate, defaultCustomTemplateId)

    /** Standardvorlage setzen (eingebaut oder eigen). */
    fun withDefault(c: TemplateChoice): SettingsState =
        copy(defaultTemplate = if (c.customId != null) ProtocolTemplate.ALLGEMEIN else c.builtin, defaultCustomTemplateId = c.customId)

    /**
     * Branche wechseln: Unterbereiche anderer Branchen fallen weg, die Standardvorlage folgt der Branche,
     * solange sie nicht selbst geändert wurde ([Branche.nextTemplate]).
     */
    fun withBranche(b: Branche, subs: Set<Unterbereich> = subareas): SettingsState = copy(
        branche = b,
        subareas = subs.filter { it.branche == b }.toSet(),
        // eigene Standardvorlage bleibt bei einem Branchenwechsel erhalten
        defaultTemplate = if (defaultCustomTemplateId != null) defaultTemplate
        else Branche.nextTemplate(defaultTemplate, branche, b),
    )
}

object AppSettings {
    /** Oberflächensprache aus der Einstellung (nur Sprachen mit eigener Übersetzung, sonst Deutsch). */
    fun uiLang(code: String): de.protokollki.engine.Lang =
        de.protokollki.engine.Lang.of(code).takeIf { it.ui } ?: de.protokollki.engine.Lang.DE

    private lateinit var prefs: SharedPreferences
    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        _state.value = SettingsState(
            defaultMode = runCatching {
                ProtocolMode.valueOf(prefs.getString("defaultMode", null) ?: "ERGEBNIS")
            }.getOrDefault(ProtocolMode.ERGEBNIS),
            autoProcess = prefs.getBoolean("autoProcess", true),
            language = prefs.getString("language", "de") ?: "de",
            uiLanguage = prefs.getString("uiLanguage", "de") ?: "de",
            protocolOriginal = prefs.getBoolean("protocolOriginal", false),
            guestSummary = prefs.getBoolean("guestSummary", true),
            modelSetId = prefs.getString("modelSetId", null),
            onboardingDone = prefs.getBoolean("onboardingDone", false),
            phoneConsentShown = prefs.getBoolean("phoneConsentShown", false),
            appLock = prefs.getBoolean("appLock", false),
            blockScreenshots = prefs.getBoolean("blockScreenshots", false),
            audioRetentionDays = prefs.getInt("audioRetentionDays", 0),
            meetingRetentionDays = prefs.getInt("meetingRetentionDays", 0),
            askConsent = prefs.getBoolean("askConsent", false),
            customTerms = (prefs.getString("customTerms", "") ?: "").split("\n")
                .map { it.trim() }.filter { it.isNotEmpty() },
            trackTasks = prefs.getBoolean("trackTasks", true),
            detectTasks = prefs.getBoolean("detectTasks", true),
            defaultTemplate = ProtocolTemplate.of(prefs.getString("defaultTemplate", null)),
            vocabulary = (prefs.getString("vocabulary", "") ?: "").split("\n")
                .map { it.trim() }.filter { it.isNotEmpty() },
            organization = prefs.getString("organization", "") ?: "",
            branche = Branche.of(prefs.getString("branche", null)),
            subareas = (prefs.getString("subareas", "") ?: "").split("\n")
                .mapNotNull { Unterbereich.of(it.trim()) }.toSet(),
            liveTranscript = prefs.getBoolean("liveTranscript", true),
            liveSpeakers = prefs.getBoolean("liveSpeakers", LIVE_SPEAKERS_DEFAULT),
            defaultCustomTemplateId = prefs.getString("defaultCustomTemplateId", null)?.ifBlank { null },
            autoTemplate = prefs.getBoolean("autoTemplate", true),
            fachGenauer = prefs.getBoolean("fachGenauer", true),
        )
        de.protokollki.i18n.Tr.ui = uiLang(_state.value.uiLanguage)
    }

    fun update(change: (SettingsState) -> SettingsState) {
        val s = change(_state.value)
        _state.value = s
        de.protokollki.i18n.Tr.ui = uiLang(s.uiLanguage)
        prefs.edit()
            .putString("defaultMode", s.defaultMode.name)
            .putBoolean("autoProcess", s.autoProcess)
            .putString("language", s.language)
            .putString("uiLanguage", s.uiLanguage)
            .putBoolean("protocolOriginal", s.protocolOriginal)
            .putBoolean("guestSummary", s.guestSummary)
            .putString("modelSetId", s.modelSetId)
            .putBoolean("onboardingDone", s.onboardingDone)
            .putBoolean("phoneConsentShown", s.phoneConsentShown)
            .putBoolean("appLock", s.appLock)
            .putBoolean("blockScreenshots", s.blockScreenshots)
            .putInt("audioRetentionDays", s.audioRetentionDays)
            .putInt("meetingRetentionDays", s.meetingRetentionDays)
            .putBoolean("askConsent", s.askConsent)
            .putString("customTerms", s.customTerms.joinToString("\n"))
            .putBoolean("trackTasks", s.trackTasks)
            .putBoolean("detectTasks", s.detectTasks)
            .putString("defaultTemplate", s.defaultTemplate.name)
            .putString("vocabulary", s.vocabulary.joinToString("\n"))
            .putString("organization", s.organization)
            .putString("branche", s.branche.name)
            .putString("subareas", s.subareas.joinToString("\n") { it.name })
            .putBoolean("liveTranscript", s.liveTranscript)
            .putBoolean("liveSpeakers", s.liveSpeakers)
            .putString("defaultCustomTemplateId", s.defaultCustomTemplateId)
            .putBoolean("autoTemplate", s.autoTemplate)
            .putBoolean("fachGenauer", s.fachGenauer)
            .apply()
    }
}
