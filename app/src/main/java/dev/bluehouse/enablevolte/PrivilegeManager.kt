package dev.bluehouse.enablevolte

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.wifi.IWifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ServiceManager
import android.util.Log
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ipc.RootService
import rikka.shizuku.ShizukuBinderWrapper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class PrivilegeMode {
    SHIZUKU,
    ROOT,
}

object PrivilegeManager {
    private const val TAG = "PrivilegeManager"
    private const val PREFS = "pixel_ims_privilege"
    private const val MODE = "mode"
    private const val LAST_ROOT_FAILURE = "last_root_failure"

    @Volatile
    private var rootBridge: IPrivilegedService? = null
    private var rootConnection: ServiceConnection? = null
    private val rootRequests = RootRequestQueue<RootConnectionResult>()

    private data class RootConnectionResult(
        val ready: Boolean,
        val error: String?,
    )

    @Volatile
    var activeMode: PrivilegeMode = PrivilegeMode.SHIZUKU
        private set

    /** How the running root service was started, for the shared diagnostics. Null while root is not running. */
    @Volatile
    internal var rootRoute: RootRoute? = null
        private set

    private const val SHIZUKU_SHELL_SECONDS = 10L
    private const val SU_SHELL_SECONDS = 30L

    /** How long a root shell that opened has to produce the root service before the person is told it did not. */
    private const val ROOT_SERVICE_SECONDS = 20L
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var rootServiceTimeout: Runnable? = null

    /** What one try at a root shell gave: the shell, or why there is none. Each route is tried in order. */
    private class RootShellOutcome(
        val shell: Shell?,
        val route: RootRoute?,
        val failures: List<Pair<RootRoute, String?>>,
    )

    /**
     * Why the last attempt to start root failed, with the time, kept for the shared diagnostics.
     * Cleared when root starts. A deliberate disconnect does not overwrite it. It is also written to
     * disk, because MIUI and HyperOS end the app's process often and the failure is wanted afterwards.
     */
    @Volatile
    private var rootFailure: String? = null

    @Volatile
    private var appContext: Context? = null

    fun lastRootFailure(context: Context): String? =
        rootFailure ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(LAST_ROOT_FAILURE, null)

    private fun rememberRootFailure(text: String?) {
        rootFailure = text
        val editor = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit() ?: return
        if (text == null) editor.remove(LAST_ROOT_FAILURE) else editor.putString(LAST_ROOT_FAILURE, text)
        editor.apply()
    }

    fun selectedMode(context: Context): PrivilegeMode? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(MODE, null)
            ?.let { runCatching { PrivilegeMode.valueOf(it) }.getOrNull() }

    fun activate(context: Context, mode: PrivilegeMode) {
        activeMode = mode
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(MODE, mode.name).apply()
        InterfaceCache.cache.clear()
    }

    fun clearMode(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(MODE).apply()
        disconnectRoot()
        InterfaceCache.cache.clear()
    }

    fun isRootReady(): Boolean = runCatching { rootBridge?.serviceUid == 0 }.getOrDefault(false)

    fun getRootSystemProperty(name: String): String? =
        if (activeMode == PrivilegeMode.ROOT && isRootReady()) {
            runCatching { rootBridge?.getAllowedSystemProperty(name) }.getOrNull()
        } else {
            null
        }

    fun setRootSystemProperty(name: String, value: String): Boolean =
        activeMode == PrivilegeMode.ROOT &&
            isRootReady() &&
            runCatching { rootBridge?.setAllowedSystemProperty(name, value) == true }.getOrDefault(false)

    fun getRootTelephonyDiagnostic(kind: String): String? {
        if (activeMode != PrivilegeMode.ROOT || !isRootReady()) return null
        return try {
            rootBridge?.getTelephonyDiagnosticSnapshot(kind)
        } catch (error: Throwable) {
            Log.w(TAG, "Root diagnostic '$kind' failed", error)
            rootBridge = null
            rootConnection = null
            InterfaceCache.cache.clear()
            null
        }
    }

