package de.protokollki.i18n

/**
 * Texte der Runde „Robustheit“ (20.12.2026): Warnung bei belegtem Mikrofon, Hinweis zur Akku-Einschränkung.
 * Eigener Teil der Übersetzungstabellen (leichtere Zusammenführung paralleler Arbeiten).
 */
internal object RobustTexts {
    private const val MIC = "Das Mikrofon wird gerade von einem Anruf oder einer anderen App benutzt. So lange nimmt Android nur Stille auf. Die Aufnahme läuft danach von selbst weiter."
    private const val AKKU = "Damit Android die Verarbeitung nicht abbricht: in den App-Einstellungen unter „Akku“ „Nicht eingeschränkt“ wählen."

    fun en(): Map<String, String> = mapOf(
        MIC to "The microphone is being used by a call or another app. Until then Android only records silence. Recording continues on its own afterwards.",
        AKKU to "So that Android does not stop the processing: in the app settings under “Battery”, choose “Unrestricted”.",
    )

    fun tr(): Map<String, String> = mapOf(
        MIC to "Mikrofon şu anda bir arama veya başka bir uygulama tarafından kullanılıyor. Bu süre boyunca Android yalnızca sessizlik kaydeder. Kayıt ardından kendiliğinden devam eder.",
        AKKU to "Android'in işlemeyi durdurmaması için: uygulama ayarlarında „Pil“ altında „Kısıtlanmamış“ seçeneğini seçin.",
    )

    fun ar(): Map<String, String> = mapOf(
        MIC to "الميكروفون مستخدم الآن من قبل مكالمة أو تطبيق آخر. خلال ذلك يسجّل أندرويد صمتًا فقط. يستمر التسجيل بعد ذلك تلقائيًا.",
        AKKU to "حتى لا يوقف أندرويد المعالجة: اختر «غير مقيّد» في إعدادات التطبيق ضمن «البطارية».",
    )

    fun pl(): Map<String, String> = mapOf(
        MIC to "Mikrofon jest teraz używany przez połączenie lub inną aplikację. Do tego czasu Android nagrywa tylko ciszę. Potem nagrywanie samo będzie kontynuowane.",
        AKKU to "Aby Android nie przerwał przetwarzania: w ustawieniach aplikacji w sekcji „Bateria” wybierz „Bez ograniczeń”.",
    )

    fun ru(): Map<String, String> = mapOf(
        MIC to "Микрофон сейчас занят звонком или другим приложением. Пока это так, Android записывает только тишину. Затем запись продолжится сама.",
        AKKU to "Чтобы Android не прерывал обработку: в настройках приложения в разделе «Батарея» выберите «Без ограничений».",
    )

    fun uk(): Map<String, String> = mapOf(
        MIC to "Мікрофон зараз використовує дзвінок або інший застосунок. Доки так, Android записує лише тишу. Потім запис продовжиться сам.",
        AKKU to "Щоб Android не перервав обробку: у налаштуваннях застосунку в розділі «Акумулятор» виберіть «Без обмежень».",
    )
}
