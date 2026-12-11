package dev.bluehouse.enablevolte

/**
 * The report sections that come from the phone's own commands (`dumpsys`, `cmd phone`, `logcat -b radio`),
 * run as the Shizuku user. They only read. The commands print a lot and in formats nobody promises, so
 * each one is cut down to the lines that say something about 5G, registration or carrier settings, and
 * the identifiers a line may carry are removed again when the whole report is rendered.
 */
object ShellDiagnostics {
    private const val WAIT_MS = 15_000L
    private const val OUTPUT_LIMIT = 1_500_000
    private const val LINE_WIDTH = 360
    private const val HELP_LINES = 260
    private const val CONFIG_LINES = 150
    private const val REGISTRY_LINES = 120
    private const val DUMP_LINES = 140
    private const val RADIO_LOG_LINES = 110
    private const val IMS_LINES = 60
    private const val PHONE_DUMP_LINES = 150
    private const val NETWORK_TYPE_LINES = 20
    private const val TIMELINE_LINES = 40

    /** Settings worth showing from `cc get-value` and `dumpsys carrier_config`. */
    val INTERESTING_KEY = Regex(
        "(?i)5g|(^|_)nr(_|$)|vonr|volte|vowifi|wfc|endc|nsa|(^|_)sa(_|$)|lte_plus|enhanced_4g|show_4g|network_type|ims_",
    )

    /** Lines of `dumpsys telephony.registry` that say what the radio is doing. */
    val REGISTRY_LINE = Regex(
        "(?i)mServiceState|mDataConnectionState|mDataConnectionNetworkType|TelephonyDisplayInfo|" +
            "mPreciseDataConnectionState|mSrvccState|mCellInfo|mPhysicalChannelConfig|NrCapabilit|" +
            "accessNetworkTechnology|nrState|nrFrequencyRange|mDataActivity|isDataEnabled|overrideNetwork",
    )

    /** Lines of the radio log about 5G registration, standalone or non-standalone, rejections and network-type requests. */
    val RADIO_LOG_LINE = Regex(
        "(?i)\\b(5GMM|5GS|5G|NR|SA|NSA|EN-?DC|NGC|reject(?:ed|ion)?|cause|PreferredNetworkType|NetworkTypeBitmap|" +
            "AllowedNetworkTypes|RadioCapability|VoNR|IMS_?REG\\w*|REGISTRATION_STATE|TelephonyDisplayInfo|NetworkTypeController|" +
            "isNrAvailable|isEnDcAvailable)\\b",
    )

    /** Lines that may carry a person's location, number or message and are never copied into the report. */
    val PRIVATE_LINE = Regex(
        "(?i)cell_?info|cell_?location|latitude|longitude|incomingnumber|phone_?number|\\bmNumber\\b|\\bsms\\b|\\bdial\\b|" +
            "\\bpdu\\b|call_?list|getCurrentCalls|\\bmms\\b|contact",
    )

    val IMS_LINE = Regex("(?i)regist|mmtel|vonr|\\bnr\\b|capabilit|ims state|imsregistration")

    /** Lines of `dumpsys phone` about the allowed network types, the 5G state machine and the carrier's 5G modes. */
    val PHONE_DUMP_LINE = Regex(
        "(?i)AllowedNetworkTypes|PreferredNetworkType|NetworkTypeController|DisplayInfoController|NrAvailab|" +
            "isNrAdvanced|OverrideNetworkType|NrState|NrFrequency|CarrierNr|VoNr|isNrSa|standalone",
    )

    /** One command and how its output is cut down. */
    class Probe(
        val title: String,
        val script: String,
        val timeoutMs: Long = WAIT_MS,
        val shape: (String) -> List<String>,
    )

    /** The commands to run for the SIM in [slot] (the first slot when it is not known). */
    fun probes(slot: Int?): List<Probe> {
        val sim = (slot ?: 0).coerceIn(0, 9)
        return listOf(
            Probe("Shizuku shell: who it runs as", IDENTITY_SCRIPT) { plain(it) },
            Probe("Shizuku shell: carrier settings printed by `cmd phone cc get-value` (slot $sim)", "cmd phone cc get-value -s $sim") {
                configLines(it)
            },
            Probe("Shizuku shell: what `cmd phone` offers on this ROM", "cmd phone help") { head(it, HELP_LINES) },
            Probe("Shizuku shell: radio state from dumpsys telephony.registry", "dumpsys telephony.registry") { registryLines(it) },
            Probe("Shizuku shell: carrier settings from dumpsys carrier_config", "dumpsys carrier_config") { dumpLines(it) },
            Probe("Shizuku shell: IMS state from dumpsys telephony_ims", "dumpsys telephony_ims") { imsLines(it) },
            Probe(
                "Shizuku shell: allowed network types and the 5G state machine from dumpsys phone",
                "dumpsys phone",
            ) { phoneDumpLines(it) },
            Probe("Shizuku shell: allowed network types by `cmd phone` (slot $sim)", "cmd phone get-allowed-network-types-for-users -s $sim") {
                head(it, NETWORK_TYPE_LINES)
            },
            Probe(
                "Shizuku shell: 5G lines of the radio log",
                "logcat -b radio -d -v threadtime -t 12000",
            ) { radioLogLines(it) },
        )
    }

