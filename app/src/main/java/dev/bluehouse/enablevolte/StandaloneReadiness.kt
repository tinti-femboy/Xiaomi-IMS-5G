package dev.bluehouse.enablevolte

/** One allowed-network-type reason (User, Power, Carrier, ...), reduced to what the SA check reads. */
data class NrGate(
    val label: String,
    /** False when the phone would not report this reason's mask. */
    val readable: Boolean,
    val lteAllowed: Boolean,
    val nrAllowed: Boolean,
)

/** Everything the standalone-5G check looks at, as plain values so the rules can be tested. */
data class StandaloneInputs(
    val inService: Boolean,
    /** Android's name for the data technology: "NR" is standalone, "LTE" may carry NSA. */
    val dataRat: String,
    /** `NetworkRegistrationInfo.getNrState()`: 3 means the 4G anchor has a 5G secondary cell. */
    val nrState: Int,
    val servingNrBands: List<Int>,
    val visibleNrBands: List<Int>,
    val nrAvailable: Boolean?,
    val endcAvailable: Boolean?,
    val gates: List<NrGate>,
    /** The carrier configuration lists 5G NSA / 5G SA as available. */
    val carrierNsa: Boolean,
    val carrierSa: Boolean,
    /** `KEY_VONR_ENABLED_BOOL`; null where Android has no such key (before Android 14). */
    val voNrEnabled: Boolean?,
    val imsRegistered: Boolean,
    val imsTransport: String,
    val rejectCause: Int?,
    val registeredPlmn: String?,
    val simPlmn: String?,
    /**
     * Android's word for the service state: "In service", "Out of service", "Emergency only", "Radio off" or
     * "Unknown" when the phone would not say. Null leaves the decision to [inService].
     */
    val serviceState: String? = null,
    /**
     * False when the reply that said whether IMS is registered cannot be trusted, because another reading from the same
     * route had to be taken from elsewhere. An unreadable answer must not read as "not registered".
     */
    val imsReadable: Boolean = true,
)

enum class StandaloneVerdict {
    /** The data connection is on NR. */
    SA_CONNECTED,

    /** 5G runs on a 4G anchor. */
    NSA_CONNECTED,
    NO_SERVICE,

    /** A setting on the phone keeps standalone off; Fix 5G can open it. */
    PHONE_BLOCKS_SA,

    /** Every setting on the phone allows standalone, yet the phone is not on it. */
    PHONE_OPEN_NOT_ON_SA,
    UNKNOWN,
}

enum class FindingTone { GOOD, WARNING, BAD, INFO }

data class StandaloneFinding(
    val tone: FindingTone,
    val title: String,
    val detail: String,
)

data class StandaloneReadiness(
    val verdict: StandaloneVerdict,
    val headline: String,
    val summary: String,
    val findings: List<StandaloneFinding>,
    val nextSteps: List<String>,
    val carrier: CarrierProfile?,
    /** A local setting, not the modem or the network, is what holds standalone back. */
    val phoneBlocksSa: Boolean,
) {
    /** Fix 5G helps only when the phone itself is the blocker. */
    val fixableHere: Boolean
        get() = phoneBlocksSa && verdict != StandaloneVerdict.SA_CONNECTED && verdict != StandaloneVerdict.NO_SERVICE

    /** Plain text for a shared field-test report. */
    fun toReportLines(): List<String> = buildList {
        add("Standalone 5G check: $headline")
        add("  $summary")
        findings.forEach { add("  [${it.tone.name}] ${it.title}: ${it.detail}") }
        nextSteps.forEachIndexed { index, step -> add("  Next ${index + 1}: $step") }
    }
}

object StandaloneReadinessRules {
    private const val NR_STATE_CONNECTED = 3
    private const val SERVICE_UNREADABLE = "Unknown"
    private val READABLE_DATA_RATS = setOf("NR", "LTE")
    private const val UNREADABLE_SERVICE_SUMMARY =
        "Android did not return the phone's service state, so 5G standalone cannot be judged yet. " +
            "This is not the same as having no service."

