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
     * is rarely seen on consumer SIMs. Telekom's own pages (read on 2026-12-10) sell its standalone
     * 5G, "5G+", as the free 5G+ Ultra option: a current MagentaMobil tariff, a phone on Telekom's
     * supported list and an app that uses it. That gate is on Telekom's side, so a phone with every
     * local setting open can still stay on 4G or 5G NSA. The pages say nothing on plain SA for all.
     */
    val TELEKOM_DE = CarrierProfile(
        id = "telekom-de",
        name = "Telekom Deutschland",
        country = "DE",
        plmns = setOf("26201", "26206"),
        consumerSa = true,
        networkNote = "Telekom offers standalone 5G (its \"5G+\") as the 5G+ Ultra option. Its pages ask for a current " +
            "MagentaMobil tariff, a phone on its supported-device list and an app that uses it. This app opens every " +
            "setting on the phone, but it cannot book the option, add a phone to Telekom's list or change the modem's " +
            "carrier profile.",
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
