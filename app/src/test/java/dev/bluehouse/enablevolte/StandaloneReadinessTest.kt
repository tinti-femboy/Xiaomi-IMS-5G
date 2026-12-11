package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StandaloneReadinessTest {
    private val openGates = listOf(
        NrGate("User", readable = true, lteAllowed = true, nrAllowed = true),
        NrGate("Carrier", readable = true, lteAllowed = true, nrAllowed = true),
    )

    /** Defaults describe a phone on 4G with every local setting open, registered on Telekom. */
    private fun inputs(
        inService: Boolean = true,
        dataRat: String = "LTE",
        nrState: Int = 0,
        servingNrBands: List<Int> = emptyList(),
        visibleNrBands: List<Int> = emptyList(),
        gates: List<NrGate> = openGates,
        carrierNsa: Boolean = true,
        carrierSa: Boolean = true,
        voNrEnabled: Boolean? = true,
        imsRegistered: Boolean = true,
        imsReadable: Boolean = true,
        rejectCause: Int? = null,
        registeredPlmn: String? = "26201",
        simPlmn: String? = "26201",
        nrAvailable: Boolean? = null,
        endcAvailable: Boolean? = null,
        serviceState: String? = null,
    ) = StandaloneInputs(
        inService = inService, dataRat = dataRat, nrState = nrState, servingNrBands = servingNrBands,
        visibleNrBands = visibleNrBands, nrAvailable = nrAvailable, endcAvailable = endcAvailable, gates = gates,
        carrierNsa = carrierNsa, carrierSa = carrierSa, voNrEnabled = voNrEnabled, imsRegistered = imsRegistered, imsReadable = imsReadable,
        imsTransport = "NR", rejectCause = rejectCause, registeredPlmn = registeredPlmn, simPlmn = simPlmn,
        serviceState = serviceState,
    )

    private fun StandaloneReadiness.finding(titlePart: String) = findings.firstOrNull { it.title.contains(titlePart) }

    @Test
    fun dataOnNrIsStandaloneAndNamesTheBand() {
        val result = StandaloneReadinessRules.evaluate(inputs(dataRat = "NR", servingNrBands = listOf(78)))
        assertEquals(StandaloneVerdict.SA_CONNECTED, result.verdict)
        assertTrue(result.headline.contains("standalone"))
        assertTrue(result.summary.contains("n78"))
        assertFalse(result.fixableHere)
    }

    @Test
    fun anLteAnchorWithASecondaryNrCellIsNsaNotSa() {
        val result = StandaloneReadinessRules.evaluate(inputs(dataRat = "LTE", nrState = 3))
        assertEquals(StandaloneVerdict.NSA_CONNECTED, result.verdict)
        assertFalse(result.phoneBlocksSa)
        assertTrue(result.summary.contains("Every setting on the phone allows standalone"))
        assertFalse(result.fixableHere)
    }

    @Test
    fun nsaWithStandaloneMissingFromTheCarrierConfigIsFixable() {
        val result = StandaloneReadinessRules.evaluate(inputs(dataRat = "LTE", nrState = 3, carrierSa = false))
        assertEquals(StandaloneVerdict.NSA_CONNECTED, result.verdict)
        assertTrue(result.phoneBlocksSa)
        assertTrue(result.fixableHere)
    }

    @Test
    fun aCarrierConfigWithoutSaBlocksStandalone() {
        val result = StandaloneReadinessRules.evaluate(inputs(carrierSa = false))
        assertEquals(StandaloneVerdict.PHONE_BLOCKS_SA, result.verdict)
        assertTrue(result.fixableHere)
        assertEquals(FindingTone.BAD, result.finding("leave out SA")?.tone)
        assertTrue(result.summary.startsWith("Carrier settings leave out SA"))
        assertTrue(result.nextSteps.first().contains("Fix 5G"))
    }

    @Test
    fun aConfigWithNoFiveGAtAllSaysSo() {
        val result = StandaloneReadinessRules.evaluate(inputs(carrierNsa = false, carrierSa = false))
        assertTrue(result.finding("leave out SA")!!.detail.contains("no 5G at all"))
    }

    @Test
    fun aClosedNetworkTypeReasonNamesItself() {
        val gates = listOf(
            NrGate("User", readable = true, lteAllowed = true, nrAllowed = true),
            NrGate("Carrier", readable = true, lteAllowed = true, nrAllowed = false),
            NrGate("Power", readable = true, lteAllowed = true, nrAllowed = false),
        )
        val result = StandaloneReadinessRules.evaluate(inputs(gates = gates))
        assertEquals(StandaloneVerdict.PHONE_BLOCKS_SA, result.verdict)
        assertEquals(FindingTone.BAD, result.finding("5G blocked by Carrier, Power")?.tone)
        assertTrue(result.summary.contains("5G is blocked by Carrier, Power"))
    }

    @Test
    fun a4gOnlyMaskIsAWarningNotABlockOnStandalone() {
        val gates = listOf(NrGate("User", readable = true, lteAllowed = false, nrAllowed = true))
        val result = StandaloneReadinessRules.evaluate(inputs(gates = gates))
        assertEquals(StandaloneVerdict.PHONE_OPEN_NOT_ON_SA, result.verdict)
        assertEquals(FindingTone.WARNING, result.finding("4G blocked by User")?.tone)
    }

    @Test
    fun unreadableMasksAreReportedAsUnknownAndDoNotBlock() {
        val gates = listOf(NrGate("User", readable = false, lteAllowed = false, nrAllowed = false))
        val result = StandaloneReadinessRules.evaluate(inputs(gates = gates))
        assertFalse(result.phoneBlocksSa)
        assertEquals(StandaloneVerdict.PHONE_OPEN_NOT_ON_SA, result.verdict)
        assertEquals(FindingTone.INFO, result.finding("not readable")?.tone)
    }

    @Test
    fun everythingOpenOn4gPointsAtCoverageModemOrNetworkAndNeverClaimsAFix() {
        val result = StandaloneReadinessRules.evaluate(inputs())
        assertEquals(StandaloneVerdict.PHONE_OPEN_NOT_ON_SA, result.verdict)
        assertFalse(result.fixableHere)
        assertTrue(result.summary.contains("coverage, the modem's carrier profile or the network's own device rules"))
        assertTrue(result.nextSteps.any { it.contains("SA only") })
        assertTrue(result.nextSteps.any { it.contains("airplane mode") })
        assertTrue(result.nextSteps.any { it.contains("Test standalone 5G") && it.contains("refusal reason") })
        assertTrue(result.nextSteps.any { it.startsWith("Restart modem") && it.contains("writes nothing to the modem") })
    }

    @Test
    fun noServiceIsNotBlamedOnFiveG() {
        val result = StandaloneReadinessRules.evaluate(inputs(inService = false, carrierSa = false))
        assertEquals(StandaloneVerdict.NO_SERVICE, result.verdict)
        assertFalse(result.fixableHere)
    }

    @Test
    fun aMissingTechnologyReadingIsUnknownWhenTheGatesAreOpen() {
        assertEquals(StandaloneVerdict.UNKNOWN, StandaloneReadinessRules.evaluate(inputs(dataRat = "Unknown")).verdict)
        assertEquals(
            StandaloneVerdict.PHONE_BLOCKS_SA,
            StandaloneReadinessRules.evaluate(inputs(dataRat = "Unknown", carrierSa = false)).verdict,
        )
    }

    @Test
    fun voiceFindingsFollowVoNrAndIms() {
        assertEquals(FindingTone.GOOD, StandaloneReadinessRules.evaluate(inputs(voNrEnabled = true)).finding("VoNR")?.tone)
        assertEquals(FindingTone.WARNING, StandaloneReadinessRules.evaluate(inputs(voNrEnabled = false)).finding("VoNR")?.tone)
        assertEquals(FindingTone.INFO, StandaloneReadinessRules.evaluate(inputs(voNrEnabled = null)).finding("VoNR")?.tone)
        assertEquals(FindingTone.WARNING, StandaloneReadinessRules.evaluate(inputs(imsRegistered = false)).finding("IMS")?.tone)
    }

    @Test
    fun anImsAnswerThatCameBackEmptyIsNotReportedAsAnUnregisteredIms() {
        val unreadable = StandaloneReadinessRules.evaluate(inputs(imsRegistered = false, imsReadable = false))
        assertEquals(FindingTone.INFO, unreadable.finding("IMS registration not readable")?.tone)
        assertNull(unreadable.finding("IMS not registered"))
        // A readable "no" is still a warning, and a "yes" is still good.
        assertEquals(FindingTone.WARNING, StandaloneReadinessRules.evaluate(inputs(imsRegistered = false, imsReadable = true)).finding("IMS not registered")?.tone)
        assertNull(StandaloneReadinessRules.evaluate(inputs(imsRegistered = true, imsReadable = false)).finding("IMS registration not readable"))
    }

    @Test
    fun aRejectCauseIsShownOnlyWhenTheNetworkActuallyRejected() {
        assertNotNull(StandaloneReadinessRules.evaluate(inputs(rejectCause = 15)).finding("reject cause 15"))
        assertNull(StandaloneReadinessRules.evaluate(inputs(rejectCause = 0)).finding("reject cause"))
        assertNull(StandaloneReadinessRules.evaluate(inputs(rejectCause = null)).finding("reject cause"))
    }

    @Test
    fun fiveGCellsAreReportedAsEvidenceNotAsProofOfStandalone() {
        val seen = StandaloneReadinessRules.evaluate(inputs(visibleNrBands = listOf(28, 78))).finding("5G cells seen")
        assertEquals("n28 · n78. This does not show whether they are standalone or NSA cells.", seen?.detail)
        assertNotNull(StandaloneReadinessRules.evaluate(inputs()).finding("No 5G cells reported"))
        assertEquals("n78", StandaloneReadinessRules.evaluate(inputs(servingNrBands = listOf(78))).finding("Serving 5G band")?.detail)
    }

    @Test
    fun theTelekomNoteAppearsForTelekomOnly() {
        val telekom = StandaloneReadinessRules.evaluate(inputs())
        assertEquals("telekom-de", telekom.carrier?.id)
        assertEquals(CarrierProfiles.TELEKOM_DE.networkNote, telekom.finding("Telekom Deutschland network")!!.detail)

        val other = StandaloneReadinessRules.evaluate(inputs(registeredPlmn = "26202", simPlmn = "26202"))
        assertNull(other.carrier)
        // The carrier finding is titled "<name> network"; the network-type policy finding must not be mistaken for it.
        assertTrue(other.findings.none { it.title.endsWith(" network") })
    }

    @Test
    fun theReportLinesStartWithTheHeadlineAndListEveryStep() {
        val result = StandaloneReadinessRules.evaluate(inputs())
        val lines = result.toReportLines()
        assertEquals("Standalone 5G check: ${result.headline}", lines.first())
        assertEquals(result.nextSteps.size, lines.count { it.startsWith("  Next ") })
        assertEquals(result.findings.size, lines.count { it.startsWith("  [") })
    }

    @Test
    fun anUnreadableServiceStateIsNotReportedAsNoService() {
        val result = StandaloneReadinessRules.evaluate(inputs(inService = false, dataRat = "Unknown", serviceState = "Unknown"))
        assertEquals(StandaloneVerdict.UNKNOWN, result.verdict)
        assertEquals("Could not read the service state", result.headline)
        assertNotNull(result.finding("Service state not readable"))
        assertTrue(result.nextSteps.first().contains("Copy diagnostics"))
        assertFalse(result.fixableHere)
    }

    @Test
    fun anUnreadableServiceStateWithAReadableDataTechnologyStillCountsAsConnected() {
        val result = StandaloneReadinessRules.evaluate(
            inputs(inService = false, dataRat = "LTE", nrState = 3, serviceState = "Unknown"),
        )
        assertEquals(StandaloneVerdict.NSA_CONNECTED, result.verdict)
    }

    @Test
    fun aRadioThatIsOffAndEmergencyOnlyAreNamedApart() {
        val off = StandaloneReadinessRules.evaluate(inputs(inService = false, serviceState = "Radio off"))
        assertEquals(StandaloneVerdict.NO_SERVICE, off.verdict)
        assertEquals("The radio is off", off.headline)
        val emergency = StandaloneReadinessRules.evaluate(inputs(inService = false, serviceState = "Emergency only"))
        assertEquals(StandaloneVerdict.NO_SERVICE, emergency.verdict)
        assertEquals("Emergency calls only", emergency.headline)
    }

    @Test
    fun outOfServiceAndAMissingServiceStateKeepTheOldWording() {
        listOf("Out of service", null).forEach { state ->
            val result = StandaloneReadinessRules.evaluate(inputs(inService = false, serviceState = state))
            assertEquals(StandaloneVerdict.NO_SERVICE, result.verdict)
            assertEquals("No cellular service", result.headline)
        }
    }
}