    fun evaluate(input: StandaloneInputs): StandaloneReadiness {
        val carrier = CarrierProfiles.forNetworks(input.registeredPlmn, input.simPlmn)
        val readable = input.gates.filter { it.readable }
        val nrClosed = readable.filter { !it.nrAllowed }
        val lteClosed = readable.filter { !it.lteAllowed }
        val phoneBlocksSa = !input.carrierSa || nrClosed.isNotEmpty()
        val serviceUnreadable = input.serviceState.equals(SERVICE_UNREADABLE, ignoreCase = true)
        // An unreadable service state with a readable data technology still shows the phone is connected.
        val connected = input.inService || (serviceUnreadable && input.dataRat in READABLE_DATA_RATS)
        val verdict = when {
            !connected && serviceUnreadable -> StandaloneVerdict.UNKNOWN
            !connected -> StandaloneVerdict.NO_SERVICE
            input.dataRat == "NR" -> StandaloneVerdict.SA_CONNECTED
            input.dataRat == "LTE" && input.nrState == NR_STATE_CONNECTED -> StandaloneVerdict.NSA_CONNECTED
            phoneBlocksSa -> StandaloneVerdict.PHONE_BLOCKS_SA
            input.dataRat.equals("Unknown", ignoreCase = true) -> StandaloneVerdict.UNKNOWN
            else -> StandaloneVerdict.PHONE_OPEN_NOT_ON_SA
        }

        val findings = buildList {
            if (serviceUnreadable) {
                add(
                    StandaloneFinding(
                        FindingTone.WARNING,
                        "Service state not readable",
                        "Android returned nothing for the phone's service state, so the rest is read without it.",
                    ),
                )
            }
            add(
                if (input.carrierSa) {
                    StandaloneFinding(FindingTone.GOOD, "Carrier settings allow SA", "The carrier configuration lists 5G standalone.")
                } else {
                    StandaloneFinding(
                        FindingTone.BAD,
                        "Carrier settings leave out SA",
                        if (input.carrierNsa) {
                            "The carrier configuration lists 5G NSA only. Fix 5G adds standalone."
                        } else {
                            "The carrier configuration lists no 5G at all. Fix 5G adds NSA and SA."
                        },
                    )
                },
            )
            add(
                when {
                    readable.isEmpty() -> StandaloneFinding(
                        FindingTone.INFO,
                        "Network-type policy not readable",
                        "The phone did not report which network types are allowed.",
                    )
                    nrClosed.isNotEmpty() -> StandaloneFinding(
                        FindingTone.BAD,
                        "5G blocked by ${nrClosed.joinToString { it.label }}",
                        "These allowed-network-type reasons leave 5G out. Fix 5G adds it back; Undo restores the old masks.",
                    )
                    else -> StandaloneFinding(
                        FindingTone.GOOD,
                        "5G allowed by the network-type policy",
                        "Checked: ${readable.joinToString { it.label }}.",
                    )
                },
            )
            if (lteClosed.isNotEmpty() && nrClosed.isEmpty()) {
                add(
                    StandaloneFinding(
                        FindingTone.WARNING,
                        "4G blocked by ${lteClosed.joinToString { it.label }}",
                        "5G NSA and a fall back to 4G for calls need 4G allowed.",
                    ),
                )
            }
            add(
                when (input.voNrEnabled) {
                    true -> StandaloneFinding(FindingTone.GOOD, "Voice over 5G (VoNR) is on", "Calls can stay on 5G.")
                    false -> StandaloneFinding(
                        FindingTone.WARNING,
                        "VoNR is off",
                        "On standalone 5G, calls need VoNR or a fall back to 4G. Fix 5G turns VoNR on.",
                    )
                    null -> StandaloneFinding(FindingTone.INFO, "VoNR setting not available", "Android 14 or later has it.")
                },
            )
            add(
                when {
                    input.imsRegistered -> StandaloneFinding(FindingTone.GOOD, "IMS registered", "Over ${input.imsTransport}.")
                    !input.imsReadable -> StandaloneFinding(
                        FindingTone.INFO,
                        "IMS registration not readable",
                        "Android's answer for this came back empty, so it says nothing about whether IMS is registered. " +
                            "Copy diagnostics on Home shows the raw reading.",
                    )
                    else -> StandaloneFinding(
                        FindingTone.WARNING,
                        "IMS not registered",
                        "Calls over VoLTE or VoNR need it. Restart IMS, or look at the VoLTE check.",
                    )
                },
            )
            val rejectCause = input.rejectCause
            if (rejectCause != null && rejectCause > 0) {
                add(
                    StandaloneFinding(
                        FindingTone.WARNING,
                        "Network reject cause $rejectCause",
                        "The network refused a registration step. Note the number if you ask for help.",
                    ),
                )
            }
            add(
                when {
                    input.servingNrBands.isNotEmpty() -> StandaloneFinding(
                        FindingTone.INFO,
                        "Serving 5G band",
                        input.servingNrBands.joinToString(" · ") { "n$it" },
                    )
                    input.visibleNrBands.isNotEmpty() -> StandaloneFinding(
                        FindingTone.INFO,
                        "5G cells seen",
                        input.visibleNrBands.joinToString(" · ") { "n$it" } +
                            ". This does not show whether they are standalone or NSA cells.",
                    )
                    else -> StandaloneFinding(
                        FindingTone.INFO,
                        "No 5G cells reported",
                        "The phone often hides 5G cells while it is on 4G, so this alone proves nothing.",
                    )
                },
            )
            add(
                StandaloneFinding(
                    FindingTone.INFO,
                    "4G cell offers 5G NSA",
                    when {
                        input.endcAvailable == true -> "Yes (EN-DC available)."
                        input.nrAvailable == true -> "NR is available but EN-DC is not."
                        input.endcAvailable == false || input.nrAvailable == false -> "No."
                        else -> "Not reported."
                    },
                ),
            )
            carrier?.let { add(StandaloneFinding(FindingTone.INFO, "${it.name} network", it.networkNote)) }
        }

        val (headline, summary) = headlineAndSummary(verdict, input, phoneBlocksSa, nrClosed, serviceUnreadable)
        return StandaloneReadiness(
            verdict = verdict,
            headline = headline,
            summary = summary,
            findings = findings,
            nextSteps = nextSteps(verdict, serviceUnreadable),
            carrier = carrier,
            phoneBlocksSa = phoneBlocksSa,
        )
    }

