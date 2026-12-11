package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTextTest {
    @Test
    fun theTestReasonIsNotSetUntilSomethingSetsItAndIsNotCalledUnreadable() {
        assertEquals("not set (normal until a test sets it)", DiagnosticsCollector.unsetMaskText(4))
        assertFalse("unreadable" in DiagnosticsCollector.unsetMaskText(4))
    }

    @Test
    fun anyOtherReasonWithNoValueReallyWasNotReadable() {
        listOf(0, 1, 2, 3).forEach { assertEquals("unreadable", DiagnosticsCollector.unsetMaskText(it)) }
    }

    @Test
    fun aRootShellThatCouldNotStartSaysWhyAndWhatToTry() {
        val text = rootShellFailureText("Timed out")
        assertTrue(text.startsWith("Root could not start: su gave this app no root shell."))
        assertTrue("Magisk" in text)
        assertTrue("Display pop-up windows while running in the background" in text)
        assertTrue(text.endsWith("Timed out"))
    }

    @Test
    fun withNoDetailTheTextSaysSuDidNotReturnRoot() {
        assertTrue(rootShellFailureText(null).endsWith("su did not return UID 0"))
    }
}
