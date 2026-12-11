package dev.bluehouse.enablevolte

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.telephony.NetworkRegistrationInfo
import android.telephony.ServiceState
import android.telephony.TelephonyManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Work that changes the phone; each one is confirmed in a dialog first. */
enum class FiveGFixAction {
    AUTO,
    CARRIER_PATCH,
    CAPABILITY_PATCH,
    BOTH_PATCHES,
    REMOVE_CARRIER_PATCH,
    REMOVE_CAPABILITY_PATCH,
    REBOOT,

    /** Airplane mode for a few seconds so the modem registers again with the new settings (root, or a Shizuku shell). */
    REATTACH,

    /** "5G only" for a minute to see whether the phone can register on standalone 5G at all; the old setting is put back. */
    SA_TRIAL,

    /** Puts back the network-type setting of a standalone test that did not finish. */
    SA_RESTORE,

    /** Restarts the modem, which then picks its carrier profile for the SIM again. Calls and data stop for a short while. */
    RESTART_MODEM,
}

data class FiveGFixUiState(
    val loading: Boolean = true,
    val busy: FiveGFixAction? = null,
    val rootMode: Boolean = false,
    /** Airplane mode can be cycled from here: through the root service, or by a shell Shizuku starts. */
    val canReattach: Boolean = false,
    val plmn: String? = null,
    val device: DeviceProfile = DeviceProfiles.current,
    val capability: CapabilityPatchStatus? = null,
    val carrier: RegionalModemPatchStatus? = null,
    val plan: FiveGPlan? = null,
    /** The standalone-5G check; read only on phones that are not Tensor Pixels. */
    val standalone: StandaloneReadiness? = null,
    val checkingStandalone: Boolean = false,
    /** The standalone test can run: Shizuku offers a shell to read and write the network types with. */
    val canTrial: Boolean = false,
    /** The modem can be restarted from here: through the root service or Shizuku, on a phone that is not a Tensor Pixel. */
    val canRestartModem: Boolean = false,
    /** A standalone test that left the network types changed, until its setting is back. */
    val trialPending: SaTrialPending? = null,
    /** What the running standalone test is doing, one line. */
    val trialStatus: String? = null,
    val confirming: FiveGFixAction? = null,
    /** Result lines of the last run, kept until dismissed. */
    val outcome: List<String> = emptyList(),
    val rebootNeeded: Boolean = false,
)

/**
 * Runs "Fix 5G on this device": on a Tensor Pixel it first reads whether the phone tells the tower
 * its 5G bands, then applies the carrier settings and only the modem patches that phone needs. On
 * any other phone there are no modem patches: it applies the Android-side settings and reads
 * whether the phone ends up on 5G standalone.
 */
