package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

class ShizukuRootShellTest {
    /**
     * A process the way Shizuku hands one back. While it runs, exitValue() fails with a plain
     * IllegalArgumentException: Binder turns the IllegalThreadStateException the server threw into its parent class.
     */
    private class FakeRemote(
        var running: Boolean = true,
        private val exitCode: Int = 0,
        private val whileRunning: () -> Throwable = { IllegalArgumentException("process hasn't exited") },
    ) : Process() {
        val stdin = ByteArrayOutputStream()
        val stdout = ByteArrayInputStream("out".toByteArray())
        val stderr = ByteArrayInputStream("err".toByteArray())
        var destroyed = false
        var waitedFor = 0

        override fun getOutputStream(): OutputStream = stdin

        override fun getInputStream(): InputStream = stdout

        override fun getErrorStream(): InputStream = stderr

        override fun waitFor(): Int {
            waitedFor++
            running = false
            return exitCode
        }

        override fun exitValue(): Int {
            if (running) throw whileRunning()
            return exitCode
        }

        override fun destroy() {
            destroyed = true
            running = false
        }
    }

    private fun wrap(remote: FakeRemote) = RemoteShellProcess(remote) { remote.running }

    // --- the process libsu is handed ----------------------------------------------------------------------

    @Test
    fun aProcessThatRunsAnswersExitValueTheWayJavaDoesSoLibsuReadsItAsAlive() {
        val process = wrap(FakeRemote(running = true))
        try {
            process.exitValue()
            fail("exitValue() of a running process must throw")
        } catch (expected: IllegalThreadStateException) {
            // libsu's first check treats exactly this exception as "the shell is still running".
        }
        assertTrue(process.isAlive)
    }

    @Test
    fun withoutTheWrapperTheRemoteFailsLibsusCheckWithTheParentException() {
        val remote = FakeRemote(running = true)
        val error = runCatching { remote.exitValue() }.exceptionOrNull()
        assertEquals(IllegalArgumentException::class.java, error?.javaClass)
        assertFalse(error is IllegalThreadStateException)
    }

    @Test
    fun aProcessThatExitedGivesItsExitCodeAndIsNotAlive() {
        val process = wrap(FakeRemote(running = false, exitCode = 7))
        assertEquals(7, process.exitValue())
        assertFalse(process.isAlive)
    }

    @Test
    fun theWrapperFollowsTheRemoteFromRunningToExited() {
        val remote = FakeRemote(running = true, exitCode = 3)
        val process = wrap(remote)
        assertTrue(process.isAlive)
        remote.running = false
        assertEquals(3, process.exitValue())
        assertFalse(process.isAlive)
    }

    @Test
    fun aLivenessCheckThatLostTheRaceStillGivesTheRightException() {
        // The check said "exited" but the remote still answers like a running process.
        val remote = FakeRemote(running = true)
        val process = RemoteShellProcess(remote) { false }
        try {
            process.exitValue()
            fail("exitValue() must throw")
        } catch (error: IllegalThreadStateException) {
            assertEquals("process hasn't exited", error.message)
        }
    }

    @Test
    fun aFailureThatIsNotAboutRunningIsNotTurnedIntoAnAliveProcess() {
        // A dead Binder connection must not look like a shell that is merely still running.
        val remote = FakeRemote(running = true, whileRunning = { RuntimeException("binder died") })
        val process = RemoteShellProcess(remote) { false }
        try {
            process.exitValue()
            fail("the failure must come out")
        } catch (error: IllegalThreadStateException) {
            fail("a dead connection was reported as a running process")
        } catch (error: RuntimeException) {
            assertEquals("binder died", error.message)
        }
    }

    @Test
    fun theLivenessCheckIsAskedEveryTimeNotRemembered() {
        var asked = 0
        val process = RemoteShellProcess(FakeRemote(running = false, exitCode = 0)) {
            asked++
            false
        }
        process.exitValue()
        process.exitValue()
        assertEquals(2, asked)
    }

    // --- everything else goes straight to the remote -------------------------------------------------------

    @Test
    fun theStreamsAreTheRemotesOwn() {
        val remote = FakeRemote()
        val process = wrap(remote)
        assertSame(remote.stdin, process.outputStream)
        assertSame(remote.stdout, process.inputStream)
        assertSame(remote.stderr, process.errorStream)
    }

    @Test
    fun destroyAndWaitForGoToTheRemote() {
        val remote = FakeRemote(running = true, exitCode = 5)
        val process = wrap(remote)
        assertEquals(5, process.waitFor())
        assertEquals(1, remote.waitedFor)
        process.destroy()
        assertTrue(remote.destroyed)
    }

    @Test
    fun waitingWithATimeoutWorksThroughTheWrapper() {
        val remote = FakeRemote(running = true)
        val process = wrap(remote)
        assertFalse(process.waitFor(30, TimeUnit.MILLISECONDS))
        remote.running = false
        assertTrue(process.waitFor(1, TimeUnit.SECONDS))
    }

    // --- which routes are tried ----------------------------------------------------------------------------