    private val IDENTITY_SCRIPT =
        """
        echo "id: ${'$'}(id)"
        echo "selinux context: ${'$'}(cat /proc/self/attr/current 2>&1)"
        echo "sdk: ${'$'}(getprop ro.build.version.sdk)"
        echo "cmd phone: ${'$'}(cmd phone help 2>&1 | head -n 1)"
        """.trimIndent()

    /** Runs one probe through [runner] and turns what it printed into a report section. */
    fun run(runner: CommandRunner, probe: Probe): DiagnosticsSection = DiagnosticsReport.section(probe.title) {
        val result = runner.run(ShizukuShell.script(probe.script), probe.timeoutMs, OUTPUT_LIMIT)
        describe(probe, result)
    }

    /** The section's lines for a finished (or failed) command; separate from [run] so it can be tested without a process. */
    fun describe(probe: Probe, result: CommandResult): List<String> = buildList {
        result.startError?.let { error("the command could not start: $it") }
        if (result.timedOut) add("(stopped after ${probe.timeoutMs / 1000} s; what it had printed by then is used)")
        result.exitCode?.takeIf { it != 0 }?.let { add("(exit code $it)") }
        val shaped = probe.shape(result.output)
        when {
            shaped.isNotEmpty() -> addAll(shaped)
            result.output.isBlank() -> add("(it printed nothing)")
            else -> add("(${result.output.lines().size} lines came out, none of them about this)")
        }
    }

    // --- Cutting the output down -----------------------------------------------------------------------------------

    private fun plain(text: String): List<String> = text.lines().filter { it.isNotBlank() }.map { clip(it) }

    fun head(text: String, count: Int): List<String> {
        val lines = text.lines().filter { it.isNotBlank() }
        val more = if (lines.size > count) listOf("… ${lines.size - count} more lines not shown") else emptyList()
        return lines.take(count).map { clip(it) } + more
    }

    /** The first lines as printed, so the format shows, then every line about 5G, VoNR, VoLTE and the icons. */
    fun configLines(text: String): List<String> {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return emptyList()
        val first = lines.take(3)
        val matching = lines.drop(3).filter { INTERESTING_KEY.containsMatchIn(it) }.take(CONFIG_LINES)
        return (first + matching).map { clip(it) } + "(${lines.size} lines in all)"
    }

    fun registryLines(text: String): List<String> = text.lines()
        .map { it.trim() }
        .filter { REGISTRY_LINE.containsMatchIn(it) && !PRIVATE_LINE.containsMatchIn(it) }
        .distinct()
        .take(REGISTRY_LINES)
        .map { clip(it) }

    fun dumpLines(text: String): List<String> = text.lines()
        .map { it.trim() }
        .filter { INTERESTING_KEY.containsMatchIn(it) }
        .distinct()
        .take(DUMP_LINES)
        .map { clip(it) }

    fun phoneDumpLines(text: String): List<String> = text.lines()
        .map { it.trim() }
        .filter { PHONE_DUMP_LINE.containsMatchIn(it) && !PRIVATE_LINE.containsMatchIn(it) }
        .distinct()
        .take(PHONE_DUMP_LINES)
        .map { clip(it) }

    fun imsLines(text: String): List<String> = text.lines()
        .map { it.trim() }
        .filter { IMS_LINE.containsMatchIn(it) && !PRIVATE_LINE.containsMatchIn(it) }
        .distinct()
        .take(IMS_LINES)
        .map { clip(it) }

    /**
     * The 5G changes the Field Test already knows how to read out of this log, then the newest lines about 5G or
     * registration, without anything that places or names a person.
     */
    fun radioLogLines(text: String): List<String> {
        val timeline = RadioLogDigest.nrTimeline(text, TIMELINE_LINES)
        val matching = text.lines()
            .filter { RADIO_LOG_LINE.containsMatchIn(it) && !PRIVATE_LINE.containsMatchIn(it) }
            .takeLast(RADIO_LOG_LINES)
            .map { clip(it.trim()) }
        return buildList {
            if (timeline.isNotEmpty()) {
                add("5G changes found in the log, oldest first:")
                timeline.forEach { add("  ${clip(it)}") }
            }
            if (matching.isNotEmpty()) {
                add("Lines about 5G, registration and network-type requests, newest last:")
                matching.forEach { add("  $it") }
            }
        }
    }

    private fun clip(line: String): String = if (line.length <= LINE_WIDTH) line else line.take(LINE_WIDTH) + " …"
}
