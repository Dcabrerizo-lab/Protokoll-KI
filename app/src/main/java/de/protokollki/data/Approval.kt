package de.protokollki.data

import org.json.JSONArray
import org.json.JSONObject

/*
 * Freigabe, Unterschriften und Versionsverlauf eines Protokolls (Datenteil).
 * Logik: data/Freigabe.kt (Status, Sperre, Prüfsumme) und data/History.kt (Verlauf, Vergleich).
 *
 * JSON (abgestimmt mit der PC-Version, beide Felder nur geschrieben, wenn gesetzt):
 *   approval: {status: "entwurf"|"zur_freigabe"|"freigegeben", by, at, contentHash (ContentHash),
 *              signature (Base64-PNG der freigebenden Person; die App lässt es leer),
 *              signatures: [{by (Name), at, signature (Base64-PNG), role, place}]}
 * Siehe docs/freigabe.md.
 *   history:  [{at, by, action, contentHash, note, snapshot}]
 */

/** Statuswerte von [Approval.status]. Unbekannte Werte gelten als Entwurf. */
object ApprovalStatus {
    const val ENTWURF = "entwurf"
    const val ZUR_FREIGABE = "zur_freigabe"
    const val FREIGEGEBEN = "freigegeben"

    fun of(s: String?): String = when (s?.trim()?.lowercase()) {
        ZUR_FREIGABE, "zur freigabe", "review" -> ZUR_FREIGABE
        FREIGEGEBEN, "approved" -> FREIGEGEBEN
        else -> ENTWURF
    }
}

/** Eine Unterschrift auf dem Bildschirm: Rolle der Vorlage, Name, Zeitpunkt, Ort und Bild (Base64-PNG). */
data class SignatureEntry(
    val role: String,
    val name: String = "",
    val at: Long = 0L,
    val image: String = "",
    val place: String = "",
)

/**
 * Freigabestand. [contentHash]: SHA-256 des Inhalts ([Freigabe.contentHash]) beim Vorlegen bzw. bei der
 * Freigabe; [by]/[at]: wer zuletzt den Status geändert hat. [signature] = Bild der ersten Unterschrift
 * (PC-Version; die App legt alle Unterschriften in [signatures] ab).
 */
data class Approval(
    val status: String = ApprovalStatus.ENTWURF,
    val by: String = "",
    val at: Long = 0L,
    val contentHash: String = "",
    val signature: String = "",
    val signatures: List<SignatureEntry> = emptyList(),
) {
    val isDefault: Boolean get() = this == Approval()
    val approved: Boolean get() = status == ApprovalStatus.FREIGEGEBEN
    fun signatureFor(role: String): SignatureEntry? = signatures.firstOrNull { it.role == role }
}

/**
 * Ein Stand im Versionsverlauf. [action]: erstellt, neu_erstellt, bearbeitet, fassung, wiederhergestellt,
 * ausgangsstand, zur_freigabe, unterschrieben, freigegeben, freigabe_zurueckgenommen, zurueck_entwurf.
 * [snapshot]: Base64(gzip(JSON mit title, summary, tasks und im Wortprotokoll segments/speakers)) für
 * Vergleich und Wiederherstellen; leer, wenn aus Platzgründen entfernt oder ohne Inhaltsänderung.
 */
data class HistoryEntry(
    val at: Long,
    val by: String,
    val action: String,
    val contentHash: String,
    val note: String = "",
    val snapshot: String = "",
)

// ---------------------------------------------------------------- JSON

fun SignatureEntry.toJson(): JSONObject = JSONObject().put("by", name).put("at", at).put("signature", image)
    .put("role", role).also { if (place.isNotEmpty()) it.put("place", place) }

fun Approval.toJson(): JSONObject = JSONObject().apply {
    put("status", status); put("by", by); put("at", at); put("contentHash", contentHash)
    if (signature.isNotEmpty()) put("signature", signature)
    if (signatures.isNotEmpty()) put("signatures", JSONArray().also { a -> signatures.forEach { a.put(it.toJson()) } })
}

fun approvalFromJson(o: JSONObject?): Approval {
    if (o == null) return Approval()
    val sigs = o.optJSONArray("signatures") ?: JSONArray()
    return Approval(
        status = ApprovalStatus.of(o.optString("status")),
        by = o.optString("by"),
        at = o.optLong("at", 0L),
        contentHash = o.optString("contentHash"),
        signature = o.optString("signature"),
        signatures = (0 until sigs.length()).mapNotNull { i ->
            sigs.optJSONObject(i)?.let {
                // Unterschrift vom PC ohne Rolle: als Unterschrift der freigebenden Person
                SignatureEntry(it.optString("role").ifBlank { "Unterschrift" },
                    it.optString("by").ifEmpty { it.optString("name") }, it.optLong("at", 0L),
                    it.optString("signature").ifEmpty { it.optString("image") }, it.optString("place"))
            }
        },
    )
}

fun HistoryEntry.toJson(): JSONObject = JSONObject().put("at", at).put("by", by).put("action", action)
    .put("contentHash", contentHash).put("note", note).also { if (snapshot.isNotEmpty()) it.put("snapshot", snapshot) }

fun historyFromJson(a: JSONArray?): List<HistoryEntry> {
    if (a == null) return emptyList()
    return (0 until a.length()).mapNotNull { i ->
        a.optJSONObject(i)?.let {
            HistoryEntry(it.optLong("at", 0L), it.optString("by"), it.optString("action"),
                it.optString("contentHash"), it.optString("note"), it.optString("snapshot"))
        }
    }.filter { it.action.isNotBlank() }
}
