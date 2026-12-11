package dev.bluehouse.enablevolte

/**
 * Android's allowed-network-type masks (one bit per network type, `TelephonyManager.NETWORK_TYPE_BITMASK_*`) and the
 * text `cmd phone get-allowed-network-types-for-users` prints for them.
 *
 * The shell command is the one reliable way to read and write this setting on a phone where calls forwarded through
 * Shizuku come back empty, so the text has to be turned back into the exact mask. The names below are the ones
 * `TelephonyManager.getNetworkTypeName` gives (the platform prints them with `convertNetworkTypeBitmaskToString`).
 */
object NetworkTypeMasks {
    const val TYPE_LTE = 13
    const val TYPE_LTE_CA = 19
    const val TYPE_NR = 20

    /** Every network type a mask can hold, with the name the platform prints for it. */
    private val TYPES: List<Pair<Int, String>> = listOf(
        1 to "GPRS",
        2 to "EDGE",
        3 to "UMTS",
        4 to "CDMA",
        5 to "CDMA - EvDo rev. 0",
        6 to "CDMA - EvDo rev. A",
        7 to "CDMA - 1xRTT",
        8 to "HSDPA",
        9 to "HSUPA",
        10 to "HSPA",
        11 to "iDEN",
        12 to "CDMA - EvDo rev. B",
        13 to "LTE",
        14 to "CDMA - eHRPD",
        15 to "HSPA+",
        16 to "GSM",
        17 to "TD_SCDMA",
        18 to "IWLAN",
        19 to "LTE_CA",
        20 to "NR",
    )

    /** The bit for a network type: the platform's `1 << (type - 1)`. */
    fun bit(type: Int): Long = 1L shl (type - 1)

    val LTE: Long = bit(TYPE_LTE)
    val LTE_CA: Long = bit(TYPE_LTE_CA)
    val NR: Long = bit(TYPE_NR)

    fun allowsNr(mask: Long): Boolean = mask and NR != 0L

    fun allowsLte(mask: Long): Boolean = mask and LTE != 0L

    /** Only 5G, which on a phone that supports it is standalone: there is no 4G to anchor on. */
    fun isNrOnly(mask: Long): Boolean = allowsNr(mask) && mask and NR.inv() == 0L

    /** The text the platform prints for [mask], for example `LTE|LTE_CA|NR`; "UNKNOWN" when no known type is in it. */
    fun names(mask: Long): String =
        TYPES.filter { (type, _) -> mask and bit(type) != 0L }.joinToString("|") { it.second }.ifEmpty { "UNKNOWN" }

    /**
     * The mask a line of `cmd phone get-allowed-network-types-for-users` stands for, or null when the line is not a
     * list of known network types (an error, an empty answer, or "UNKNOWN"): a mask that cannot be rebuilt exactly
     * must never be written back.
     */
    fun parse(line: String): Long? {
        val text = line.trim()
        if (text.isEmpty() || text == "UNKNOWN") return null
        var mask = 0L
        for (token in text.split('|')) {
            val type = TYPES.firstOrNull { it.second == token.trim() }?.first ?: return null
            mask = mask or bit(type)
        }
        return mask.takeIf { it != 0L }
    }

    /** The argument `cmd phone set-allowed-network-types-for-users` takes: the mask written in binary. */
    fun binary(mask: Long): String = java.lang.Long.toBinaryString(mask)
}
