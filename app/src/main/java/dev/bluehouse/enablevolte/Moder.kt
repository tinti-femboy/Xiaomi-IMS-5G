package dev.bluehouse.enablevolte

import android.annotation.SuppressLint
import android.app.IActivityManager
import android.app.UiAutomationConnection
import android.app.IInstrumentationWatcher
import android.content.ComponentName
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Build.VERSION_CODES
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.os.IInterface
import android.os.IBinder
import android.os.Parcel
import android.os.PersistableBundle
import android.os.IPowerManager
import android.os.ServiceManager
import android.telephony.CarrierConfigManager
import android.telephony.AccessNetworkConstants
import android.telephony.AccessNetworkUtils
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfo
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.ICellInfoCallback
import android.telephony.NetworkRegistrationInfo
import android.telephony.RadioAccessSpecifier
import android.telephony.ServiceState
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.telephony.TelephonyFrameworkInitializer
import android.util.Log
import androidx.annotation.RequiresApi
import com.android.internal.telephony.ICarrierConfigLoader
import com.android.internal.telephony.IBooleanConsumer
import com.android.internal.telephony.IPhoneSubInfo
import com.android.internal.telephony.ISub
import com.android.internal.telephony.ITelephony
import rikka.shizuku.SystemServiceHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

object InterfaceCache {
    val cache = java.util.concurrent.ConcurrentHashMap<String, IInterface>()
}

open class Moder {
    @Suppress("ktlint:standard:property-naming")
    val KEY_IMS_USER_AGENT = "ims.ims_user_agent_string"

    protected inline fun <reified T : IInterface> loadCachedInterface(interfaceLoader: () -> T): T {
        // On a Xiaomi 12 every call through an interface kept from an earlier moment came back empty (zeros and nulls,
        // no error) while the same call on a binder looked up just then worked, so there nothing is kept.
        if (!DeviceProfiles.current.isTensorPixel && PrivilegeManager.activeMode == PrivilegeMode.SHIZUKU) return interfaceLoader()
        InterfaceCache.cache[T::class.java.name]?.let {
            return it as T
        } ?: run {
            val i = interfaceLoader()
            InterfaceCache.cache[T::class.java.name] = i
            return i
        }
    }

    /**
     * The binder of a telephony service. Phones other than Pixels ask the service manager at the moment of the call (the
     * lookup the transport self-test makes, which worked on a Xiaomi 12); Pixels keep asking the framework's registerer.
     */
    protected fun serviceBinder(name: String, viaFramework: () -> IBinder?): IBinder {
        if (!DeviceProfiles.current.isTensorPixel) {
            runCatching { ServiceManager.getService(name) }.getOrNull()?.let { return it }
        }
        val binder = try {
            viaFramework()
        } catch (e: NoClassDefFoundError) {
            ServiceManager.getService(name)
        }
        return binder ?: error("The $name service is not registered")
    }

    protected val carrierConfigLoader: ICarrierConfigLoader
        get() =
            ICarrierConfigLoader.Stub.asInterface(
                PrivilegeManager.wrapService(
                    Context.CARRIER_CONFIG_SERVICE,
                    serviceBinder(Context.CARRIER_CONFIG_SERVICE) {
                        TelephonyFrameworkInitializer.getTelephonyServiceManager().carrierConfigServiceRegisterer.get()
                    },
                ),
            )

    protected val telephony: ITelephony
        get() =
            ITelephony.Stub.asInterface(
                PrivilegeManager.wrapService(
                    Context.TELEPHONY_SERVICE,
                    serviceBinder(Context.TELEPHONY_SERVICE) {
                        TelephonyFrameworkInitializer.getTelephonyServiceManager().telephonyServiceRegisterer.get()
                    },
                ),
            )

    protected val phoneSubInfo: IPhoneSubInfo
        get() =
            IPhoneSubInfo.Stub.asInterface(
                PrivilegeManager.wrapService(
                    "iphonesubinfo",
                    serviceBinder("iphonesubinfo") {
                        TelephonyFrameworkInitializer.getTelephonyServiceManager().phoneSubServiceRegisterer.get()
                    },
                ),
            )

    protected val sub: ISub
        get() =
            ISub.Stub.asInterface(
                PrivilegeManager.wrapService(
                    "isub",
                    serviceBinder("isub") {
                        TelephonyFrameworkInitializer.getTelephonyServiceManager().subscriptionServiceRegisterer.get()
                    },
                ),
            )
}

/**
 * A deliberate pause inside a privileged sequence.
 *
 * The functions that call this are suspend so the compiler keeps them off the
 * main thread. The pause itself blocks rather than using delay: these are
 * multi-step modem writes, and a cancellation landing between two steps —
 * navigating away mid-operation, say — would leave the radio half-configured.
 */
private fun settlePause(millis: Long) = Thread.sleep(millis)

/** How long a background caller waits for the Shizuku broker to report its result. */
private const val BROKER_TIMEOUT_SECONDS = 5L

/** On phones other than Pixels, how often and how long to wait before the read-back is called unconfirmed. */
// The carrier configuration is empty for a few seconds after an override while the phone reloads it (a Xiaomi 12 took longer than two).
private const val READ_BACK_RETRIES = 6
private const val READ_BACK_PAUSE_MS = 1_000L
private const val SHOWS_CHANGE_READS = 8
private const val SHOWS_CHANGE_PAUSE_MS = 750L
private const val TRACE_NOTE_ENTRIES = 4
private const val READ_VIA_SHELL = "the Shizuku shell"
private const val MAX_SHELL_SLOT = 9
private const val SHELL_MASK_WAIT_MS = 8_000L
private const val SHELL_MASK_CHARS = 2_000
private const val KEY_NOTE_CHARS = 36
private const val ANSWER_NOTE_CHARS = 60

class CarrierModer(
    private val context: Context,
) : Moder() {
    fun getActiveSubscriptionInfoForSimSlotIndex(index: Int): SubscriptionInfo? {
        val sub = this.loadCachedInterface { sub }
        try {
            return sub.getActiveSubscriptionInfoForSimSlotIndex(index, null, null)
        } catch (e: NoSuchMethodError) {
        }
        try {
            val method = sub.javaClass.getMethod("getActiveSubscriptionInfoForSimSlotIndex", Int::class.javaPrimitiveType, String::class.java)
            return method.invoke(sub, index, null) as? SubscriptionInfo
        } catch (e: NoSuchMethodException) {
        }
        // A newer Android (18+) changed the signature again: match by name and parameter types.
        return HiddenApi.call(sub, "getActiveSubscriptionInfoForSimSlotIndex", HiddenApi.Args(ints = listOf(index), strings = listOf(null, null)))
            as? SubscriptionInfo
    }

    @Suppress("UNCHECKED_CAST")
    val subscriptions: List<SubscriptionInfo>
        get() {
            val sub = this.loadCachedInterface { sub }
            try {
                return sub.getActiveSubscriptionInfoList(null, null, true) ?: emptyList()
            } catch (e: NoSuchMethodError) {
            }
            try {
                val method = sub.javaClass.getMethod("getActiveSubscriptionInfoList", String::class.java, String::class.java)
                return (method.invoke(sub, null, null) as? List<SubscriptionInfo>) ?: emptyList()
            } catch (e: NoSuchMethodException) {
            }
            try {
                val method = sub.javaClass.getMethod("getActiveSubscriptionInfoList", String::class.java)
                return (method.invoke(sub, null) as? List<SubscriptionInfo>) ?: emptyList()
            } catch (e: NoSuchMethodException) {
            }
            return (
                HiddenApi.call(sub, "getActiveSubscriptionInfoList", HiddenApi.Args(strings = listOf(null, null), booleans = listOf(true)))
                    as? List<SubscriptionInfo>
                ) ?: emptyList()
        }

    val defaultSubId: Int
        get() {
            val sub = this.loadCachedInterface { sub }
            return sub.defaultSubId
        }

    val deviceSupportsIMS: Boolean
        get() {
            val res = Resources.getSystem()
            val volteConfigId = res.getIdentifier("config_device_volte_available", "bool", "android")
            return res.getBoolean(volteConfigId)
        }

    suspend fun restoreAllManagedSettingsAndReboot() {
        subscriptions.forEach { SubscriptionModer(context, it.subscriptionId).restoreGoogleDefaults() }
        context.getSharedPreferences("pixel_ims_5g_network_modes", Context.MODE_PRIVATE).edit().clear().commit()
        WhatsNewStore.forget(context)
        val power = IPowerManager.Stub.asInterface(
            PrivilegeManager.wrapService(
                Context.POWER_SERVICE,
                ServiceManager.getService(Context.POWER_SERVICE),
            ),
        )
        power.reboot(false, "Pixel IMS 5G restore", false)
    }

    /** Reboots so the modem reloads its firmware files; only called after the user confirms. */
    fun reboot(reason: String) {
        val power = IPowerManager.Stub.asInterface(
            PrivilegeManager.wrapService(
                Context.POWER_SERVICE,
                ServiceManager.getService(Context.POWER_SERVICE),
            ),
        )
        power.reboot(false, reason, false)
    }
}

