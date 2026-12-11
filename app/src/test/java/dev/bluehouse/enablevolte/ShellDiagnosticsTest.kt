package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ShellDiagnosticsTest {
    private fun probe(shape: (String) -> List<String>) = ShellDiagnostics.Probe("title", "true", shape = shape)

    @Test
    fun configLinesKeepTheFirstLinesAsPrintedThenOnlyTheInterestingKeys() {
        val text = listOf(
            "carrier_config values for sub 2",
            "key_a = 1",
            "key_b = 2",
            "vonr_enabled_bool = true",
            "unrelated_thing = 3",
            "carrier_nr_availabilities_int_array = [1, 2]",
        ).joinToString("\n")
        assertEquals(
            listOf(
                "carrier_config values for sub 2",
                "key_a = 1",
                "key_b = 2",
                "vonr_enabled_bool = true",
                "carrier_nr_availabilities_int_array = [1, 2]",
                "(6 lines in all)",
            ),
            ShellDiagnostics.configLines(text),
        )
        assertTrue(ShellDiagnostics.configLines("\n  \n").isEmpty())
    }

    @Test
    fun registryLinesKeepTheRadioStateOnceAndDropAnythingThatPlacesAPerson() {
        val text = listOf(
            "mServiceState={Operator=Telekom.de, mDataRegState=0}",
            "mCellInfo=[CellInfoLte:{mCellIdentity=1}]",
            "mServiceState={cellLocation latitude=52.5}",
            "mDataConnectionNetworkType=20",
            "unrelated line",
            "mDataConnectionNetworkType=20",
        ).joinToString("\n")
        assertEquals(
            listOf("mServiceState={Operator=Telekom.de, mDataRegState=0}", "mDataConnectionNetworkType=20"),
            ShellDiagnostics.registryLines(text),
        )
    }

    @Test
    fun theCarrierConfigDumpAndTheImsDumpAreCutDownToTheirInterestingLines() {
        assertEquals(
            listOf("carrier_volte_available_bool = true", "vonr_enabled_bool = true", "carrier_volte_available_bool = true"),
            ShellDiagnostics.dumpLines("x = 1\ncarrier_volte_available_bool = true\n  vonr_enabled_bool = true\ncarrier_volte_available_bool = true"),
        )
        assertEquals(
            listOf("MmTel registration: registered over LTE"),
            ShellDiagnostics.imsLines("unrelated\nMmTel registration: registered over LTE\nphone_number=+49170"),
        )
    }

    @Test
    fun thePhoneDumpIsCutDownToNetworkTypesAndTheFiveGStateMachine() {
        val text = listOf(
            "Phone: mAllowedNetworkTypesForReasons={0=0x2b8f0, 2=0x2b8f0}",
            "mPhoneId=1 mSomethingElse=3",
            "NetworkTypeController[1]: mCurrentState=connected_mmwave isNrAdvanced=false",
            "CarrierNrAvailabilities=[1, 2]",
            "contact=someone",
            "Phone: mAllowedNetworkTypesForReasons={0=0x2b8f0, 2=0x2b8f0}",
        ).joinToString("\n")
        assertEquals(
            listOf(
                "Phone: mAllowedNetworkTypesForReasons={0=0x2b8f0, 2=0x2b8f0}",
                "NetworkTypeController[1]: mCurrentState=connected_mmwave isNrAdvanced=false",
                "CarrierNrAvailabilities=[1, 2]",
            ),
            ShellDiagnostics.phoneDumpLines(text),
        )
    }

    @Test
    fun theRadioLogGivesTheFiveGTimelineFirstAndThenTheMatchingLinesWithoutPrivateOnes() {
        val log = listOf(
            "11-03 22:00:20.600  3391  3391 D SST-0   : combine mChannelNumber=400 domain=PS isNrAvailable = true isEnDcAvailable = true",
            "11-03 22:00:21.000  3391  3391 D RILJ    : [0123]< SET_PREFERRED_NETWORK_TYPE_BITMAP reject cause=7",
            "11-03 22:00:22.000  3391  3391 D RILJ    : getCurrentCalls number=+491701234567 cause=1",
            "11-03 22:00:23.000  3391  3391 D Other   : nothing here",
        ).joinToString("\n")
        val lines = ShellDiagnostics.radioLogLines(log)
        assertEquals("5G changes found in the log, oldest first:", lines.first())
        assertTrue(lines.any { it.contains("NR advertised=true, EN-DC available=true") })
        assertTrue(lines.any { it.contains("Lines about 5G, registration and network-type requests, newest last:") })
        assertTrue(lines.any { it.contains("SET_PREFERRED_NETWORK_TYPE_BITMAP") })
        assertTrue(lines.none { it.contains("491701234567") || it.contains("nothing here") })
    }

    @Test
    fun anEmptyRadioLogGivesNoLinesSoTheSectionSaysSo() {
        assertTrue(ShellDiagnostics.radioLogLines("").isEmpty())
        assertEquals(
            listOf("(it printed nothing)"),
            ShellDiagnostics.describe(probe { ShellDiagnostics.radioLogLines(it) }, CommandResult("", 0)),
        )
    }

    @Test
    fun aCommandThatCouldNotStartIsAnErrorForTheSectionToReport() {
        val failure = runCatching {
            ShellDiagnostics.describe(probe { listOf(it) }, CommandResult("", null, startError = "IOException: nope"))
        }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.contains("nope"))
    }

    @Test
    fun theSectionSaysWhenACommandTimedOutOrExitedWithAnError() {
        val timedOut = ShellDiagnostics.describe(probe { listOf(it) }, CommandResult("partial", null, timedOut = true))
        assertEquals("(stopped after 15 s; what it had printed by then is used)", timedOut.first())
        assertEquals("partial", timedOut.last())
        val failed = ShellDiagnostics.describe(probe { listOf(it) }, CommandResult("oops", 3))
        assertEquals(listOf("(exit code 3)", "oops"), failed)
    }

    @Test
    fun outputThatHasNothingAboutThisIsCountedInsteadOfDumped() {
        val lines = ShellDiagnostics.describe(probe { ShellDiagnostics.registryLines(it) }, CommandResult("foo\nbar", 0))
        assertEquals(listOf("(2 lines came out, none of them about this)"), lines)
    }

    @Test
    fun aVeryLongLineIsCutAndAHelpTextKeepsOnlyItsFirstLines() {
        val long = ShellDiagnostics.head("x".repeat(1_000), 5).single()
        assertTrue(long.length < 400)
        assertTrue(long.endsWith(" …"))
        val help = ShellDiagnostics.head((1..400).joinToString("\n") { "line $it" }, 260)
        assertEquals(261, help.size)
        assertEquals("… 140 more lines not shown", help.last())
    }

    @Test
    fun theProbesAskForTheSlotOfTheSimAndStayInsideTheAllowedSlots() {
        val probes = ShellDiagnostics.probes(1, userBuild = false)
        assertTrue(probes.all { it.title.startsWith("Shizuku shell:") })
        assertTrue(probes.any { it.script == "cmd phone cc get-value -s 1" })
        assertTrue(probes.any { it.script == "cmd phone get-allowed-network-types-for-users -s 1" })
        assertTrue(probes.any { it.script.startsWith("logcat -b radio") })
        assertTrue(ShellDiagnostics.probes(null, userBuild = false).any { it.script == "cmd phone cc get-value -s 0" })
        assertTrue(ShellDiagnostics.probes(99, userBuild = false).any { it.script == "cmd phone cc get-value -s 9" })
    }

    @Test
    fun aUserBuildGetsAnExplanationInsteadOfACommandAndroidWillRefuse() {
        val probes = ShellDiagnostics.probes(1, userBuild = true)
        assertTrue(probes.none { it.script.contains("cc get-value") })
        val note = probes.single { it.script.startsWith("echo 'Not run: Android refuses `cmd phone cc`") }
        assertTrue(note.title.contains("cmd phone cc"))
        // The network-type read does not depend on the build type.
        assertTrue(probes.any { it.script == "cmd phone get-allowed-network-types-for-users -s 1" })
    }

    @Test
    fun everyProbeHasItsOwnTitleSoOneSectionCannotHideAnother() {
        val titles = ShellDiagnostics.probes(1, userBuild = false).map { it.title }
        assertEquals(titles.size, titles.toSet().size)
        assertTrue(titles.any { it.contains("modem carrier profiles") })
        assertTrue(titles.any { it.contains("network-mode settings") })
        assertTrue(titles.any { it.contains("Qualcomm and Xiaomi") })
    }

    @Test
    fun theCarrierConfigDumpKeepsTheLinesThatNameThePhoneAndSubscription() {
        val text = listOf(
            "Phone Id = 0, subId = 1",
            "carrier_volte_available_bool = false",
            "Phone Id = 1, subId = 2",
            "carrier_volte_available_bool = true",
            "unrelated = 3",
        ).joinToString("\n")
        assertEquals(
            listOf(
                "Phone Id = 0, subId = 1",
                "carrier_volte_available_bool = false",
                "Phone Id = 1, subId = 2",
                "carrier_volte_available_bool = true",
            ),
            ShellDiagnostics.dumpLines(text),
        )
    }

    // --- the probes only read ---------------------------------------------------------------------------------

    private val allScripts: List<Pair<String, String>>
        get() = (ShellDiagnostics.probes(1, userBuild = false) + ShellDiagnostics.probes(1, userBuild = true))
            .map { it.title to it.script }
            .distinct()

    /** The commands that would change a file, a setting or a process, as a shell would see them. */
    private val writingCommand = Regex(
        "(?i)(^|[;&|(\\s])(rm|mv|cp|dd|chmod|chown|chcon|mount|umount|kill|killall|reboot|setprop|resetprop|insmod|rmmod|" +
            "tee|truncate|mkdir|touch|ln|sed\\s+-i)\\s",
    )

    /** A redirect to a file; `2>&1`, `>/dev/null` and `2>/dev/null` change nothing. */
    private val redirectToFile = Regex("(?<![<>&0-9])[0-9]?>{1,2}\\s*(?!&|/dev/null)[^\\s&|;)]")

    @Test
    fun noProbeWritesAnythingOrRunsAChangingCommand() {
        allScripts.forEach { (title, script) ->
            assertFalse("\"$title\" runs a changing command", writingCommand.containsMatchIn(script))
            assertFalse("\"$title\" redirects into a file", redirectToFile.containsMatchIn(script))
            assertFalse("\"$title\" changes a setting", Regex("settings\\s+(put|delete)").containsMatchIn(script))
            assertFalse("\"$title\" writes to the carrier config", Regex("cc\\s+(set-value|clear-values|set-values)").containsMatchIn(script))
        }
    }

    @Test
    fun theModemProfileProbeLooksInTheUsualPlacesAndInTheMountNamespaceOfInit() {
        val script = ShellDiagnostics.MODEM_PROFILE_SCRIPT
        listOf("/readonly/firmware/image", "/vendor/firmware_mnt/image", "/firmware/image").forEach { assertTrue(it in script) }
        assertTrue("nsenter -t 1 -m" in script)
        assertTrue("oem_sw.txt" in script)
        assertTrue("it says what it could not read, and why", "/proc/1/ns/mnt" in script && "/proc/mounts" in script)
    }

    @Test
    fun theQualcommProbeReadsMethodNamesOnlyAndSaysWhenItCannotUnpack() {
        val script = ShellDiagnostics.QTI_METHODS_SCRIPT
        assertTrue("unzip -p" in script)
        assertTrue("grep -a -o" in script)
        assertTrue("Nr" in script && "5g" in script)
        assertTrue("unzip is not available" in script)
        assertTrue("com.qti.phone" in script)
    }

    @Test
    fun theNewProbesCarryTheirOwnTitlesAndLongerWaits() {
        val probes = ShellDiagnostics.probes(1, userBuild = false)
        val profile = probes.single { it.title.contains("modem carrier profiles") }
        val qti = probes.single { it.title.contains("Qualcomm telephony calls about 5G modes") }
        assertTrue(profile.timeoutMs > 15_000L)
        assertTrue(qti.timeoutMs > profile.timeoutMs)
        val shown = ShellDiagnostics.head((1..300).joinToString("\n") { "m$it" }, 140)
        assertEquals(141, shown.size)
        assertEquals("… 160 more lines not shown", shown.last())
    }

    @Test
    fun theMagiskLogProbeOnlyReadsTheLogAndSaysWhenItHoldsNothing() {
        val script = ShellDiagnostics.MAGISK_LOG_SCRIPT
        assertTrue("logcat -d" in script)
        assertTrue("magisk" in script && "su: " in script)
        assertTrue("tail -n 60" in script)
        assertTrue("The log holds no line from Magisk or su." in script)
        // `logcat -c` would clear the log and `-G` would resize its buffer: neither is a read.
        listOf(" -c", " --clear", " -G", " -S", " --rotate").forEach { assertFalse("the log probe uses$it", it in script) }
    }

    @Test
    fun theMagiskLogProbeIsInTheReportOnEveryBuildTypeAndKeepsItsLinesBounded() {
        listOf(false, true).forEach { userBuild ->
            val probe = ShellDiagnostics.probes(1, userBuild = userBuild).single { it.title.contains("Magisk's daemon") }
            assertTrue(probe.title.contains("read only"))
            assertEquals(ShellDiagnostics.MAGISK_LOG_SCRIPT, probe.script)
            val shown = probe.shape((1..200).joinToString("\n") { "log line $it" })
            assertEquals(61, shown.size)
            assertEquals("log line 1", shown.first())
            assertTrue(shown.last().contains("more lines not shown"))
        }
    }

    /** The scripts are written for Android's shell, but a syntax slip shows up in any shell: check with the ones this machine has. */
    @Test
    fun everyProbeScriptIsValidShell() {
        val shells = listOf("/bin/sh", "/bin/bash", "/usr/bin/bash", "/bin/dash").map(::File).filter { it.canExecute() }.distinctBy { it.canonicalPath }
        assumeTrue("no shell to check with", shells.isNotEmpty())
        val dir = java.nio.file.Files.createTempDirectory("probe-syntax").toFile()
        try {
            allScripts.forEachIndexed { index, (title, script) ->
                val file = File(dir, "probe$index.sh").apply { writeText(script) }
                shells.forEach { shell ->
                    val process = ProcessBuilder(shell.path, "-n", file.path).redirectErrorStream(true).start()
                    val said = process.inputStream.bufferedReader().readText()
                    assertEquals("\"$title\" in ${shell.path}: $said", 0, process.waitFor())
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
