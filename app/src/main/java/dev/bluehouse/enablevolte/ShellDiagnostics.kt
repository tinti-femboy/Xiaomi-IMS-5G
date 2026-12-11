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
    private const val DUMP_LINES = 400
    private const val RADIO_LOG_LINES = 110
    private const val IMS_LINES = 60
    private const val PHONE_DUMP_LINES = 150
    private const val NETWORK_TYPE_LINES = 20
    private const val TIMELINE_LINES = 40
    private const val PROFILE_LINES = 130
    private const val PROPERTY_LINES = 120
    private const val SETTINGS_LINES = 40
    private const val SERVICE_LINES = 100
    private const val QTI_LINES = 140
    private const val MAGISK_LOG_LINES = 60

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

    /**
     * The commands to run for the SIM in [slot] (the first slot when it is not known). [userBuild] is true on a
     * ROM built as "user": Android's own source refuses `cmd phone cc` there, even to root.
     */
    fun probes(slot: Int?, userBuild: Boolean = android.os.Build.TYPE == "user"): List<Probe> {
        val sim = (slot ?: 0).coerceIn(0, 9)
        return buildList {
            add(Probe("Shizuku shell: who it runs as", IDENTITY_SCRIPT) { plain(it) })
            add(Probe("Shizuku shell: what Magisk's daemon logged about su (read only)", MAGISK_LOG_SCRIPT) { head(it, MAGISK_LOG_LINES) })
            add(Probe("Shizuku shell: allowed network types by `cmd phone` (slot $sim)", SaTrialScripts.read(sim)) { head(it, NETWORK_TYPE_LINES) })
            if (userBuild) {
                add(Probe("Shizuku shell: carrier settings by `cmd phone cc` (slot $sim)", CC_REFUSED_SCRIPT) { plain(it) })
            } else {
                add(Probe("Shizuku shell: carrier settings printed by `cmd phone cc get-value` (slot $sim)", "cmd phone cc get-value -s $sim") {
                    configLines(it)
                })
            }
            add(Probe("Shizuku shell: what `cmd phone` offers on this ROM", "cmd phone help") { head(it, HELP_LINES) })
            add(Probe("Shizuku shell: radio state from dumpsys telephony.registry", "dumpsys telephony.registry") { registryLines(it) })
            add(Probe("Shizuku shell: carrier settings from dumpsys carrier_config", "dumpsys carrier_config") { dumpLines(it) })
            add(Probe("Shizuku shell: IMS state from dumpsys telephony_ims", "dumpsys telephony_ims") { imsLines(it) })
            add(
                Probe(
                    "Shizuku shell: allowed network types and the 5G state machine from dumpsys phone",
                    "dumpsys phone",
                ) { phoneDumpLines(it) },
            )
            add(Probe("Shizuku shell: modem carrier profiles (read only)", MODEM_PROFILE_SCRIPT, 25_000L) { head(it, PROFILE_LINES) })
            add(
                Probe(
                    "Shizuku shell: Qualcomm telephony calls about 5G modes (method names only, read only)",
                    QTI_METHODS_SCRIPT,
                    45_000L,
                ) { head(it, QTI_LINES) },
            )
            add(Probe("Shizuku shell: system properties about 5G, standalone and modem profiles", PROPERTY_GREP_SCRIPT) { head(it, PROPERTY_LINES) })
            add(Probe("Shizuku shell: network-mode settings", SETTINGS_GREP_SCRIPT) { head(it, SETTINGS_LINES) })
            add(Probe("Shizuku shell: telephony services and apps from Qualcomm and Xiaomi", SERVICES_SCRIPT) { head(it, SERVICE_LINES) })
            add(
                Probe(
                    "Shizuku shell: 5G lines of the radio log",
                    "logcat -b radio -d -v threadtime -t 12000",
                ) { radioLogLines(it) },
            )
        }
    }

    private val IDENTITY_SCRIPT =
        """
        echo "id: ${'$'}(id)"
        echo "selinux context: ${'$'}(cat /proc/self/attr/current 2>&1)"
        echo "sdk: ${'$'}(getprop ro.build.version.sdk), build type: ${'$'}(getprop ro.build.type), debuggable: ${'$'}(getprop ro.debuggable)"
        echo "cmd phone: ${'$'}(cmd phone help 2>&1 | head -n 1)"
        """.trimIndent()

    /**
     * The log lines Magisk and its su wrote: a request waiting on a prompt, a refusal, an answer. The log is only read.
     * Nothing prints when the buffers hold none, so the script says so.
     */
    internal val MAGISK_LOG_SCRIPT =
        "lines=${'$'}(logcat -d -b main,system,crash 2>&1 | grep -i -E 'magisk|su: ' | tail -n $MAGISK_LOG_LINES); " +
            "if [ -n \"${'$'}lines\" ]; then echo \"${'$'}lines\"; else echo 'The log holds no line from Magisk or su.'; fi"

    private const val CC_REFUSED_SCRIPT =
        "echo 'Not run: Android refuses `cmd phone cc` on a ROM built as \"user\", even to root, so carrier settings " +
            "cannot be read or written through it on this phone.'"

    /**
     * The modem's carrier-profile (MBN) list the ROM keeps, cut down to the entries that could belong to Telekom
     * Germany. It looks in the usual places for the firmware image, and in the mount namespace of process 1 when this
     * shell's own does not have it (Xiaomi mounts it under /readonly, which a shell started by Magisk may not see).
     * Only reads.
     */
    internal val MODEM_PROFILE_SCRIPT =
        """
        rd() { if [ -n "${'$'}via" ]; then nsenter -t 1 -m -- "${'$'}@"; else "${'$'}@"; fi; }
        ROOTS="/readonly/firmware/image /vendor/firmware_mnt/image /firmware/image /vendor/firmware/image"
        found=""; via=""
        for r in ${'$'}ROOTS; do
          if [ -r "${'$'}r/modem_pr/mcfg/configs/mcfg_sw/oem_sw.txt" ]; then found="${'$'}r"; break; fi
        done
        if [ -z "${'$'}found" ]; then
          for r in ${'$'}ROOTS; do
            if nsenter -t 1 -m -- test -r "${'$'}r/modem_pr/mcfg/configs/mcfg_sw/oem_sw.txt" 2>/dev/null; then found="${'$'}r"; via=1; break; fi
          done
        fi
        if [ -z "${'$'}found" ]; then
          echo "oem_sw.txt is not readable here, in this shell's mounts or in init's"
          echo "namespace ids (mnt): this shell ${'$'}(readlink /proc/self/ns/mnt 2>&1), process 1 ${'$'}(readlink /proc/1/ns/mnt 2>&1)"
          for r in /readonly /readonly/firmware /readonly/firmware/image /vendor/firmware_mnt /firmware; do ls -ldZ "${'$'}r" 2>&1; done
          grep -E 'modem|firmware|readonly' /proc/mounts 2>&1 | head -n 8
        else
          f="${'$'}found/modem_pr/mcfg/configs/mcfg_sw/oem_sw.txt"
          echo "profile root: ${'$'}found"
          if [ -n "${'$'}via" ]; then echo "(read through nsenter from the view of process 1, not this shell's)"; fi
          echo "oem_sw.txt: ${'$'}(rd cat "${'$'}f" | wc -l) lines"
          rd cat "${'$'}f" | head -n 6
          echo "-- entries naming Telekom, DT or Germany --"
          rd cat "${'$'}f" | grep -iE 'telekom|(^|[/_ -])dt([/_ .-]|${'$'})|germany|deutsch|(^|[/_ ])de([/_ .-]|${'$'})' | head -n 60
          d="${'$'}found/modem_pr/mcfg/configs/mcfg_sw"
          echo "-- ${'$'}d/generic --"
          rd ls "${'$'}d/generic" 2>&1 | head -n 40
          echo "-- profile files whose path names Telekom, DT or Germany (size, path) --"
          rd find "${'$'}d" -maxdepth 8 -iname '*.mbn' 2>/dev/null | grep -iE 'telekom|/dt/|_dt_|-dt-|germany|deutsch' | head -n 30 | while read -r m; do echo "${'$'}(rd ls -l "${'$'}m" 2>&1 | awk '{print ${'$'}5}') ${'$'}m"; done
        fi
        """.trimIndent()

    /**
     * Method names about 5G modes in the Qualcomm telephony packages and frameworks, read from their dex files with
     * grep. It shows whether the vendor stack has a call for choosing standalone or non-standalone 5G, which is what
     * a later version could use. Only reads.
     */
    internal val QTI_METHODS_SCRIPT =
        """
        files=""
        for p in com.qti.phone org.codeaurora.ims vendor.qti.imsrcs com.qualcomm.qcrilmsgtunnel; do
          a="${'$'}(cmd package path "${'$'}p" 2>/dev/null | head -n 1 | sed 's/^package://')"
          [ -n "${'$'}a" ] && files="${'$'}files ${'$'}a"
        done
        for d in /system_ext/framework /system/framework /vendor/framework /product/framework; do
          for j in ${'$'}(ls "${'$'}d" 2>/dev/null | grep -iE 'qti|qualcomm|codeaurora'); do files="${'$'}files ${'$'}d/${'$'}j"; done
        done
        if ! command -v unzip >/dev/null 2>&1; then echo "unzip is not available in this shell, so the packages cannot be read"; exit 0; fi
        n=0
        for f in ${'$'}files; do
          n=${'$'}((n+1)); [ "${'$'}n" -gt 12 ] && break
          echo "-- ${'$'}f --"
          unzip -p "${'$'}f" 'classes*.dex' 2>/dev/null | grep -a -o -E 'set[A-Za-z0-9_]*(Nr|5g|5G|Nsa|NSA|Endc|EnDc)[A-Za-z0-9_]*|query[A-Za-z0-9_]*(Nr|5g|5G|Endc)[A-Za-z0-9_]*|[A-Za-z0-9_]*NrConfig[A-Za-z0-9_]*' | sort -u | head -n 30
        done
        """.trimIndent()

    private const val PROPERTY_GREP_SCRIPT =
        "getprop | grep -iE '5g|nr5g|nsa|endc|vonr|standalone|[._]sa[._=]|mbn|mcfg|volte|vowifi|carrier_?policy' | head -n 120"

    private const val SETTINGS_GREP_SCRIPT =
        "for t in global system secure; do settings list \$t 2>&1 | grep -iE 'network_mode|preferred_network|5g|nr_|nsa|sa_mode|volte|vonr|enhanced_4g' | sed \"s/^/\$t: /\"; done"

    private const val SERVICES_SCRIPT =
        "service list 2>&1 | grep -iE 'qti|oemrilhook|radio|ims|phone|miui|xiaomi' | head -n 50; " +
            "echo '-- packages --'; " +
            "pm list packages 2>&1 | grep -iE 'qualcomm|qti|miui.*(phone|tele|net|sim)|xiaomi.*(phone|tele|ims|volte)|android\\.phone|telephony|\\.ims' | head -n 40"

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

    /** Lines that start a section for one phone or subscription in a dump, so the lines under it can be told apart. */
    private val DUMP_HEADER = Regex("(?i)^(phone ?(id)?\\b|sub(scription)? ?id\\b|slot\\b|for phone\\b|config for\\b)")

    fun dumpLines(text: String): List<String> = text.lines()
        .map { it.trim() }
        .filter { INTERESTING_KEY.containsMatchIn(it) || DUMP_HEADER.containsMatchIn(it) }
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
