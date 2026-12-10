package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The real runner against a real shell, so what the root test relies on (exit code, merged output, time limit) is checked. */
class ProcessCommandRunnerTest {
    @Before
    fun needsAShell() = assumeTrue(File("/bin/sh").canExecute())

    private fun shell(script: String, timeoutMs: Long = 5_000, maxChars: Int = 10_000) =
        ProcessCommandRunner.run(listOf("/bin/sh", "-c", script), timeoutMs, maxChars)

    @Test
    fun itReturnsTheExitCodeAndMergesStandardErrorIntoTheOutput() {
        val result = shell("echo out; echo err 1>&2; exit 3")
        assertEquals(3, result.exitCode)
        assertFalse(result.timedOut)
        assertNull(result.startError)
        assertTrue(result.output.contains("out"))
        assertTrue(result.output.contains("err"))
    }

    @Test
    fun aCommandThatOutlivesItsTimeLimitIsStoppedAndSaidToHaveTimedOut() {
        val started = System.nanoTime()
        val result = shell("exec sleep 30", timeoutMs = 300)
        val tookMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(result.timedOut)
        assertNull(result.exitCode)
        assertTrue("took ${tookMs}ms", tookMs < 5_000)
    }

    @Test
    fun aBinaryThatDoesNotExistIsAStartErrorNotACrash() {
        val result = ProcessCommandRunner.run(listOf("/nonexistent/su-for-tests"), 1_000, 100)
        assertNotNull(result.startError)
        assertTrue(result.startError!!.contains("IOException"))
        assertNull(result.exitCode)
    }

    @Test
    fun theOutputIsCutAtTheLimit() {
        val result = shell("head -c 50000 /dev/zero | tr '\\000' 'a'", maxChars = 1_000)
        assertEquals(1_000, result.output.length)
        assertEquals(0, result.exitCode)
    }

    @Test
    fun theProbeCopesWithAMachineWhereNoAndroidShellExists() {
        // Android's /system/bin/sh is absent here, so every command fails to start: the probe must still return a reading.
        assumeTrue(!File("/system/bin/sh").exists())
        val lines = RootProbe.run(ProcessCommandRunner, "Pixel IMS 5G Preview")
        assertTrue(lines.any { it.startsWith("Environment: could not start: ") })
        assertTrue(lines.single { it.startsWith("Reading: ") }.contains("no su binary can be reached"))
    }
}
