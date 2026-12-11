package dev.bluehouse.enablevolte

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.telephony.SubscriptionInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Gathers the report behind "Copy diagnostics". Every source is read inside its own section, so a
 * service that is not running or a method this ROM changed costs one section, never the report.
 * Nothing here changes the phone. The root test starts `su`, so a root manager may show its prompt.
 */
object DiagnosticsCollector {
    private const val GETPROP = "/system/bin/getprop"
    private const val LOGCAT = "logcat"
    private const val COMMAND_WAIT_MS = 8_000L
    private const val GETPROP_LIMIT = 400_000
    private const val LOGCAT_LIMIT = 900_000
    private const val MAX_PROPERTY_LINES = 120
    private const val MAX_CONFIG_LINES = 160
    private const val MAX_CELLS = 12
    private const val RAW_STATE_WIDTH = 150

    /** Packages whose presence says which root solution this phone uses. They are listed under <queries> in the manifest. */
    private val ROOT_MANAGERS = listOf(
        "com.topjohnwu.magisk" to "Magisk",
        "io.github.vvb2060.magisk" to "Magisk Alpha",
        "io.github.huskydg.magisk" to "Kitsune Mask",
        "me.weishu.kernelsu" to "KernelSU",
        "com.rifsxd.ksunext" to "KernelSU Next",
        "com.sukisu.ultra" to "SukiSU Ultra",
        "me.bmax.apatch" to "APatch",
        "moe.shizuku.privileged.api" to "Shizuku",
    )

    /** Carrier settings worth reading on every phone: the ones that decide 5G, VoNR and the icons. */
    internal val KEYS_OF_INTEREST = listOf(
        "carrier_nr_availabilities_int_array",
        "vonr_enabled_bool",
        "vonr_setting_visibility_bool",
        "carrier_volte_available_bool",
        "carrier_wfc_ims_available_bool",
        "editable_enhanced_4g_lte_bool",
        "enhanced_4g_lte_on_by_default_bool",
        "hide_enhanced_4g_lte_bool",
        "hide_lte_plus_data_icon_bool",
        "show_4g_for_lte_data_icon_bool",
        "5g_icon_configuration_string",
        "additional_nr_advanced_bands_int_array",
        "nr_advanced_threshold_bandwidth_khz_int",
        "lte_endc_using_user_data_for_rrc_detection_bool",
        "unmetered_nr_sa_bool",
        "unmetered_nr_nsa_bool",
    )

    private val INTERESTING_KEY = Regex(
        "(?i)5g|(^|_)nr(_|$)|vonr|volte|vowifi|wfc|endc|nsa|(^|_)sa(_|$)|lte_plus|enhanced_4g|show_4g|network_type|ims_",
    )

    suspend fun collect(
        context: Context,
        subscriptions: List<SubscriptionInfo>,
        selectedId: Int?,
        runner: CommandRunner = ProcessCommandRunner,
    ): String = coroutineScope {
        val app = context.applicationContext
        val label = runCatching { app.applicationInfo.loadLabel(app.packageManager).toString() }.getOrDefault("this app")
        val subscription = subscriptions.firstOrNull { it.subscriptionId == selectedId } ?: subscriptions.firstOrNull()

        val slot = subscription?.simSlotIndex?.takeIf { it >= 0 }

        // `su` may wait on a prompt, so it runs beside everything else instead of in front of it.
        val rootTest = async(Dispatchers.IO) {
            DiagnosticsReport.section("Root test: what su says to this app") { RootProbe.run(runner, label) }
        }
        val selfTest = async(Dispatchers.IO) {
            DiagnosticsReport.section("Transport self-test: does the route this app reads through carry replies?") {
                TransportSelfTest.run(app, subscription?.subscriptionId, slot) {
                    subscription?.let { SubscriptionModer(app, it.subscriptionId).appPathSelfCheck() }.orEmpty()
                }
            }
        }
        val shell = async(Dispatchers.IO) { shellSections(slot) }
        val others = withContext(Dispatchers.IO) { collectOthers(app, subscriptions, subscription, runner) }
        val sections = listOf(others.access, selfTest.await(), rootTest.await()) + shell.await() +
            others.phone + listOf(others.overrides) + others.device

        DiagnosticsReport.render(header(app), sections, footer())
    }

