package de.protokollki.privacy

import de.protokollki.data.ApprovalStatus
import de.protokollki.data.Meeting
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * „Beim Speichern schwärzen“ (reine Logik, wie pc/pkpc/saveredact.py).
 *
 * Nach der Verarbeitung werden Transkript, Protokoll, Aufgaben und Fassungen nur noch geschwärzt gespeichert:
 * Namen der Teilnehmenden und erkannte sensible Begriffe (wie beim geschwärzten Export,
 * [Redactor.suggestedTerms]) plus die Liste „Immer schwärzen“. Ein Original wird nicht aufbewahrt; auf Wunsch
 * wird auch die Aufnahme gelöscht (service/AfterProcessing.kt). Freigegebene Protokolle bleiben unangetastet
 * (ihre Prüfsumme gälte sonst nicht mehr).
 */
object SaveRedaction {
    private val PLACEHOLDER = Regex("^Person [A-Z]{1,3}$")

    /** „Person A“ usw. (schon geschwärzt) nicht noch einmal schwärzen. */
    fun isPlaceholder(term: String): Boolean = PLACEHOLDER.matches(term.replace(Regex("\\s+"), " ").trim())

    /** Zu schwärzende Begriffe: Vorschlag des geschwärzten Exports plus vorab eingegebene Teilnehmende. */
    fun termsFor(m: Meeting): List<String> =
        (Redactor.suggestedTerms(m).map { it.first } + m.participants).filter { it.isNotBlank() && !isPlaceholder(it) }

    /** Geschwärzte Kopie zum Speichern; [always] = „Immer schwärzen“. Freigegebene bleiben, wie sie sind. */
    fun apply(m: Meeting, always: List<String>, table: PseudonymTable): Meeting {
        if (m.approval.status == ApprovalStatus.FREIGEGEBEN) return m
        val extra = always.filter { it.isNotBlank() && !isPlaceholder(it) }
        val out = Redactor.redact(m, RedactionChoice(terms = termsFor(m), extra = extra), table.session())
        // alte Stände im Verlauf enthielten die Namen im Klartext
        return out.copy(redacted = true, history = out.history.map { it.copy(snapshot = "") }, evidence = null)
    }
}

/**
 * Lokale Zuordnungstabelle Name → Buchstabe („Person A“ bleibt über Sitzungen „Person A“, damit Aufgaben und
 * Beschlüsse über Sitzungen zusammenpassen). Gespeichert sind nur gesalzene SHA-256-Prüfsummen der Namen, keine
 * Namen. Gleiches Format wie pc/pkpc/saveredact.py (Datei „pseudonyme.json“).
 */
class PseudonymTable(salt: String = "", entries: Map<String, Int> = emptyMap(), next: Int = 0) {
    val salt: String = salt.ifEmpty { randomSalt() }
    private val entries = LinkedHashMap(entries)
    var next: Int = next
        private set

    private fun h(key: String): String =
        MessageDigest.getInstance("SHA-256").digest("$salt\n$key".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }.substring(0, 16)

    private fun keys(name: String): List<String> {
        val n = normalize(name)
        val words = n.split(' ')
        return listOf(n) + if (words.size > 1) listOf(words.last()) else emptyList()
    }

    /** Platzhalter einer schon bekannten Person (z. B. für die Suche nach „Becker“), sonst null. */
    fun lookup(name: String): String? =
        keys(name).firstNotNullOfOrNull { entries[h(it)] }?.let { "Person " + RedactionPlan.letters(it) }

    /** Platzhalter-Vergabe für eine Besprechung (zwei Personen derselben Besprechung nie mit demselben Buchstaben). */
    fun session(): (String) -> String {
        val used = HashSet<Int>()
        return { name ->
            val ks = keys(name)
            var idx = ks.firstNotNullOfOrNull { entries[h(it)] }
            if (idx == null || idx in used) idx = next++
            entries[h(ks[0])] = idx
            ks.drop(1).forEach { k -> entries.putIfAbsent(h(k), idx) }
            used += idx
            "Person " + RedactionPlan.letters(idx)
        }
    }

    fun toJson(): JSONObject = JSONObject().put("salt", salt).put("next", next)
        .put("entries", JSONObject().also { o -> entries.forEach { (k, v) -> o.put(k, v) } })

    companion object {
        const val FILE_NAME = "pseudonyme.json"

        fun fromJson(o: JSONObject?): PseudonymTable {
            if (o == null) return PseudonymTable()
            val e = o.optJSONObject("entries")
            val map = LinkedHashMap<String, Int>()
            e?.keys()?.forEach { k -> e.opt(k).let { v -> if (v is Int) map[k] = v } }
            val next = (listOf(o.optInt("next", 0)) + map.values.map { it + 1 }).max()
            return PseudonymTable(o.optString("salt"), map, next)
        }

        private fun randomSalt(): String {
            val b = ByteArray(16)
            SecureRandom().nextBytes(b)
            return b.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }
    }
}