    fun getRegionalModemPatchStatus(): RegionalModemPatchStatus =
        rootRegionalPatchCall { it.getRegionalModemPatchStatus() }

    fun installRegionalModemPatch(): RegionalModemPatchStatus =
        rootRegionalPatchCall { it.installRegionalModemPatch() }

    fun scheduleRegionalModemPatchRemoval(): RegionalModemPatchStatus =
        rootRegionalPatchCall { it.scheduleRegionalModemPatchRemoval() }

    /** [simPlmns] are MCC+MNC strings such as "41302". */
    fun getCapabilityPatchStatus(simPlmns: List<String>): CapabilityPatchStatus =
        rootCapabilityCall { it.getCapabilityPatchStatus(simPlmns.joinToString(",")) }

    fun installCapabilityPatch(mccs: List<String>, simPlmns: List<String>): CapabilityPatchStatus =
        rootCapabilityCall { it.installCapabilityPatch(mccs.joinToString(","), simPlmns.joinToString(",")) }

    fun scheduleCapabilityPatchRemoval(simPlmns: List<String>): CapabilityPatchStatus =
        rootCapabilityCall { it.scheduleCapabilityPatchRemoval(simPlmns.joinToString(",")) }

    private fun rootCapabilityCall(call: (IPrivilegedService) -> String): CapabilityPatchStatus {
        if (activeMode != PrivilegeMode.ROOT || !isRootReady()) {
            return CapabilityPatchStatus.unavailable("Root mode is required to read the modem's capability table.")
        }
        return runCatching {
            CapabilityPatchStatus.fromJson(call(requireNotNull(rootBridge)))
        }.getOrElse {
            Log.w(TAG, "Capability patch operation failed", it)
            CapabilityPatchStatus.unavailable(it.message ?: "Root service operation failed.")
        }
    }

    /**
     * Writes a ZIP of radio logs into [output] from the root service. Root only: the vendor
     * RIL and modem log directories are not readable through Shizuku.
     */
    fun captureRadioLogs(
        output: android.os.ParcelFileDescriptor,
        redact: Boolean,
        includeModem: Boolean,
        modemSinceMs: Long = 0L,
    ): String {
        if (activeMode != PrivilegeMode.ROOT || !isRootReady()) {
            return org.json.JSONObject()
                .put("ok", false)
                .put("message", "Root access is required to read the RIL and modem logs.")
                .toString()
        }
        return requireNotNull(rootBridge) { "Root service is not connected" }
            .captureRadioLogs(output, redact, includeModem, modemSinceMs)
    }

    /** Airplane mode on for [offSeconds], then off, so the modem re-attaches. Root only. */
    fun cycleAirplaneMode(offSeconds: Int): String = rootModemLoggingCall { it.cycleAirplaneMode(offSeconds) }

    /** Shannon modem diagnostic logging state, as JSON from the root service. Root only. */
    fun getModemLoggingStatus(): String = rootModemLoggingCall { it.getModemLoggingStatus() }

    /** Asks the vendor logger to start or stop; the result reports what it actually did. Root only. */
    fun setModemLogging(enable: Boolean): String = rootModemLoggingCall { it.setModemLogging(enable) }

    private fun rootModemLoggingCall(block: (IPrivilegedService) -> String): String {
        val bridge = rootBridge
        if (activeMode != PrivilegeMode.ROOT || !isRootReady() || bridge == null) {
            return org.json.JSONObject()
                .put("ok", false)
                .put("state", "UNSUPPORTED")
                .put("message", "Root access is required to control modem logging.")
                .toString()
        }
        return block(bridge)
    }

    fun getRootVoWifiStatus(subscriptionId: Int): RootVoWifiStatus =
        rootVoWifiCall(subscriptionId) { it.getRootVoWifiStatus(subscriptionId) }

    fun applyRootVoWifiRepair(subscriptionId: Int): RootVoWifiStatus =
        rootVoWifiCall(subscriptionId) { it.applyRootVoWifiRepair(subscriptionId) }

