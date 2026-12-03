package de.protokollki.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Freigabe: Prüfsumme (gemeinsame Fälle mit der PC-Version), Statuswechsel, Sperre und Datenformat. */
class FreigabeTest {

    private val base = FreigabeFixture.meeting()
    private val roles = Freigabe.roles(listOf("Vorsitz", "Protokollführung"))
    private val img = "iVBORw0KGgo="   // Inhalt egal (nur Kennzeichen „unterschrieben“)

    private fun sig(role: String, name: String = "N. N.") = SignatureEntry(role, name, 1000L, img, "Berlin")

    // ------------------------------------------------------------ Prüfsumme

    @Test
    fun hashIsSharedContentHash_ignoringDoneFlags() {
        val h = Freigabe.contentHash(base)
        assertEquals(ContentHash.of(base), h)
        assertEquals(h, Freigabe.contentHash(base.copy(tasks = base.tasks.map { it.copy(done = !it.done) })))
        assertNotEquals(h, Freigabe.contentHash(base.copy(summary = base.summary.copy(decisions = listOf("Abgelehnt")))))
        assertNotEquals(h, Freigabe.contentHash(base.copy(segments = base.segments.map { it.copy(text = "anders") })))
        assertEquals(64, h.length)
        assertEquals(h.take(4) + " " + h.substring(4, 8), Freigabe.shortHash(h).take(9))
    }

    @Test
    fun compareTextHasOneLinePerItem() {
        val lines = History.lines(base)
        assertEquals("Titel: Sitzung des Vorstands", lines[0])
        assertTrue(lines.contains("Beschluss: Haushalt 2027 beschlossen (5 Ja, 0 Nein)"))
        assertTrue(lines.contains("Aufgabe: Haushalt veröffentlichen | Ben Kurz | 31.01.2027"))
    }

    @Test
    fun rolesFallBackToMinuteTaker() {
        assertEquals(listOf("Protokollführung"), Freigabe.roles(emptyList()))
        assertEquals(listOf("Vorsitz", "Protokollführung"), Freigabe.roles(listOf(" Vorsitz", "Protokollführung", "", "Vorsitz")))
    }

    // ------------------------------------------------------------ Statuswechsel

    @Test
    fun draftToReviewToApproved() {
        assertEquals(ApprovalStatus.ENTWURF, base.approval.status)
        assertFalse(Freigabe.canApprove(base, roles))
        val r = Freigabe.submit(base, "Anna", 10L)
        assertEquals(ApprovalStatus.ZUR_FREIGABE, r.approval.status)
        assertEquals(Freigabe.contentHash(base), r.approval.contentHash)
        assertEquals("zur_freigabe", r.history.last().action)
        assertTrue("erster Eintrag hält den Inhalt fest", r.history.last().snapshot.isNotEmpty())

        val s1 = Freigabe.sign(r, sig("Vorsitz", "Anna Schmidt"), "Anna", 20L)
        assertEquals(listOf("Protokollführung"), Freigabe.missing(s1, roles))
        assertFalse(Freigabe.canApprove(s1, roles))
        assertSame("ohne Unterschrift keine Freigabe", s1, Freigabe.approve(s1, roles, "Anna", 25L))
        val s2 = Freigabe.sign(s1, sig("Protokollführung", "Ben Kurz"), "Ben", 30L)
        assertTrue(Freigabe.canApprove(s2, roles))
        assertEquals("unterschrieben", s2.history.last().action)
        assertEquals("Protokollführung: Ben Kurz", s2.history.last().note)

        val a = Freigabe.approve(s2, roles, "Anna", 40L)
        assertTrue(a.isLocked)
        assertEquals(ApprovalStatus.FREIGEGEBEN, a.approval.status)
        assertEquals("Anna", a.approval.by)
        assertEquals(40L, a.approval.at)
        assertEquals("Bild nur in signatures (PC zeigt signature zusätzlich)", "", a.approval.signature)
        assertEquals(2, a.approval.signatures.size)
        assertEquals("freigegeben", a.history.last().action)
        assertTrue(Freigabe.verify(a)!!)
        assertNull(Freigabe.verify(base))
    }

    @Test
    fun signingADraftSubmitsIt_andResigningReplaces() {
        val s = Freigabe.sign(base, sig("Vorsitz", "A"), "A", 5L)
        assertEquals(ApprovalStatus.ZUR_FREIGABE, s.approval.status)
        assertEquals(listOf("zur_freigabe", "unterschrieben"), s.history.map { it.action })
        val again = Freigabe.sign(s, sig("Vorsitz", "B"), "B", 6L)
        assertEquals(1, again.approval.signatures.size)
        assertEquals("B", again.approval.signatures[0].name)
        assertEquals(0, Freigabe.removeSignature(again, "Vorsitz").approval.signatures.size)
        assertSame("leeres Bild zählt nicht", s, Freigabe.sign(s, sig("Vorsitz").copy(image = ""), "A", 7L))
    }

