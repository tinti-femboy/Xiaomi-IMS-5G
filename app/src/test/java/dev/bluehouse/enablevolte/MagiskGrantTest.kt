package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MagiskGrantTest {
    private val uid = 10389

    /** Answers every command with [result] and remembers what it was asked. */
    private class Scripted(private val result: CommandResult) : CommandRunner {
        val asked = mutableListOf<List<String>>()

        override fun run(argv: List<String>, timeoutMs: Long, maxChars: Int): CommandResult {
            asked += argv
            return result
        }
    }

    private fun answering(output: String, exitCode: Int? = 0, timedOut: Boolean = false, startError: String? = null) =
        Scripted(CommandResult(output, exitCode, timedOut, startError))

    // --- the scripts --------------------------------------------------------------------------------------------

    @Test
    fun theGrantWritesOneAllowRowForThisAppAndReadsItBack() {
        val script = MagiskGrant.grantScript(uid)
        assertTrue("REPLACE INTO policies (uid,policy,until,logging,notification) VALUES($uid,2,0,1,1)" in script)
        assertTrue("SELECT uid,policy,until FROM policies WHERE uid=$uid" in script)
        assertFalse("nothing is deleted or dropped", Regex("(?i)\\b(DELETE|DROP|UPDATE)\\b").containsMatchIn(script))
        assertEquals("one write only", 1, Regex("(?i)REPLACE INTO").findAll(script).count())
    }

    @Test
    fun theStatusScriptOnlyReads() {
        val script = MagiskGrant.statusScript(uid)
        assertFalse(Regex("(?i)\\b(INSERT|REPLACE|UPDATE|DELETE|DROP|CREATE|ALTER)\\b").containsMatchIn(script))
        assertTrue("SELECT uid,policy,until,logging,notification FROM policies WHERE uid=$uid" in script)
        assertTrue("the program's own version is printed beside the running daemon's", "-c" in script && "-v" in script && "-V" in script)
    }

    @Test
    fun bothScriptsLookForTheMagiskProgramInTheUsualPlacesAndSayWhenThereIsNone() {
        listOf(MagiskGrant.grantScript(uid), MagiskGrant.statusScript(uid)).forEach { script ->
            assertTrue("/debug_ramdisk/magisk" in script)
            assertTrue("/data/adb/magisk/magisk" in script)
            assertTrue(MagiskGrant.NO_MAGISK in script)
        }
    }

    @Test
    fun aSystemUserIdIsRefusedBeforeAnythingIsBuilt() {
        listOf(0, 1000, 2000, 9999).forEach { system ->
            try {
                MagiskGrant.grantScript(system)
                fail("$system is not an app")
            } catch (expected: IllegalArgumentException) {
                assertTrue("$system" in expected.message.orEmpty())
            }
            try {
                MagiskGrant.statusScript(system)
                fail("$system is not an app")
            } catch (expected: IllegalArgumentException) {
                assertTrue("$system" in expected.message.orEmpty())
            }
        }
    }

    // --- reading what Magisk printed ---------------------------------------------------------------------------

    @Test
    fun theRowIsReadFromTheColumnEqualsValueFormat() {
        val policy = MagiskGrant.parsePolicy("uid=10389|policy=2|until=0|logging=1|notification=1", uid)
        assertNotNull(policy)
        assertEquals(2, policy!!.policy)
        assertEquals(0L, policy.until)
        assertTrue(policy.allowed)
        assertEquals("allowed with no end date", policy.describe())
    }

    @Test
    fun onlyTheRowOfThisAppCounts() {
        val output = "uid=10100|policy=2|until=0\nuid=10389|policy=1|until=0\nuid=10555|policy=2|until=0"
        val policy = MagiskGrant.parsePolicy(output, uid)!!
        assertTrue(policy.denied)
        assertFalse(policy.allowed)
        assertEquals("denied", policy.describe())
        assertNull(MagiskGrant.parsePolicy(output, 10999))
    }

    @Test
    fun noRowAndNoiseGiveNull() {
        assertNull(MagiskGrant.parsePolicy("", uid))
        assertNull(MagiskGrant.parsePolicy("row for uid $uid:\nrows in all: 0", uid))
        assertNull(MagiskGrant.parsePolicy("uid=abc|policy=2", uid))
        assertNull("a row without a policy says nothing", MagiskGrant.parsePolicy("uid=$uid|until=0", uid))
    }

    @Test
    fun anAllowThatEndsIsNotAnAllowWithNoEnd() {
        val ending = MagiskGrant.parsePolicy("uid=$uid|policy=2|until=1900000000", uid)!!
        assertFalse(ending.allowed)
        assertTrue("until 1900000000" in ending.describe())
        assertEquals("ask each time", MagiskGrant.Policy(uid, MagiskGrant.ASK, 0L).describe())
        assertEquals("policy 9", MagiskGrant.Policy(uid, 9, 0L).describe())
    }

    // --- grant() -----------------------------------------------------------------------------------------------

    @Test
    fun aRowReadBackAsAllowIsAGrant() {
        val runner = answering("row now:\nuid=$uid|policy=2|until=0")
        val outcome = MagiskGrant.grant(runner, uid)
        assertTrue(outcome.granted)
        assertTrue(outcome.lines.single().contains("allowed with no end date"))
        assertEquals("one command was run, as the Shizuku user", 1, runner.asked.size)
        assertTrue("REPLACE INTO policies" in runner.asked.single()[2])
    }

    @Test
    fun nothingIsClaimedWhenTheRowIsNotAllow() {
        val denied = MagiskGrant.grant(answering("uid=$uid|policy=1|until=0"), uid)
        assertFalse(denied.granted)
        assertTrue(denied.lines.single().contains("denied"))
    }

    @Test
    fun nothingIsClaimedWhenMagiskPrintsNoRow() {
        val outcome = MagiskGrant.grant(answering("Error: no such table: policies"), uid)
        assertFalse(outcome.granted)
        assertTrue(outcome.lines.first().contains("not confirmed"))
        assertTrue("what Magisk printed is shown", outcome.lines.any { "no such table" in it })
    }

    @Test
    fun noMagiskProgramIsSaidPlainly() {
        val outcome = MagiskGrant.grant(answering(MagiskGrant.NO_MAGISK, exitCode = 3), uid)
        assertFalse(outcome.granted)
        assertTrue(outcome.lines.single().contains("only works with Magisk"))
    }

    @Test
    fun aCommandThatCouldNotStartOrTimedOutIsNotAGrant() {
        val noStart = MagiskGrant.grant(answering("", exitCode = null, startError = "Shizuku is not running"), uid)
        assertFalse(noStart.granted)
        assertTrue("Shizuku is not running" in noStart.lines.single())

        val slow = MagiskGrant.grant(answering("", exitCode = null, timedOut = true), uid)
        assertFalse(slow.granted)
        assertTrue("did not answer" in slow.lines.single())
    }

    // --- status() ----------------------------------------------------------------------------------------------

    @Test
    fun theStatusSaysWhyTheAppIsNotInTheSuperuserListWhenThereIsNoRow() {
        val lines = MagiskGrant.status(
            answering("binary: /debug_ramdisk/magisk\nrow for uid $uid:\nrows in all: 0"),
            uid,
        )
        assertTrue(lines.any { it.startsWith("binary:") })
        assertTrue(lines.last().contains("never recorded an answer"))
        assertTrue(lines.last().contains("not in the Superuser list"))
    }

    @Test
    fun theStatusEchoesWhatMagiskPrintedAndReadsTheRow() {
        val allowed = MagiskGrant.status(answering("uid=$uid|policy=2|until=0|logging=1|notification=1"), uid)
        assertTrue(allowed.first().startsWith("uid=$uid"))
        assertTrue(allowed.last().contains("allows this app"))

        val denied = MagiskGrant.status(answering("uid=$uid|policy=1|until=0"), uid)
        assertTrue(denied.last().contains("says denied"))
    }

    @Test
    fun theStatusExplainsAMissingProgramATimeoutAndASystemUserId() {
        assertTrue(MagiskGrant.status(answering(MagiskGrant.NO_MAGISK), uid).single().contains("KernelSU or APatch"))
        assertTrue(MagiskGrant.status(answering("", null, startError = "boom"), uid).single().contains("boom"))
        assertTrue(MagiskGrant.status(answering("x"), 1000).single().contains("not an app user id"))
        val stopped = MagiskGrant.status(answering("binary: /x", null, timedOut = true), uid)
        assertTrue(stopped.first().contains("stopped after"))
    }

    @Test
    fun theOutputIsCutToAReadableLength() {
        val long = (1..200).joinToString("\n") { "line $it " + "x".repeat(400) }
        val lines = MagiskGrant.status(answering(long), uid)
        assertTrue("at most 24 echoed lines and the reading", lines.size <= 26)
        assertTrue(lines.all { it.length <= 400 })
    }

    // --- Magisk's "Superuser access" setting -------------------------------------------------------------------

    @Test
    fun theAccessSettingIsReadAndNamed() {
        assertEquals(2, MagiskGrant.parseRootAccess("access setting:\nkey=root_access|value=2"))
        assertEquals(3, MagiskGrant.parseRootAccess("key=zygisk|value=1\nkey=root_access|value=3"))
        assertNull(MagiskGrant.parseRootAccess("key=zygisk|value=1"))
        assertNull(MagiskGrant.parseRootAccess(""))
        assertEquals("disabled", MagiskGrant.accessName(0))
        assertEquals("apps only", MagiskGrant.accessName(1))
        assertEquals("ADB only", MagiskGrant.accessName(2))
        assertEquals("apps and ADB", MagiskGrant.accessName(3))
        assertEquals("setting 7", MagiskGrant.accessName(7))
    }

    @Test
    fun onlyAppsOnlyAndAppsAndAdbLetAnAppUseRoot() {
        assertTrue(MagiskGrant.appsMayUseRoot(1))
        assertTrue(MagiskGrant.appsMayUseRoot(3))
        assertTrue("a missing row is Magisk's default", MagiskGrant.appsMayUseRoot(null))
        assertFalse(MagiskGrant.appsMayUseRoot(0))
        assertFalse(MagiskGrant.appsMayUseRoot(2))
    }

    @Test
    fun theGrantScriptAlsoReadsTheAccessSetting() {
        assertTrue("SELECT key,value FROM settings WHERE key='root_access'" in MagiskGrant.grantScript(uid))
    }

    @Test
    fun aRowThatAllowsIsNotAGrantWhenMagiskDoesNotLetAppsUseRoot() {
        val adbOnly = MagiskGrant.grant(
            answering("row now:\nuid=$uid|policy=2|until=0\naccess setting:\nkey=root_access|value=2"),
            uid,
        )
        assertFalse("the app would still get no root, so root is not retried", adbOnly.granted)
        assertTrue("ADB only" in adbOnly.lines.single())
        assertTrue("Superuser access" in adbOnly.lines.single())

        val disabled = MagiskGrant.grant(
            answering("uid=$uid|policy=2|until=0\nkey=root_access|value=0"),
            uid,
        )
        assertFalse(disabled.granted)
        assertTrue("disabled" in disabled.lines.single())
    }

    @Test
    fun anAppsOnlyOrAppsAndAdbSettingLeavesTheGrantStanding() {
        listOf(1, 3).forEach { value ->
            val outcome = MagiskGrant.grant(answering("uid=$uid|policy=2|until=0\nkey=root_access|value=$value"), uid)
            assertTrue("value $value", outcome.granted)
        }
        assertTrue("no row in the settings table is the default", MagiskGrant.grant(answering("uid=$uid|policy=2|until=0"), uid).granted)
    }

    @Test
    fun theStatusSaysWhenTheAccessSettingKeepsAppsOut() {
        val lines = MagiskGrant.status(answering("uid=$uid|policy=2|until=0\nkey=root_access|value=2"), uid)
        assertTrue(lines.any { "Superuser access setting is \"ADB only\"" in it && "whatever their row says" in it })
        assertTrue("the row itself is still read", lines.last().contains("allows this app"))
        val fine = MagiskGrant.status(answering("uid=$uid|policy=2|until=0\nkey=root_access|value=3"), uid)
        assertFalse(fine.any { "Superuser access setting" in it })
    }
}