    fun restoreRootVoWifiRepair(subscriptionId: Int): RootVoWifiStatus =
        rootVoWifiCall(subscriptionId) { it.restoreRootVoWifiRepair(subscriptionId) }

    fun setRootImsStatusBarMonitoring(
        enabled: Boolean,
        subscriptionIds: IntArray,
    ): Boolean =
        activeMode == PrivilegeMode.ROOT &&
            isRootReady() &&
            runCatching {
                rootBridge?.setImsStatusBarMonitoring(enabled, subscriptionIds) == true
            }.onFailure {
                Log.w(TAG, "Unable to update root IMS status-bar monitoring", it)
            }.getOrDefault(false)

    private fun rootVoWifiCall(
        subscriptionId: Int,
        call: (IPrivilegedService) -> String,
    ): RootVoWifiStatus {
        if (activeMode != PrivilegeMode.ROOT || !isRootReady()) {
            return RootVoWifiStatus.unavailable(subscriptionId, "Root mode is required.")
        }
        return runCatching {
            RootVoWifiStatus.fromJson(call(requireNotNull(rootBridge)))
        }.getOrElse {
            Log.w(TAG, "Root VoWiFi operation failed", it)
            RootVoWifiStatus.unavailable(subscriptionId, it.message ?: "Root service operation failed.")
        }
    }

    private fun rootRegionalPatchCall(call: (IPrivilegedService) -> String): RegionalModemPatchStatus {
        if (activeMode != PrivilegeMode.ROOT || !isRootReady()) {
            return RegionalModemPatchStatus.unavailable("Root mode is required.")
        }
        return runCatching {
            RegionalModemPatchStatus.fromJson(call(requireNotNull(rootBridge)))
        }.getOrElse {
            Log.w(TAG, "Regional modem patch operation failed", it)
            RegionalModemPatchStatus.unavailable(it.message ?: "Root service operation failed.")
        }
    }

    fun connectRoot(
        context: Context,
        reapplyPersistedConfig: Boolean = true,
        result: (Boolean, String?) -> Unit,
    ) {
        appContext = context.applicationContext
        val shouldStart = rootRequests.enqueue { connectionResult ->
            result(connectionResult.ready, connectionResult.error)
        }
        if (!shouldStart) {
            return
        }
        if (isRootReady()) {
            completeRootConnection(context, reapplyPersistedConfig)
            return
        }
        // Verify a root shell before queuing a RootService bind. KernelSU authorizes the app
        // UID in its manager; a denied shell must not leave libsu's service bind pending.
        requestRootShell(context, reapplyPersistedConfig)
    }

    private fun requestRootShell(
        context: Context,
        reapplyPersistedConfig: Boolean,
    ) {
        Thread {
            val outcome = openRootShell(context)
            context.mainExecutor.execute {
                val shell = outcome.shell
                if (shell == null) {
                    finishRootConnection(
                        ready = false,
                        error = rootStartFailureText(outcome.failures),
                        detail = outcome.failures.joinToString("; ") { "${it.first.label}: ${it.second}" },
                    )
                    return@execute
                }
                rootRoute = outcome.route
                bindRootService(context, reapplyPersistedConfig, shell, outcome.route)
            }
        }.start()
    }

    /**
     * Asks for a root shell by each route in turn and stops at the first that gives one. Shizuku's root shell comes
     * first when it is available: it needs no prompt, so it cannot wait on one that never appears.
     */
    private fun openRootShell(context: Context): RootShellOutcome {
        val failures = mutableListOf<Pair<RootRoute, String?>>()
        for (route in rootRoutes(ShizukuShell.rootAvailable())) {
            val opened = runCatching {
                val builder = Shell.Builder.create().setContext(context.applicationContext)
                when (route) {
                    RootRoute.SHIZUKU -> builder.setTimeout(SHIZUKU_SHELL_SECONDS).build(ShizukuShell.openShell())
                    RootRoute.SU -> builder.setTimeout(SU_SHELL_SECONDS).build(*rootShellCommand())
                }
            }
            val shell = opened.getOrNull()
            if (shell?.isRoot == true) return RootShellOutcome(shell, route, failures)
            Thread { runCatching { shell?.waitAndClose(2, TimeUnit.SECONDS) } }.start()
            Log.w(TAG, "Root shell through ${route.label} failed", opened.exceptionOrNull())
            val reason = opened.exceptionOrNull()?.let { DiagnosticsReport.brief(it, frames = 0) }
                ?: "a shell started but it was not UID 0"
            failures += route to reason
        }
        return RootShellOutcome(null, null, failures)
    }