class SubscriptionModer(
    private val context: Context,
    val subscriptionId: Int,
) : Moder() {
    @Suppress("ktlint:standard:property-naming")
    private val TAG = "CarrierModer"

    companion object {
        private const val NETWORK_PREFS = "pixel_ims_5g_network_modes"
        private const val ORIGINAL_MASK_PREFIX = "original_user_mask_"
        private const val ORIGINAL_CARRIER_MASK_PREFIX = "original_carrier_mask_"
        private const val ORIGINAL_NR_AVAIL_PREFIX = "original_nr_availability_"
        private const val PROFILE_MODE_PREFIX = "radio_profile_mode_"
        private const val LAST_ACTION_PREFIX = "last_action_"
        private const val LAST_USER_MASK_PREFIX = "last_user_mask_"
        private const val LAST_CARRIER_MASK_PREFIX = "last_carrier_mask_"
        private const val LAST_LTE_BANDS_PREFIX = "last_lte_bands_"
        private const val LAST_NR_BANDS_PREFIX = "last_nr_bands_"
        private const val LAST_NR_AVAIL_PREFIX = "last_nr_availability_"
        private const val LAST_PROFILE_MODE_PREFIX = "last_radio_profile_mode_"
        private const val LAST_CA_PREFIX = "last_tensor_ca_"
        private const val CACHED_LTE_BANDS_PREFIX = "cached_lte_bands_"
        private const val CACHED_NR_BANDS_PREFIX = "cached_nr_bands_"
        private const val BAND_CACHE_VALID_PREFIX = "band_cache_valid_"
        private const val EASY_MODE_PREFIX = "easy_mode_"
        private const val ORIGINAL_CA_PREFIX = "original_tensor_ca_"
        private const val ROOT_FORCE_ACTIVE_PREFIX = "root_force_active_"
        private const val ROOT_FORCE_MASK_PREFIX = "root_force_mask_"
        private const val ROOT_FORCE_NR_AVAIL_PREFIX = "root_force_nr_availability_"
        private const val ROOT_FORCE_LTE_BANDS_PREFIX = "root_force_lte_bands_"
        private const val ROOT_FORCE_NR_BANDS_PREFIX = "root_force_nr_bands_"
        private const val ROOT_FORCE_PROPERTY_PREFIX = "root_force_property_"
        private const val ROOT_VOWIFI_CONFIG_SNAPSHOT_PREFIX = "root_vowifi_config_snapshot_"
        private const val OEM_RIL_SERVICE = "telephony.oem.oemrilhook"
        private const val OEM_RIL_DESCRIPTOR = "com.samsung.slsi.telephony.oem.oemrilhook.IOemRilHook"
        private const val OEM_RIL_GET_RADIO_NODE = 1
        private const val OEM_RIL_SET_RADIO_NODE_INT = 2
        private const val TENSOR_LTE_CA_ENABLEMENT_NODE = 12300
        private val ROOT_FORCE_REASONS = listOf(
            0 to "User",
            1 to "Power",
            2 to "Carrier",
            3 to "2G control",
            4 to "Test",
        )
        private val ROOT_FORCE_PROPERTIES = listOf(
            "persist.dbg.ims_volte_enable" to "1",
            "persist.dbg.volte_avail_ovr" to "1",
            "persist.dbg.wfc_avail_ovr" to "1",
            "persist.dbg.vt_avail_ovr" to "1",
        )

        /**
         * The IMS issue the service state settles by itself, or null when the SIM is in service and the checks go on.
         * An unreadable state is not "no service": on phones other than Tensor Pixels it is reported as unreadable.
         */
        internal fun serviceIssue(inService: Boolean?, tensorPixel: Boolean): ImsIssue? = when {
            inService == true -> null
            inService == null && !tensorPixel -> ImsIssue.STATUS_UNAVAILABLE
            else -> ImsIssue.NO_CELLULAR_SERVICE
        }
    }

    enum class ImsIssue {
        REGISTERED,
        NO_CELLULAR_SERVICE,
        VOLTE_DISABLED_BY_CONFIG,
        LTE_NR_NOT_ALLOWED,
        CARRIER_PROVISIONING_OR_NETWORK,
        STATUS_UNAVAILABLE,
    }

    data class ImsDiagnosis(
        val registered: Boolean,
        val issue: ImsIssue,
    )

    data class EasyModeResult(
        val applied: Boolean,
        val caEnabled: Boolean?,
    )

    data class NetworkGate(
        val reason: Int,
        val label: String,
        val mask: Long?,
        val lteAllowed: Boolean,
        val nrAllowed: Boolean,
    )

    enum class RootForceVerdict {
        NR_CONNECTED,
        NSA_AVAILABLE,
        LOCAL_POLICY_BLOCKED,
        WAITING_FOR_NR_CELL,
        MODEM_OR_NETWORK_REJECTED,
        UNKNOWN,
    }

    data class RootForceReport(
        val active: Boolean,
        val gates: List<NetworkGate>,
        val carrierNsa: Boolean,
        val carrierSa: Boolean,
        val nrAvailable: Boolean?,
        val endcAvailable: Boolean?,
        val dataRat: String,
        val verdict: RootForceVerdict,
    )

    data class RootForceResult(
        val applied: Boolean,
        val failedGates: List<String>,
        val report: RootForceReport,
    )

    data class ShizukuRegionalResult(
        val applied: Boolean,
        val failedGates: List<String>,
        val limitations: List<String>,
        val report: RootForceReport,
    )

    val easyModeEnabled: Boolean
        get() = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
            .getBoolean(EASY_MODE_PREFIX + subscriptionId, false)

    suspend fun setEasyMode(enabled: Boolean): EasyModeResult {
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        if (!enabled) {
            prefs.edit().putBoolean(EASY_MODE_PREFIX + subscriptionId, false).apply()
            return EasyModeResult(true, getTensorLteCaEnabled())
        }
        saveChangeSnapshot("Enabled VoLTE + LTE CA Easy Mode")
        if (!prefs.contains(ORIGINAL_CA_PREFIX + subscriptionId)) {
            prefs.edit().putInt(
                ORIGINAL_CA_PREFIX + subscriptionId,
                when (getTensorLteCaEnabled()) { true -> 1; false -> 0; null -> -1 },
            ).apply()
        }
        setBandSelectionInternal(intArrayOf(), intArrayOf())
        setRadioMode(1, recordChange = false)
        publishBundle {
            it.putBoolean(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_ENHANCED_4G_LTE_ON_BY_DEFAULT_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL, false)
            it.putBoolean(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL, false)
            it.putBoolean(CarrierConfigManager.KEY_SHOW_4G_FOR_LTE_DATA_ICON_BOOL, false)
            it.putBoolean(CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL, true)
        }
        val caRequested = if (getTensorLteCaEnabled() == true) true else setTensorLteCaEnabled(true)
        restartIMSRegistration()
        settlePause(750)
        val caEnabled = getTensorLteCaEnabled()
        val applied = isVoLteConfigEnabled && (caEnabled != false || caRequested != false)
        prefs.edit().putBoolean(EASY_MODE_PREFIX + subscriptionId, applied).apply()
        return EasyModeResult(applied, caEnabled)
    }

    data class FiveGSettingsResult(
        val volte: Boolean,
        val vonr: Boolean?,
        val nrModes: Boolean,
        val ltePlusIcon: Boolean,
        val lteCa: Boolean?,
        /** Whether the user and carrier network-type masks now allow 5G; null when they were left alone. */
        val networkTypesOpen: Boolean? = null,
        /**
         * How many settings the carrier configuration returned on read-back. Null means the read failed and 0 an
         * empty answer: either way the read-back says nothing about whether the change applied.
         */
        val configKeys: Int? = null,
        /** How the change was sent, for example "broker: FAILED; direct: returned without error". */
        val overrideNote: String? = null,
        /** Set when the settings above came from another route because the normal read came back empty. */
        val readVia: String? = null,
        /** The network-type masks could not be read, so the policy was left as it is. */
        val networkTypesUnreadable: Boolean = false,
    ) {
        /** The carrier configuration answered with real content, so a "false" above means off, not unreadable. */
        val readable: Boolean get() = (configKeys ?: 0) > 0

        /** Everything this change set reads back as set. */
        val settled: Boolean get() = volte && vonr != false && nrModes
    }

    /**
     * The Android half of "Fix 5G": VoLTE, VoNR, the LTE+ icon, LTE carrier aggregation and
     * 5G NSA + SA. Bands are left as they are, and so is the network-type preference unless
     * [openNetworkTypes] is set (then NR and LTE are added to the user and carrier masks only if
     * either leaves one out). Undo restores the previous state from the snapshot.
     */
    suspend fun applyFiveGSettings(openNetworkTypes: Boolean = false): FiveGSettingsResult {
        saveChangeSnapshot("Fix 5G: carrier settings")
        val vonrSupported = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        publishBundle {
            it.putBoolean(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_ENHANCED_4G_LTE_ON_BY_DEFAULT_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL, false)
            it.putBoolean(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL, false)
            it.putBoolean(CarrierConfigManager.KEY_SHOW_4G_FOR_LTE_DATA_ICON_BOOL, false)
            if (vonrSupported) {
                it.putBoolean(CarrierConfigManager.KEY_VONR_ENABLED_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_VONR_SETTING_VISIBILITY_BOOL, true)
            }
            it.putIntArray(
                CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                intArrayOf(CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA, CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA),
            )
        }
        val networkTypesOpen = if (openNetworkTypes) openNrNetworkTypes() else null
        val networkTypesUnreadable = openNetworkTypes && networkTypesOpen == null
        val ca = if (getTensorLteCaEnabled() == true) true else setTensorLteCaEnabled(true)
        restartIMSRegistration()
        settlePause(750)
        fun readBack() = FiveGSettingsResult(
            volte = isVoLteConfigEnabled,
            vonr = if (vonrSupported) isVoNrConfigEnabled else null,
            nrModes = nrAvailabilityIndex == 3,
            ltePlusIcon = !getBooleanValue(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL),
            lteCa = ca,
            networkTypesOpen = networkTypesOpen,
            networkTypesUnreadable = networkTypesUnreadable,
            configKeys = readConfigKeyCount(),
        )
        var result = readBack()
        if (!DeviceProfiles.current.isTensorPixel) {
            // Some ROMs publish an override a moment later: ask again before calling it unconfirmed.
            for (attempt in 1..READ_BACK_RETRIES) {
                if (result.settled) break
                settlePause(READ_BACK_PAUSE_MS)
                result = readBack()
            }
        }
        if (!result.readable && ShizukuShell.carrierConfigCommandUsable()) result = shellReadBack(result, vonrSupported)
        val sent = OverrideTrace.recent(context, subscriptionId).takeLast(TRACE_NOTE_ENTRIES)
        return result.copy(overrideNote = sent.takeIf { it.isNotEmpty() }?.joinToString("; ") { it.display() })
    }

    /**
     * Reads the settings Fix 5G sets through the phone's own shell command, for phones where the normal read comes
     * back empty. The raw answers are kept in the trace so a report shows what the shell really printed.
     */
    private fun shellReadBack(previous: FiveGSettingsResult, vonrSupported: Boolean): FiveGSettingsResult {
        val slot = shellSlot() ?: return previous
        val keys = buildList {
            add(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL)
            add(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL)
            add(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)
            if (vonrSupported) {
                add(CarrierConfigManager.KEY_VONR_ENABLED_BOOL)
                add(CarrierConfigManager.KEY_VONR_SETTING_VISIBILITY_BOOL)
            }
        }
        val answers = runCatching { ShellCarrierConfig.read(ShizukuShell.runner, slot, keys) }.getOrNull()
        if (answers == null) {
            OverrideTrace.record(context, subscriptionId, "shell read-back", "could not run", "slot $slot")
            return previous
        }
        val understood = answers.count { it.understood }
        OverrideTrace.record(
            context,
            subscriptionId,
            "shell read-back",
            "$understood of ${answers.size} understood",
            answers.joinToString(" | ") { answer -> "${answer.key.take(KEY_NOTE_CHARS)}=${answer.raw.trim().take(ANSWER_NOTE_CHARS)}" },
        )
        if (understood == 0) return previous
        val byKey = answers.associateBy { it.key }
        val nrModes = byKey[CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY]?.ints
        return previous.copy(
            volte = byKey[CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL]?.boolean == true,
            vonr = if (vonrSupported) {
                byKey[CarrierConfigManager.KEY_VONR_ENABLED_BOOL]?.boolean == true &&
                    byKey[CarrierConfigManager.KEY_VONR_SETTING_VISIBILITY_BOOL]?.boolean == true
            } else {
                null
            },
            nrModes = nrModes != null &&
                nrModes.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA) &&
                nrModes.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA),
            ltePlusIcon = byKey[CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL]?.boolean == false,
            configKeys = understood,
            readVia = READ_VIA_SHELL,
        )
    }

    /** The SIM slot for a shell command, or null when it cannot be found. */
    private fun shellSlot(): Int? = runCatching { simSlotIndex }.getOrNull()?.takeIf { it in 0..MAX_SHELL_SLOT }

    /** How many settings the carrier configuration returns, or null when it cannot be read; 0 is an empty answer. */
    private fun readConfigKeyCount(): Int? = try {
        readConfigSnapshot()?.size()
    } catch (error: Throwable) {
        OverrideTrace.record(context, subscriptionId, "read-back", "FAILED", DiagnosticsReport.brief(error, frames = 2))
        null
    }

    /**
     * Adds NR and LTE to the user and carrier network-type masks when either leaves one out, and
     * does nothing otherwise, so a phone that already allows 5G keeps its own preference.
     */
    private fun openNrNetworkTypes(): Boolean? {
        val phone = this.loadCachedInterface { telephony }
        val needed = TelephonyManager.NETWORK_TYPE_BITMASK_NR or TelephonyManager.NETWORK_TYPE_BITMASK_LTE
        val masks = listOf(
            TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER,
            TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER,
        ).map { reason -> runCatching { phone.getAllowedNetworkTypesForReason(subscriptionId, reason) }.getOrNull() }
        // No answer, or a mask of 0 (an empty reply), says nothing about the policy: leave it as it is.
        if (masks.any { it == null || it == 0L }) return null
        val readable = masks.filterNotNull()
        if (readable.all { it and needed == needed }) return true
        if (!setRadioMode(1, recordChange = false)) return false
        return listOf(
            TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER,
            TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER,
        ).all { reason ->
            runCatching { phone.getAllowedNetworkTypesForReason(subscriptionId, reason) and needed == needed }.getOrDefault(false)
        }
    }

    /**
     * Reads the live state and decides, from what Android exposes, whether the phone is on 5G
     * standalone and, if not, whether a setting on the phone is what holds it back. Reads only;
     * works with root or Shizuku. [simPlmn] is the SIM's MCC+MNC.
     */
    fun getStandaloneReadiness(simPlmn: String?): StandaloneReadiness {
        val radio = getRadioDiagnostics()
        return standaloneReadinessFrom(radio, getRootForceReport(radio), simPlmn)
    }

    /** The same check from readings the caller already has, for example the last sample of a field test. */
    fun standaloneReadinessFrom(
        radio: RadioDiagnostics,
        force: RootForceReport,
        simPlmn: String?,
    ): StandaloneReadiness {
        val voNr = if (Build.VERSION.SDK_INT >= VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching { getBooleanValue(CarrierConfigManager.KEY_VONR_ENABLED_BOOL) }.getOrNull()
        } else {
            null
        }
        return StandaloneReadinessRules.evaluate(
            StandaloneInputs(
                inService = radio.serviceState == "In service",
                dataRat = radio.dataRat,
                nrState = radio.nrState,
                servingNrBands = radio.servingNrBands.toList(),
                visibleNrBands = radio.nrBands.toList(),
                nrAvailable = radio.nrAvailable,
                endcAvailable = radio.endcAvailable,
                gates = force.gates.map { NrGate(it.label, it.mask != null, it.lteAllowed, it.nrAllowed) },
                carrierNsa = force.carrierNsa,
                carrierSa = force.carrierSa,
                voNrEnabled = voNr,
                imsRegistered = radio.imsRegistered,
                imsTransport = radio.imsTransport,
                rejectCause = radio.registrationRejectCause,
                registeredPlmn = radio.registeredPlmn?.takeIf { it.isNotBlank() } ?: radio.operatorNumeric.ifBlank { null },
                simPlmn = simPlmn,
                serviceState = radio.serviceState,
                // The service state came from elsewhere because this route had nothing: its other answers are as empty.
                imsReadable = radio.serviceStateVia == null,
            ),
        )
    }

    val radioModeIndex: Int
        get() {
            return context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
                .getInt(PROFILE_MODE_PREFIX + subscriptionId, 0)
        }

    fun setRadioMode(index: Int, recordChange: Boolean = true): Boolean {
        val phone = this.loadCachedInterface { telephony }
        val userReason = TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER
        val carrierReason = TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER
        val currentUser = phone.getAllowedNetworkTypesForReason(subscriptionId, userReason)
        val currentCarrier = phone.getAllowedNetworkTypesForReason(subscriptionId, carrierReason)
        // A mask of 0 is an empty reply. Adding NR and LTE to it would drop every other network type the phone allows.
        if (currentUser == 0L || currentCarrier == 0L) return false
        if (recordChange) saveChangeSnapshot("Radio profile changed")
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        val originalKey = ORIGINAL_MASK_PREFIX + subscriptionId
        val originalCarrierKey = ORIGINAL_CARRIER_MASK_PREFIX + subscriptionId

        if (index != 0 && !prefs.contains(originalKey)) {
            prefs.edit()
                .putLong(originalKey, currentUser)
                .putLong(originalCarrierKey, currentCarrier)
                .apply()
        }

        val requestedUser = when (index) {
            0 -> prefs.getLong(originalKey, currentUser)
            1 -> currentUser or
                TelephonyManager.NETWORK_TYPE_BITMASK_NR or
                TelephonyManager.NETWORK_TYPE_BITMASK_LTE
            2 -> TelephonyManager.NETWORK_TYPE_BITMASK_NR
            else -> throw IllegalArgumentException("Unknown radio mode index: $index")
        }
        val requestedCarrier = when (index) {
            0 -> prefs.getLong(originalCarrierKey, currentCarrier)
            else -> currentCarrier or
                TelephonyManager.NETWORK_TYPE_BITMASK_NR or
                TelephonyManager.NETWORK_TYPE_BITMASK_LTE
        }

        val carrierChanged = setAllowedNetworkTypesForReason(phone, carrierReason, requestedCarrier)
        val userChanged = setAllowedNetworkTypesForReason(phone, userReason, requestedUser)
        if (carrierChanged && userChanged) {
            prefs.edit().putInt(PROFILE_MODE_PREFIX + subscriptionId, index).apply()
        }
        if (carrierChanged && userChanged && index == 0) {
            prefs.edit().remove(originalKey).remove(originalCarrierKey).apply()
        }
        return carrierChanged && userChanged
    }

    private fun encode(values: IntArray): String = values.joinToString(",")

    private fun decode(value: String?): IntArray = value.orEmpty()
        .split(',')
        .mapNotNull { it.trim().toIntOrNull() }
        .distinct()
        .sorted()
        .toIntArray()

    private fun saveChangeSnapshot(action: String) {
        val phone = this.loadCachedInterface { telephony }
        val bands = try { getBandSelection() } catch (_: Exception) { BandSelection(intArrayOf(), intArrayOf()) }
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)

        // A mask of 0 is what an empty reply reads as, never a real setting. Keeping it would make Undo write 0 back,
        // which allows no network type at all, so it is kept as "not known" (-1) and Undo leaves that mask alone.
        fun mask(reason: Int): Long = phone.getAllowedNetworkTypesForReason(subscriptionId, reason).takeIf { it != 0L } ?: -1L
        // The same for the carrier's 5G modes: an unreadable configuration is not an empty list.
        val nrAvailability = runCatching { readConfigSnapshot() }.getOrNull()
            ?.takeIf { it.size() > 0 }
            ?.getIntArray(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)
        val editor = prefs.edit()
            .putString(LAST_ACTION_PREFIX + subscriptionId, action)
            .putLong(LAST_USER_MASK_PREFIX + subscriptionId, mask(TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER))
            .putLong(LAST_CARRIER_MASK_PREFIX + subscriptionId, mask(TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER))
            .putString(LAST_LTE_BANDS_PREFIX + subscriptionId, encode(bands.lteBands))
            .putString(LAST_NR_BANDS_PREFIX + subscriptionId, encode(bands.nrBands))
            .putInt(LAST_PROFILE_MODE_PREFIX + subscriptionId, prefs.getInt(PROFILE_MODE_PREFIX + subscriptionId, 0))
            .putInt(
                LAST_CA_PREFIX + subscriptionId,
                when (getTensorLteCaEnabled()) { true -> 1; false -> 0; null -> -1 },
            )
        if (nrAvailability != null) {
            editor.putString(LAST_NR_AVAIL_PREFIX + subscriptionId, encode(nrAvailability))
        } else {
            editor.remove(LAST_NR_AVAIL_PREFIX + subscriptionId)
        }
        editor.apply()
    }

    val lastChangeDescription: String?
        get() = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
            .getString(LAST_ACTION_PREFIX + subscriptionId, null)

    /**
     * Whether the SIM is in service: true or false when Android says so, null when nothing answered. The privileged
     * read comes first; where it answers nothing, the service state an ordinary app is given is used instead.
     */
    fun cellularServiceOrNull(): Boolean? {
        val privileged = try {
            this.loadCachedInterface { telephony }
                .getServiceStateForSlot(simSlotIndex, false, false, "com.android.shell", null)
        } catch (_: Exception) {
            null
        }
        val state = privileged ?: publicServiceState() ?: return null
        return state.state == ServiceState.STATE_IN_SERVICE
    }

    fun hasCellularService(): Boolean = cellularServiceOrNull() == true

    /** One look at how the packet-data registration stands, for the standalone test. A null field means it was not read. */
    data class RegistrationGlance(
        val inService: Boolean?,
        /** A [TelephonyManager] network type such as NETWORK_TYPE_NR or NETWORK_TYPE_LTE. */
        val technology: Int?,
        /** A [NetworkRegistrationInfo] REGISTRATION_STATE value. */
        val registrationState: Int?,
        /** The 3GPP reason of the network's last refusal, 0 when there is none. */
        val rejectCause: Int?,
        val nrCells: Int?,
        val nrRegistered: Boolean?,
    )

    /**
     * The service state, the packet-data registration (with the network's refusal reason, where Android reports one)
     * and how many 5G cells the modem lists. Only counts are kept: nothing that places the phone leaves this function.
     * Null when Android answered nothing at all.
     */
    fun registrationGlance(): RegistrationGlance? {
        val phone = this.loadCachedInterface { telephony }
        val state = try {
            phone.getServiceStateForSlot(simSlotIndex, false, false, "com.android.shell", null)
        } catch (_: Exception) {
            null
        } ?: publicServiceState() ?: return null
        val registration = runCatching {
            state.getNetworkRegistrationInfo(NetworkRegistrationInfo.DOMAIN_PS, AccessNetworkConstants.TRANSPORT_TYPE_WWAN)
        }.getOrNull()
        val cells = try {
            phone.getAllCellInfo("com.android.shell", null)
        } catch (_: Exception) {
            null
        }
        val nr = cells?.filterIsInstance<CellInfoNr>()
        return RegistrationGlance(
            inService = state.state == ServiceState.STATE_IN_SERVICE,
            technology = registration?.accessNetworkTechnology,
            registrationState = registration?.registrationState,
            rejectCause = if (Build.VERSION.SDK_INT >= 35) registration?.rejectCause else null,
            nrCells = nr?.size,
            nrRegistered = nr?.any { it.isRegistered },
        )
    }

    /**
     * Restarts the modem through the telephony service, which is what `cmd phone restart-modem` does on a ROM that
     * lets it. The modem picks its carrier profile for the SIM again when it starts. Calls and data are down for a
     * short while. False when the phone refuses; a SecurityException says what was missing.
     */
    fun restartModem(): Boolean = this.loadCachedInterface { telephony }.rebootModem(simSlotIndex)

    suspend fun undoLastChange(restoreBands: Boolean = true): Boolean {
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(LAST_ACTION_PREFIX + subscriptionId)) return false
        val phone = this.loadCachedInterface { telephony }
        var restored = true
        val user = prefs.getLong(LAST_USER_MASK_PREFIX + subscriptionId, -1L)
        val carrier = prefs.getLong(LAST_CARRIER_MASK_PREFIX + subscriptionId, -1L)
        if (user >= 0) {
            restored = runCatching {
                setAllowedNetworkTypesForReason(phone, TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER, user)
            }.getOrDefault(false) && restored
        }
        if (carrier >= 0) {
            restored = runCatching {
                setAllowedNetworkTypesForReason(phone, TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER, carrier)
            }.getOrDefault(false) && restored
        }
        if (prefs.contains(LAST_NR_AVAIL_PREFIX + subscriptionId)) {
            restored = runCatching {
                updateCarrierConfig(
                    CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                    decode(prefs.getString(LAST_NR_AVAIL_PREFIX + subscriptionId, "")),
                )
            }.isSuccess && restored
        }
        // Some Pixel 6 radio builds reject system-selection-channel reads and resets. Continue
        // restoring all other gates and report the band limitation instead of abandoning rollback.
        if (restoreBands) {
            restored = runCatching {
                setBandSelectionInternal(
                    decode(prefs.getString(LAST_LTE_BANDS_PREFIX + subscriptionId, "")),
                    decode(prefs.getString(LAST_NR_BANDS_PREFIX + subscriptionId, "")),
                )
            }.getOrDefault(false) && restored
        }
        prefs.edit().putInt(
            PROFILE_MODE_PREFIX + subscriptionId,
            prefs.getInt(LAST_PROFILE_MODE_PREFIX + subscriptionId, 0),
        ).apply()
        prefs.getInt(LAST_CA_PREFIX + subscriptionId, -1).takeIf { it >= 0 }?.let {
            val caRestored = runCatching { setTensorLteCaEnabled(it == 1) }.getOrNull()
            if (caRestored == false) restored = false
        }
        clearLastChange(prefs)
        runCatching { restartIMSRegistration() }
        return restored
    }

    private fun clearLastChange(prefs: android.content.SharedPreferences = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)) {
        prefs.edit()
            .remove(LAST_ACTION_PREFIX + subscriptionId)
            .remove(LAST_USER_MASK_PREFIX + subscriptionId)
            .remove(LAST_CARRIER_MASK_PREFIX + subscriptionId)
            .remove(LAST_LTE_BANDS_PREFIX + subscriptionId)
            .remove(LAST_NR_BANDS_PREFIX + subscriptionId)
            .remove(LAST_NR_AVAIL_PREFIX + subscriptionId)
            .remove(LAST_PROFILE_MODE_PREFIX + subscriptionId)
            .remove(LAST_CA_PREFIX + subscriptionId)
            .apply()
    }

    private fun setAllowedNetworkTypesForReason(
        phone: ITelephony,
        reason: Int,
        networkTypes: Long,
    ): Boolean {
        try {
            return phone.setAllowedNetworkTypesForReason(subscriptionId, reason, networkTypes)
        } catch (e: NoSuchMethodError) {
        }
        try {
            // Android 17 adds the calling package to this hidden Binder method.
            val method = phone.javaClass.getMethod(
                "setAllowedNetworkTypesForReason",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Long::class.javaPrimitiveType,
                String::class.java,
            )
            return method.invoke(phone, subscriptionId, reason, networkTypes, "com.android.shell") as Boolean
        } catch (e: NoSuchMethodException) {
        }
        // Neither the Android 16 nor the Android 17 form exists (Android 18+): match by name and types.
        return HiddenApi.call(
            phone,
            "setAllowedNetworkTypesForReason",
            HiddenApi.Args(ints = listOf(subscriptionId, reason), longs = listOf(networkTypes), strings = listOf("com.android.shell")),
        ) as? Boolean ?: false
    }

    data class BandSelection(
        val lteBands: IntArray,
        val nrBands: IntArray,
        val modemReadbackAvailable: Boolean = true,
        val knownSelection: Boolean = true,
    )

    data class RadioDiagnostics(
        val lteBands: IntArray,
        val nrBands: IntArray,
        val servingLteBands: IntArray,
        val servingNrBands: IntArray,
        val dataRat: String,
        val displayTechnology: String,
        val usingCarrierAggregation: Boolean,
        val nrState: Int,
        val nrAvailable: Boolean?,
        val endcAvailable: Boolean?,
        val dcNrRestricted: Boolean?,
        val imsRegistered: Boolean,
        val imsTransport: String,
        val serviceState: String,
        val operatorName: String,
        val operatorNumeric: String,
        val roaming: Boolean?,
        val channelNumber: Int?,
        val duplexMode: Int?,
        val registrationRejectCause: Int?,
        val registeredPlmn: String?,
        val registrationServices: List<Int>,
        val networkSearching: Boolean?,
        val nonTerrestrialNetwork: Boolean?,
        val registrationSummary: String,
        val serviceStateSummary: String,
        val cells: List<CellSnapshot>,
        val cellBandwidthsKhz: List<Int> = emptyList(),
        val cellsScopedToSubscription: Boolean = false,
        /** Set when the service state came from another route because the privileged read had nothing. */
        val serviceStateVia: String? = null,
    )

    data class CellSnapshot(
        val type: String,
        val registered: Boolean,
        val band: String,
        val channel: Int,
        val pci: Int,
        val tac: Int,
        val cellId: String,
        val dbm: Int,
        val level: Int,
        val rsrp: Int?,
        val rsrq: Int?,
        val sinr: Int?,
        val rssi: Int?,
        val cqi: Int?,
        val timingAdvance: Int?,
        val bandwidthKhz: Int?,
        val frequencyKhz: Long?,
        val allBands: String,
        val csiRsrp: Int?,
        val csiRsrq: Int?,
        val csiSinr: Int?,
        val csiCqiTable: Int?,
        val csiCqiReport: String?,
        val connectionStatus: Int,
        val operator: String,
    )

    @SuppressLint("MissingPermission")
    fun getRadioDiagnostics(): RadioDiagnostics {
        val phone = this.loadCachedInterface { telephony }
        var refreshedCells: List<CellInfo>? = null
        val refreshLatch = CountDownLatch(1)
        val callback = object : ICellInfoCallback.Stub() {
            override fun onCellInfo(cellInfo: MutableList<CellInfo>?) {
                refreshedCells = cellInfo?.toList()
                refreshLatch.countDown()
            }

            override fun onError(errorCode: Int, exceptionName: String?, message: String?) {
                Log.w(TAG, "Cell scan refresh failed: $errorCode $exceptionName $message")
                refreshLatch.countDown()
            }
        }
        val cells = try {
            phone.requestCellInfoUpdate(subscriptionId, callback, "com.android.shell", null)
            refreshLatch.await(4, TimeUnit.SECONDS)
            refreshedCells ?: phone.getAllCellInfo("com.android.shell", null) ?: emptyList()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read visible cells", e)
            try {
                phone.getAllCellInfo("com.android.shell", null) ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }
        val lteCells = cells.filterIsInstance<CellInfoLte>()
        val nrCells = cells.filterIsInstance<CellInfoNr>()
        val privilegedState = try {
            phone.getServiceStateForSlot(simSlotIndex, false, false, "com.android.shell", null)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read service state", e)
            null
        }
        val publicState = if (privilegedState == null) publicServiceState() else null
        val state = privilegedState ?: publicState
        val registration = state?.getNetworkRegistrationInfo(
            NetworkRegistrationInfo.DOMAIN_PS,
            AccessNetworkConstants.TRANSPORT_TYPE_WWAN,
        )
        val dataInfo = registration?.dataSpecificInfo
        val servingIdentity = registration?.cellIdentity
        val scannedSnapshots = cells.mapNotNull { cell ->
            when (cell) {
                is CellInfoLte -> {
                    val identity = cell.cellIdentity
                    val signal = cell.cellSignalStrength
                    val band = identity.bands.firstOrNull()
                        ?: AccessNetworkUtils.getOperatingBandForEarfcn(identity.earfcn)
                    CellSnapshot(
                        type = "LTE",
                        registered = cell.isRegistered,
                        band = if (band == AccessNetworkUtils.INVALID_BAND) "—" else "B$band",
                        channel = identity.earfcn,
                        pci = identity.pci,
                        tac = identity.tac,
                        cellId = identity.ci.toString(),
                        dbm = signal.dbm,
                        level = signal.level,
                        rsrp = signal.rsrp.validSignalValue(),
                        rsrq = signal.rsrq.validSignalValue(),
                        sinr = signal.rssnr.validSignalValue(),
                        rssi = signal.rssi.validSignalValue(),
                        cqi = signal.cqi.validSignalValue(),
                        timingAdvance = signal.timingAdvance.validSignalValue(),
                        bandwidthKhz = identity.bandwidth.takeIf { it > 0 && it != Int.MAX_VALUE },
                        frequencyKhz = runCatching {
                            AccessNetworkUtils.getFrequencyFromEarfcn(band, identity.earfcn, false)
                                .takeIf { it > 0 && it != Int.MAX_VALUE }?.toLong()
                        }.getOrNull(),
                        allBands = identity.bands.joinToString(prefix = "[", postfix = "]") { "B$it" },
                        csiRsrp = null,
                        csiRsrq = null,
                        csiSinr = null,
                        csiCqiTable = null,
                        csiCqiReport = null,
                        connectionStatus = cell.cellConnectionStatus,
                        operator = listOfNotNull(identity.mccString, identity.mncString).joinToString("-"),
                    )
                }
                is CellInfoNr -> {
                    val identity = cell.cellIdentity as CellIdentityNr
                    val signal = cell.cellSignalStrength as CellSignalStrengthNr
                    val band = identity.bands.firstOrNull()
                        ?: AccessNetworkUtils.getOperatingBandForNrarfcn(identity.nrarfcn)
                    CellSnapshot(
                        type = "NR",
                        registered = cell.isRegistered,
                        band = if (band == AccessNetworkUtils.INVALID_BAND) "—" else "n$band",
                        channel = identity.nrarfcn,
                        pci = identity.pci,
                        tac = identity.tac,
                        cellId = identity.nci.toString(),
                        dbm = signal.dbm,
                        level = signal.level,
                        rsrp = signal.ssRsrp.validSignalValue(),
                        rsrq = signal.ssRsrq.validSignalValue(),
                        sinr = signal.ssSinr.validSignalValue(),
                        rssi = null,
                        cqi = null,
                        timingAdvance = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            signal.timingAdvanceMicros.validSignalValue()
                        } else {
                            null
                        },
                        bandwidthKhz = null,
                        frequencyKhz = nrArfcnToFrequencyKhz(identity.nrarfcn),
                        allBands = identity.bands.joinToString(prefix = "[", postfix = "]") { "n$it" },
                        csiRsrp = signal.csiRsrp.validSignalValue(),
                        csiRsrq = signal.csiRsrq.validSignalValue(),
                        csiSinr = signal.csiSinr.validSignalValue(),
                        csiCqiTable = signal.csiCqiTableIndex.validSignalValue(),
                        csiCqiReport = signal.csiCqiReport
                            .takeIf { it.isNotEmpty() }
                            ?.joinToString(prefix = "[", postfix = "]"),
                        connectionStatus = cell.cellConnectionStatus,
                        operator = listOfNotNull(identity.mccString, identity.mncString).joinToString("-"),
                    )
                }
                else -> null
            }
        }.sortedWith(compareByDescending<CellSnapshot> { it.registered }.thenByDescending { it.dbm })
        val imsRegistered = runCatching { phone.isImsRegistered(subscriptionId) }.getOrDefault(false)
        val imsTechnology = runCatching {
            val method = phone.javaClass.methods.first {
                it.name == "getImsRegTechnologyForMmTel" && it.parameterCount == 1
            }
            method.invoke(phone, subscriptionId) as Int
        }.getOrDefault(-1)
        val nrState = runCatching {
            state?.javaClass?.getMethod("getNrState")?.invoke(state) as Int
        }.getOrDefault(0)
        val usingCarrierAggregation = runCatching {
            state?.javaClass?.getMethod("isUsingCarrierAggregation")?.invoke(state) as Boolean
        }.getOrDefault(false)
        val dataRat = registration?.accessNetworkTechnology?.let(TelephonyManager::getNetworkTypeName) ?: "Unknown"
        val displayTechnology = when {
            dataRat == "NR" -> "5G SA"
            dataRat == "LTE" && nrState == 3 -> "5G NSA"
            dataRat == "LTE" && usingCarrierAggregation -> "LTE+"
            else -> dataRat
        }
        // The cell scan sometimes omits CQI, RSSI or timing advance for the serving LTE cell
        // while Android's live signal report still has them; fill only those gaps from it.
        val liveLte = runCatching {
            context.getSystemService(TelephonyManager::class.java)
                ?.createForSubscriptionId(subscriptionId)
                ?.signalStrength
                ?.getCellSignalStrengths(CellSignalStrengthLte::class.java)
                ?.firstOrNull()
        }.getOrNull()
        val cellSnapshots = scannedSnapshots.map { snapshot ->
            if (liveLte == null || snapshot.type != "LTE" || !snapshot.registered) {
                snapshot
            } else {
                snapshot.copy(
                    rssi = snapshot.rssi ?: liveLte.rssi.validSignalValue(),
                    cqi = snapshot.cqi ?: liveLte.cqi.validSignalValue(),
                    timingAdvance = snapshot.timingAdvance?.takeIf { it > 0 }
                        ?: liveLte.timingAdvance.validSignalValue()?.takeIf { it > 0 }
                        ?: snapshot.timingAdvance,
                )
            }
        }
        return RadioDiagnostics(
            lteBands = lteCells.flatMap {
                val identity = it.cellIdentity
                identity.bands.toList().ifEmpty {
                    AccessNetworkUtils.getOperatingBandForEarfcn(identity.earfcn)
                        .takeIf { band -> band != AccessNetworkUtils.INVALID_BAND }
                        ?.let(::listOf) ?: emptyList()
                }
            }.distinct().sorted().toIntArray(),
            nrBands = nrCells.flatMap {
                val identity = it.cellIdentity as CellIdentityNr
                identity.bands.toList().ifEmpty {
                    AccessNetworkUtils.getOperatingBandForNrarfcn(identity.nrarfcn)
                        .takeIf { band -> band != AccessNetworkUtils.INVALID_BAND }
                        ?.let(::listOf) ?: emptyList()
                }
            }.distinct().sorted().toIntArray(),
            servingLteBands = (servingIdentity as? CellIdentityLte)?.bands
                ?.toList()
                ?.distinct()
                ?.sorted()
                ?.toIntArray()
                ?: intArrayOf(),
            servingNrBands = (servingIdentity as? CellIdentityNr)?.bands
                ?.toList()
                ?.distinct()
                ?.sorted()
                ?.toIntArray()
                ?: intArrayOf(),
            dataRat = dataRat,
            displayTechnology = displayTechnology,
            usingCarrierAggregation = usingCarrierAggregation,
            nrState = nrState,
            nrAvailable = dataInfo?.isNrAvailable,
            endcAvailable = dataInfo?.isEnDcAvailable,
            dcNrRestricted = dataInfo?.isDcNrRestricted,
            imsRegistered = imsRegistered,
            imsTransport = when (imsTechnology) {
                0 -> "LTE"
                1 -> "IWLAN"
                2 -> "Cross-SIM"
                3 -> "NR"
                else -> if (imsRegistered) "Registered (transport hidden)" else "Not registered"
            },
            serviceState = when (state?.state) {
                ServiceState.STATE_IN_SERVICE -> "In service"
                ServiceState.STATE_EMERGENCY_ONLY -> "Emergency only"
                ServiceState.STATE_OUT_OF_SERVICE -> "Out of service"
                ServiceState.STATE_POWER_OFF -> "Radio off"
                else -> "Unknown"
            },
            operatorName = runCatching { state?.operatorAlphaLong.orEmpty() }.getOrDefault(""),
            operatorNumeric = runCatching { state?.operatorNumeric.orEmpty() }.getOrDefault(""),
            roaming = state?.roaming,
            channelNumber = state?.channelNumber?.takeIf { it >= 0 },
            duplexMode = state?.duplexMode?.takeIf { it >= 0 },
            registrationRejectCause = if (Build.VERSION.SDK_INT >= 35) registration?.rejectCause else null,
            registeredPlmn = registration?.registeredPlmn,
            registrationServices = registration?.availableServices.orEmpty(),
            networkSearching = if (Build.VERSION.SDK_INT >= 34) registration?.isNetworkSearching else null,
            nonTerrestrialNetwork =
                if (Build.VERSION.SDK_INT >= 35) registration?.isNonTerrestrialNetwork else null,
            registrationSummary = registration?.toString().orEmpty(),
            serviceStateSummary = state?.toString().orEmpty(),
            cells = cellSnapshots,
            cellsScopedToSubscription = refreshedCells != null && cells === refreshedCells,
            cellBandwidthsKhz = runCatching { state?.cellBandwidths?.filter { it > 0 && it != Int.MAX_VALUE }.orEmpty() }.getOrDefault(emptyList()),
            serviceStateVia = if (publicState != null) "the public telephony API, because the privileged read came back empty" else null,
        )
    }

    /** The service state an ordinary app is given. Null without the Phone permission, and always null on Tensor Pixels. */
    private fun publicServiceState(): ServiceState? {
        if (DeviceProfiles.current.isTensorPixel) return null
        return runCatching {
            context.getSystemService(TelephonyManager::class.java)?.createForSubscriptionId(subscriptionId)?.serviceState
        }.getOrNull()
    }

    private fun Int.validSignalValue(): Int? =
        takeUnless { it == Int.MAX_VALUE || it == Int.MIN_VALUE || it == 99 || it == 2147483647 }

    /**
     * 3GPP TS 38.104 global NR-ARFCN raster. This is the reference frequency Android's
     * NRARFCN represents; the configured carrier bandwidth still determines occupied spectrum.
     */
    private fun nrArfcnToFrequencyKhz(nrarfcn: Int): Long? = when (nrarfcn) {
        in 0..599_999 -> nrarfcn * 5L
        in 600_000..2_016_666 -> 3_000_000L + (nrarfcn - 600_000L) * 15L
        in 2_016_667..3_279_165 -> 24_250_080L + (nrarfcn - 2_016_667L) * 60L
        else -> null
    }

    /**
     * The user's network-type mask as `cmd phone get-allowed-network-types-for-users` prints it, for phones where the
     * forwarded read comes back empty. Null when Shizuku has no shell, or the answer is not a list of known types.
     */
    private fun shellUserMask(): Long? {
        if (!ShizukuShell.available()) return null
        val slot = shellSlot() ?: return null
        val result = ShizukuShell.runner.run(ShizukuShell.script(SaTrialScripts.read(slot)), SHELL_MASK_WAIT_MS, SHELL_MASK_CHARS)
        if (result.exitCode != 0) return null
        return NetworkTypeMasks.parse(result.output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty())
    }

    fun getRootForceReport(radio: RadioDiagnostics? = null): RootForceReport {
        val phone = this.loadCachedInterface { telephony }
        val gates = ROOT_FORCE_REASONS.map { (reason, label) ->
            val mask = runCatching {
                phone.getAllowedNetworkTypesForReason(subscriptionId, reason)
            }.getOrNull()
                // No phone allows nothing at all: a mask of 0 on another phone is an empty reply, not a policy.
                ?.takeUnless { it == 0L && !DeviceProfiles.current.isTensorPixel }
                ?: if (reason == TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER && !DeviceProfiles.current.isTensorPixel) {
                    runCatching { shellUserMask() }.getOrNull()
                } else {
                    null
                }
            NetworkGate(
                reason = reason,
                label = label,
                mask = mask,
                lteAllowed = mask?.let { it and TelephonyManager.NETWORK_TYPE_BITMASK_LTE != 0L } == true,
                nrAllowed = mask?.let { it and TelephonyManager.NETWORK_TYPE_BITMASK_NR != 0L } == true,
            )
        }
        val nrAvailability = getIntArrayValue(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)
        val currentRadio = radio ?: getRadioDiagnostics()
        val localPolicyOpen = gates.filter { it.mask != null }.all { it.lteAllowed && it.nrAllowed } &&
            nrAvailability.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA) &&
            nrAvailability.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA)
        val verdict = when {
            currentRadio.dataRat == "NR" || currentRadio.servingNrBands.isNotEmpty() ->
                RootForceVerdict.NR_CONNECTED
            !localPolicyOpen -> RootForceVerdict.LOCAL_POLICY_BLOCKED
            currentRadio.endcAvailable == true -> RootForceVerdict.NSA_AVAILABLE
            currentRadio.endcAvailable == false && currentRadio.nrBands.isEmpty() ->
                RootForceVerdict.WAITING_FOR_NR_CELL
            currentRadio.nrAvailable == true -> RootForceVerdict.MODEM_OR_NETWORK_REJECTED
            else -> RootForceVerdict.UNKNOWN
        }
        return RootForceReport(
            active = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
                .getBoolean(ROOT_FORCE_ACTIVE_PREFIX + subscriptionId, false),
            gates = gates,
            carrierNsa = nrAvailability.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA),
            carrierSa = nrAvailability.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA),
            nrAvailable = currentRadio.nrAvailable,
            endcAvailable = currentRadio.endcAvailable,
            dataRat = currentRadio.dataRat,
            verdict = verdict,
        )
    }

    /**
     * Opens every Android-side NR gate exposed by TelephonyManager and CarrierConfig. This cannot
     * make a cell broadcast NR/EN-DC, add unsupported RF bands, or bypass network authentication.
     */
    suspend fun applyRootForce(): RootForceResult {
        check(PrivilegeManager.activeMode == PrivilegeMode.ROOT && PrivilegeManager.isRootReady()) {
            "Root Force requires the UID 0 backend"
        }
        val phone = this.loadCachedInterface { telephony }
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        val firstApply = !prefs.getBoolean(ROOT_FORCE_ACTIVE_PREFIX + subscriptionId, false)
        val editor = prefs.edit()
        if (firstApply) {
            ROOT_FORCE_REASONS.forEach { (reason, _) ->
                runCatching { phone.getAllowedNetworkTypesForReason(subscriptionId, reason) }
                    .onSuccess { editor.putLong("$ROOT_FORCE_MASK_PREFIX${subscriptionId}_$reason", it) }
            }
            val bands = runCatching { getBandSelection() }.getOrNull()
            editor
                .putString(
                    ROOT_FORCE_NR_AVAIL_PREFIX + subscriptionId,
                    encode(getIntArrayValue(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)),
                )
                .putString(ROOT_FORCE_LTE_BANDS_PREFIX + subscriptionId, encode(bands?.lteBands ?: intArrayOf()))
                .putString(ROOT_FORCE_NR_BANDS_PREFIX + subscriptionId, encode(bands?.nrBands ?: intArrayOf()))
            (ROOT_FORCE_PROPERTIES + ("persist.radio.is_vonr_enabled_$simSlotIndex" to "true")).forEach { (name, _) ->
                editor.putString(
                    "$ROOT_FORCE_PROPERTY_PREFIX${subscriptionId}_$name",
                    PrivilegeManager.getRootSystemProperty(name).orEmpty(),
                )
            }
            editor.apply()
        }

        val failedGates = mutableListOf<String>()
        val requiredTypes =
            TelephonyManager.NETWORK_TYPE_BITMASK_LTE or TelephonyManager.NETWORK_TYPE_BITMASK_NR
        ROOT_FORCE_REASONS.forEach { (reason, label) ->
            val current = runCatching {
                phone.getAllowedNetworkTypesForReason(subscriptionId, reason)
            }.getOrNull() ?: return@forEach
            val accepted = runCatching {
                setAllowedNetworkTypesForReason(phone, reason, current or requiredTypes)
            }.getOrDefault(false)
            if (!accepted) failedGates += label
        }
        runCatching { setBandSelectionInternal(intArrayOf(), intArrayOf()) }
            .onFailure { failedGates += "Automatic bands" }
        (ROOT_FORCE_PROPERTIES + ("persist.radio.is_vonr_enabled_$simSlotIndex" to "true")).forEach { (name, value) ->
            if (!PrivilegeManager.setRootSystemProperty(name, value)) failedGates += name
        }
        // resetIms can reload carrier state on recent Android builds, so restart first and publish
        // the force override afterwards.
        runCatching { restartIMSRegistration() }.onFailure { failedGates += "IMS restart" }
        runCatching {
            publishBundle(persistForRoot = false) {
                it.putIntArray(
                    CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                    intArrayOf(
                        CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA,
                        CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA,
                    ),
                )
                it.putBoolean(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL, false)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL, false)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_4G_FOR_LTE_DATA_ICON_BOOL, false)
            }
        }.onFailure { failedGates += "Carrier configuration" }
        settlePause(1_500)
        // CarrierConfig changes may cause Phone to recompute the carrier reason. Reassert every
        // readable reason after the broadcast, then verify the actual intersection below.
        ROOT_FORCE_REASONS.forEach { (reason, label) ->
            val current = runCatching {
                phone.getAllowedNetworkTypesForReason(subscriptionId, reason)
            }.getOrNull() ?: return@forEach
            val accepted = runCatching {
                setAllowedNetworkTypesForReason(phone, reason, current or requiredTypes)
            }.getOrDefault(false)
            if (!accepted) failedGates += label
        }
        prefs.edit()
            .putBoolean(ROOT_FORCE_ACTIVE_PREFIX + subscriptionId, true)
            .putInt(PROFILE_MODE_PREFIX + subscriptionId, 0)
            .apply()
        settlePause(750)
        val report = getRootForceReport()
        val readableGatesOpen = report.gates.filter { it.mask != null }.all { it.lteAllowed && it.nrAllowed }
        return RootForceResult(
            applied = failedGates.isEmpty() && readableGatesOpen && report.carrierNsa && report.carrierSa,
            failedGates = failedGates.distinct(),
            report = report,
        )
    }

    fun restoreRootForce(): Boolean {
        if (PrivilegeManager.activeMode != PrivilegeMode.ROOT || !PrivilegeManager.isRootReady()) return false
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(ROOT_FORCE_ACTIVE_PREFIX + subscriptionId, false)) return true
        val phone = this.loadCachedInterface { telephony }
        var restored = true
        ROOT_FORCE_REASONS.forEach { (reason, _) ->
            val key = "$ROOT_FORCE_MASK_PREFIX${subscriptionId}_$reason"
            if (prefs.contains(key)) {
                restored = runCatching {
                    setAllowedNetworkTypesForReason(phone, reason, prefs.getLong(key, 0L))
                }.getOrDefault(false) && restored
            }
        }
        restored = runCatching {
            publishBundle(persistForRoot = false) {
                it.putIntArray(
                    CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                    decode(prefs.getString(ROOT_FORCE_NR_AVAIL_PREFIX + subscriptionId, "")),
                )
            }
            setBandSelectionInternal(
                decode(prefs.getString(ROOT_FORCE_LTE_BANDS_PREFIX + subscriptionId, "")),
                decode(prefs.getString(ROOT_FORCE_NR_BANDS_PREFIX + subscriptionId, "")),
            )
        }.isSuccess && restored
        (ROOT_FORCE_PROPERTIES + ("persist.radio.is_vonr_enabled_$simSlotIndex" to "true")).forEach { (name, _) ->
            val key = "$ROOT_FORCE_PROPERTY_PREFIX${subscriptionId}_$name"
            if (prefs.contains(key)) {
                restored = PrivilegeManager.setRootSystemProperty(name, prefs.getString(key, "").orEmpty()) && restored
            }
        }
        val editor = prefs.edit().remove(ROOT_FORCE_ACTIVE_PREFIX + subscriptionId)
        ROOT_FORCE_REASONS.forEach { (reason, _) ->
            editor.remove("$ROOT_FORCE_MASK_PREFIX${subscriptionId}_$reason")
        }
        editor
            .remove(ROOT_FORCE_NR_AVAIL_PREFIX + subscriptionId)
            .remove(ROOT_FORCE_LTE_BANDS_PREFIX + subscriptionId)
            .remove(ROOT_FORCE_NR_BANDS_PREFIX + subscriptionId)
        (ROOT_FORCE_PROPERTIES + ("persist.radio.is_vonr_enabled_$simSlotIndex" to "true")).forEach { (name, _) ->
            editor.remove("$ROOT_FORCE_PROPERTY_PREFIX${subscriptionId}_$name")
        }
        editor.apply()
        runCatching { restartIMSRegistration() }
        return restored
    }

    fun requestNsaOnly(): Boolean {
        saveChangeSnapshot("Forced NSA (LTE + NR)")
        rememberOriginalNrAvailability()
        updateCarrierConfig(
            CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
            intArrayOf(CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA),
        )
        return setRadioMode(1, recordChange = false)
    }

    fun requestSaOnly(): Boolean {
        saveChangeSnapshot("Forced SA (NR only)")
        rememberOriginalNrAvailability()
        updateCarrierConfig(
            CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
            intArrayOf(CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA),
        )
        return setRadioMode(2, recordChange = false)
    }

    fun requestAutomaticRadio(): Boolean {
        saveChangeSnapshot("Restored automatic radio selection")
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        val key = ORIGINAL_NR_AVAIL_PREFIX + subscriptionId
        if (prefs.contains(key)) {
            updateCarrierConfig(
                CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                decode(prefs.getString(key, "")),
            )
            prefs.edit().remove(key).apply()
        }
        return setRadioMode(0, recordChange = false)
    }

    private fun rememberOriginalNrAvailability() {
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        val key = ORIGINAL_NR_AVAIL_PREFIX + subscriptionId
        if (!prefs.contains(key)) {
            prefs.edit().putString(
                key,
                encode(getIntArrayValue(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)),
            ).apply()
        }
    }

    fun getBandSelection(): BandSelection {
        return try {
            readBandSelectionFromModem().also(::cacheBandSelection)
        } catch (error: IllegalStateException) {
            // Pixel 6 radio implementations can support the setter while omitting the HAL 1.6
            // getter. Android CTS explicitly treats this getter failure as optional.
            Log.i(TAG, "Band readback is unavailable; using the last callback-confirmed selection", error)
            getCachedBandSelection()
        }
    }

    private fun readBandSelectionFromModem(): BandSelection {
        val specifiers = this.loadCachedInterface { telephony }
            .getSystemSelectionChannels(subscriptionId)
            ?: emptyList()
        val lte = specifiers.firstOrNull {
            it.radioAccessNetwork == AccessNetworkConstants.AccessNetworkType.EUTRAN
        }?.bands ?: intArrayOf()
        val nr = specifiers.firstOrNull {
            it.radioAccessNetwork == AccessNetworkConstants.AccessNetworkType.NGRAN
        }?.bands ?: intArrayOf()
        return BandSelection(lte.sortedArray(), nr.sortedArray())
    }

    private fun cacheBandSelection(selection: BandSelection) {
        context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(CACHED_LTE_BANDS_PREFIX + subscriptionId, encode(selection.lteBands))
            .putString(CACHED_NR_BANDS_PREFIX + subscriptionId, encode(selection.nrBands))
            .putBoolean(BAND_CACHE_VALID_PREFIX + subscriptionId, true)
            .apply()
    }

    private fun getCachedBandSelection(): BandSelection {
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        val known = prefs.getBoolean(BAND_CACHE_VALID_PREFIX + subscriptionId, false)
        return BandSelection(
            lteBands = decode(prefs.getString(CACHED_LTE_BANDS_PREFIX + subscriptionId, "")),
            nrBands = decode(prefs.getString(CACHED_NR_BANDS_PREFIX + subscriptionId, "")),
            modemReadbackAvailable = false,
            knownSelection = known,
        )
    }

    fun setBandSelection(
        lteBands: IntArray,
        nrBands: IntArray,
    ): Boolean {
        saveChangeSnapshot(
            if (lteBands.isEmpty() && nrBands.isEmpty()) "Restored automatic band selection"
            else "Restricted LTE/NR bands",
        )
        return setBandSelectionInternal(lteBands, nrBands)
    }

    private fun setBandSelectionInternal(
        lteBands: IntArray,
        nrBands: IntArray,
    ): Boolean {
        val normalizedLte = lteBands.distinct().sorted().toIntArray()
        val normalizedNr = nrBands.distinct().sorted().toIntArray()
        val specifiers = mutableListOf<RadioAccessSpecifier>()
        if (normalizedLte.isNotEmpty()) {
            specifiers.add(
                RadioAccessSpecifier(
                    AccessNetworkConstants.AccessNetworkType.EUTRAN,
                    normalizedLte,
                    intArrayOf(),
                ),
            )
        }
        if (normalizedNr.isNotEmpty()) {
            specifiers.add(
                RadioAccessSpecifier(
                    AccessNetworkConstants.AccessNetworkType.NGRAN,
                    normalizedNr,
                    intArrayOf(),
                ),
            )
        }
        val result = AtomicReference<Boolean?>(null)
        val latch = CountDownLatch(1)
        val callback = object : IBooleanConsumer.Stub() {
            override fun accept(accepted: Boolean) {
                result.set(accepted)
                latch.countDown()
            }
        }
        this.loadCachedInterface { telephony }
            .setSystemSelectionChannels(specifiers, subscriptionId, callback)
        if (!latch.await(3, TimeUnit.SECONDS) || result.get() != true) return false

        val acceptedSelection = BandSelection(normalizedLte, normalizedNr)
        cacheBandSelection(acceptedSelection)
        val readback = try {
            readBandSelectionFromModem()
        } catch (_: IllegalStateException) {
            return true
        }
        return readback.lteBands.contentEquals(normalizedLte) &&
            readback.nrBands.contentEquals(normalizedNr)
    }

    fun diagnoseIms(): ImsDiagnosis {
        return try {
            if (isIMSRegistered) return ImsDiagnosis(true, ImsIssue.REGISTERED)
            serviceIssue(cellularServiceOrNull(), DeviceProfiles.current.isTensorPixel)?.let {
                return ImsDiagnosis(false, it)
            }
            if (!isVoLteConfigEnabled) return ImsDiagnosis(false, ImsIssue.VOLTE_DISABLED_BY_CONFIG)
            val mask = this.loadCachedInterface { telephony }.getAllowedNetworkTypesForReason(
                subscriptionId,
                TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER,
            )
            if (mask and (TelephonyManager.NETWORK_TYPE_BITMASK_LTE or TelephonyManager.NETWORK_TYPE_BITMASK_NR) == 0L) {
                ImsDiagnosis(false, ImsIssue.LTE_NR_NOT_ALLOWED)
            } else {
                ImsDiagnosis(false, ImsIssue.CARRIER_PROVISIONING_OR_NETWORK)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to diagnose IMS", e)
            ImsDiagnosis(false, ImsIssue.STATUS_UNAVAILABLE)
        }
    }

    suspend fun restoreGoogleDefaults(): Boolean {
        return try {
            setBandSelectionInternal(intArrayOf(), intArrayOf())
            setRadioMode(0, recordChange = false)
            clearCarrierConfig()
            val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
            prefs.getInt(ORIGINAL_CA_PREFIX + subscriptionId, -1).takeIf { it >= 0 }?.let {
                setTensorLteCaEnabled(it == 1)
            }
            prefs.edit()
                .remove(ORIGINAL_NR_AVAIL_PREFIX + subscriptionId)
                .remove(EASY_MODE_PREFIX + subscriptionId)
                .remove(ORIGINAL_CA_PREFIX + subscriptionId)
                .apply()
            clearLastChange()
            settlePause(500)
            restartIMSRegistration()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Unable to restore Google defaults", e)
            false
        }
    }

    /**
     * Applies conservative, globally useful IMS visibility flags while leaving radio mode and
     * band selection automatic. This can expose carrier-supported features but cannot provision
     * an IMS account or bypass the carrier's subscriber/device authorization.
     */
    fun applyCompatibilityProfile(advertiseNr: Boolean): Boolean =
        runCatching {
            publishBundle {
                it.putBoolean(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_MODE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_ROAMING_MODE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_IMS_REGISTRATION_STATUS_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_ENHANCED_4G_LTE_ON_BY_DEFAULT_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL, false)
                it.putBoolean(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL, false)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_4G_FOR_LTE_DATA_ICON_BOOL, false)
                if (advertiseNr) {
                    it.putIntArray(
                        CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                        intArrayOf(
                            CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA,
                            CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA,
                        ),
                    )
                }
            }
            setBandSelectionInternal(intArrayOf(), intArrayOf())
            setRadioMode(0, recordChange = false)
            restartIMSRegistration()
            true
        }.onFailure { Log.e(TAG, "Unable to apply compatibility profile", it) }.getOrDefault(false)

    /**
     * Opens the Android-side WFC gates, then asks the UID-0 service to update the subscription's
     * real ImsMmTelManager user setting. Carrier entitlement and ePDG authentication remain
     * network-controlled and are reported by the read-back status instead of being misrepresented.
     */
    fun applyRootVoWifiRepair(): RootVoWifiStatus {
        check(PrivilegeManager.activeMode == PrivilegeMode.ROOT && PrivilegeManager.isRootReady()) {
            "Root mode is required for the VoWiFi repair."
        }
        val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
        val snapshotKey = ROOT_VOWIFI_CONFIG_SNAPSHOT_PREFIX + subscriptionId
        if (!prefs.contains(snapshotKey)) {
            prefs.edit().putString(
                snapshotKey,
                org.json.JSONObject()
                    .put("available", getBooleanValue(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL))
                    .put("defaultEnabled", getBooleanValue(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_ENABLED_BOOL))
                    .put("defaultMode", getIntValue(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_MODE_INT))
                    .put("defaultRoamingMode", getIntValue(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_ROAMING_MODE_INT))
                    .put("editableMode", getBooleanValue(CarrierConfigManager.KEY_EDITABLE_WFC_MODE_BOOL))
                    .put("editableRoamingMode", getBooleanValue(CarrierConfigManager.KEY_EDITABLE_WFC_ROAMING_MODE_BOOL))
                    .put("showIcon", getBooleanValue(CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL))
                    .put("wifiOnly", getBooleanValue(CarrierConfigManager.KEY_CARRIER_WFC_SUPPORTS_WIFI_ONLY_BOOL))
                    .toString(),
            ).apply()
        }
        publishBundle {
            it.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_ENABLED_BOOL, true)
            it.putInt(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_MODE_INT, 2)
            it.putInt(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_ROAMING_MODE_INT, 2)
            it.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_MODE_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_ROAMING_MODE_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL, true)
            it.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_SUPPORTS_WIFI_ONLY_BOOL, true)
        }
        ROOT_FORCE_PROPERTIES.forEach { (name, value) ->
            if (name.contains("ims") || name.contains("wfc") || name.contains("volte")) {
                PrivilegeManager.setRootSystemProperty(name, value)
            }
        }
        val status = PrivilegeManager.applyRootVoWifiRepair(subscriptionId)
        runCatching { restartIMSRegistration() }
        return status
    }

    fun restoreRootVoWifiRepair(): RootVoWifiStatus {
        check(PrivilegeManager.activeMode == PrivilegeMode.ROOT && PrivilegeManager.isRootReady()) {
            "Root mode is required for the VoWiFi restore."
        }
        val status = PrivilegeManager.restoreRootVoWifiRepair(subscriptionId)
        if (status.operationSucceeded) {
            val prefs = context.getSharedPreferences(NETWORK_PREFS, Context.MODE_PRIVATE)
            val snapshotKey = ROOT_VOWIFI_CONFIG_SNAPSHOT_PREFIX + subscriptionId
            prefs.getString(snapshotKey, null)?.let { raw ->
                val original = org.json.JSONObject(raw)
                publishBundle {
                    it.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL, original.optBoolean("available"))
                    it.putBoolean(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_ENABLED_BOOL, original.optBoolean("defaultEnabled"))
                    it.putInt(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_MODE_INT, original.optInt("defaultMode"))
                    it.putInt(
                        CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_ROAMING_MODE_INT,
                        original.optInt("defaultRoamingMode"),
                    )
                    it.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_MODE_BOOL, original.optBoolean("editableMode"))
                    it.putBoolean(
                        CarrierConfigManager.KEY_EDITABLE_WFC_ROAMING_MODE_BOOL,
                        original.optBoolean("editableRoamingMode"),
                    )
                    it.putBoolean(
                        CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL,
                        original.optBoolean("showIcon"),
                    )
                    it.putBoolean(
                        CarrierConfigManager.KEY_CARRIER_WFC_SUPPORTS_WIFI_ONLY_BOOL,
                        original.optBoolean("wifiOnly"),
                    )
                }
                prefs.edit().remove(snapshotKey).apply()
            }
            runCatching { restartIMSRegistration() }
        }
        return status
    }

    /**
     * Applies the strongest reversible regional 5G profile available to the Shizuku shell UID.
     * This deliberately does not claim to replace Tensor cfg.db: Android 17 SELinux and verified
     * vendor partitions keep that operation root-only.
     */
    suspend fun applyShizukuRegionalCompatibility(): ShizukuRegionalResult {
        check(PrivilegeManager.activeMode == PrivilegeMode.SHIZUKU) {
            "The Shizuku regional profile requires Shizuku mode"
        }
        saveChangeSnapshot("Applied Shizuku regional 5G profile")
        val failed = mutableListOf<String>()
        val limitations = mutableListOf<String>()
        val phone = this.loadCachedInterface { telephony }
        val requiredTypes =
            TelephonyManager.NETWORK_TYPE_BITMASK_LTE or TelephonyManager.NETWORK_TYPE_BITMASK_NR

        // Pixel 6 radio implementations can reject the system-selection-channel API even
        // though all Android-side NR and IMS gates below remain configurable. Band reset is
        // therefore best-effort and must not make the regional profile report total failure.
        val automaticBandsRestored = runCatching {
            setBandSelectionInternal(intArrayOf(), intArrayOf())
        }.onFailure {
            Log.i(TAG, "Automatic band reset is unavailable; preserving the current selection", it)
        }.getOrDefault(false)
        if (!automaticBandsRestored) {
            limitations += "Automatic bands unchanged (modem API unavailable)"
        }
        if (!runCatching { setRadioMode(1, recordChange = false) }.getOrDefault(false)) {
            failed += "LTE + NR allowed-network policy"
        }
        val endcControlAvailable = runCatching {
            phone.isRadioInterfaceCapabilitySupported(
                TelephonyManager.CAPABILITY_NR_DUAL_CONNECTIVITY_CONFIGURATION_AVAILABLE,
            )
        }.getOrNull()
        if (endcControlAvailable == true) {
            val endcResult = runCatching {
                phone.setNrDualConnectivityState(
                    subscriptionId,
                    TelephonyManager.NR_DUAL_CONNECTIVITY_ENABLE,
                )
            }.getOrNull()
            if (endcResult != TelephonyManager.ENABLE_NR_DUAL_CONNECTIVITY_SUCCESS) {
                failed += "EN-DC control (result ${endcResult ?: "unreadable"})"
            } else {
                settlePause(500)
                if (!runCatching { phone.isNrDualConnectivityEnabled(subscriptionId) }.getOrDefault(false)) {
                    failed += "EN-DC enablement did not persist"
                }
            }
        } else if (endcControlAvailable == false) {
            Log.i(TAG, "The modem HAL does not expose configurable NR dual connectivity")
        } else {
            failed += "EN-DC control status"
        }
        runCatching { restartIMSRegistration() }.onFailure { failed += "IMS restart" }
        runCatching {
            publishBundle {
                it.putIntArray(
                    CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY,
                    intArrayOf(
                        CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA,
                        CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA,
                    ),
                )
                it.putBoolean(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_VONR_ENABLED_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_VONR_SETTING_VISIBILITY_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_MODE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_EDITABLE_WFC_ROAMING_MODE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_ENHANCED_4G_LTE_ON_BY_DEFAULT_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL, false)
                it.putBoolean(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL, false)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_4G_FOR_LTE_DATA_ICON_BOOL, false)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL, true)
                it.putBoolean(CarrierConfigManager.KEY_SHOW_IMS_REGISTRATION_STATUS_BOOL, true)
            }
        }.onFailure { failed += "Carrier configuration" }

        settlePause(1_250)
        listOf(
            TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER to "User network policy",
            TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER to "Carrier network policy",
        ).forEach { (reason, label) ->
            val current = runCatching { phone.getAllowedNetworkTypesForReason(subscriptionId, reason) }
                .getOrNull() ?: return@forEach
            val accepted = runCatching {
                setAllowedNetworkTypesForReason(phone, reason, current or requiredTypes)
            }.getOrDefault(false)
            if (!accepted) failed += label
        }
        settlePause(500)
        val report = getRootForceReport()
        val relevantGates = report.gates.filter {
            it.reason == TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_USER ||
                it.reason == TelephonyManager.ALLOWED_NETWORK_TYPES_REASON_CARRIER
        }
        val gatesOpen = relevantGates.isNotEmpty() && relevantGates.all { it.lteAllowed && it.nrAllowed }
        return ShizukuRegionalResult(
            applied = failed.isEmpty() && gatesOpen && report.carrierNsa,
            failedGates = failed.distinct(),
            limitations = limitations.distinct(),
            report = report,
        )
    }

    fun getNrDualConnectivityEnabled(): Boolean? =
        runCatching {
            this.loadCachedInterface { telephony }.isNrDualConnectivityEnabled(subscriptionId)
        }.getOrNull()

    /** Returns null on devices without Samsung SLSI's OEM radio service. */
    fun getTensorLteCaEnabled(): Boolean? {
        // The interface and node number are Samsung's; never send them to another vendor's service.
        if (!DeviceProfiles.current.mayHaveSamsungOemRil) return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            val service = SystemServiceHelper.getSystemService(OEM_RIL_SERVICE) ?: return null
            val binder: IBinder = PrivilegeManager.wrapService(OEM_RIL_SERVICE, service)
            data.writeInterfaceToken(OEM_RIL_DESCRIPTOR)
            data.writeInt(TENSOR_LTE_CA_ENABLEMENT_NODE)
            data.writeInt(simSlotIndex)
            if (!binder.transact(OEM_RIL_GET_RADIO_NODE, data, reply, 0)) return null
            reply.readException()
            when (reply.readString()?.trim()) {
                "1" -> true
                "0" -> false
                else -> null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to read Tensor LTE CA status", e)
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    /** Requests the Tensor modem CA node and verifies the value through the matching getter. */
    suspend fun setTensorLteCaEnabled(enabled: Boolean): Boolean? {
        if (!DeviceProfiles.current.mayHaveSamsungOemRil) return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            val service = SystemServiceHelper.getSystemService(OEM_RIL_SERVICE) ?: return null
            val binder: IBinder = PrivilegeManager.wrapService(OEM_RIL_SERVICE, service)
            data.writeInterfaceToken(OEM_RIL_DESCRIPTOR)
            data.writeInt(TENSOR_LTE_CA_ENABLEMENT_NODE)
            data.writeInt(if (enabled) 1 else 0)
            data.writeInt(simSlotIndex)
            if (!binder.transact(OEM_RIL_SET_RADIO_NODE_INT, data, reply, 0)) return false
            reply.readException()
            val accepted = reply.readBoolean()
            settlePause(300)
            val verified = getTensorLteCaEnabled()
            when {
                verified == enabled -> true
                !accepted -> false
                else -> null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to set Tensor LTE CA status", e)
            null
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun overrideConfigDirectly(bundle: Bundle?) {
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }
        val args = bundle?.let { toPersistableBundle(it) }
        fun override(persistent: Boolean) {
            try {
                iCclInstance.overrideConfig(subscriptionId, args, persistent)
            } catch (e: NoSuchMethodError) {
                // Android 18+ changed the signature: match by name and types, passing the same bundle.
                HiddenApi.call(
                    iCclInstance,
                    "overrideConfig",
                    HiddenApi.Args(ints = listOf(subscriptionId), booleans = listOf(persistent), objects = listOf(args)),
                )
            }
        }
        try {
            override(true)
        } catch (e: SecurityException) {
            if (e.message?.contains("persistent=true") == true) {
                override(false)
            } else {
                throw e
            }
        }
    }

    private fun overrideConfigUsingBroker(bundle: Bundle?, failOnTimeout: Boolean = false) {
        if (PrivilegeManager.activeMode == PrivilegeMode.ROOT) {
            overrideConfigDirectly(bundle)
            return
        }
        val am =
            IActivityManager.Stub.asInterface(
                PrivilegeManager.wrapService(
                    Context.ACTIVITY_SERVICE,
                    SystemServiceHelper.getSystemService(Context.ACTIVITY_SERVICE),
                ),
            )

        val arg =
            bundle ?: run {
                val empty = Bundle()
                empty.putBoolean("moder_clear", true)
                empty
            }
        arg.putInt("moder_subId", subscriptionId)

        // startInstrumentation returns before the broker has run, so a read-back
        // straight after it raced the write and reported "did not accept" (#14).
        // The watcher lets callers off the main thread wait for the real result.
        val finished = CountDownLatch(1)
        val brokerError = AtomicReference<String?>(null)
        val watcher = object : IInstrumentationWatcher.Stub() {
            override fun instrumentationStatus(name: ComponentName?, resultCode: Int, results: Bundle?) = Unit

            override fun instrumentationFinished(name: ComponentName?, resultCode: Int, results: Bundle?) {
                brokerError.set(results?.getString(BrokerInstrumentation.RESULT_ERROR))
                finished.countDown()
            }
        }

        am.startInstrumentation(
            ComponentName(context, Class.forName("dev.bluehouse.enablevolte.BrokerInstrumentation")),
            null,
            8,
            arg,
            watcher,
            UiAutomationConnection(),
            0,
            null,
        )
        // The broker runs on the main thread, so waiting there would deadlock.
        if (Looper.myLooper() != Looper.getMainLooper()) {
            if (!finished.await(BROKER_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                Log.w(TAG, "Broker did not report back within ${BROKER_TIMEOUT_SECONDS}s")
                if (failOnTimeout) {
                    throw IllegalStateException("The Shizuku broker did not report back within ${BROKER_TIMEOUT_SECONDS}s")
                }
            }
            brokerError.get()?.let { throw IllegalStateException(it) }
        }
    }

    private enum class OverrideRoute(val label: String) {
        /** The carrier-config service called as the shell user. */
        DIRECT("direct"),

        /** An instrumentation started through the shell user, which makes the call from inside this app. */
        BROKER("broker"),

        /** `cmd phone cc` run as the Shizuku user: the phone process applies it, so no Binder reply is involved. */
        SHELL("shell"),
    }

    /**
     * Sends [bundle] with the phone's shell command, or clears every override when it is null. Asks for an override that
     * survives a restart first and for one that lasts until the next restart if the phone refuses that.
     */
    private fun overrideConfigViaShell(bundle: Bundle?) {
        check(ShizukuShell.available()) { "Shizuku is not running, or this app is not allowed to use it" }
        val slot = shellSlot() ?: throw IllegalStateException("The SIM slot of subscription $subscriptionId could not be found")
        var outcome = ShellCarrierConfig.write(ShizukuShell.runner, slot, bundle)
        if (!outcome.ok && bundle != null) {
            val retry = ShellCarrierConfig.write(ShizukuShell.runner, slot, bundle, persistent = false)
            if (retry.accepted.size > outcome.accepted.size) outcome = retry
        }
        if (!outcome.ok) {
            val printed = outcome.raw.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("@@") }.orEmpty()
            throw IllegalStateException("The shell refused ${outcome.refused.joinToString().ifEmpty { "the change" }}: ${printed.take(ANSWER_NOTE_CHARS)}")
        }
    }

    /** Pixels with a 2025-10 or later security patch need the broker; the date is a rule learned on Pixels. */
    private fun brokerPreferred(): Boolean {
        val patch = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(Build.VERSION.SECURITY_PATCH) }.getOrNull()
            ?: return false
        val calendar = Calendar.getInstance().apply { time = patch }
        return calendar.get(Calendar.YEAR) > 2025 || (calendar.get(Calendar.YEAR) == 2025 && calendar.get(Calendar.MONTH) >= 9)
    }

    /** Sends the change one way and records how it ended. Returns the failure, or null when the call returned normally. */
    private fun tryRoute(route: OverrideRoute, bundle: Bundle?, failOnTimeout: Boolean): Throwable? {
        val started = SystemClock.elapsedRealtime()
        return try {
            when (route) {
                OverrideRoute.DIRECT -> overrideConfigDirectly(bundle)
                OverrideRoute.BROKER -> overrideConfigUsingBroker(bundle, failOnTimeout)
                OverrideRoute.SHELL -> overrideConfigViaShell(bundle)
            }
            val tookMs = SystemClock.elapsedRealtime() - started
            OverrideTrace.record(context, subscriptionId, route.label, "returned without error", "$tookMs ms")
            null
        } catch (error: Throwable) {
            OverrideTrace.record(context, subscriptionId, route.label, "FAILED", DiagnosticsReport.brief(error, frames = 2))
            error
        }
    }

    /**
     * Whether the carrier configuration now shows a boolean this change set. When the normal read answers with
     * nothing at all, the phone's shell is asked instead; if that says nothing either, the change counts as not shown.
     */
    private fun showsChange(delta: Bundle?): Boolean {
        val key = delta?.keySet()?.firstOrNull { delta.get(it) is Boolean } ?: return true
        val expected = delta.getBoolean(key)
        var answered = false
        for (attempt in 1..SHOWS_CHANGE_READS) {
            val config = runCatching { readConfigSnapshot() }.getOrNull()
            if (config != null && config.size() > 0) answered = true
            if (config != null && config.containsKey(key) && config.getBoolean(key) == expected) return true
            if (attempt < SHOWS_CHANGE_READS) settlePause(SHOWS_CHANGE_PAUSE_MS)
        }
        return !answered && shellShows(key, expected)
    }

    private fun shellShows(key: String, expected: Boolean): Boolean {
        if (!ShizukuShell.carrierConfigCommandUsable()) return false
        val slot = shellSlot() ?: return false
        val answer = runCatching { ShellCarrierConfig.read(ShizukuShell.runner, slot, listOf(key)) }.getOrNull()?.firstOrNull()
            ?: return false
        OverrideTrace.record(
            context,
            subscriptionId,
            "shell read-back",
            if (answer.boolean == expected) "shows the change" else "does not show the change",
            "${key.take(KEY_NOTE_CHARS)}=${answer.raw.trim().take(ANSWER_NOTE_CHARS)}",
        )
        return answer.boolean == expected
    }

    private fun overrideConfig(bundle: Bundle?) {
        val first = if (brokerPreferred()) OverrideRoute.BROKER else OverrideRoute.DIRECT
        if (DeviceProfiles.current.isTensorPixel || PrivilegeManager.activeMode == PrivilegeMode.ROOT) {
            // Pixels and root keep the route they always used; the attempt is only recorded.
            tryRoute(first, bundle, failOnTimeout = false)?.let { throw it }
            return
        }
        // On other phones the route is a guess made from the security-patch date, so a route that fails, or
        // that the carrier configuration does not show afterwards, is followed by the next: the other Binder
        // route, then the phone's shell where Shizuku offers one.
        val second = if (first == OverrideRoute.BROKER) OverrideRoute.DIRECT else OverrideRoute.BROKER
        val routes = listOfNotNull(first, second, OverrideRoute.SHELL.takeIf { ShizukuShell.carrierConfigCommandUsable() })
        val errors = LinkedHashMap<OverrideRoute, Throwable?>()
        for (route in routes) {
            val error = tryRoute(route, bundle?.let { Bundle(it) }, failOnTimeout = true)
            errors[route] = error
            if (error == null && showsChange(bundle)) return
        }
        if (errors.values.any { it == null }) return
        throw IllegalStateException(
            "Android did not take the carrier-settings change by ${if (errors.size > 2) "any" else "either"} route. " +
                errors.entries.joinToString(". ") { (route, error) -> "${route.label}: ${DiagnosticsReport.brief(error!!, frames = 0)}" },
            errors.values.first(),
        )
    }

    private fun publishBundle(
        persistForRoot: Boolean = true,
        fn: (Bundle) -> Unit,
    ) {
        val delta = Bundle()
        fn(delta)
        // Root always keeps a profile; Shizuku only when "reapply after reboot" is on.
        if (
            PrivilegeManager.activeMode == PrivilegeMode.ROOT ||
            (persistForRoot && ShizukuBootReapply.isEnabled(context))
        ) {
            val store = RootCarrierConfigStore(context)
            val merged = store.merge(subscriptionId, delta)
            this.overrideConfig(merged)
            if (persistForRoot) store.save(subscriptionId, merged)
        } else {
            this.overrideConfig(delta)
        }
    }

    fun updateCarrierConfig(
        key: String,
        value: Boolean,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putBoolean(key, value) }
    }

    fun updateCarrierConfig(
        key: String,
        value: String,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putString(key, value) }
    }

    fun updateCarrierConfig(
        key: String,
        value: Int,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putInt(key, value) }
    }

    fun updateCarrierConfig(
        key: String,
        value: Long,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putLong(key, value) }
    }

    fun updateCarrierConfig(
        key: String,
        value: IntArray,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putIntArray(key, value) }
    }

    fun updateCarrierConfig(
        key: String,
        value: BooleanArray,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putBooleanArray(key, value) }
    }

    fun updateCarrierConfig(
        key: String,
        value: Array<String>,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putStringArray(key, value) }
    }

    fun updateCarrierConfig(
        key: String,
        value: LongArray,
    ) {
        Log.d(TAG, "Setting $key to $value")
        publishBundle { it.putLongArray(key, value) }
    }

    fun clearCarrierConfig() {
        this.overrideConfig(null)
        RootCarrierConfigStore(context).clear(subscriptionId)
    }

    internal fun reapplyPersistedCarrierConfig(): Boolean =
        runCatching {
            check(PrivilegeManager.activeMode == PrivilegeMode.SHIZUKU || PrivilegeManager.isRootReady())
            val store = RootCarrierConfigStore(context)
            if (!store.hasProfile(subscriptionId)) return true
            this.overrideConfig(store.load(subscriptionId))
            true
        }.onFailure { Log.e(TAG, "Unable to reapply saved Root CarrierConfig", it) }.getOrDefault(false)

    fun restartIMSRegistration() {
        val telephony = this.loadCachedInterface { telephony }
        telephony.resetIms(simSlotIndex)
    }

    fun getStringValue(key: String): String? {
        Log.d(TAG, "Resolving string value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return ""
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.getString(key)
    }

    fun getBooleanValue(key: String): Boolean {
        Log.d(TAG, "Resolving boolean value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return false
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.getBoolean(key) ?: false
    }

    fun getIntValue(key: String): Int {
        Log.d(TAG, "Resolving integer value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return -1
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.getInt(key) ?: -1
    }

    fun getLongValue(key: String): Long {
        Log.d(TAG, "Resolving long value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return -1
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.getLong(key) ?: -1L
    }

    fun getBooleanArrayValue(key: String): BooleanArray {
        Log.d(TAG, "Resolving boolean array value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return booleanArrayOf()
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.getBooleanArray(key) ?: BooleanArray(0)
    }

    fun getIntArrayValue(key: String): IntArray {
        Log.d(TAG, "Resolving integer value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return intArrayOf()
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.getIntArray(key) ?: IntArray(0)
    }

    fun getStringArrayValue(key: String): Array<String> {
        Log.d(TAG, "Resolving string array value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return arrayOf()
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.getStringArray(key) ?: emptyArray()
    }

    fun getValue(key: String): Any? {
        Log.d(TAG, "Resolving value of key $key")
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return null
        }
        val iCclInstance = this.loadCachedInterface { carrierConfigLoader }

        val config = this.getConfigForSubId(iCclInstance, subscriptionId)
        return config?.get(key)
    }

    fun getConfigForSubId(
        iCclInstance: ICarrierConfigLoader,
        subscriptionId: Int,
    ): PersistableBundle? {
        val privileged = privilegedConfigForSubId(iCclInstance, subscriptionId)
        if (privileged != null && privileged.size() > 0) return privileged
        return publicConfigForSubId(subscriptionId) ?: privileged
    }

    private fun privilegedConfigForSubId(
        iCclInstance: ICarrierConfigLoader,
        subscriptionId: Int,
    ): PersistableBundle? {
        // An empty answer for the package name would make the next call anonymous; the shell's name always passes the check.
        val callingPackage = iCclInstance.defaultCarrierServicePackageName ?: "com.android.shell"
        try {
            return iCclInstance.getConfigForSubIdWithFeature(subscriptionId, callingPackage, "")
        } catch (e: NoSuchMethodError) {
        }
        try {
            return iCclInstance.getConfigForSubId(subscriptionId, callingPackage)
        } catch (e: NoSuchMethodError) {
        }
        try {
            val method = iCclInstance.javaClass.getMethod("getConfigForSubId", Int::class.javaPrimitiveType)
            return method.invoke(iCclInstance, subscriptionId) as? PersistableBundle
        } catch (e: NoSuchMethodException) {
        }
        return HiddenApi.call(
            iCclInstance,
            "getConfigForSubId",
            HiddenApi.Args(ints = listOf(subscriptionId), strings = listOf(callingPackage, "")),
        ) as? PersistableBundle
    }

    /**
     * The effective carrier configuration, overrides included, as Android tells any app that may read the phone
     * state. On phones other than Pixels it stands in when the privileged read comes back empty, which happens on
     * some ROMs. Null without the Phone permission, and always null on Tensor Pixels, which keep their own route.
     */
    private fun publicConfigForSubId(subscriptionId: Int): PersistableBundle? {
        if (DeviceProfiles.current.isTensorPixel) return null
        return runCatching {
            context.getSystemService(CarrierConfigManager::class.java)?.getConfigForSubId(subscriptionId)
        }.getOrNull()?.takeIf { it.size() > 0 }
    }

    /**
     * Reads the whole carrier config in a single binder round trip.
     *
     * Each getXValue above fetches the bundle again, so drawing a page of
     * thirty controls costs thirty IPCs. Callers that need more than one value
     * should read the bundle once through here and pull keys out of it.
     */
    fun readConfigSnapshot(): PersistableBundle? {
        val subscriptionId = this.subscriptionId
        if (subscriptionId < 0) {
            return null
        }
        return this.getConfigForSubId(this.loadCachedInterface { carrierConfigLoader }, subscriptionId)
    }

    /**
     * Calls the telephony services the way the rest of this class does and says what each call returned or threw, in the
     * same words as the transport self-test, which makes the same calls on binders it looks up itself. Side by side, the
     * two lists show whether the fault lies in how this class gets its interfaces.
     */
    fun appPathSelfCheck(): List<String> = buildList {
        fun check(label: String, block: () -> String) {
            add("$label: " + runCatching(block).getOrElse { "threw ${DiagnosticsReport.brief(it, frames = 0)}" })
        }

        fun alive(binder: IBinder?) = if (binder == null) "null" else "alive=${binder.pingBinder()}"
        val slot = runCatching { simSlotIndex }.getOrNull()
        add("slot index this app uses for subscription $subscriptionId: ${slot ?: "unknown"}")
        check("phone binder, by the service manager and by the framework") {
            val viaManager = ServiceManager.getService(Context.TELEPHONY_SERVICE)
            val viaFramework = TelephonyFrameworkInitializer.getTelephonyServiceManager().telephonyServiceRegisterer.get()
            "service manager ${alive(viaManager)}, framework ${alive(viaFramework)}, same object ${viaManager == viaFramework}"
        }
        check("mode and interface") {
            "mode ${PrivilegeManager.activeMode}, the phone interface is kept between calls: " +
                (InterfaceCache.cache.containsKey(ITelephony::class.java.name))
        }
        val phone = runCatching { this@SubscriptionModer.loadCachedInterface { telephony } }
        phone.onFailure { add("phone interface: threw ${DiagnosticsReport.brief(it, frames = 0)}") }
        phone.getOrNull()?.let { telephony ->
            check("getServiceStateForSlot(slot ${slot ?: -1}, shell package)") {
                val state = telephony.getServiceStateForSlot(slot ?: 0, false, false, "com.android.shell", null)
                if (state == null) "null (nothing came back)" else "state ${state.state}"
            }
            ROOT_FORCE_REASONS.forEach { (reason, label) ->
                check("getAllowedNetworkTypesForReason($label)") {
                    val mask = telephony.getAllowedNetworkTypesForReason(subscriptionId, reason)
                    "0x${java.lang.Long.toHexString(mask)} (${NetworkTypeMasks.names(mask)})"
                }
            }
            check("isImsRegistered") { telephony.isImsRegistered(subscriptionId).toString() }
            check("getAllCellInfo") { "${telephony.getAllCellInfo("com.android.shell", null)?.size ?: "null"} cells" }
        }
        check("carrier configuration") {
            val loader = this@SubscriptionModer.loadCachedInterface { carrierConfigLoader }
            val packageName = loader.defaultCarrierServicePackageName
            val privileged = privilegedConfigForSubId(loader, subscriptionId)
            "package ${packageName ?: "null"}, privileged read ${privileged?.size() ?: "null"} settings, " +
                "public read ${publicConfigForSubId(subscriptionId)?.size() ?: "null"} settings"
        }
    }

    /**
     * The slot of this subscription. On phones other than Pixels it is asked the plain way first, then from the
     * subscription list, because the single lookup can come back as 0 through Shizuku or the root service whatever the
     * slot is, which points every slot-based call at the wrong SIM; each entry of the list names its own slot.
     */
    val simSlotIndex: Int
        get() {
            if (!DeviceProfiles.current.isTensorPixel) {
                // First the plain SubscriptionManager call, made as this app: it does not go through Root or Shizuku,
                // so it cannot come back as 0 the way a forwarded lookup did in Root mode ("No valid subscription").
                val plain = runCatching { SubscriptionManager.getSlotIndex(subscriptionId) }.getOrNull()
                if (plain != null && plain >= 0) return plain
                val listed = runCatching {
                    CarrierModer(context).subscriptions.firstOrNull { it.subscriptionId == subscriptionId }?.simSlotIndex
                }.getOrNull()
                if (listed != null && listed >= 0) return listed
            }
            return this.loadCachedInterface { sub }.getSlotIndex(subscriptionId)
        }

    val isVoLteConfigEnabled: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_CARRIER_VOLTE_AVAILABLE_BOOL)

    val isVoNrConfigEnabled: Boolean
        @RequiresApi(VERSION_CODES.UPSIDE_DOWN_CAKE)
        get() =
            this.getBooleanValue(CarrierConfigManager.KEY_VONR_ENABLED_BOOL) &&
                this.getBooleanValue(CarrierConfigManager.KEY_VONR_SETTING_VISIBILITY_BOOL)

    val isCrossSIMConfigEnabled: Boolean
        get() {
            return if (Build.VERSION.SDK_INT >= VERSION_CODES.TIRAMISU) {
                this.getBooleanValue(CarrierConfigManager.KEY_CARRIER_CROSS_SIM_IMS_AVAILABLE_BOOL) &&
                    this.getBooleanValue(CarrierConfigManager.KEY_ENABLE_CROSS_SIM_CALLING_ON_OPPORTUNISTIC_DATA_BOOL)
            } else {
                false
            }
        }

    val isVoWifiConfigEnabled: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_CARRIER_WFC_IMS_AVAILABLE_BOOL)

    val isVoWifiWhileRoamingEnabled: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_CARRIER_DEFAULT_WFC_IMS_ROAMING_ENABLED_BOOL)

    val showIMSinSIMInfo: Boolean
        @RequiresApi(VERSION_CODES.R)
        get() = this.getBooleanValue(CarrierConfigManager.KEY_SHOW_IMS_REGISTRATION_STATUS_BOOL)

    val allowAddingAPNs: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_ALLOW_ADDING_APNS_BOOL)

    val showVoWifiMode: Boolean
        @RequiresApi(VERSION_CODES.R)
        get() = this.getBooleanValue(CarrierConfigManager.KEY_EDITABLE_WFC_MODE_BOOL)

    val showVoWifiRoamingMode: Boolean
        @RequiresApi(VERSION_CODES.R)
        get() = this.getBooleanValue(CarrierConfigManager.KEY_EDITABLE_WFC_ROAMING_MODE_BOOL)

    val wfcSpnFormatIndex: Int
        get() = this.getIntValue(CarrierConfigManager.KEY_WFC_SPN_FORMAT_IDX_INT)

    val carrierName: String?
        get() = this.loadCachedInterface { telephony }.getSubscriptionCarrierName(this.subscriptionId)

    val showVoWifiIcon: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_SHOW_WIFI_CALLING_ICON_IN_STATUS_BAR_BOOL)

    val alwaysDataRATIcon: Boolean
        @RequiresApi(VERSION_CODES.R)
        get() = this.getBooleanValue(CarrierConfigManager.KEY_ALWAYS_SHOW_DATA_RAT_ICON_BOOL)

    val supportWfcWifiOnly: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_CARRIER_WFC_SUPPORTS_WIFI_ONLY_BOOL)

    val isVtConfigEnabled: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_CARRIER_VT_AVAILABLE_BOOL)

    val ssOverUtEnabled: Boolean
        get() =
            if (Build.VERSION.SDK_INT >= VERSION_CODES.Q) {
                this.getBooleanValue(CarrierConfigManager.KEY_CARRIER_SUPPORTS_SS_OVER_UT_BOOL)
            } else {
                false
            }

    val ssOverCDMAEnabled: Boolean
        get() = this.getBooleanValue(CarrierConfigManager.KEY_SUPPORT_SS_OVER_CDMA_BOOL)

    val isShow4GForLteEnabled: Boolean
        @RequiresApi(VERSION_CODES.R)
        get() = this.getBooleanValue(CarrierConfigManager.KEY_SHOW_4G_FOR_LTE_DATA_ICON_BOOL)

    val isHideEnhancedDataIconEnabled: Boolean
        @RequiresApi(VERSION_CODES.R)
        get() = this.getBooleanValue(CarrierConfigManager.KEY_HIDE_LTE_PLUS_DATA_ICON_BOOL)

    val is4GPlusEnabled: Boolean
        get() =
            if (Build.VERSION.SDK_INT >= VERSION_CODES.Q) {
                this.getBooleanValue(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL) &&
                    this.getBooleanValue(CarrierConfigManager.KEY_ENHANCED_4G_LTE_ON_BY_DEFAULT_BOOL) &&
                    !this.getBooleanValue(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL)
            } else {
                this.getBooleanValue(CarrierConfigManager.KEY_EDITABLE_ENHANCED_4G_LTE_BOOL) &&
                    !this.getBooleanValue(CarrierConfigManager.KEY_HIDE_ENHANCED_4G_LTE_BOOL)
            }

    val isNRConfigEnabled: Boolean
        get() =
            if (Build.VERSION.SDK_INT >= VERSION_CODES.S) {
                this
                    .getIntArrayValue(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)
                    .contentEquals(intArrayOf(1, 2))
            } else {
                false
            }

    val nrAvailabilityIndex: Int
        get() {
            val values = this.getIntArrayValue(CarrierConfigManager.KEY_CARRIER_NR_AVAILABILITIES_INT_ARRAY)
            val nsa = values.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_NSA)
            val sa = values.contains(CarrierConfigManager.CARRIER_NR_AVAILABILITY_SA)
            return when {
                nsa && sa -> 3
                nsa -> 1
                sa -> 2
                else -> 0
            }
        }

    val userAgentConfig: String
        get() = this.getStringValue(KEY_IMS_USER_AGENT) ?: ""

    val isIMSRegistered: Boolean
        get() {
            val telephony = this.loadCachedInterface { telephony }
            return telephony.isImsRegistered(this.subscriptionId)
        }
}