    /** Commands run as the Shizuku user, beside the rest: they do not depend on the forwarding the rest of the app reads through. */
    private suspend fun shellSections(slot: Int?): List<DiagnosticsSection> = coroutineScope {
        if (!ShizukuShell.available()) {
            return@coroutineScope listOf(
                DiagnosticsSection(
                    "Shizuku shell",
                    listOf("Shizuku is not running, or this app has not been allowed to use it, so no command was run as the Shizuku user."),
                ),
            )
        }
        // One command after the other: side by side, the commands came back with each other's output on a Xiaomi 12.
        withContext(Dispatchers.IO) {
            listOf(magiskSection()) +
                ShellDiagnostics.probes(slot).map { probe -> ShellDiagnostics.run(ShizukuShell.runner, probe) } +
                DiagnosticsReport.section("Shizuku shell: radio and ROM properties it can read, vendor ones included") {
                    propertyLines(ShizukuShell.runner, "the Shizuku user")
                }
        }
    }

    /**
     * What Magisk has recorded for this app, read through the Shizuku shell when that runs as root. It says whether the
     * prompt ever wrote an answer, which is the usual reason a phone shows no prompt and no entry in the Superuser list.
     */
    private fun magiskSection(): DiagnosticsSection =
        DiagnosticsReport.section("Magisk's own view of this app (read through the Shizuku shell)") {
            val uid = ShizukuShell.serverUid()
            if (uid != 0) {
                listOf(
                    "Not read: the Shizuku server does not run as root (its user id is ${uid ?: "unknown"}), " +
                        "so it cannot open Magisk's database.",
                )
            } else {
                MagiskGrant.status(ShizukuShell.runner, android.os.Process.myUid())
            }
        }

    private class Collected(
        val access: DiagnosticsSection,
        val overrides: DiagnosticsSection,
        val phone: List<DiagnosticsSection>,
        val device: List<DiagnosticsSection>,
    )

    private fun collectOthers(
        context: Context,
        subscriptions: List<SubscriptionInfo>,
        subscription: SubscriptionInfo?,
        runner: CommandRunner,
    ): Collected {
        val subscriptionId = subscription?.subscriptionId
        val simPlmn = subscription?.let { sim ->
            val mcc = sim.mccString
            val mnc = sim.mncString
            if (mcc.isNullOrBlank() || mnc.isNullOrBlank()) null else mcc + mnc
        }
        val moder = subscriptionId?.let { SubscriptionModer(context, it) }

        var radio: SubscriptionModer.RadioDiagnostics? = null
        val radioSection = DiagnosticsReport.section("Radio state of the selected SIM") {
            val reading = requireNotNull(moder) { "There is no active SIM to read." }.getRadioDiagnostics()
            radio = reading
            radioLines(reading)
        }
        var force: SubscriptionModer.RootForceReport? = null
        val policySection = DiagnosticsReport.section("Network-type policy") {
            val phone = requireNotNull(moder) { "There is no active SIM to read." }
            val report = phone.getRootForceReport(radio)
            force = report
            policyLines(report)
        }
        val standaloneSection = DiagnosticsReport.section("Standalone 5G check") {
            val phone = requireNotNull(moder) { "There is no active SIM to read." }
            val reading = requireNotNull(radio) { "The radio state could not be read, so there is nothing to judge." }
            val policy = requireNotNull(force) { "The network-type policy could not be read, so there is nothing to judge." }
            phone.standaloneReadinessFrom(reading, policy, simPlmn).toReportLines()
        }
        val configSection = DiagnosticsReport.section("Carrier configuration the phone reports for this SIM") {
            configLines(requireNotNull(moder) { "There is no active SIM to read." })
        }

        return Collected(
            access = DiagnosticsReport.section("Access: root and Shizuku") { accessLines(context) },
            overrides = DiagnosticsReport.section("Attempts to change carrier settings") { overrideLines(context, subscriptionId) },
            phone = listOf(
                DiagnosticsReport.section("The phone as an ordinary app sees it (public Android calls only, no Shizuku, no root)") {
                    PublicApiView.lines(context, subscriptionId)
                },
                DiagnosticsReport.section("SIM cards") { simLines(subscriptions, subscriptionId) },
                radioSection,
                standaloneSection,
                DiagnosticsReport.section("Last standalone 5G test (kept from when it ran, with what the phone and the network said)") {
                    PreferencesSaTrialLog(context).last()?.reportLines(System.currentTimeMillis())
                        ?: listOf("No standalone test has been run on this phone yet. Home, then Test standalone 5G.")
                },
                policySection,
                configSection,
            ),
            device = listOf(
                DiagnosticsReport.section("Phone") { deviceLines() },
                DiagnosticsReport.section("Radio and ROM properties") { propertyLines(runner) },
                DiagnosticsReport.section("This app's own log (warnings, errors and its own messages)") { logLines(runner) },
            ),
        )
    }