    private fun bindRootService(
        context: Context,
        reapplyPersistedConfig: Boolean,
        shell: Shell,
        route: RootRoute?,
    ) {
        val connection = object : ServiceConnection {
            // A connection that was given up on (timed out, or the person left Root mode) must not answer late.
            private val stale get() = rootConnection !== this

            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (stale) return
                // It answered: the saved profile may still take a while to reapply, and that is not a failure to start.
                cancelRootServiceTimeout()
                rootBridge = IPrivilegedService.Stub.asInterface(service)
                forwardingVerdicts.clear()
                val ready = isRootReady()
                Log.i(TAG, "Root service connected: component=$name ready=$ready")
                if (!ready) rootBridge = null
                if (ready) {
                    completeRootConnection(context, reapplyPersistedConfig)
                } else {
                    finishRootConnection(false, "The root service did not start as UID 0")
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                if (stale) return
                Log.w(TAG, "Root service disconnected: $name")
                rootBridge = null
                rootConnection = null
                InterfaceCache.cache.clear()
                finishRootConnection(false, "Root service disconnected before setup completed")
            }

            override fun onNullBinding(name: ComponentName) {
                if (stale) return
                rootBridge = null
                rootConnection = null
                finishRootConnection(
                    false,
                    "The root shell was verified, but the root service returned no Binder. Check the root manager " +
                        "profile and service startup logs.",
                )
            }

            override fun onBindingDied(name: ComponentName) {
                if (stale) return
                Log.w(TAG, "Root service binding died: $name")
                rootBridge = null
                rootConnection = null
                InterfaceCache.cache.clear()
                finishRootConnection(false, "Root service binding died before setup completed")
            }
        }
        rootConnection = connection
        armRootServiceTimeout(connection, route)
        runCatching {
            val intent = Intent(context, PrivilegedService::class.java)
            // Execute the launch task on the verified shell; RootService.bind() would create
            // another main shell using libsu's direct Runtime.exec("su") path.
            val task = RootService.bindOrTask(intent, context.mainExecutor, connection)
            Thread {
                try {
                    if (task != null) shell.execTask(task)
                } catch (error: Exception) {
                    Log.w(TAG, "Root service launch failed", error)
                    context.mainExecutor.execute {
                        runCatching { RootService.unbind(connection) }
                        finishRootConnection(false, "Root service launch failed: ${error.message}")
                    }
                } finally {
                    runCatching { shell.waitAndClose(2, TimeUnit.SECONDS) }
                }
            }.start()
        }.onFailure {
            Thread { runCatching { shell.waitAndClose(2, TimeUnit.SECONDS) } }.start()
            Log.w(TAG, "Unable to bind root service", it)
            rootConnection = null
            finishRootConnection(false, it.message ?: "Unable to request root access")
        }
    }

    /**
     * A root shell that opened does not guarantee a root service: nothing tells libsu's caller when the process it
     * started never reports back. Without this the dialog would stay on "Connecting" for good.
     */
    private fun armRootServiceTimeout(connection: ServiceConnection, route: RootRoute?) {
        val timeout = Runnable {
            if (rootConnection !== connection) return@Runnable
            Log.w(TAG, "The root service did not answer within $ROOT_SERVICE_SECONDS seconds (${route?.label})")
            runCatching { RootService.unbind(connection) }
            finishRootConnection(false, rootServiceTimeoutText(route, ROOT_SERVICE_SECONDS))
        }
        rootServiceTimeout = timeout
        mainHandler.postDelayed(timeout, ROOT_SERVICE_SECONDS * 1000)
    }

