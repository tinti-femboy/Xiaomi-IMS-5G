package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverrideTraceTest {
    @Test
    fun anEntrySurvivesStorageAndLosesOnlyItsLineBreaks() {
        val entry = TraceEntry(1_700_000_000_000, 3, "broker", "FAILED", "java.lang.IllegalStateException: no\nsecond line")
        val back = TraceEntry.parse(entry.serialize())
        assertEquals(entry.copy(detail = "java.lang.IllegalStateException: no second line"), back)
    }

    @Test
    fun aCorruptLineIsIgnoredInsteadOfBreakingTheList() {
        assertNull(TraceEntry.parse("garbage"))
        assertNull(TraceEntry.parse("a\u001fb\u001fc\u001fd\u001fe"))
    }

    @Test
    fun theTraceKeepsOnlyTheNewestEntries() {
        var list = emptyList<TraceEntry>()
        repeat(40) { list = OverrideTrace.appended(list, TraceEntry(it.toLong(), 1, "direct", "ok"), max = 30) }
        assertEquals(30, list.size)
        assertEquals(10L, list.first().timeMs)
        assertEquals(39L, list.last().timeMs)
    }

    @Test
    fun theDisplayNamesTheSimTheRouteAndTheOutcome() {
        assertTrue(TraceEntry(0, 3, "broker", "FAILED", "timeout").display().endsWith("sub=3 broker: FAILED (timeout)"))
        val bare = TraceEntry(0, 3, "direct", "returned without error").display()
        assertTrue(bare.endsWith("sub=3 direct: returned without error"))
        assertFalse(bare.contains("("))
    }
}