    private fun header(context: Context): List<String> = buildList {
        val utc = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        add("Created: ${utc.format(Date())}")
        add("App: ${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}, ${BuildConfig.BUILD_TYPE})")
        val device = DeviceProfiles.current
        add(
            "Phone: ${device.displayName} · ${device.modem.label} ${device.socLabel} · Android ${Build.VERSION.RELEASE} " +
                "(API ${Build.VERSION.SDK_INT}) · security patch ${Build.VERSION.SECURITY_PATCH}",
        )
        val offsetMinutes = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000
        val offset = "%s%02d:%02d".format(Locale.US, if (offsetMinutes < 0) "-" else "+", abs(offsetMinutes) / 60, abs(offsetMinutes) % 60)
        add("Log times below are the phone's clock, UTC$offset")
        add("Package: ${context.packageName}")
    }

    private fun footer(): List<String> = listOf(
        "Not read, so not in this report: phone number, IMSI, ICCID, IMEI, serial number, cell IDs and tracking areas, " +
            "Wi-Fi name, accounts. Where text arrives from Android itself (the raw service state, log lines), addresses " +
            "and long numbers are masked as [ip], [ipv6], [mac], [number] or [redacted].",
    )

    // --- Access -----------------------------------------------------------------------------------------------

    private fun accessLines(context: Context): List<String> = buildList {
        add("Saved mode: ${PrivilegeManager.selectedMode(context)?.name ?: "none chosen"}")
        add("Active mode: ${PrivilegeManager.activeMode.name}")
        add(
            "Root service ready: ${PrivilegeManager.isRootReady()}" +
                (PrivilegeManager.rootRoute?.let { " (started through ${it.label})" } ?: ""),
        )
        PrivilegeManager.rootForwardingNote()?.let { add(it) }
        add("Last root start-up error: ${PrivilegeManager.lastRootFailure(context) ?: "none recorded by this build"}")
        add(shizukuLine())
        add("Re-apply Shizuku settings after a restart: ${ShizukuBootReapply.isEnabled(context)}")
        addAll(rootManagerLines(context))
    }

    private fun shizukuLine(): String {
        fun <T> read(block: () -> T): String = try {
            block().toString()
        } catch (error: Throwable) {
            "unreadable (${error.javaClass.simpleName})"
        }
        if (!read { Shizuku.pingBinder() }.toBoolean()) return "Shizuku: not running or not reachable"
        val uid = read { Shizuku.getUid() }
        val who = when (uid) {
            "0" -> " (root)"
            "2000" -> " (adb shell)"
            else -> ""
        }
        val granted = read { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }
        return "Shizuku: running, version ${read { Shizuku.getVersion() }}, server uid $uid$who, " +
            "permission granted to this app: $granted, SELinux context ${read { Shizuku.getSELinuxContext() }}"
    }

    @Suppress("DEPRECATION")
    private fun rootManagerLines(context: Context): List<String> {
        val found = ROOT_MANAGERS.mapNotNull { (pkg, name) ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.getOrNull()?.let { info ->
                val enabled = info.applicationInfo?.enabled != false
                "$name ($pkg ${info.versionName ?: "?"}, code ${info.longVersionCode}${if (enabled) "" else ", DISABLED"})"
            }
        }
        return listOf(
            if (found.isEmpty()) {
                "Root managers visible to this app: none of Magisk, KernelSU, APatch or Shizuku's app (a renamed manager is not visible)"
            } else {
                "Root managers visible to this app: ${found.joinToString("; ")}"
            },
        )
    }

    // --- Attempts to change settings ------------------------------------------------------------------------------

    private fun overrideLines(context: Context, subscriptionId: Int?): List<String> = buildList {
        val entries = OverrideTrace.load(context)
        if (entries.isEmpty()) {
            add("No attempt recorded yet. Tap Fix 5G, then copy the diagnostics again.")
        } else {
            add("Newest last, this app's own record. direct = carrier service called as the shell user, broker = via instrumentation:")
            entries.forEach { add("  ${it.display()}") }
        }
        if (subscriptionId != null) {
            val stored: Bundle = RootCarrierConfigStore(context).load(subscriptionId)
            if (stored.isEmpty) {
                add("Stored profile for this SIM (replayed after a restart): empty")
            } else {
                add("Stored profile for this SIM (replayed after a restart):")
                stored.keySet().sorted().forEach { key -> add("  $key = ${formatValue(stored.get(key))}") }
            }
        }
    }