    private fun cancelRootServiceTimeout() {
        rootServiceTimeout?.let(mainHandler::removeCallbacks)
        rootServiceTimeout = null
    }

    private fun completeRootConnection(
        context: Context,
        reapplyPersistedConfig: Boolean,
    ) {
        if (!reapplyPersistedConfig) {
            finishRootConnection(true, null)
            return
        }
        Thread {
            val reapplied = runCatching {
                RootCarrierConfigPersistence.reapplyAll(context.applicationContext)
            }.onFailure {
                Log.w(TAG, "Unable to reapply the saved Root CarrierConfig profile", it)
            }.getOrDefault(false)
            context.mainExecutor.execute {
                finishRootConnection(
                    true,
                    if (reapplied) null else "The saved Root SIM profile could not be fully reapplied",
                )
            }
        }.start()
    }

    private fun finishRootConnection(ready: Boolean, error: String?, detail: String? = null, record: Boolean = true) {
        cancelRootServiceTimeout()
        if (ready) {
            rememberRootFailure(null)
        } else if (record) {
            rememberRootFailure(
                listOfNotNull(
                    SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
                    error,
                    detail?.let { "[$it]" },
                ).joinToString(" "),
            )
        }
        if (!ready) {
            forwardingVerdicts.clear()
            rootBridge = null
            rootConnection = null
            rootRoute = null
            InterfaceCache.cache.clear()
        }
        val connectionResult = RootConnectionResult(ready, error)
        rootRequests.complete(connectionResult).forEach { callback -> callback(connectionResult) }
    }

    fun disconnectRoot() {
        rootConnection?.let { runCatching { RootService.unbind(it) } }
        rootConnection = null
        rootBridge = null
        finishRootConnection(false, "Root service was disconnected", record = false)
    }

    fun getPrivilegedWifiState(): Int =
        when (activeMode) {
            PrivilegeMode.ROOT ->
                requireNotNull(rootBridge) { "Root service is not connected" }.wifiEnabledState
            PrivilegeMode.SHIZUKU ->
                shizukuWifiService().wifiEnabledState
        }

    fun setPrivilegedWifiEnabled(enabled: Boolean): Boolean =
        when (activeMode) {
            PrivilegeMode.ROOT ->
                requireNotNull(rootBridge) { "Root service is not connected" }.setWifiEnabled(enabled)
            PrivilegeMode.SHIZUKU ->
                shizukuWifiService().setWifiEnabled("com.android.shell", enabled)
        }

    private fun shizukuWifiService(): IWifiManager {
        val directBinder = ServiceManager.getService(Context.WIFI_SERVICE)
            ?: error("Wi-Fi service is unavailable")
        return IWifiManager.Stub.asInterface(ShizukuBinderWrapper(directBinder))
    }

    /**
     * Per service: whether the Binder the root process forwards answers. On a phone where it does not (every reply
     * comes back empty), Shizuku's root is used for that service when it is there. Cleared whenever root restarts.
     */
    private val forwardingVerdicts = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    internal fun rootForwardingNote(): String? = rootForwardingLine(forwardingVerdicts)

    private fun descriptorOf(binder: IBinder): String? = runCatching { binder.interfaceDescriptor }.getOrNull()

    private fun rootForwarded(name: String, directBinder: IBinder): IBinder {
        val forwarded = rootBridge?.getSystemService(name) ?: error("Root service is not connected")
        val answers = forwardingVerdicts.getOrPut(name) {
            forwardedBinderAnswers(descriptorOf(forwarded), descriptorOf(directBinder))
        }
        if (answers) return forwarded
        if (!ShizukuShell.available()) return forwarded
        Log.w(TAG, "The root service gave an empty reply for $name; using Shizuku's root for it")
        return ShizukuBinderWrapper(directBinder)
    }

    fun wrapService(name: String, directBinder: IBinder): IBinder =
        when (activeMode) {
            PrivilegeMode.ROOT -> rootForwarded(name, directBinder)
            PrivilegeMode.SHIZUKU -> ShizukuBinderWrapper(directBinder)
        }
}