    @Test
    fun noApprovalWithoutContent() {
        val empty = Meeting("e", "Leer", 0L, audioFile = "", status = MeetingStatus.DONE)
        assertFalse(Freigabe.canSubmit(empty))
        assertSame(empty, Freigabe.submit(empty, "A", 1L))
    }

    private fun approved(): Meeting {
        var m = Freigabe.sign(base, sig("Vorsitz"), "A", 1L)
        m = Freigabe.sign(m, sig("Protokollführung"), "A", 2L)
        return Freigabe.approve(m, roles, "A", 3L)
    }

    @Test
    fun lockKeepsContent_butAllowsDoneFlags() {
        val a = approved()
        val edited = a.copy(
            title = "Geändert",
            summary = a.summary.copy(overview = "Anders"),
            tasks = a.tasks.map { it.copy(text = "Anders", done = true) },
        )
        val g = Freigabe.guard(a, edited)
        assertEquals(a.title, g.title)
        assertEquals(a.summary, g.summary)
        assertEquals(a.tasks.map { it.text }, g.tasks.map { it.text })
        assertTrue("Erledigt-Häkchen bleiben", g.tasks.all { it.done })
        assertEquals(Freigabe.contentHash(a), Freigabe.contentHash(g))
        // nicht gesperrt: keine Wirkung
        assertSame(edited, Freigabe.guard(base, edited))
    }

    @Test
    fun revokeIsLoggedAndUnlocks() {
        val a = approved()
        val r = Freigabe.revoke(a, "Chefin", 50L, "  Tippfehler im Beschluss ")
        assertFalse(r.isLocked)
        assertEquals(ApprovalStatus.ENTWURF, r.approval.status)
        assertTrue(r.approval.signatures.isEmpty())
        val e = r.history.last()
        assertEquals("freigabe_zurueckgenommen", e.action)
        assertEquals("Chefin", e.by)
        assertEquals("Tippfehler im Beschluss", e.note)
        assertEquals(50L, e.at)
        // nach der Rücknahme wieder bearbeitbar
        val edited = r.copy(title = "Neu")
        assertSame(edited, Freigabe.guard(r, edited))
        assertSame("nur Freigegebenes kann zurückgenommen werden", base, Freigabe.revoke(base, "x", 1L, ""))
    }

    @Test
    fun contentChangeDuringReviewDropsSignatures() {
        val s = Freigabe.sign(base, sig("Vorsitz"), "A", 1L)
        val changed = s.copy(summary = s.summary.copy(overview = "Neu"))
        val r = Freigabe.resetOnChange(s, changed, "A", 2L)
        assertEquals(ApprovalStatus.ENTWURF, r.approval.status)
        assertTrue(r.approval.signatures.isEmpty())
        assertEquals("zurueck_entwurf", r.history.last().action)
        assertEquals(Freigabe.CHANGED_NOTE, r.history.last().note)
        // nur Häkchen geändert: bleibt zur Freigabe
        val ticked = s.copy(tasks = s.tasks.map { it.copy(done = true) })
        assertSame(ticked, Freigabe.resetOnChange(s, ticked, "A", 3L))
    }

    // ------------------------------------------------------------ Datenformat

    @Test
    fun jsonRoundTrip_andOnlyWrittenWhenSet() {
        val plain = base.toJson()
        assertFalse(plain.has("approval"))
        assertFalse(plain.has("history"))
        val a = approved()
        val o = a.toJson()
        assertTrue(o.has("approval"))
        assertEquals("freigegeben", o.getJSONObject("approval").getString("status"))
        val first = o.getJSONObject("approval").getJSONArray("signatures").getJSONObject(0)
        assertEquals("Format wie docs/freigabe.md", img, first.getString("signature"))
        assertEquals("N. N.", first.getString("by"))
        assertEquals("Vorsitz", first.getString("role"))
        assertEquals("Berlin", first.getString("place"))
        assertEquals(2, o.getJSONObject("approval").getJSONArray("signatures").length())
        val back = meetingFromJson(JSONObject(o.toString()))
        assertEquals(a.approval, back.approval)
        assertEquals(a.history, back.history)
        assertEquals(a, back)
        // ältere Dateien und unbekannte Werte
        assertEquals(Approval(), meetingFromJson(JSONObject(plain.toString())).approval)
        assertEquals(ApprovalStatus.ENTWURF, approvalFromJson(JSONObject().put("status", "irgendwas")).status)
        // Unterschrift vom PC (ohne Rolle)
        val pc = approvalFromJson(JSONObject("{\"status\":\"freigegeben\",\"signatures\":[{\"by\":\"Ben\",\"at\":5,\"signature\":\"x\"}]}"))
        assertEquals(SignatureEntry("Unterschrift", "Ben", 5L, "x"), pc.signatures.single())
    }
}
