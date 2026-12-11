package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsReportTest {
    @Test
    fun aSectionKeepsWhatItReturns() {
        val section = DiagnosticsReport.section("Radio") { listOf("a", "b") }
        assertEquals(listOf("a", "b"), section.lines)
        assertNull(section.error)
    }

    @Test
    fun aSectionThatThrowsKeepsTheFailureInsteadOfCrashing() {
        val section = DiagnosticsReport.section("Radio") { error("Shizuku is not running") }
        assertTrue(section.lines.isEmpty())
        assertTrue(section.error!!.contains("IllegalStateException"))
        assertTrue(section.error!!.contains("Shizuku is not running"))
    }

    @Test
    fun aMissingHiddenMethodIsAnErrorNotAnExceptionAndIsStillCaught() {
        val section = DiagnosticsReport.section("Config") { throw NoSuchMethodError("overrideConfig") }
        assertTrue(section.error!!.contains("NoSuchMethodError: overrideConfig"))
    }

    @Test
    fun briefFollowsTheCauseChain() {
        val error = RuntimeException("outer", IllegalArgumentException("inner"))
        assertEquals(
            "java.lang.RuntimeException: outer <- java.lang.IllegalArgumentException: inner",
            DiagnosticsReport.brief(error, frames = 0),
        )
    }

    @Test
    fun briefSurvivesACauseLoopAndAMissingMessage() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertEquals(4, DiagnosticsReport.brief(a, frames = 0).split(" <- ").size)
        assertTrue(DiagnosticsReport.brief(RuntimeException(null as String?), frames = 0).endsWith("(no message)"))
    }

    @Test
    fun briefNamesTheFirstFramesAndStaysOnOneLine() {
        val text = DiagnosticsReport.brief(RuntimeException("x\ny"), frames = 2)
        assertEquals(2, text.split(" | at ").size - 1)
        assertFalse(text.contains('\n'))
    }

    @Test
    fun wrapKeepsAShortValueOnOneLine() {
        assertEquals(listOf("Raw: abc"), DiagnosticsReport.wrap("Raw: ", "abc"))
    }

    @Test
    fun wrapBreaksALongValueAtCommasAndIndentsTheRest() {
        val value = (1..40).joinToString(", ") { "field$it=value$it" }
        val lines = DiagnosticsReport.wrap("Raw: ", value, width = 60)
        assertTrue(lines.size > 3)
        assertTrue(lines.all { it.length <= 60 })
        assertTrue(lines.first().startsWith("Raw: "))
        assertTrue(lines.drop(1).all { it.startsWith("    ") })
        assertEquals("Raw:" + value.replace(" ", ""), lines.joinToString("").replace(" ", ""))
    }

    @Test
    fun wrapTerminatesOnAValueWithNoPlaceToBreak() {
        val lines = DiagnosticsReport.wrap("X: ", "a".repeat(500), width = 60)
        assertTrue(lines.all { it.length <= 60 })
        assertEquals(500, lines.sumOf { it.count { char -> char == 'a' } })
    }

    @Test
    fun renderListsEverySectionAndMarksTheOnesThatFailed() {
        val text = DiagnosticsReport.render(
            header = listOf("Created: now"),
            sections = listOf(DiagnosticsSection("Good", listOf("a = 1")), DiagnosticsSection("Bad", emptyList(), "boom")),
            footer = listOf("Not included: secrets"),
        )
        assertTrue(text.startsWith("=== Pixel IMS 5G diagnostics ==="))
        assertTrue(text.contains("Created: now"))
        assertTrue(text.contains("--- Good ---\na = 1"))
        assertTrue(text.contains("--- Bad ---\nCOULD NOT READ THIS: boom"))
        assertTrue(text.contains("Not included: secrets"))
        assertTrue(text.trimEnd().endsWith("=== end of diagnostics ==="))
    }

    @Test
    fun renderScrubsWhatItWasGiven() {
        val text = DiagnosticsReport.render(
            emptyList(),
            listOf(DiagnosticsSection("Raw", listOf("addr 192.168.1.20 imsi=262011234567890"))),
            emptyList(),
        )
        assertFalse(text.contains("192.168.1.20"))
        assertFalse(text.contains("262011234567890"))
        assertTrue(text.contains("[ip]"))
        assertTrue(text.contains("imsi=[redacted]"))
    }

    @Test
    fun renderCutsARunawayReportAndAnAbsurdLine() {
        val big = DiagnosticsSection("Big", List(2_000) { "x".repeat(100) })
        val text = DiagnosticsReport.render(emptyList(), listOf(big), emptyList())
        assertTrue(text.length <= DiagnosticsReport.MAX_CHARS + 100)
        assertTrue(text.contains("[report cut at"))

        val long = DiagnosticsReport.render(emptyList(), listOf(DiagnosticsSection("Long", listOf("y".repeat(5_000)))), emptyList())
        assertTrue(long.contains("[line cut]"))
        assertFalse(long.contains("y".repeat(1_600)))
    }

    private fun logLine(level: Char, tag: String, message: String) = "12-10 23:32:07.123  4321  4321 $level $tag: $message"

    @Test
    fun theLogKeepsWarningsErrorsAndTheAppsOwnTags() {
        val selected = DiagnosticsLog.select(
            listOf(
                "--------- beginning of main",
                logLine('D', "Choreographer", "Skipped 31 frames"),
                logLine('W', "Choreographer", "something odd"),
                logLine('I', "PrivilegeManager", "Root service connected"),
                logLine('D', "ShizukuProvider", "attached"),
                logLine('E', "AndroidRuntime", "FATAL EXCEPTION"),
                logLine('I', "ViewRootImpl", "noise"),
            ),
        )
        assertEquals(4, selected.size)
        assertTrue(selected.none { it.contains("Skipped 31 frames") || it.contains("noise") })
    }

    @Test
    fun theLogLeavesOutTheNoiseShizukuForwardingWritesAndSaysHowMuch() {
        val noise = listOf(
            logLine('W', "JavaBinder", "ibinderForJavaObject: 0x75dff126c0 is not a Binder object"),
            logLine('E', "Parcel", "Native binder in markForBinder is null for non-null jobject"),
        )
        val real = logLine('W', "CarrierModer", "Unable to read service state")
        val selected = DiagnosticsLog.select(noise + noise + listOf(real))
        assertEquals(2, selected.size)
        assertTrue(selected.first().startsWith("(4 log lines saying"))
        assertTrue(selected.last().endsWith("Unable to read service state"))
    }

    @Test
    fun aLogLineFromTheSameTagsThatSaysSomethingElseIsKept() {
        val other = logLine('E', "JavaBinder", "!!! FAILED BINDER TRANSACTION !!!  (parcel size = 4096)")
        val selected = DiagnosticsLog.select(listOf(other, logLine('E', "Parcel", "Reading a bad parcel")))
        assertEquals(2, selected.size)
        assertFalse(selected.first().startsWith("("))
    }

    @Test
    fun theLogKeepsOnlyTheNewestLinesAndCutsLongOnes() {
        val many = (1..500).map { logLine('W', "Tag", "message $it") }
        val selected = DiagnosticsLog.select(many, limit = 50)
        assertEquals(50, selected.size)
        assertTrue(selected.last().endsWith("message 500"))
        val cut = DiagnosticsLog.select(listOf(logLine('W', "Tag", "z".repeat(1_000))), width = 100)
        assertTrue(cut.single().length <= 102)
    }
}
