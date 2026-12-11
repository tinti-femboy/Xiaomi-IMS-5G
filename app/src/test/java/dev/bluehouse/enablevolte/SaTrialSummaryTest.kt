package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class SaTrialSummaryTest {
    @Test
    fun aKnownRejectCauseIsNamedAndAnUnknownOneKeepsItsNumber() {
        assertEquals("#7 services not allowed for this SIM", RejectCauses.describe(7))
        assertEquals("#11 PLMN not allowed", RejectCauses.describe(11))
        assertEquals("#31 redirection to 4G required", RejectCauses.describe(31))
        assertEquals("#62 no network slices available", RejectCauses.describe(62))
        assertEquals("#99", RejectCauses.describe(99))
    }

    @Test
    fun registrationStatesAreReadableAndMissingStaysMissing() {
        assertNull(RegistrationStates.name(null))
        assertEquals("not registered", RegistrationStates.name(0))
        assertEquals("registered (home)", RegistrationStates.name(1))
        assertEquals("searching", RegistrationStates.name(2))
        assertEquals("denied", RegistrationStates.name(3))
        assertEquals("unknown", RegistrationStates.name(4))
        assertEquals("registered (roaming)", RegistrationStates.name(5))
        assertEquals("state 42", RegistrationStates.name(42))
    }

    @Test
    fun readingsWithNothingExtraGiveOnlyTheTimeline() {
        val samples = List(5) { SaObservation(false, null) }
        val lines = SaTrialSummary.lines(samples, everySeconds = 2)
        assertEquals(1, lines.size)
        assertTrue(lines.single().startsWith("Readings: 2 s no service; 10 s no service"))
        assertNull("nothing to read from them", SaTrialSummary.reading(samples, carrierNote = null))
    }

    @Test
    fun noReadingsGiveNoLines() {
        assertTrue(SaTrialSummary.lines(emptyList(), 2).isEmpty())
        assertNull(SaTrialSummary.reading(emptyList(), null))
    }

    @Test
    fun theStatesAndCausesAreCountedAndOrderedByFirstSighting() {
        val samples = listOf(
            SaObservation(false, null, registration = "searching"),
            SaObservation(false, null, registration = "denied", rejectCause = 11),
            SaObservation(false, null, registration = "searching", rejectCause = 7),
            SaObservation(false, null, registration = "searching", rejectCause = 7),
        )
        val lines = SaTrialSummary.lines(samples, 2)
        assertTrue("Packet-data registration the phone reported: searching ×3, denied ×1" in lines)
        assertTrue(
            "Reasons the network gave for refusing: #11 PLMN not allowed ×1, #7 services not allowed for this SIM ×2" in lines,
        )
    }

    @Test
    fun aRefusalWinsOverTheCellCountInTheReading() {
        val samples = listOf(SaObservation(false, null, rejectCause = 7, nrCells = 0))
        val reading = SaTrialSummary.reading(samples, carrierNote = "note")!!
        assertTrue(reading.first().contains("refusal: #7"))
        assertEquals("note", reading.last())
        assertFalse(reading.any { "no 5G cells" in it })
    }

    @Test
    fun theTimelineIsCappedAtEightEntries() {
        val samples = List(60) { SaObservation(false, null) }
        val timeline = SaTrialSummary.lines(samples, 2).single { it.startsWith("Readings:") }
        assertEquals(8, timeline.removePrefix("Readings: ").split("; ").size)
    }

    @Test
    fun theTimelineStepFollowsTheSamplingInterval() {
        val samples = List(6) { SaObservation(false, null) }
        val timeline = SaTrialSummary.lines(samples, everySeconds = 5).single { it.startsWith("Readings:") }
        assertTrue("5 s no service" in timeline)
        assertTrue("10 s no service" in timeline)
        assertFalse("15 s no service" in timeline)
    }

    // --- the kept result ---------------------------------------------------------------------------------------

    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun theKeptResultSaysWhenItRanWhatItFoundAndWhetherTheSettingIsBack() {
        val entry = SaTrialLogEntry(
            atMs = 1_796_980_452_000L, // 2026-12-11 09:14:12 UTC
            verdict = SaTrialVerdict.NO_SA.name,
            restored = true,
            lines = listOf("No standalone 5G: …", "  a log line"),
        )
        val lines = entry.reportLines(nowMs = entry.atMs + 3 * 60_000L + 5_000L, zone = utc)
        assertEquals("Run at 2026-12-11 09:14:12 (the phone's clock), 3 min ago", lines[0])
        assertEquals("Result: no standalone 5G", lines[1])
        assertEquals("Your network-type setting after it: confirmed back", lines[2])
        assertEquals(listOf("No standalone 5G: …", "  a log line"), lines.drop(3))
    }

    @Test
    fun anUnconfirmedRestoreIsSaidLoudlyAndANotRunTestSaysItTouchedNothing() {
        val bad = SaTrialLogEntry(0L + 1_000, SaTrialVerdict.NO_READING.name, false, emptyList())
            .reportLines(nowMs = 1_000L + 2 * 3_600_000L, zone = utc)
        assertEquals("Result: no reading, the test shows nothing either way", bad[1])
        assertTrue(bad[2].contains("NOT confirmed back"))
        assertTrue(bad[0].endsWith("2 h ago"))

        val skipped = SaTrialLogEntry(1_000L, SaTrialVerdict.NOT_RUN.name, null, listOf("Not run: …"))
            .reportLines(nowMs = 1_500L, zone = utc)
        assertEquals("Result: not run", skipped[1])
        assertEquals("Your network-type setting after it: not touched", skipped[2])
        assertTrue(skipped[0].endsWith("just now"))
    }

    @Test
    fun anOldResultIsAgedInDaysAndAClockThatRanBackwardsIsJustNow() {
        val old = SaTrialLogEntry(1_000L, SaTrialVerdict.SA_WORKED.name, true, emptyList())
        assertTrue(old.reportLines(1_000L + 3 * 86_400_000L, utc)[0].endsWith("3 days ago"))
        assertEquals("Result: standalone 5G worked", old.reportLines(2_000L, utc)[1])
        assertTrue(old.reportLines(0L, utc)[0].endsWith("just now"))
        assertEquals("Result: SOMETHING_NEW", SaTrialLogEntry(1L, "SOMETHING_NEW", null, emptyList()).reportLines(1L, utc)[1])
    }
}
