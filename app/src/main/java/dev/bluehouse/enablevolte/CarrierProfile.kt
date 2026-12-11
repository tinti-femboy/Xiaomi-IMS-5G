package dev.bluehouse.enablevolte

/**
 * An operator this app has specific guidance for. Kept apart from [SriLankaCarrierProfiles],
 * which lists Sri Lankan bands for the network monitor.
 */
data class CarrierProfile(
    val id: String,
    val name: String,
    val country: String,
    /** MCC+MNC values the operator's own SIMs, and resellers on its network, register with. */
    val plmns: Set<String>,
    /**
     * The operator offers 5G standalone to customers in some form. That can still depend on an
     * option, a device list or an app, so true does not mean every phone gets it. Null when unknown.
     */
    val consumerSa: Boolean?,
    /** What the phone cannot decide on this operator's network; shown next to the SA report. */
    val networkNote: String,
)

object CarrierProfiles {
    /**
     * Telekom Deutschland. 26201 is the main code; 26206 is the same company's second code and
     * is rarely seen on consumer SIMs. "5G+" is Telekom's name for its standalone 5G. Its price list
     * and press pages (read on 2026-12-10 and 2026-12-11) tie access to a booked option (5G+ Ultra, in
     * 2025 still 5G+ Gaming), a phone on Telekom's supported list and an app that uses it. Those gates
     * are on Telekom's side, so a phone with every local setting open can still stay on 4G or 5G NSA.
     * Nothing read says whether an unlisted phone can register on SA at all; a refusal reason from the
     * network, which the standalone test records, is what would tell.
     */
    val TELEKOM_DE = CarrierProfile(
        id = "telekom-de",
        name = "Telekom Deutschland",
        country = "DE",
        plmns = setOf("26201", "26206"),
        consumerSa = true,
        networkNote = "Telekom runs its standalone 5G under the name 5G+. Its price list and press pages tie access to a " +
            "booked option (5G+ Ultra; in 2025 it was 5G+ Gaming), a phone on its supported-device list and an app that " +
            "uses it. Those gates are on Telekom's side. This app opens every setting on the phone, but it cannot book " +
            "the option, add a phone to Telekom's list or change the modem's carrier profile.",
    )

    private val all = listOf(TELEKOM_DE)

    /** The profile for a MCC+MNC string such as `26201`, or null for an operator without one. */
    fun forPlmn(plmn: String?): CarrierProfile? {
        val key = plmn?.trim().orEmpty()
        if (key.length < 5) return null
        return all.firstOrNull { key in it.plmns }
    }

    /** Prefers the network the phone is registered on, then the SIM's home network. */
    fun forNetworks(registeredPlmn: String?, simPlmn: String?): CarrierProfile? =
        forPlmn(registeredPlmn) ?: forPlmn(simPlmn)
}