class FiveGFixViewModel(
    application: Application,
    private val subId: Int,
    private val plmn: String?,
    private val allPlmns: List<String>,
) : AndroidViewModel(application) {
    private val moder = SubscriptionModer(application, subId)
    private val trialStore: SaTrialStore = PreferencesSaTrialStore(application)
    private val trialLog: SaTrialLog = PreferencesSaTrialLog(application)
    private val device = DeviceProfiles.current
    private val _state = MutableStateFlow(FiveGFixUiState(plmn = plmn, device = device))
    val state: StateFlow<FiveGFixUiState> = _state.asStateFlow()
    private var work: Job? = null

    init {
        refresh()
    }

    private fun rootReady() = PrivilegeManager.activeMode == PrivilegeMode.ROOT && PrivilegeManager.isRootReady()

    fun refresh() {
        if (work?.isActive == true) return
        work = viewModelScope.launch { reload() }
    }

    private suspend fun reload() {
        _state.value = _state.value.copy(loading = _state.value.plan == null)
        val root = rootReady()
        val shell = withContext(Dispatchers.IO) { ShizukuShell.available() }
        val canReattach = root || shell
        val pending = withContext(Dispatchers.IO) { runCatching { trialStore.read() }.getOrNull() }
        val (capability, carrier) = withContext(Dispatchers.IO) {
            // The modem files these read exist only on Tensor Pixels.
            if (root && device.hasTensorModemTools) {
                PrivilegeManager.getCapabilityPatchStatus(allPlmns.ifEmpty { listOfNotNull(plmn) }) to
                    PrivilegeManager.getRegionalModemPatchStatus()
            } else {
                null to null
            }
        }
        val standalone = if (device.hasTensorModemTools) null else readStandalone()
        _state.value = _state.value.copy(
            loading = false,
            rootMode = root,
            canReattach = canReattach,
            canTrial = shell && !device.hasTensorModemTools,
            canRestartModem = (root || shell) && !device.hasTensorModemTools,
            trialPending = pending,
            capability = capability,
            carrier = carrier,
            plan = FiveGFixPlanner.plan(device, capability, carrier, plmn),
            standalone = standalone,
            rebootNeeded = _state.value.rebootNeeded || capability?.rebootRequired == true || carrier?.rebootRequired == true,
        )
    }

    private suspend fun readStandalone(): StandaloneReadiness? =
        withContext(Dispatchers.IO) {
            runCatching { moder.getStandaloneReadiness(plmn) }
                .onFailure { Log.w(TAG, "Standalone 5G check failed", it) }
                .getOrNull()
        }

    /** Reads the live state again without changing anything. */
    fun checkStandalone() {
        if (device.hasTensorModemTools || _state.value.checkingStandalone) return
        _state.value = _state.value.copy(checkingStandalone = true)
        viewModelScope.launch {
            val result = readStandalone()
            _state.value = _state.value.copy(checkingStandalone = false, standalone = result)
        }
    }

    fun request(action: FiveGFixAction) {
        if (_state.value.busy == null) _state.value = _state.value.copy(confirming = action)
    }

    fun cancel() {
        _state.value = _state.value.copy(confirming = null)
    }

    fun dismissOutcome() {
        _state.value = _state.value.copy(outcome = emptyList())
    }

    fun confirm() {
        val action = _state.value.confirming ?: return
        _state.value = _state.value.copy(confirming = null)
        if (work?.isActive == true) return
        _state.value = _state.value.copy(busy = action)
        work = viewModelScope.launch {
            val lines = withContext(Dispatchers.IO) {
                runCatching { perform(action) }.getOrElse {
                    Log.w(TAG, "Fix 5G action $action failed", it)
                    listOf(
                        "Stopped: ${it.message ?: "the phone refused the change"}",
                        "(${it.javaClass.name}. Copy diagnostics on Home has the details.)",
                    )
                }
            }
            _state.value = _state.value.copy(busy = null, outcome = lines)
            if (action != FiveGFixAction.REBOOT) reload()
        }
    }

    private suspend fun perform(action: FiveGFixAction): List<String> {
        val lines = mutableListOf<String>()
        val sims = allPlmns.ifEmpty { listOfNotNull(plmn) }
        val mcc = plmn?.take(3)
        fun installCarrier() {
            val current = PrivilegeManager.getRegionalModemPatchStatus()
            if (current.installed && !ReadinessRules.canRevalidatePatch(current)) {
                lines += "Carrier database fix: already installed."
                return
            }
            if (!ReadinessRules.canInstallPatch(current) && !ReadinessRules.canRevalidatePatch(current)) {
                lines += "Carrier database fix: not available on this phone. ${current.message}".trim()
                return
            }
            val result = PrivilegeManager.installRegionalModemPatch()
            lines += "Carrier database fix: ${result.message.ifBlank { if (result.installed) "installed" else "not installed" }}"
            if (result.installed && result.rebootRequired) markReboot()
        }
        fun installCapability() {
            if (mcc == null) {
                lines += "5G band patch: no SIM network to add."
                return
            }
            val result = PrivilegeManager.installCapabilityPatch(listOf(mcc), sims)
            lines += "5G band patch: ${result.message}"
            if (result.installed && result.rebootRequired) markReboot()
        }
        when (action) {
            FiveGFixAction.AUTO -> {
                val tensor = device.hasTensorModemTools
                val result = moder.applyFiveGSettings(openNetworkTypes = !tensor)
                if (!result.readable) {
                    val answer = result.configKeys?.let { "it answered with $it settings" } ?: "the read failed"
                    lines += "The phone's carrier configuration could not be read back ($answer). " +
                        "The lines below say what could not be read, not what failed to apply."
                }
                result.readVia?.let {
                    lines += "The normal read of the carrier configuration came back empty, so it was read through $it instead."
                }
                lines += "VoLTE: ${onOff(result.volte, result.readable)}"
                result.vonr?.let { lines += "VoNR: ${onOff(it, result.readable)}" }
                lines += "5G (NSA + SA): ${onOff(result.nrModes, result.readable)}"
                result.networkTypesOpen?.let { lines += "5G in the network-type policy: ${onOff(it)}" }
                if (result.networkTypesUnreadable) {
                    lines += "Network-type policy: the phone gave no readable answer, so it was left as it is."
                }
                lines += "LTE+ icon: ${if (result.readable) onOff(result.ltePlusIcon) else UNREADABLE}"
                result.overrideNote?.let { lines += "How the change was sent: $it" }
                if (tensor) {
                    lines += "LTE+ carrier aggregation: " + when (result.lteCa) {
                        true -> "on"
                        false -> "the modem refused it"
                        null -> "not reported by this modem"
                    }
                }
                if (!rootReady()) {
                    lines += FiveGFixPlanner.shizukuMessage(FiveGFixPlanner.shizukuNote(device, plmn))
                    if (!tensor) lines += STANDALONE_FOLLOW_UP
                    return lines
                }
                if (!tensor) {
                    lines += FiveGFixPlanner.plan(device, null, null, plmn).explanation
                    lines += STANDALONE_FOLLOW_UP
                    return lines
                }
                val plan = FiveGFixPlanner.plan(
                    PrivilegeManager.getCapabilityPatchStatus(sims),
                    PrivilegeManager.getRegionalModemPatchStatus(),
                    plmn,
                )
                lines += plan.explanation
                if (plan.needsCarrierPatch) installCarrier() else lines += "Carrier database fix: nothing to do."
                when {
                    plan.needsCapabilityPatch -> installCapability()
                    plan.capabilityMcc != null && !plan.capabilityValidated ->
                        lines += "5G band patch: not applied automatically for MCC ${plan.capabilityMcc}. Use Manual patches if you want to try it."
                    else -> lines += "5G band patch: not needed on this phone."
                }
            }
            FiveGFixAction.CARRIER_PATCH -> installCarrier()
            FiveGFixAction.CAPABILITY_PATCH -> installCapability()
            FiveGFixAction.BOTH_PATCHES -> {
                installCarrier()
                installCapability()
            }
            FiveGFixAction.REMOVE_CARRIER_PATCH -> {
                val result = PrivilegeManager.scheduleRegionalModemPatchRemoval()
                lines += "Carrier database fix: ${result.message}"
                if (result.removalPending) markReboot()
            }
            FiveGFixAction.REMOVE_CAPABILITY_PATCH -> {
                val result = PrivilegeManager.scheduleCapabilityPatchRemoval(sims)
                lines += "5G band patch: ${result.message}"
                if (result.removalPending) markReboot()
            }
            FiveGFixAction.REBOOT -> {
                CarrierModer(getApplication()).reboot("Pixel IMS 5G: load modem patches")
                lines += "Rebooting…"
            }
            FiveGFixAction.REATTACH -> lines += reattach()
            FiveGFixAction.SA_TRIAL -> lines += standaloneTrial()
            FiveGFixAction.SA_RESTORE -> lines += restoreStandaloneTrial()
            FiveGFixAction.RESTART_MODEM -> lines += restartModem()
        }
        if (_state.value.rebootNeeded && action != FiveGFixAction.REBOOT) {
            lines += "Reboot to finish: the modem reads these files only when it starts."
        }
        return lines
    }

    /**
     * What the phone says about its registration right now. The privileged read comes first because it also carries the
     * network's refusal reason and the 5G cells the modem lists; the public read an ordinary app is given fills in
     * whatever it left out, and is all there is where the privileged read answers nothing.
     */
    private fun observeRegistration(): SaObservation {
        val ordinary = observeOrdinaryRegistration()
        val glance = runCatching { moder.registrationGlance() }.getOrNull() ?: return ordinary
        return SaObservation(
            inService = glance.inService ?: ordinary.inService,
            dataRat = glance.technology?.let { ratName(it) } ?: ordinary.dataRat,
            registration = RegistrationStates.name(glance.registrationState),
            rejectCause = glance.rejectCause?.takeIf { it > 0 },
            nrCells = glance.nrCells,
            nrRegistered = glance.nrRegistered,
        )
    }

    /** The registration Android reports for this SIM right now, from the public API an ordinary app may read. */
    @SuppressLint("MissingPermission")
    private fun observeOrdinaryRegistration(): SaObservation {
        val telephony = getApplication<Application>().getSystemService(TelephonyManager::class.java)
            ?.createForSubscriptionId(subId) ?: return SaObservation(null, null)
        val state = runCatching { telephony.serviceState }.getOrNull() ?: return SaObservation(null, null)
        var type = runCatching { telephony.dataNetworkType }.getOrDefault(TelephonyManager.NETWORK_TYPE_UNKNOWN)
        if (type == TelephonyManager.NETWORK_TYPE_UNKNOWN) {
            type = runCatching {
                state.getNetworkRegistrationInfo(NetworkRegistrationInfo.DOMAIN_PS, android.telephony.AccessNetworkConstants.TRANSPORT_TYPE_WWAN)
                    ?.accessNetworkTechnology
            }.getOrNull() ?: TelephonyManager.NETWORK_TYPE_UNKNOWN
        }
        return SaObservation(state.state == ServiceState.STATE_IN_SERVICE, ratName(type))
    }

    /** What the radio log says since [startedAtMs], without anything that places or names a person. */
    private fun radioLogSince(startedAtMs: Long): List<String> {
        val printed = ShizukuShell.runner.run(
            ShizukuShell.script("logcat -b radio -d -v threadtime -t $RADIO_LOG_TAIL"),
            RADIO_LOG_WAIT_MS,
            RADIO_LOG_CHARS,
        )
        val from = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(startedAtMs))
        return printed.output.lines()
            .filter { it.length > TIMESTAMP_CHARS && it.take(TIMESTAMP_CHARS) >= from && !ShellDiagnostics.PRIVATE_LINE.containsMatchIn(it) }
            .map { DiagnosticsRedaction.scrub(it.trim()).take(RADIO_LINE_CHARS) }
            .takeLast(RADIO_LOG_KEEP)
    }

    /** "5G only" for a minute, then the old setting back: the definitive test of whether this phone can register on SA. */
    private suspend fun standaloneTrial(): List<String> {
        check(ShizukuShell.available()) { "Shizuku is not running, or this app is not allowed to use it" }
        // Without the Phone permission the test could not see what the phone registers on, and would blame the modem.
        val canSee = getApplication<Application>().checkSelfPermission(Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED
        if (!canSee) {
            val lines = listOf(
                "Not run: the test needs the Phone permission to see what the phone is registered on. " +
                    "Allow it (Settings, Apps, this app, Permissions) and start the test again. Nothing was changed.",
            )
            remember(SaTrialVerdict.NOT_RUN, null, lines)
            return lines
        }
        val slot = moder.simSlotIndex
        val startedAt = System.currentTimeMillis()
        val trial = SaTrial(
            runner = ShizukuShell.runner,
            store = trialStore,
            observe = ::observeRegistration,
            radioLog = { radioLogSince(startedAt) },
            progress = { text -> _state.value = _state.value.copy(trialStatus = text) },
            carrierNote = CarrierProfiles.forPlmn(plmn)?.networkNote,
        )
        // Not cancellable: leaving this screen in the middle must never leave the phone set to 5G only.
        val result = withContext(NonCancellable + Dispatchers.IO) { trial.run(subId, slot) }
        _state.value = _state.value.copy(trialStatus = null, trialPending = trialStore.read())
        // A test that did not start touched nothing: say so, unless a finished-first earlier test left the setting unconfirmed.
        val restored = if (result.verdict == SaTrialVerdict.NOT_RUN && result.restored) null else result.restored
        remember(result.verdict, restored, result.lines)
        return result.lines
    }

    /** Keeps the last test for Copy diagnostics: the screen shows its lines only once. */
    private fun remember(verdict: SaTrialVerdict, restored: Boolean?, lines: List<String>) {
        runCatching { trialLog.record(SaTrialLogEntry(System.currentTimeMillis(), verdict.name, restored, lines)) }
    }

    /** Restarts the modem through the telephony service; the answer is whether the phone accepted. */
    private fun restartModem(): List<String> {
        check(rootReady() || ShizukuShell.available()) { "Neither root nor Shizuku is available to restart the modem with" }
        if (!moder.restartModem()) return listOf("Stopped: the phone did not accept the restart.")
        return listOf(
            "The modem is restarting. Calls and mobile data are down for about half a minute.",
            "As it starts it picks its carrier profile for the SIM again. When the signal is back, tap Check SA now.",
        )
    }

    private suspend fun restoreStandaloneTrial(): List<String> {
        check(ShizukuShell.available()) { "Shizuku is not running, or this app is not allowed to use it" }
        val pending = trialStore.read() ?: return listOf("There is nothing to restore.")
        val trial = SaTrial(runner = ShizukuShell.runner, store = trialStore, observe = ::observeRegistration)
        val lines = withContext(NonCancellable + Dispatchers.IO) { trial.restore(pending) }
        _state.value = _state.value.copy(trialPending = trialStore.read())
        return lines
    }

    private fun ratName(type: Int): String? = when (type) {
        TelephonyManager.NETWORK_TYPE_UNKNOWN -> null
        TelephonyManager.NETWORK_TYPE_NR -> "NR"
        TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
        else -> TelephonyManager.getNetworkTypeName(type)
    }

    /** Airplane mode on for [REATTACH_OFF_SECONDS] seconds: through the root service, or else by a shell Shizuku starts. */
    private suspend fun reattach(): String {
        if (rootReady()) {
            val cycle = org.json.JSONObject(PrivilegeManager.cycleAirplaneMode(REATTACH_OFF_SECONDS))
            return if (cycle.optBoolean("ok")) {
                REATTACHED
            } else {
                "Stopped: ${cycle.optString("message", "the phone refused the airplane-mode change")}"
            }
        }
        check(ShizukuShell.available()) { "Shizuku is not running, or this app is not allowed to use it" }
        val started = ShizukuShell.runner.run(
            ShizukuShell.script(ShizukuShell.airplaneCycleScript(REATTACH_OFF_SECONDS)),
            SHELL_START_WAIT_MS,
            SHELL_START_CHARS,
        )
        started.startError?.let { return "Stopped: the shell could not start ($it)" }
        // The cycle runs in a shell of its own, so the setting is what shows that it happened.
        val resolver = getApplication<Application>().contentResolver

        fun airplaneMode() = Settings.Global.getInt(resolver, Settings.Global.AIRPLANE_MODE_ON, -1)
        if (!waitUntil(AIRPLANE_ON_WAIT_MS) { airplaneMode() == 1 }) {
            val printed = started.output.trim().take(SHELL_NOTE_CHARS)
            return "Stopped: airplane mode did not switch on." + if (printed.isEmpty()) "" else " The shell printed: $printed"
        }
        return if (waitUntil((REATTACH_OFF_SECONDS + AIRPLANE_OFF_SLACK_SECONDS) * MS_PER_SECOND) { airplaneMode() == 0 }) {
            REATTACHED
        } else {
            "Airplane mode is still on. It should switch off by itself; if it does not, turn it off in the quick settings."
        }
    }

    private suspend fun waitUntil(limitMs: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + limitMs
        while (SystemClock.elapsedRealtime() < end) {
            if (condition()) return true
            delay(POLL_MS)
        }
        return condition()
    }

    private fun markReboot() {
        _state.value = _state.value.copy(rebootNeeded = true)
    }

    private fun onOff(value: Boolean, readable: Boolean = true) = when {
        value -> "on"
        readable -> "still off after the change"
        else -> UNREADABLE
    }

    companion object {
        private const val TAG = "FiveGFix"
        private const val UNREADABLE = "could not be read back"
        private const val REATTACH_OFF_SECONDS = 10
        private const val AIRPLANE_ON_WAIT_MS = 6_000L
        private const val AIRPLANE_OFF_SLACK_SECONDS = 8
        private const val MS_PER_SECOND = 1_000L
        private const val POLL_MS = 250L
        private const val SHELL_START_WAIT_MS = 10_000L
        private const val SHELL_START_CHARS = 4_000
        private const val SHELL_NOTE_CHARS = 160
        private const val RADIO_LOG_TAIL = 6_000
        private const val RADIO_LOG_WAIT_MS = 15_000L
        private const val RADIO_LOG_CHARS = 1_500_000
        private const val RADIO_LINE_CHARS = 300
        private const val RADIO_LOG_KEEP = 40
        private const val TIMESTAMP_CHARS = 14
        private const val REATTACHED = "Airplane mode was on for about $REATTACH_OFF_SECONDS seconds and is off again. " +
            "Give the phone a few seconds to register, then check standalone 5G."
        private const val STANDALONE_FOLLOW_UP =
            "The modem needs a few seconds, or a re-attach, to register with the new settings. " +
                "Standalone 5G is checked below; use Check SA now to repeat it."

        fun factory(application: Application, subId: Int, plmn: String?, allPlmns: List<String>): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    FiveGFixViewModel(application, subId, plmn, allPlmns) as T
            }
    }
}
