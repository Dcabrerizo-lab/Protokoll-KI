package de.protokollki.privacy

import de.protokollki.data.Approval
import de.protokollki.data.ApprovalStatus
import de.protokollki.data.Meeting
import de.protokollki.data.meetingFromJson
import de.protokollki.data.toJson
import org.junit.Assert.assertEquals
import de.protokollki.data.MeetingStatus
import de.protokollki.data.Segment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RetentionTest {
    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Test fun zeroOrNegativeDaysNeverExpire() {
        assertFalse(isExpired(now - 1000 * day, now, 0))
        assertFalse(isExpired(now - 1000 * day, now, -5))
    }

    @Test fun boundaryIsInclusive() {
        assertFalse(isExpired(now - 30 * day + 1, now, 30))
        assertTrue(isExpired(now - 30 * day, now, 30))
        assertTrue(isExpired(now - 31 * day, now, 30))
    }

    @Test fun oneDay() {
        assertFalse(isExpired(now - day + 60_000, now, 1))
        assertTrue(isExpired(now - day, now, 1))
    }

    @Test fun futureOrMissingTimestampsNeverExpire() {
        assertFalse(isExpired(now + day, now, 1))
        assertFalse(isExpired(0L, now, 1))
    }

    @Test fun largeValuesDoNotOverflow() {
        assertFalse(isExpired(now - day, now, 365_000))
        assertTrue(isExpired(now - 3651 * day, now, 3650))
    }

    private fun meeting(
        status: MeetingStatus = MeetingStatus.DONE,
        ageDays: Long = 40,
        segments: Boolean = true,
        audioDeleted: Boolean = false,
        keep: Boolean = false,
        approval: String = ApprovalStatus.ENTWURF,
    ) = Meeting(
        id = "m", title = "t", createdAt = now - ageDays * day, audioFile = "/x/audio.wav", status = status,
        segments = if (segments) listOf(Segment(0, 0f, 1f, "Hallo")) else emptyList(),
        audioDeleted = audioDeleted, keep = keep, approval = Approval(status = approval),
    )

    @Test fun deletesOnlyProcessedExpiredAudio() {
        assertTrue(shouldDeleteAudio(meeting(), now, 30))
        assertFalse(shouldDeleteAudio(meeting(ageDays = 10), now, 30))
        assertFalse(shouldDeleteAudio(meeting(), now, 0))
        assertFalse(shouldDeleteAudio(meeting(audioDeleted = true), now, 30))
    }

    @Test fun neverTouchesUnprocessedOrActiveMeetings() {
        for (s in MeetingStatus.values().filter { it != MeetingStatus.DONE }) {
            assertFalse(s.name, shouldDeleteAudio(meeting(status = s), now, 30))
        }
        assertFalse(shouldDeleteAudio(meeting(segments = false), now, 30))
    }

    @Test fun keepProtectsAudioAndMeeting() {
        assertFalse(shouldDeleteAudio(meeting(keep = true), now, 30))
        assertFalse(shouldDeleteMeeting(meeting(keep = true, ageDays = 400), now, 365))
        assertEquals(RetentionAction.NONE, retentionAction(meeting(keep = true, ageDays = 400), now, 30, 365))
    }

    @Test fun approvedMinutesLoseOnlyTheirAudio() {
        val m = meeting(ageDays = 400, approval = ApprovalStatus.FREIGEGEBEN)
        assertFalse(shouldDeleteMeeting(m, now, 365))
        assertEquals(RetentionAction.AUDIO, retentionAction(m, now, 30, 365))
        assertEquals(RetentionAction.NONE, retentionAction(m.copy(audioDeleted = true), now, 30, 365))
        // nur vorgelegt ist nicht verbindlich
        assertTrue(shouldDeleteMeeting(meeting(ageDays = 400, approval = ApprovalStatus.ZUR_FREIGABE), now, 365))
    }

    @Test fun meetingDeletionWinsAndSkipsActiveOnes() {
        assertEquals(RetentionAction.MEETING, retentionAction(meeting(ageDays = 400), now, 30, 365))
        assertEquals(RetentionAction.MEETING, retentionAction(meeting(status = MeetingStatus.ERROR, ageDays = 100), now, 0, 90))
        for (s in listOf(MeetingStatus.RECORDING, MeetingStatus.QUEUED, MeetingStatus.TRANSCRIBING, MeetingStatus.SUMMARIZING)) {
            assertEquals(s.name, RetentionAction.NONE, retentionAction(meeting(status = s, ageDays = 400), now, 30, 90))
        }
        assertEquals(RetentionAction.NONE, retentionAction(meeting(ageDays = 400), now, 0, 0))
    }

    @Test fun impactCountsWhatWouldBeDeletedNow() {
        val all = listOf(
            meeting(ageDays = 400), meeting(ageDays = 40), meeting(ageDays = 5),
            meeting(ageDays = 400, approval = ApprovalStatus.FREIGEGEBEN), meeting(ageDays = 400, keep = true),
        )
        assertEquals(RetentionImpact(meetings = 1, audio = 2), retentionImpact(all, now, 30, 365))
        assertTrue(retentionImpact(all, now, 0, 0).isEmpty)
        assertEquals("Frist 30 Tage", retentionReason(30))
    }

    @Test fun keepIsWrittenOnlyWhenSet() {
        val plain = meeting()
        assertFalse(plain.toJson().has("keep"))
        val kept = meeting(keep = true)
        assertTrue(kept.toJson().getBoolean("keep"))
        assertTrue(meetingFromJson(kept.toJson()).keep)
        assertFalse(meetingFromJson(plain.toJson()).keep)
    }
}
