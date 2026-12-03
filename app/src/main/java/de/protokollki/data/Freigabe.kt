package de.protokollki.data

import java.security.MessageDigest

/**
 * Freigabe eines Protokolls: Entwurf → zur Freigabe → freigegeben. Reine Funktionen auf [Meeting]
 * (ohne android.*, per JVM-Unit-Test geprüft). Jeder Statuswechsel erzeugt einen Eintrag im Verlauf.
 *
 * - Unterschreiben (je Rolle der Vorlage) legt ein Protokoll im Entwurf automatisch zur Freigabe vor.
 * - Ändert sich der Inhalt, während es zur Freigabe liegt, gilt es wieder als Entwurf; die Unterschriften
 *   verfallen ([resetOnChange]).
 * - Freigegeben ist der Inhalt gesperrt: [guard] verwirft jede Inhaltsänderung, bis die Freigabe
 *   ausdrücklich zurückgenommen wird ([revoke], mit Begründung im Verlauf).
 * - [contentHash] (SHA-256 über [canonicalText]) steht in den Daten, im Verlauf und im Fuß von PDF/Word.
 */
object Freigabe {

    /** Rollen für die Unterschrift: die der Vorlage, ohne Unterschriftsfeld die Protokollführung. */
    fun roles(templateSignatures: List<String>): List<String> =
        templateSignatures.map { it.trim() }.filter { it.isNotEmpty() }.distinct().ifEmpty { listOf("Protokollführung") }

    // ------------------------------------------------------------------ Prüfsumme

    private val WS = Regex("\\s+")
    private fun clean(s: String) = s.replace(WS, " ").trim()

    /**
     * Inhalt, über den die Prüfsumme gebildet wird: eine Zeile je Angabe, Leerraum vereinheitlicht.
     * Erledigt-Häkchen zählen nicht (Aufgaben werden auch nach der Freigabe abgehakt). Das Transkript zählt
     * nur im Wortprotokoll. Gleiche Regel wie die PC-Version; Prüffälle in
     * app/src/test/resources/freigabe_faelle.json.
     */
    fun canonicalText(m: Meeting): String {
        val sb = StringBuilder()
        fun line(label: String, value: String) { sb.append(label).append(": ").append(clean(value)).append('\n') }
        line("Titel", m.title)
        line("Art", m.mode.name)
        if (m.location.isNotBlank()) line("Ort", m.location)
        if (m.chair.isNotBlank()) line("Leitung", m.chair)
        if (m.minuteTaker.isNotBlank()) line("Protokollführung", m.minuteTaker)
        m.agenda.filter { it.isNotBlank() }.forEach { line("TOP", it) }
        val s = m.summary
        if (s.overview.isNotBlank()) line("Überblick", s.overview)
        s.topics.forEach { t ->
            line("Thema", t.title)
            t.points.filter { it.isNotBlank() }.forEach { line("-", it) }
        }
        s.decisions.filter { it.isNotBlank() }.forEach { line("Beschluss", it) }
        s.openPoints.filter { it.isNotBlank() }.forEach { line("Offen", it) }
        m.tasks.forEach { t -> line("Aufgabe", "${clean(t.text)} | ${clean(t.owner)} | ${clean(t.due)}") }
        if (m.mode == ProtocolMode.WORT) {
            m.segments.filter { it.text.isNotBlank() }.forEach { line("Wortlaut", "${m.speakerName(it.speakerId)}: ${it.text}") }
        }
        return sb.toString()
    }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun contentHash(m: Meeting): String = sha256(canonicalText(m))

    /** Kurzform für Anzeige und Fußzeile: erste 16 Zeichen in Vierergruppen. */
    fun shortHash(h: String): String = h.take(16).chunked(4).joinToString(" ")

    /** Freigegeben und der Inhalt entspricht noch der Prüfsumme der Freigabe? (null = nicht freigegeben) */
    fun verify(m: Meeting): Boolean? = if (!m.isLocked) null else contentHash(m) == m.approval.contentHash

    // ------------------------------------------------------------------ Statuswechsel

    /** Hat das Protokoll Inhalt, den man freigeben kann? */
    fun hasContent(m: Meeting): Boolean = !m.summary.isEmpty || m.tasks.isNotEmpty() || m.segments.isNotEmpty()

    fun canSubmit(m: Meeting): Boolean = m.approval.status == ApprovalStatus.ENTWURF && hasContent(m) && !m.isBusy

    private fun entry(m: Meeting, by: String, now: Long, action: String, note: String = "") =
        HistoryEntry(now, by, action, contentHash(m), note)

    /** Eintrag anhängen; ist dieser Inhalt noch nirgends im Verlauf festgehalten, mit Schnappschuss. */
    private fun withEntry(m: Meeting, e: HistoryEntry): Meeting {
        val snap = e.snapshot.isEmpty() && Freigabe.hasContent(m) &&
            m.history.none { it.contentHash == e.contentHash && it.snapshot.isNotEmpty() }
        val entry = if (snap) e.copy(snapshot = History.snapshot(m)) else e
        return m.copy(history = History.prune(m.history + entry))
    }

    /** Entwurf zur Freigabe vorlegen. */
    fun submit(m: Meeting, by: String, now: Long): Meeting {
        if (!canSubmit(m)) return m
        val h = contentHash(m)
        val n = m.copy(approval = m.approval.copy(status = ApprovalStatus.ZUR_FREIGABE, by = by, at = now, contentHash = h))
        return withEntry(n, entry(n, by, now, "zur_freigabe"))
    }

