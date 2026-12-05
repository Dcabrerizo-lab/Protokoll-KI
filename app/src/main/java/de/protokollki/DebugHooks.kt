package de.protokollki

/** Nur für automatisierte Tests in Debug-Builds (gesetzt über den DEBUG_IMPORT-Intent). */
object DebugHooks {
    /** Tagesordnung, die der nächsten importierten Besprechung vor der Verarbeitung zugewiesen wird. */
    @Volatile var pendingAgenda: List<String>? = null

    fun consumeAgenda(): List<String>? = pendingAgenda.also { pendingAgenda = null }

    /**
     * Testläufe importieren dieselben Szenario-Dateien immer wieder (z. B. „erneut verarbeiten“ nach einem
     * Abschuss): ohne Rückfrage zum doppelten Import. Mit `--ez check_duplicate true` prüft der Test die Rückfrage.
     */
    @Volatile var allowDuplicateImport = false

    fun consumeAllowDuplicate(): Boolean = allowDuplicateImport.also { allowDuplicateImport = false }
}