    @Test
    fun shizukuRunningAsRootIsTriedBeforeSuBecauseItNeedsNoPrompt() {
        assertEquals(listOf(RootRoute.SHIZUKU, RootRoute.SU), rootRoutes(shizukuIsRoot = true))
    }

    @Test
    fun withoutShizukuRootOnlySuIsTried() {
        assertEquals(listOf(RootRoute.SU), rootRoutes(shizukuIsRoot = false))
    }

    @Test
    fun theRoutesHaveDistinctReadableLabelsForTheReport() {
        val labels = RootRoute.values().map { it.label }
        assertEquals(labels.size, labels.toSet().size)
        assertTrue(labels.none { it.isBlank() })
        assertTrue(RootRoute.SHIZUKU.label.contains("Shizuku"))
        assertEquals("su", RootRoute.SU.label)
    }

    // --- what the person reads when no route worked --------------------------------------------------------

    @Test
    fun whenOnlySuWasTriedTheTextIsTheOneThePersonAlreadyKnew() {
        assertEquals(
            rootShellFailureText("NoShellException"),
            rootStartFailureText(listOf(RootRoute.SU to "NoShellException")),
        )
        assertEquals(rootShellFailureText(null), rootStartFailureText(listOf(RootRoute.SU to null)))
        assertEquals(rootShellFailureText(null), rootStartFailureText(emptyList()))
    }

    @Test
    fun whenBothWereTriedTheTextNamesTheShizukuFailureAndThenTheSuOne() {
        val text = rootStartFailureText(
            listOf(RootRoute.SHIZUKU to "It was not UID 0", RootRoute.SU to "NoShellException"),
        )
        assertTrue(text.startsWith("Root through Shizuku failed (It was not UID 0). "))
        assertTrue(text.endsWith(rootShellFailureText("NoShellException")))
        assertTrue(text.contains("NoShellException"))
    }

    @Test
    fun aShizukuFailureWithNoDetailStillSaysItFailed() {
        val text = rootStartFailureText(listOf(RootRoute.SHIZUKU to null, RootRoute.SU to null))
        assertTrue(text.startsWith("Root through Shizuku failed (no root shell). "))
        assertTrue(text.endsWith(rootShellFailureText(null)))
    }

    @Test
    fun aShizukuFailureWithoutAnySuEntryStillGivesAReadableText() {
        val text = rootStartFailureText(listOf(RootRoute.SHIZUKU to "boom"))
        assertTrue(text.startsWith("Root through Shizuku failed (boom). "))
        assertTrue(text.endsWith(rootShellFailureText(null)))
    }

    @Test
    fun aRootShellThatOpenedButGaveNoServiceSaysSoAndNamesTheRouteAndTheWait() {
        val shizuku = rootServiceTimeoutText(RootRoute.SHIZUKU, 20)
        assertTrue(shizuku.contains(RootRoute.SHIZUKU.label))
        assertTrue(shizuku.contains("within 20 seconds"))
        assertTrue(shizuku.contains("Close the app"))
        assertTrue(shizuku.contains("Shizuku mode needs none of this"))
        // It is not the text for a shell that never opened.
        assertFalse(shizuku.contains("gave this app no root shell"))
        assertTrue(rootServiceTimeoutText(RootRoute.SU, 20).contains("(su)"))
        assertTrue(rootServiceTimeoutText(null, 20).contains("(su)"))
    }

    @Test
    fun theSuTextAloneDoesNotMentionShizukuSoItIsNotConfusingWhenShizukuIsAbsent() {
        assertNotEquals(
            rootStartFailureText(listOf(RootRoute.SU to "x")),
            rootStartFailureText(listOf(RootRoute.SHIZUKU to "y", RootRoute.SU to "x")),
        )
        assertFalse(rootStartFailureText(listOf(RootRoute.SU to "x")).contains("Shizuku"))
    }

    @Test
    fun aForwardedBinderWithNoNameDoesNotAnswer() {
        val name = "com.android.internal.telephony.ITelephony"
        assertFalse(forwardedBinderAnswers(null, name))
        assertFalse(forwardedBinderAnswers("", name))
        assertFalse(forwardedBinderAnswers("com.android.internal.telephony.ISub", name))
        assertTrue(forwardedBinderAnswers(name, name))
    }

    @Test
    fun aForwardedBinderIsTrustedWhenTheDirectOneCouldNotBeAsked() {
        assertTrue(forwardedBinderAnswers("com.android.internal.telephony.ISub", null))
        assertTrue(forwardedBinderAnswers("com.android.internal.telephony.ISub", ""))
        assertFalse(forwardedBinderAnswers(null, null))
    }

    @Test
    fun theDiagnosticsNameOnlyTheServicesThatWereReplaced() {
        assertEquals(null, rootForwardingLine(emptyMap()))
        assertEquals(null, rootForwardingLine(mapOf("phone" to true, "isub" to true)))
        val line = rootForwardingLine(mapOf("phone" to false, "carrier_config" to false, "isub" to true))
        assertTrue(line!!.contains("carrier_config, phone"))
        assertFalse(line.contains("isub"))
        assertTrue(line.contains("through Shizuku"))
    }
}