    /** Zur Freigabe vorgelegt → zurück in den Entwurf (Unterschriften verfallen). */
    fun backToDraft(m: Meeting, by: String, now: Long, note: String = ""): Meeting {
        if (m.approval.status != ApprovalStatus.ZUR_FREIGABE) return m
        val n = m.copy(approval = Approval(status = ApprovalStatus.ENTWURF, by = by, at = now))
        return withEntry(n, entry(n, by, now, "zurueck_entwurf", note))
    }

    /**
     * Unterschrift für [sig].role setzen (ersetzt eine frühere derselben Rolle). Im Entwurf wird das
     * Protokoll dabei zur Freigabe vorgelegt; freigegeben ist nichts mehr zu unterschreiben.
     */
    fun sign(m: Meeting, sig: SignatureEntry, by: String, now: Long): Meeting {
        if (m.isLocked || sig.role.isBlank() || sig.image.isEmpty()) return m
        var n = if (m.approval.status == ApprovalStatus.ENTWURF) submit(m, by, now) else m
        if (n.approval.status != ApprovalStatus.ZUR_FREIGABE) return m
        val s = sig.copy(name = sig.name.trim(), place = sig.place.trim(), at = if (sig.at > 0L) sig.at else now)
        val sigs = n.approval.signatures.filterNot { it.role == s.role } + s
        n = n.copy(approval = n.approval.copy(signatures = sigs, signature = sigs.first().image))
        val who = if (s.name.isNotEmpty()) "${s.role}: ${s.name}" else s.role
        return withEntry(n, entry(n, by, now, "unterschrieben", who))
    }

    /** Unterschrift einer Rolle entfernen (nur vor der Freigabe). */
    fun removeSignature(m: Meeting, role: String): Meeting {
        if (m.isLocked) return m
        val sigs = m.approval.signatures.filterNot { it.role == role }
        if (sigs.size == m.approval.signatures.size) return m
        return m.copy(approval = m.approval.copy(signatures = sigs, signature = sigs.firstOrNull()?.image ?: ""))
    }

    /** Rollen ohne Unterschrift. */
    fun missing(m: Meeting, roles: List<String>): List<String> = roles.filter { m.approval.signatureFor(it) == null }

    fun canApprove(m: Meeting, roles: List<String>): Boolean =
        m.approval.status == ApprovalStatus.ZUR_FREIGABE && missing(m, roles).isEmpty() && !m.isBusy &&
            contentHash(m) == m.approval.contentHash

    /** Freigeben: alle Rollen haben unterschrieben. Danach ist der Inhalt gesperrt. */
    fun approve(m: Meeting, roles: List<String>, by: String, now: Long): Meeting {
        if (!canApprove(m, roles)) return m
        val h = contentHash(m)
        val n = m.copy(approval = m.approval.copy(status = ApprovalStatus.FREIGEGEBEN, by = by, at = now, contentHash = h,
            signature = m.approval.signatures.firstOrNull()?.image ?: ""))
        return withEntry(n, entry(n, by, now, "freigegeben"))
    }

    /** Freigabe ausdrücklich zurücknehmen (Begründung in den Verlauf); danach wieder Entwurf. */
    fun revoke(m: Meeting, by: String, now: Long, reason: String): Meeting {
        if (!m.isLocked) return m
        val n = m.copy(approval = Approval(status = ApprovalStatus.ENTWURF, by = by, at = now))
        return withEntry(n, entry(n, by, now, "freigabe_zurueckgenommen", reason.trim()))
    }

    // ------------------------------------------------------------------ Schutz beim Speichern

    /**
     * Beim Speichern ([MeetingRepository.save]), vor dem Verlauf: Freigegeben bleibt der Inhalt des bisherigen
     * Stands ([old]) erhalten; Erledigt-Häkchen und alles andere dürfen sich ändern.
     */
    fun guard(old: Meeting?, new: Meeting): Meeting {
        if (old == null || !old.isLocked || !new.isLocked) return new
        if (contentHash(new) == contentHash(old)) return new
        val doneById = new.tasks.associateBy { it.id }
        return new.copy(
            title = old.title, mode = old.mode, location = old.location, chair = old.chair,
            minuteTaker = old.minuteTaker, agenda = old.agenda, summary = old.summary,
            tasks = old.tasks.map { t -> doneById[t.id]?.let { t.copy(done = it.done, doneNote = it.doneNote) } ?: t },
            segments = old.segments, speakers = old.speakers,
        )
    }

    /**
     * Beim Speichern, nach dem Verlauf: Liegt das Protokoll zur Freigabe und der Inhalt hat sich geändert,
     * gilt es wieder als Entwurf, die Unterschriften verfallen.
     */
    fun resetOnChange(old: Meeting?, new: Meeting, by: String, now: Long): Meeting {
        if (old == null || old.approval.status != ApprovalStatus.ZUR_FREIGABE) return new
        if (new.approval.status != ApprovalStatus.ZUR_FREIGABE || contentHash(new) == new.approval.contentHash) return new
        return backToDraft(new, by, now, CHANGED_NOTE)
    }

    const val CHANGED_NOTE = "Inhalt geändert – Unterschriften verworfen"
}
