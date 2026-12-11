package dev.bluehouse.enablevolte

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellCarrierConfigTest {
    private fun printing(output: String, exitCode: Int? = 0) = CommandRunner { _, _, _ -> CommandResult(output, exitCode) }

    @Test
    fun theReadScriptAsksForEachKeyOnTheGivenSlotUnderAMarker() {
        val script = ShellCarrierConfig.readScript(1, listOf("carrier_volte_available_bool", "vonr_enabled_bool"))
        assertEquals(
            "echo '@@read carrier_volte_available_bool'; cmd phone cc get-value -s 1 carrier_volte_available_bool; " +
                "echo '@@read vonr_enabled_bool'; cmd phone cc get-value -s 1 vonr_enabled_bool",
            script,
        )
    }

    @Test
    fun aKeyOrSlotThatCouldCarryShellSyntaxIsNeverBuiltIntoACommand() {
        assertNull(ShellCarrierConfig.readScript(1, listOf("a; reboot")))
        assertNull(ShellCarrierConfig.readScript(1, listOf("a b")))
        assertNull(ShellCarrierConfig.readScript(1, listOf("\$(id)")))
        assertNull(ShellCarrierConfig.readScript(1, listOf("")))
        assertNull(ShellCarrierConfig.readScript(1, emptyList()))
        assertNull(ShellCarrierConfig.readScript(-1, listOf("k")))
        assertNull(ShellCarrierConfig.readScript(10, listOf("k")))
        assertNull(ShellCarrierConfig.setCommand(1, "bad key", true))
        assertNull(ShellCarrierConfig.setCommand(1, "k;reboot", true))
        assertNull(ShellCarrierConfig.setCommand(11, "key", true))
        assertNull(ShellCarrierConfig.clearCommand(-1))
    }

    @Test
    fun theAnswersAreSplitAtTheirMarkersInTheOrderAsked() {
        val answers = ShellCarrierConfig.split("noise before\n@@read a\na = true\n@@read b\n\nb = [1, 2]\n")
        assertEquals(listOf("a", "b"), answers.keys.toList())
        assertEquals("a = true", answers["a"])
        assertEquals("b = [1, 2]", answers["b"])
    }

    @Test
    fun readGivesOneAnswerPerKeyAndNullWhenTheShellCouldNotRun() {
        val answers = ShellCarrierConfig.read(printing("@@read k1\nk1 = true\n@@read k2\nk2 = false"), 0, listOf("k1", "k2"))!!
        assertEquals(listOf(true, false), answers.map { it.boolean })
        assertNull(ShellCarrierConfig.read(CommandRunner { _, _, _ -> CommandResult("", null, startError = "boom") }, 0, listOf("k1")))
        assertNull(ShellCarrierConfig.read(CommandRunner { _, _, _ -> CommandResult("", null, timedOut = true) }, 0, listOf("k1")))
        assertNull(ShellCarrierConfig.read(printing(""), 0, listOf("bad key")))
    }

    @Test
    fun readRunsTheScriptAsAShellScriptWithNothingToReadFrom() {
        var argv: List<String>? = null
        val recording = CommandRunner { command, _, _ ->
            argv = command
            CommandResult("", 0)
        }
        ShellCarrierConfig.read(recording, 1, listOf("k"))
        assertEquals(listOf("/system/bin/sh", "-c"), argv!!.take(2))
        assertTrue(argv!![2].startsWith("(echo '@@read k'; cmd phone cc get-value -s 1 k)"))
        assertTrue(argv!![2].endsWith("2>&1 </dev/null"))
    }

    @Test
    fun aKeyTheShellSaidNothingAboutIsAnAnswerThatIsNotUnderstood() {
        val answers = ShellCarrierConfig.read(printing("@@read k1\n"), 0, listOf("k1"))!!
        assertEquals("", answers.single().raw)
        assertFalse(answers.single().understood)
    }

    @Test
    fun booleansAreReadWhetherOrNotTheKeyIsPrinted() {
        assertEquals(true, ShellCarrierConfig.parseBoolean("carrier_volte_available_bool = true", "carrier_volte_available_bool"))
        assertEquals(false, ShellCarrierConfig.parseBoolean("carrier_volte_available_bool: false", "carrier_volte_available_bool"))
        assertEquals(true, ShellCarrierConfig.parseBoolean("true", "k"))
        assertEquals(false, ShellCarrierConfig.parseBoolean("\n  FALSE \n", "k"))
        assertEquals(true, ShellCarrierConfig.parseBoolean("k=\"true\"", "k"))
        assertNull(ShellCarrierConfig.parseBoolean("", "k"))
        assertNull(ShellCarrierConfig.parseBoolean("Unknown key k", "k"))
        assertNull(ShellCarrierConfig.parseBoolean("k = 3", "k"))
    }

    @Test
    fun listsAreReadInTheFormsAShellMayPrintThem() {
        val key = "carrier_nr_availabilities_int_array"
        assertArrayEquals(intArrayOf(1, 2), ShellCarrierConfig.parseIntArray("$key = [1, 2]", key))
        assertArrayEquals(intArrayOf(1, 2), ShellCarrierConfig.parseIntArray("[1,2]", key))
        assertArrayEquals(intArrayOf(1, 2), ShellCarrierConfig.parseIntArray("{1, 2}", key))
        assertArrayEquals(intArrayOf(1, 2), ShellCarrierConfig.parseIntArray("1 2", key))
        assertArrayEquals(intArrayOf(2), ShellCarrierConfig.parseIntArray("$key=2", key))
        assertArrayEquals(IntArray(0), ShellCarrierConfig.parseIntArray("$key = []", key))
        assertNull(ShellCarrierConfig.parseIntArray("", key))
        assertNull(ShellCarrierConfig.parseIntArray("[a, b]", key))
        assertNull(ShellCarrierConfig.parseIntArray("Unknown key", key))
    }

    @Test
    fun anAnswerIsUnderstoodWhenItIsABooleanOrAListOfNumbers() {
        assertTrue(ShellCarrierConfig.Answer("k", "k = true").understood)
        assertTrue(ShellCarrierConfig.Answer("k", "k = [1, 2]").understood)
        assertFalse(ShellCarrierConfig.Answer("k", "Exception: no such key").understood)
    }

    @Test
    fun settingsAreSentWithTheTypesTheShellCommandTakes() {
        assertEquals("cmd phone cc set-value -p -s 1 vonr_enabled_bool true", ShellCarrierConfig.setCommand(1, "vonr_enabled_bool", true))
        assertEquals("cmd phone cc set-value -s 1 k 5", ShellCarrierConfig.setCommand(1, "k", 5, persistent = false))
        assertEquals("cmd phone cc set-value -p -s 0 k 1 2", ShellCarrierConfig.setCommand(0, "k", intArrayOf(1, 2)))
        assertEquals("cmd phone cc set-value -p -s 0 k 'it'\\''s'", ShellCarrierConfig.setCommand(0, "k", "it's"))
        assertEquals("cmd phone cc set-value -p -s 0 k 'a' 'b c'", ShellCarrierConfig.setCommand(0, "k", arrayOf("a", "b c")))
        assertEquals("cmd phone cc clear-values -s 1", ShellCarrierConfig.clearCommand(1))
    }

    @Test
    fun aValueTheShellCommandCannotTakeIsNotSent() {
        assertNull(ShellCarrierConfig.setCommand(0, "k", intArrayOf()))
        assertNull(ShellCarrierConfig.setCommand(0, "k", "two\nlines"))
        assertNull(ShellCarrierConfig.setCommand(0, "k", Any()))
        assertNull(ShellCarrierConfig.setCommand(0, "k", null))
    }

    @Test
    fun clearingIsAcceptedWhenTheCommandExitsWithZeroAndPrintsNoComplaint() {
        val result = ShellCarrierConfig.write(printing("@@write clear-values\n@@exit 0"), 1, null)
        assertEquals(listOf("clear-values"), result.accepted)
        assertTrue(result.refused.isEmpty())
        assertTrue(result.ok)
    }

    @Test
    fun aCommandThatPrintsAComplaintOrFailsIsRefusedEvenWithExitCodeZero() {
        val complaint = ShellCarrierConfig.write(printing("@@write clear-values\nError: unknown command\n@@exit 0"), 1, null)
        assertFalse(complaint.ok)
        assertEquals(listOf("clear-values"), complaint.refused)
        val failed = ShellCarrierConfig.write(printing("@@write clear-values\n@@exit 1"), 1, null)
        assertFalse(failed.ok)
    }

    @Test
    fun aWriteThatCouldNotRunAtAllIsAFailureTheCallerCanReport() {
        val noShell = runCatching {
            ShellCarrierConfig.write(CommandRunner { _, _, _ -> CommandResult("", null, startError = "no shell") }, 1, null)
        }.exceptionOrNull()
        assertTrue(noShell is IllegalStateException)
        val stuck = runCatching {
            ShellCarrierConfig.write(CommandRunner { _, _, _ -> CommandResult("", null, timedOut = true) }, 1, null)
        }.exceptionOrNull()
        assertTrue(stuck is IllegalStateException)
        val nothingToSend = runCatching { ShellCarrierConfig.write(printing(""), 11, null) }.exceptionOrNull()
        assertTrue(nothingToSend is IllegalStateException)
    }

    @Test
    fun complaintsAreRecognisedInTheWordsACommandUses() {
        assertTrue(ShellCarrierConfig.complains("java.lang.IllegalArgumentException: Unknown key"))
        assertTrue(ShellCarrierConfig.complains("Usage: cmd phone cc set-value ..."))
        assertTrue(ShellCarrierConfig.complains("Permission denied"))
        assertFalse(ShellCarrierConfig.complains("vonr_enabled_bool = true"))
        assertFalse(ShellCarrierConfig.complains(""))
    }
}
