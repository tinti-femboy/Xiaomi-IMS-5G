package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** The generalised runner Shizuku's shell uses: how the process is started and waited for is the caller's, the rest is shared. */
class RunThroughTest {
    @Before
    fun needsAShell() = assumeTrue(File("/bin/sh").canExecute())

    private fun local(waitFor: ((Process, Long) -> Boolean)? = null): ProcessLauncher {
        val start = { argv: List<String> -> ProcessBuilder(argv).redirectErrorStream(true).start() }
        return if (waitFor == null) ProcessLauncher(start) else ProcessLauncher(start, waitFor)
    }

    @Test
    fun aLauncherThatCannotStartIsAStartErrorNotACrash() {
        val launcher = ProcessLauncher(start = { throw java.io.IOException("no such server") })
        val result = runThrough(launcher, listOf("anything"), 1_000, 100)
        assertTrue(result.startError!!.contains("no such server"))
        assertNull(result.exitCode)
    }

    @Test
    fun theLaunchersWaitDecidesWhetherTheCommandTimedOut() {
        val result = runThrough(local(waitFor = { _, _ -> false }), listOf("/bin/sh", "-c", "exec sleep 30"), 200, 100)
        assertTrue(result.timedOut)
        assertNull(result.exitCode)
    }

    @Test
    fun aCommandThatFinishesGivesItsOutputAndExitCodeThroughAnyLauncher() {
        val result = runThrough(local(), listOf("/bin/sh", "-c", "echo hello; exit 4"), 5_000, 1_000)
        assertEquals("hello", result.output)
        assertEquals(4, result.exitCode)
    }

    @Test
    fun theOutputIsCutAtTheLimitWhateverTheLauncher() {
        val result = runThrough(local(), listOf("/bin/sh", "-c", "head -c 50000 /dev/zero | tr '\\000' 'a'"), 5_000, 1_000)
        assertEquals(1_000, result.output.length)
    }
}
