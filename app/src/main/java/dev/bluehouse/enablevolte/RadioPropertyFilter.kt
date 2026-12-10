package dev.bluehouse.enablevolte

/**
 * Which `getprop` lines the root diagnostics keep for a shared report. Reading a property changes
 * nothing; this only decides what is shown. What the app may write stays a fixed, much shorter
 * list in the root service.
 */
object RadioPropertyFilter {
    /** Matches one line of `getprop` output, such as `[gsm.version.baseband]: [...]`. */
    val RADIO_PROPERTY = Regex(
        "(?i)^\\[(?:" +
            // The SIM, the serving network and the modem as Android reports them.
            "gsm\\.(?:operator|sim\\.operator)\\.(?:numeric|iso-country)|" +
            "gsm\\.version\\.baseband|" +
            // Radio and IMS settings from Google's and Qualcomm's vendor code.
            "persist\\.(?:radio|vendor\\.radio|vendor\\.ril|vendor\\.modem|vendor\\.ims)\\.|" +
            "ro\\.(?:baseband|build\\.expect\\.baseband|carrier|vendor\\.config\\.build_carrier|telephony\\.default_network)|" +
            "vendor\\.ril\\.(?:modem\\.cfg|sim)\\.carrier_id|vendor\\.radio\\.|ril\\.|" +
            // Which Xiaomi ROM and region this is: carrier configuration differs between regional builds.
            "ro\\.(?:miui\\.(?:ui\\.version\\.(?:name|code)|region)|mi\\.os\\.version\\.(?:name|code)|product\\.mod_device)" +
            ")",
    )
}