    private fun headlineAndSummary(
        verdict: StandaloneVerdict,
        input: StandaloneInputs,
        phoneBlocksSa: Boolean,
        nrClosed: List<NrGate>,
        serviceUnreadable: Boolean,
    ): Pair<String, String> {
        val rest = "what is left is coverage, the modem's carrier profile or the network's own device rules"
        val servingBands = input.servingNrBands.joinToString(" · ") { "n$it" }
        val blockers = listOfNotNull(
            "carrier settings leave out SA".takeIf { !input.carrierSa },
            nrClosed.takeIf { it.isNotEmpty() }?.joinToString(prefix = "5G is blocked by ") { it.label },
        ).joinToString("; ").replaceFirstChar { it.uppercase() }
        return when (verdict) {
            StandaloneVerdict.SA_CONNECTED -> "Connected to 5G standalone" to
                "Data is on NR${if (servingBands.isEmpty()) "" else " ($servingBands)"}. That is 5G SA, not 5G on a 4G anchor."
            StandaloneVerdict.NSA_CONNECTED -> "On 5G NSA, not standalone" to
                if (phoneBlocksSa) {
                    "The phone's own settings do not allow standalone yet. Fix 5G opens them."
                } else {
                    "5G is running on a 4G anchor. Every setting on the phone allows standalone, so $rest."
                }
            StandaloneVerdict.NO_SERVICE -> when (input.serviceState?.lowercase()) {
                "radio off" -> "The radio is off" to "Airplane mode is on, or the radio was switched off. Turn it back on first."
                "emergency only" -> "Emergency calls only" to
                    "The SIM is not registered on the network. Check that it is active and not locked."
                else -> "No cellular service" to "Check the SIM and that the radio is on before looking at 5G."
            }
            StandaloneVerdict.PHONE_BLOCKS_SA -> "The phone is blocking 5G standalone" to
                "$blockers. Fix 5G opens these."
            StandaloneVerdict.PHONE_OPEN_NOT_ON_SA -> "Phone side is open, not on standalone yet" to
                "The phone is on ${input.dataRat} and every setting on it allows standalone 5G, so $rest."
            StandaloneVerdict.UNKNOWN -> if (serviceUnreadable) {
                "Could not read the service state" to UNREADABLE_SERVICE_SUMMARY
            } else {
                "Standalone 5G state unknown" to "The phone did not report which technology its data uses."
            }
        }
    }

    private fun nextSteps(verdict: StandaloneVerdict, serviceUnreadable: Boolean): List<String> = when {
        serviceUnreadable && verdict == StandaloneVerdict.UNKNOWN -> listOf(
            "On Home, tap Copy diagnostics and send it: it records the exact reason the state could not be read.",
            "Check that the SIM is active and the radio is on, then run this check again.",
        )
        else -> nextSteps(verdict)
    }

    private fun nextSteps(verdict: StandaloneVerdict): List<String> = when (verdict) {
        StandaloneVerdict.SA_CONNECTED -> listOf("Nothing to fix. If calls misbehave, look at the VoNR and IMS lines above.")
        StandaloneVerdict.NO_SERVICE -> listOf("Check the SIM and airplane mode, then run this check again.")
        StandaloneVerdict.PHONE_BLOCKS_SA -> listOf(
            "Tap Fix 5G on this device, then run this check again.",
            "Undo in Controls puts the network-type and 5G settings back.",
        )
        StandaloneVerdict.NSA_CONNECTED,
        StandaloneVerdict.PHONE_OPEN_NOT_ON_SA,
        StandaloneVerdict.UNKNOWN,
        -> listOf(
            "Switch airplane mode on for ten seconds, or restart the phone, so the modem registers again with the new settings.",
            "Try where the operator's 5G coverage is strong; standalone can cover less area than 4G.",
            "In Bands, the SA only mode makes the modem try standalone alone. If it finds no service there, the limit is the " +
                "modem's carrier profile or the network, not these settings. Switch back to Automatic afterwards.",
            "On Home, tap Test standalone 5G (about a minute): it allows only 5G, watches the registration and keeps what the " +
                "phone and the network said, including the network's refusal reason if there is one. Then Copy diagnostics.",
            "Restart modem on Home makes the modem pick its carrier profile for the SIM again. It writes nothing to the modem.",
            "Save a field-test report if you want help reading the result.",
        )
    }
}
