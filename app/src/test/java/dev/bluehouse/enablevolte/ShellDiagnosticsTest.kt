package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
