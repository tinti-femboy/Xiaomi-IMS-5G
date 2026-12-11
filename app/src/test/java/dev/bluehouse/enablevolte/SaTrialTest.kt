package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaTrialTest {
    private val original = NetworkTypeMasks.LTE or NetworkTypeMasks.LTE_CA or NetworkTypeMasks.NR
    private val slot = 1

    /** A phone that answers `cmd phone` the way the platform's source says it does, and remembers what it was asked. */
    private class FakePhone(var mask: Long, private val slot: Int) : CommandRunner {
        val writes = mutableListOf<Long>()
        val scripts = mutableListOf<String>()
        var timerStarted = false
        var timerCancelled = false
        var timerFails = false
        var readOutput: String? = null
        var readExit = 0

        /** After this many writes the phone says "completed" and changes nothing. */
        var writesTaken = Int.MAX_VALUE

        var writeReply = "set-allowed-network-types-for-users completed"

        override fun run(argv: List<String>, timeoutMs: Long, maxChars: Int): CommandResult {
            val text = argv[2]
            scripts += text
            return when {
                SaTrialScripts.TOKEN in text && "sleep" in text ->
                    if (timerFails) {
                        CommandResult("cannot write the token", 1)
                    } else {
                        timerStarted = true
                        CommandResult(SaTrialScripts.TIMER_STARTED, 0)
                    }
                "rm -f ${SaTrialScripts.TOKEN}" in text -> {
                    timerCancelled = true
                    CommandResult("", 0)
                }
                "get-allowed-network-types-for-users" in text ->
                    CommandResult(readOutput ?: NetworkTypeMasks.names(mask), readExit)
                "set-allowed-network-types-for-users" in text -> {
                    val wanted = java.lang.Long.parseLong(Regex("-s $slot ([01]+)").find(text)!!.groupValues[1], 2)
                    writes += wanted
                    if (writes.size <= writesTaken && "failed" !in writeReply) mask = wanted
                    CommandResult(writeReply, 0)
                }
                else -> CommandResult("", 127)
            }
        }
    }

    private class MemoryStore : SaTrialStore {
        var pending: SaTrialPending? = null
        override fun read() = pending
        override fun save(pending: SaTrialPending) {
            this.pending = pending
        }

        override fun clear() {
            pending = null
        }
    }

    private val inService5g = SaObservation(true, "NR")
    private val onLte = SaObservation(true, "LTE")
    private val noService = SaObservation(false, null)

    private fun trial(
        phone: FakePhone,
        store: SaTrialStore,
        observations: List<SaObservation>,
        log: List<String> = emptyList(),
        sleeps: MutableList<Long> = mutableListOf(),
        progress: MutableList<String> = mutableListOf(),
        carrierNote: String? = null,
    ): SaTrial {
        var next = 0
        return SaTrial(
            runner = phone,
            store = store,
            observe = { observations[minOf(next++, observations.size - 1)] },
            radioLog = { log },
            sleep = { sleeps += it },
            now = { 1_000L },
            progress = { progress += it },
            carrierNote = carrierNote,
        )
    }

    @Test
    fun standaloneWorkedWhenThePhoneRegistersOnFiveGAloneAndTheSettingComesBack() {
        val phone = FakePhone(original, slot)
        val store = MemoryStore()
        val progress = mutableListOf<String>()
        val result = trial(phone, store, listOf(noService, noService, inService5g, inService5g), progress = progress).run(2, slot)

        assertEquals(SaTrialVerdict.SA_WORKED, result.verdict)
        assertTrue(result.restored)
        assertEquals("the setting is the one it was", original, phone.mask)
        assertEquals("5G only first, then the old setting", listOf(NetworkTypeMasks.NR, original), phone.writes)
        assertTrue(phone.timerStarted)
        assertTrue("the timer is stopped once the setting is verified", phone.timerCancelled)
        assertNull("nothing is left to finish", store.pending)
        assertTrue(result.lines.any { it.startsWith("Standalone 5G WORKED") })
        assertTrue(result.lines.any { "back: LTE|LTE_CA|NR" in it })
        assertTrue(progress.any { "5G only" in it })
    }

    @Test
    fun theTimerIsRunningBeforeTheFirstChangeIsMade() {
        val phone = FakePhone(original, slot)
        trial(phone, MemoryStore(), listOf(inService5g, inService5g)).run(2, slot)
        val timerAt = phone.scripts.indexOfFirst { SaTrialScripts.TOKEN in it && "sleep" in it }
        val firstWriteAt = phone.scripts.indexOfFirst { "set-allowed-network-types-for-users" in it && "sleep" !in it }
        assertTrue(timerAt >= 0)
        assertTrue("the timer ($timerAt) comes before the write ($firstWriteAt)", timerAt < firstWriteAt)
    }

    @Test
    fun noStandaloneWhenThePhoneNeverRegistersAndTheRadioLogSaysWhy() {
        val phone = FakePhone(original, slot)
        val store = MemoryStore()
        val log = listOf(
            "12-11 09:01:02.000 1 1 D RILJ: unrelated",
            "12-11 09:01:03.000 1 1 D QCRIL: 5GMM registration rejected, cause #7 5GS services not allowed",
        )
        val sleeps = mutableListOf<Long>()
        val result = trial(phone, store, listOf(noService), log = log, sleeps = sleeps).run(2, slot, durationSeconds = 10)

        assertEquals(SaTrialVerdict.NO_SA, result.verdict)
        assertTrue(result.restored)
        assertEquals(original, phone.mask)
        assertNull(store.pending)
        assertEquals("a sample every two seconds for ten", 5, sleeps.size)
        assertTrue(result.lines.any { it.startsWith("No standalone 5G") })
        assertTrue(result.lines.any { "cause #7" in it })
        assertFalse(result.lines.any { "unrelated" in it })
    }

    @Test
    fun withoutAnyRadioLogLineTheModemIsSaidToHaveNeverTried() {
        val phone = FakePhone(original, slot)
        val result = trial(phone, MemoryStore(), listOf(noService)).run(2, slot, durationSeconds = 4)
        assertEquals(SaTrialVerdict.NO_SA, result.verdict)
        assertTrue(result.lines.any { "probably never tried" in it })
    }

    @Test
    fun a4gRegistrationDoesNotCountAsStandalone() {
        val phone = FakePhone(original, slot)
        val result = trial(phone, MemoryStore(), listOf(onLte)).run(2, slot, durationSeconds = 6)
        assertEquals(SaTrialVerdict.NO_SA, result.verdict)
    }

    @Test
    fun oneReadingOnFiveGIsNotEnoughButTwoInARowAre() {
        val phone = FakePhone(original, slot)
        val single = trial(phone, MemoryStore(), listOf(inService5g, onLte, inService5g, onLte)).run(2, slot, durationSeconds = 8)
        assertEquals(SaTrialVerdict.NO_SA, single.verdict)
        val pair = trial(FakePhone(original, slot), MemoryStore(), listOf(onLte, inService5g, inService5g)).run(2, slot, durationSeconds = 8)
        assertEquals(SaTrialVerdict.SA_WORKED, pair.verdict)
    }

    @Test
    fun anObservationThatThrowsCountsAsNoAnswerAndTheTestStillEnds() {
        val phone = FakePhone(original, slot)
        val result = SaTrial(
            runner = phone,
            store = MemoryStore(),
            observe = { error("telephony is gone") },
            sleep = {},
            now = { 0L },
        ).run(2, slot, durationSeconds = 4)
        assertEquals(SaTrialVerdict.NO_READING, result.verdict)
        assertEquals(original, phone.mask)
    }

    @Test
    fun aTestThatNeverSawThePhoneSaysSoInsteadOfBlamingTheModem() {
        val phone = FakePhone(original, slot)
        val store = MemoryStore()
        val result = trial(phone, store, listOf(SaObservation(null, null)), log = emptyList()).run(2, slot, durationSeconds = 6)
        assertEquals(SaTrialVerdict.NO_READING, result.verdict)
        val text = result.lines.joinToString("\n")
        assertTrue("shows nothing either way" in text)
        assertTrue("Phone permission" in text)
        assertFalse("never tried" in text)
        assertFalse("No standalone 5G" in text)
        // Still put back, and the note is gone.
        assertEquals(original, phone.mask)
        assertNull(store.pending)
        assertTrue(result.restored)
    }

    @Test
    fun oneReadingThatSaysNoServiceIsAnAnswerSoTheVerdictIsNoSaAfterAll() {
        val phone = FakePhone(original, slot)
        val result = trial(phone, MemoryStore(), listOf(SaObservation(null, null), noService)).run(2, slot, durationSeconds = 6)
        assertEquals(SaTrialVerdict.NO_SA, result.verdict)
    }

    @Test
    fun theRadioLogIsStillShownWhenThePhoneCouldNotBeRead() {
        val phone = FakePhone(original, slot)
        val result = trial(
            phone,
            MemoryStore(),
            listOf(SaObservation(null, null)),
            log = listOf("12-11 08:00:01.000 I RIL: 5GMM registration reject cause 7"),
        ).run(2, slot, durationSeconds = 4)
        assertEquals(SaTrialVerdict.NO_READING, result.verdict)
        assertTrue(result.lines.any { "5GMM registration reject cause 7" in it })
    }

    @Test
    fun aRomThatPrintsNothingForASuccessfulWriteIsStillJudgedByTheReadBack() {
        val phone = FakePhone(original, slot).apply { writeReply = "" }
        val result = trial(phone, MemoryStore(), listOf(onLte, inService5g, inService5g)).run(2, slot, durationSeconds = 8)
        assertEquals(SaTrialVerdict.SA_WORKED, result.verdict)
        assertEquals(listOf(NetworkTypeMasks.NR, original), phone.writes)
        assertEquals(original, phone.mask)
    }

    @Test
    fun nothingIsChangedWhenTheCurrentSettingCannotBeRead() {
        val phone = FakePhone(original, slot).apply {
            readOutput = "cc: Permission denied."
            readExit = 255
        }
        val store = MemoryStore()
        val result = trial(phone, store, listOf(inService5g)).run(2, slot)
        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertTrue(phone.writes.isEmpty())
        assertFalse(phone.timerStarted)
        assertNull(store.pending)
        assertTrue(result.lines.single().contains("could not be read"))
    }

    @Test
    fun aSettingThatCannotBeRebuiltExactlyIsNeverWrittenBack() {
        val phone = FakePhone(original, slot).apply { readOutput = "LTE|SOMETHING_NEW" }
        val result = trial(phone, MemoryStore(), listOf(inService5g)).run(2, slot)
        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertTrue(phone.writes.isEmpty())
    }

    @Test
    fun aPhoneThatDoesNotAllowFiveGIsToldToRunFixFiveGFirst() {
        val phone = FakePhone(NetworkTypeMasks.LTE or NetworkTypeMasks.bit(16), slot)
        val result = trial(phone, MemoryStore(), listOf(inService5g)).run(2, slot)
        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertTrue(result.lines.single().contains("Run Fix 5G first"))
        assertTrue(phone.writes.isEmpty())
    }

    @Test
    fun aPhoneAlreadyOnFiveGOnlyHasNothingToTest() {
        val phone = FakePhone(NetworkTypeMasks.NR, slot)
        val result = trial(phone, MemoryStore(), listOf(inService5g)).run(2, slot)
        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertTrue(phone.writes.isEmpty())
        assertTrue(result.lines.single().contains("already set to 5G only"))
    }

    @Test
    fun nothingIsChangedWhenTheSafetyTimerCannotStart() {
        val phone = FakePhone(original, slot).apply { timerFails = true }
        val store = MemoryStore()
        val result = trial(phone, store, listOf(inService5g)).run(2, slot)
        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertTrue(phone.writes.isEmpty())
        assertNull(store.pending)
        assertTrue(result.lines.single().contains("safety timer could not be started"))
    }

    @Test
    fun aPhoneThatDropsTheWriteIsLeftAsItWasAndSaysSo() {
        val phone = FakePhone(original, slot).apply { writesTaken = 0 }
        val store = MemoryStore()
        val result = trial(phone, store, listOf(inService5g)).run(2, slot)
        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertEquals(original, phone.mask)
        assertTrue(result.restored)
        assertNull(store.pending)
        assertTrue(result.lines.any { "did not accept 5G only" in it })
    }

    @Test
    fun aPhoneThatRefusesTheWriteIsNotTestedEither() {
        val phone = FakePhone(original, slot).apply { writeReply = "set-allowed-network-types-for-users failed" }
        val result = trial(phone, MemoryStore(), listOf(inService5g)).run(2, slot)
        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertEquals(original, phone.mask)
    }

    @Test
    fun aRestoreThatCannotBeConfirmedKeepsTheNoteAndSaysHowToFixItByHand() {
        // The phone takes the 5G-only write, then ignores every later one.
        val phone = FakePhone(original, slot).apply { writesTaken = 1 }
        val store = MemoryStore()
        val result = trial(phone, store, listOf(noService)).run(2, slot, durationSeconds = 4)

        assertFalse(result.restored)
        assertNotNull("the note stays so the next start of the app can finish it", store.pending)
        assertEquals(original, store.pending!!.original)
        assertFalse("the timer must keep running when the restore is not confirmed", phone.timerCancelled)
        assertTrue(result.lines.any { "could NOT be confirmed" in it })
        assertTrue(result.lines.any { "Preferred network type" in it })
        assertEquals("four tries to put it back", 1 + 4, phone.writes.size)
    }

    @Test
    fun anEarlierUnfinishedTestIsFinishedBeforeAnotherStarts() {
        val phone = FakePhone(NetworkTypeMasks.NR, slot)
        val store = MemoryStore().apply { pending = SaTrialPending(2, slot, original, 5L) }
        val result = trial(phone, store, listOf(inService5g)).run(2, slot)

        assertEquals(SaTrialVerdict.NOT_RUN, result.verdict)
        assertTrue(result.restored)
        assertEquals(original, phone.mask)
        assertNull(store.pending)
        assertFalse("no new test was started", phone.timerStarted)
        assertTrue(result.lines.first().contains("never finished"))
    }

    @Test
    fun restoringWritesTheOriginalAndOnlyAVerifiedRestoreClearsTheNote() {
        val phone = FakePhone(NetworkTypeMasks.NR, slot)
        val store = MemoryStore().apply { pending = SaTrialPending(2, slot, original, 5L) }
        val lines = trial(phone, store, emptyList()).restore(store.pending!!)

        assertEquals(original, phone.mask)
        assertNull(store.pending)
        assertTrue(phone.timerCancelled)
        assertTrue(lines.single().contains("LTE|LTE_CA|NR"))
    }

    @Test
    fun anInterruptedTestStillPutsTheSettingBack() {
        val phone = FakePhone(original, slot)
        val store = MemoryStore()
        var calls = 0
        val result = SaTrial(
            runner = phone,
            store = store,
            observe = { onLte },
            sleep = { if (++calls == 3) throw InterruptedException() },
            now = { 0L },
        ).run(2, slot, durationSeconds = 20)
        Thread.interrupted() // the test's own thread must not stay interrupted

        assertEquals(original, phone.mask)
        assertTrue(result.restored)
        assertNull(store.pending)
        assertTrue(result.lines.any { "interrupted" in it })
    }

    @Test
    fun theScriptsUseTheDocumentedCommandsAndClampTheSlot() {
        assertEquals("cmd phone get-allowed-network-types-for-users -s 1", SaTrialScripts.read(1))
        assertEquals("cmd phone get-allowed-network-types-for-users -s 9", SaTrialScripts.read(99))
        assertEquals("cmd phone get-allowed-network-types-for-users -s 0", SaTrialScripts.read(-3))
        assertEquals(
            "cmd phone set-allowed-network-types-for-users -s 1 10000000000000000000",
            SaTrialScripts.write(1, NetworkTypeMasks.NR),
        )
    }

    @Test
    fun theTimerScriptWritesTheTokenKeepsNoOutputOpenAndRestoresOnlyWhileTheTokenIsThere() {
        val script = SaTrialScripts.startTimer(1, original, 150)
        assertTrue(script.contains("echo 1 > ${SaTrialScripts.TOKEN}"))
        assertTrue(script.contains("sleep 150"))
        assertTrue(script.contains("if [ -e ${SaTrialScripts.TOKEN} ]; then ${SaTrialScripts.write(1, original)}; rm -f ${SaTrialScripts.TOKEN}; fi"))
        assertTrue("no output is kept open", script.contains(">/dev/null 2>&1 </dev/null &"))
        assertTrue(script.trimEnd().endsWith("echo \"${SaTrialScripts.TIMER_STARTED}\""))
    }

    @Test
    fun theTimerLengthStaysInsideSaneBounds() {
        assertTrue(SaTrialScripts.startTimer(1, original, 1).contains("sleep 20"))
        assertTrue(SaTrialScripts.startTimer(1, original, 99_999).contains("sleep 600"))
    }

    @Test
    fun theRadioLogFilterKeepsRegistrationLinesAndDropsTheRest() {
        val keep = listOf("5GMM reject cause 11", "REGISTRATION_STATE response", "NR5G SA attach", "no service")
        val drop = listOf("battery 55%", "wifi scan done")
        keep.forEach { assertTrue(it, SaTrialScripts.REJECT_LINE.containsMatchIn(it)) }
        drop.forEach { assertFalse(it, SaTrialScripts.REJECT_LINE.containsMatchIn(it)) }
    }

    @Test
    fun anObservationReadsAsAPersonWouldSayIt() {
        assertEquals("no answer", SaObservation(null, null).describe())
        assertFalse(SaObservation(null, null).answered())
        assertTrue(SaObservation(false, null).answered())
        assertTrue(SaObservation(null, "LTE").answered())
        assertEquals("no service", noService.describe())
        assertEquals("in service on LTE", onLte.describe())
        assertEquals("in service on an unknown technology", SaObservation(true, null).describe())
        assertTrue(inService5g.onNr())
        assertFalse(onLte.onNr())
        assertFalse(SaObservation(false, "NR").onNr())
    }

    // --- what the readings add: registration state, the network's refusal, 5G cells ------------------------------

    private val refused = SaObservation(
        inService = false,
        dataRat = null,
        registration = "denied",
        rejectCause = 7,
        nrCells = 2,
        nrRegistered = false,
    )

    @Test
    fun aRefusalFromTheNetworkIsNamedAndIsNotBlamedOnTheModem() {
        val phone = FakePhone(original, slot)
        val result = trial(phone, MemoryStore(), listOf(refused), carrierNote = "Telekom ties SA to a booked option.")
            .run(2, slot, durationSeconds = 6)

        assertEquals(SaTrialVerdict.NO_SA, result.verdict)
        assertTrue(result.restored)
        assertEquals(original, phone.mask)
        assertTrue(result.lines.any { "Reasons the network gave for refusing: #7 services not allowed for this SIM" in it })
        assertTrue(result.lines.any { it.startsWith("The network answered the phone's registration with a refusal: #7") })
        assertTrue(result.lines.any { "no setting on the phone can overrule it" in it })
        assertTrue("the operator's own note follows", result.lines.any { it == "Telekom ties SA to a booked option." })
        assertFalse("a refusal means the modem did try", result.lines.any { "probably never tried" in it })
    }

    @Test
    fun theOperatorNoteIsLeftOutWhenThereIsNone() {
        val result = trial(FakePhone(original, slot), MemoryStore(), listOf(refused)).run(2, slot, durationSeconds = 4)
        assertFalse(result.lines.any { "Telekom" in it })
        assertTrue(result.lines.any { "no setting on the phone can overrule it" in it })
    }

    @Test
    fun noFiveGCellsAtAllIsReportedAsNoCoverageOrNoScanning() {
        val noCells = SaObservation(false, null, registration = "searching", nrCells = 0, nrRegistered = false)
        val result = trial(FakePhone(original, slot), MemoryStore(), listOf(noCells)).run(2, slot, durationSeconds = 6)

        assertEquals(SaTrialVerdict.NO_SA, result.verdict)
        assertTrue(result.lines.any { "5G cells the modem listed: none, at any of 3 readings" in it })
        assertTrue(result.lines.any { "listed no 5G cells at any reading" in it })
        assertTrue(result.lines.any { "Packet-data registration the phone reported: searching ×3" in it })
        assertFalse(result.lines.any { "probably never tried" in it })
    }

    @Test
    fun fiveGCellsWithoutARegistrationOrARefusalAreNotBlamedOnAnything() {
        val seen = SaObservation(false, null, registration = "searching", nrCells = 3, nrRegistered = false)
        val result = trial(FakePhone(original, slot), MemoryStore(), listOf(seen)).run(2, slot, durationSeconds = 4)

        assertTrue(result.lines.any { "up to 3" in it })
        assertTrue(result.lines.any { "never registered on one, and Android reported no refusal" in it })
        assertFalse(result.lines.any { "probably never tried" in it })
        assertFalse(result.lines.any { "refusal: #" in it })
    }

    @Test
    fun theReadingsAreListedEveryTenSecondsAndRadioLogLinesStillFollow() {
        val log = listOf("12-11 09:01:03.000 1 1 D QCRIL: 5GMM registration rejected, cause #11 PLMN not allowed")
        val result = trial(FakePhone(original, slot), MemoryStore(), listOf(refused), log = log).run(2, slot, durationSeconds = 20)

        val timeline = result.lines.single { it.startsWith("Readings: ") }
        assertTrue("2 s no service (denied, refused: #7 services not allowed for this SIM, 2 5G cells listed)" in timeline)
        assertTrue("10 s no service" in timeline)
        assertTrue("20 s no service" in timeline)
        assertFalse("not every two seconds", "4 s no service" in timeline)
        assertTrue(result.lines.any { it.startsWith("What the radio log says about 5G registration") })
        assertTrue(result.lines.any { "cause #11" in it })
    }

    @Test
    fun aSessionThatWorkedStaysShortAndCarriesNoRefusalText() {
        val registered = SaObservation(true, "NR", registration = "registered (home)", nrCells = 1, nrRegistered = true)
        val result = trial(FakePhone(original, slot), MemoryStore(), listOf(registered, registered)).run(2, slot)
        assertEquals(SaTrialVerdict.SA_WORKED, result.verdict)
        assertFalse(result.lines.any { "refusal" in it })
    }

    @Test
    fun theExtraFieldsChangeNothingForAPhoneThatOnlyAnswersInServiceOrNot() {
        assertEquals("no service", SaObservation(false, null).describe())
        assertFalse(SaObservation(false, null).describe().contains("("))
        assertEquals("no answer", SaObservation(null, null).describe())
        assertFalse(SaObservation(null, null).answered())
    }

    @Test
    fun aReadingThatOnlyKnowsTheRegistrationStillCountsAsAnAnswer() {
        val onlyState = SaObservation(null, null, registration = "searching")
        assertTrue(onlyState.answered())
        assertEquals("no service state (searching)", onlyState.describe())
        assertFalse(onlyState.onNr())
    }

    @Test
    fun theDescriptionNamesTheRefusalAndCountsCellsInTheSingular() {
        val one = SaObservation(false, null, registration = "denied", rejectCause = 27, nrCells = 1)
        assertEquals(
            "no service (denied, refused: #27 N1 mode not allowed (standalone 5G not allowed for this SIM), 1 5G cell listed)",
            one.describe(),
        )
        assertEquals("no service (no 5G cells listed)", SaObservation(false, null, nrCells = 0).describe())
        assertEquals("a cause of 0 is no cause", "no service", SaObservation(false, null, rejectCause = 0).describe())
    }
}
