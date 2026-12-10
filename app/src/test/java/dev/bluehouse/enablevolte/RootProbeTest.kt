package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootProbeTest {
    /** Answers by a fragment of the shell script, and remembers what was asked and in which order. */
    private class FakeRunner(private val answers: Map<String, CommandResult>) : CommandRunner {
        val asked = mutableListOf<List<String>>()

        override fun run(argv: List<String>, timeoutMs: Long, maxChars: Int): CommandResult {
            asked += argv
            val script = argv.last()
            return answers.entries.firstOrNull { script.contains(it.key) }?.value ?: CommandResult("", 0)
        }
    }

    private fun lines(vararg answers: Pair<String, CommandResult>) = RootProbe.run(FakeRunner(answers.toMap()), "Pixel IMS 5G Preview")

    private fun reading(lines: List<String>) = lines.single { it.startsWith("Reading: ") }

    @Test
    fun rootThatWorksIsSaidToWorkAndPointsAtTheAppsOwnError() {
        val out = lines("su -c id" to CommandResult("uid=0(root) gid=0(root) context=u:r:magisk:s0", 0))
        assertTrue(reading(out).contains("su works from a plain process"))
        assertTrue(reading(out).contains("Last root start-up error"))
    }

    @Test
    fun aMissingSuIsSaidToBeMissingAndNamesTheAppToAllow() {
        val gone = CommandResult("/system/bin/sh: su: inaccessible or not found", 127)
        val out = lines("su -c id" to gone, "su -v" to gone, "su -V" to gone)
        assertTrue(reading(out).contains("no su binary can be reached"))
        assertTrue(reading(out).contains("'Pixel IMS 5G Preview'"))
        assertTrue(reading(out).contains("KernelSU and APatch hide su"))
    }

    @Test
    fun aRefusalIsDeniedNotMissing() {
        val out = lines("su -c id" to CommandResult("su: Permission denied", 1))
        assertTrue(reading(out).contains("refused this app"))
    }

    @Test
    fun aSuThatAnswersItsVersionButGivesNoOutputForTheRequestIsDenied() {
        val out = lines(
            "su -v" to CommandResult("27.0:MAGISKSU", 0),
            "su -c id" to CommandResult("", 1),
        )
        assertTrue(reading(out).contains("refused this app"))
    }

    @Test
    fun noAnswerInTimeBlamesAHiddenPromptAndNamesTheMiuiSwitch() {
        val out = lines("su -c id" to CommandResult("", null, timedOut = true))
        assertTrue(reading(out).contains("did not answer within 20 s"))
        assertTrue(reading(out).contains("Display pop-up windows while running in the background"))
        assertTrue(out.any { it.contains("no answer within the time allowed") })
    }

    @Test
    fun anAnswerThatIsNeitherRootNorARefusalIsUnclearAndShownInFull() {
        val out = lines("su -c id" to CommandResult("something unexpected", 0))
        assertTrue(reading(out).contains("neither uid 0 nor a refusal"))
        assertTrue(out.any { it.trim() == "something unexpected" })
    }

    @Test
    fun aSuThatCannotEvenStartIsMissing() {
        val request = CommandResult("", null, startError = "java.io.IOException: Cannot run program")
        assertEquals(
            RootProbe.Reading.NOT_FOUND,
            RootProbe.read(request, CommandResult("", null, startError = "java.io.IOException")),
        )
    }

    @Test
    fun theVersionIsAskedBeforeRootIsAndRootIsAskedOnlyThroughSu() {
        val runner = FakeRunner(emptyMap())
        RootProbe.run(runner, "App")
        assertEquals(4, runner.asked.size)
        assertTrue(runner.asked[0].last().contains("selinux context"))
        assertTrue(runner.asked[1].last().contains("su -v"))
        assertTrue(runner.asked[2].last().contains("su -V"))
        assertTrue(runner.asked[3].last().contains("su -c id"))
        assertTrue(runner.asked.all { it.first() == "/system/bin/sh" })
    }

    @Test
    fun theOutputIsListedUnderEachCommandWithItsExitCode() {
        val out = lines("su -c id" to CommandResult("uid=0(root)", 0))
        assertTrue(out.any { it == "su -c id (asks for root; your root manager may show a prompt): exit 0" })
        assertTrue(out.any { it == "    uid=0(root)" })
    }
}