    // --- SIMs and radio -----------------------------------------------------------------------------------------

    private fun simLines(subscriptions: List<SubscriptionInfo>, selectedId: Int?): List<String> {
        if (subscriptions.isEmpty()) return listOf("No active SIM subscription is visible to this app.")
        return subscriptions.map { sim ->
            val plmn = "${sim.mccString.orEmpty()}${sim.mncString.orEmpty()}"
            "${if (sim.subscriptionId == selectedId) "* " else "  "}sub ${sim.subscriptionId}, slot ${sim.simSlotIndex + 1}: " +
                "${sim.carrierName}, PLMN ${plmn.ifBlank { "unknown" }}, carrier id ${sim.carrierId}, " +
                "country ${sim.countryIso.orEmpty().ifBlank { "unknown" }}, embedded ${sim.isEmbedded}"
        } + "(* marks the SIM this report reads)"
    }

    private fun radioLines(radio: SubscriptionModer.RadioDiagnostics): List<String> = buildList {
        add("Service state: ${radio.serviceState}${if (radio.serviceState == "Unknown") "  <- the phone would not say" else ""}")
        radio.serviceStateVia?.let { add("  (read through $it)") }
        add("Operator: ${radio.operatorName} (${radio.operatorNumeric}), roaming ${radio.roaming}")
        add("Registered PLMN: ${radio.registeredPlmn ?: "not reported"}, registration services ${radio.registrationServices}")
        add(
            "Data technology: ${radio.dataRat}, shown as ${radio.displayTechnology}, NR state ${radio.nrState}, " +
                "NR available ${radio.nrAvailable}, EN-DC available ${radio.endcAvailable}, DC-NR restricted ${radio.dcNrRestricted}",
        )
        add("Carrier aggregation in use: ${radio.usingCarrierAggregation}, channel ${radio.channelNumber}, duplex ${radio.duplexMode}")
        add("IMS: registered ${radio.imsRegistered}, over ${radio.imsTransport}")
        add(
            "Network reject cause: ${radio.registrationRejectCause ?: "none reported"}, " +
                "searching ${radio.networkSearching}, satellite ${radio.nonTerrestrialNetwork}",
        )
        add("LTE bands the phone lists: ${radio.lteBands.joinToString()}; serving: ${radio.servingLteBands.joinToString()}")
        add("NR bands the phone lists: ${radio.nrBands.joinToString()}; serving: ${radio.servingNrBands.joinToString()}")
        add("Cells seen: ${radio.cells.size}${if (radio.cellsScopedToSubscription) " (this SIM's)" else ""}")
        radio.cells.take(MAX_CELLS).forEach { cell ->
            val measures = listOfNotNull(
                "dBm ${cell.dbm}",
                "level ${cell.level}",
                cell.rsrp?.let { "RSRP $it" },
                cell.rsrq?.let { "RSRQ $it" },
                cell.sinr?.let { "SINR $it" },
                cell.bandwidthKhz?.let { "bandwidth $it kHz" },
                cell.frequencyKhz?.let { "frequency $it kHz" },
            ).joinToString(", ")
            val role = if (cell.registered) "registered" else "neighbour"
            add("  ${cell.type} $role, band ${cell.band}, channel ${cell.channel}, PCI ${cell.pci}, $measures")
        }
        addAll(DiagnosticsReport.wrap("Registration summary (raw): ", radio.registrationSummary, RAW_STATE_WIDTH))
        addAll(DiagnosticsReport.wrap("Service state (raw): ", radio.serviceStateSummary, RAW_STATE_WIDTH))
    }

    /**
     * Android answers the "test" reason (4) with an error until something has set it, which is normal and says nothing
     * about 5G, so it is not called unreadable. Any other reason that gives no value really could not be read.
     */
    internal fun unsetMaskText(reason: Int): String = if (reason == TEST_REASON) "not set (normal until a test sets it)" else "unreadable"

    private const val TEST_REASON = 4

    private fun policyLines(report: SubscriptionModer.RootForceReport): List<String> = buildList {
        report.gates.forEach { gate ->
            val mask = gate.mask?.let { "0x" + it.toString(16) } ?: unsetMaskText(gate.reason)
            add("${gate.label} (reason ${gate.reason}): mask $mask, 4G ${gate.lteAllowed}, 5G ${gate.nrAllowed}")
        }
        add("Carrier settings list NSA ${report.carrierNsa}, SA ${report.carrierSa}")
        add("NR available ${report.nrAvailable}, EN-DC available ${report.endcAvailable}, data technology ${report.dataRat}")
        add("Verdict of the older check: ${report.verdict}")
    }

    private fun configLines(moder: SubscriptionModer): List<String> = buildList {
        val config = moder.readConfigSnapshot()
        if (config == null) {
            add("readConfigSnapshot() returned null: the carrier-config service gave nothing for this SIM.")
            return@buildList
        }
        val empty = if (config.size() == 0) "  <- EMPTY: nothing can be confirmed from it" else ""
        add("The service returned ${config.size()} settings$empty")
        KEYS_OF_INTEREST.forEach { key ->
            add("$key = ${if (config.containsKey(key)) formatValue(config.get(key)) else "(not present)"}")
        }
        config.keySet().sorted()
            .filter { it !in KEYS_OF_INTEREST && INTERESTING_KEY.containsMatchIn(it) }
            .take(MAX_CONFIG_LINES)
            .forEach { add("$it = ${formatValue(config.get(it))}") }
    }

    internal fun formatValue(value: Any?): String = when (value) {
        null -> "null"
        is IntArray -> value.joinToString(prefix = "[", postfix = "]")
        is LongArray -> value.joinToString(prefix = "[", postfix = "]")
        is BooleanArray -> value.joinToString(prefix = "[", postfix = "]")
        is DoubleArray -> value.joinToString(prefix = "[", postfix = "]")
        is Array<*> -> value.joinToString(prefix = "[", postfix = "]")
        is String -> if (value.length <= VALUE_WIDTH) "\"$value\"" else "\"${value.take(VALUE_WIDTH)}…\""
        else -> value.toString()
    }

    // --- The phone ------------------------------------------------------------------------------------------------

    private fun deviceLines(): List<String> = buildList {
        add("Maker ${Build.MANUFACTURER}, brand ${Build.BRAND}, model ${Build.MODEL}, device ${Build.DEVICE}, product ${Build.PRODUCT}")
        add("Hardware ${Build.HARDWARE}, board ${Build.BOARD}, SoC ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}")
        add(
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}, " +
                "incremental ${Build.VERSION.INCREMENTAL}",
        )
        add("Build ${Build.DISPLAY}, type ${Build.TYPE}, tags ${Build.TAGS}")
        add("Fingerprint ${Build.FINGERPRINT}")
        add("Baseband ${Build.getRadioVersion() ?: "unknown"}")
        val device = DeviceProfiles.current
        add("This app treats the phone as: ${device.family.label}, modem ${device.modem.label}, named target ${device.namedTarget}")
    }

    private fun propertyLines(runner: CommandRunner, reader: String = "this app"): List<String> {
        val result = runner.run(listOf(GETPROP), COMMAND_WAIT_MS, GETPROP_LIMIT)
        result.startError?.let { error("getprop could not start: $it") }
        if (result.timedOut) error("getprop did not finish in time")
        val all = result.output.lines().filter { it.isNotBlank() }
        val matched = all
            .filter { RadioPropertyFilter.RADIO_PROPERTY.containsMatchIn(it) }
            .filterNot { DiagnosticsRedaction.isIdentifierProperty(it) }
            .sorted()
        return buildList {
            add(
                "${all.size} properties readable by $reader, ${matched.size} about the radio, SIM, IMS or ROM " +
                    "(a property $reader may not read is missing, not empty)",
            )
            addAll(matched.take(MAX_PROPERTY_LINES))
            if (matched.size > MAX_PROPERTY_LINES) add("… ${matched.size - MAX_PROPERTY_LINES} more not shown")
        }
    }

    private fun logLines(runner: CommandRunner): List<String> {
        val result = runner.run(listOf(LOGCAT, "-d", "-v", "threadtime", "-t", "8000"), COMMAND_WAIT_MS, LOGCAT_LIMIT)
        result.startError?.let { error("logcat could not start: $it") }
        val selected = DiagnosticsLog.select(result.output.lines())
        return if (selected.isEmpty()) {
            listOf("No warnings, errors or messages from this app are in the log right now (it keeps only the last few minutes).")
        } else {
            selected
        }
    }

    private const val VALUE_WIDTH = 160
}
