package dev.bluehouse.enablevolte

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.AccessNetworkConstants
import android.telephony.CarrierConfigManager
import android.telephony.NetworkRegistrationInfo
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * What the phone says to an ordinary app: only Android's public telephony calls, made as this app, with
 * no Shizuku and no root. It is the check on everything else in the report. If this says the phone is on
 * 5G standalone while the privileged reads say "unknown", the privileged reads are what is wrong.
 * It needs the Phone permission; without it each line says so.
 */
object PublicApiView {
    private const val DISPLAY_WAIT_SECONDS = 3L

    /** The name Android gives a network type number. */
    fun networkTypeName(type: Int): String = when (type) {
        0 -> "UNKNOWN"
        1 -> "GPRS"
        2 -> "EDGE"
        3 -> "UMTS"
        4 -> "CDMA"
        5 -> "EVDO_0"
        6 -> "EVDO_A"
        7 -> "1xRTT"
        8 -> "HSDPA"
        9 -> "HSUPA"
        10 -> "HSPA"
        11 -> "IDEN"
        12 -> "EVDO_B"
        13 -> "LTE"
        14 -> "EHRPD"
        15 -> "HSPAP"
        16 -> "GSM"
        17 -> "TD_SCDMA"
        18 -> "IWLAN"
        19 -> "LTE_CA"
        20 -> "NR"
        else -> "type $type"
    }.let { if (type in 0..20) "$it ($type)" else it }

    /** What the status bar is told on top of the network type: NSA 5G on an LTE anchor shows up here and nowhere else. */
    fun overrideName(overrideType: Int): String = when (overrideType) {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE -> "NONE"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA -> "LTE_CA"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "LTE_ADVANCED_PRO"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA -> "NR_NSA"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "NR_ADVANCED"
        else -> "override $overrideType"
    }

    /**
     * The one-line reading of a data network type and its display override: the phone is on 5G standalone when it
     * reports NR itself, on non-standalone 5G when it reports LTE with an NR override, on LTE otherwise.
     */
    fun summarise(dataType: Int, overrideType: Int?): String = when {
        dataType == 20 -> "5G standalone (NR)"
        dataType == 13 || dataType == 19 -> when (overrideType) {
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED,
            -> "5G non-standalone (LTE anchor with NR)"
            null -> "LTE (display override not read)"
            else -> "LTE only"
        }
        dataType == 0 -> "no data network"
        else -> networkTypeName(dataType)
    }

    private fun <T> read(label: String, format: (T) -> String = { it.toString() }, block: () -> T): String =
        try {
            "$label: ${format(block())}"
        } catch (error: Throwable) {
            "$label: threw ${DiagnosticsReport.brief(error, frames = 0)}"
        }

    private fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun lines(context: Context, subscriptionId: Int?): List<String> = buildList {
        val phoneState = granted(context, Manifest.permission.READ_PHONE_STATE)
        add(
            "Permissions: Phone (read phone state) ${if (phoneState) "granted" else "NOT granted: most lines below fail until it is"}, " +
                "precise location ${granted(context, Manifest.permission.ACCESS_FINE_LOCATION)}, " +
                "approximate location ${granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)}",
        )
        val base = context.getSystemService(TelephonyManager::class.java)
        val phone = if (subscriptionId != null) base.createForSubscriptionId(subscriptionId) else base
        add(
            read("SIM state, SIM operator, network operator") {
                "${phone.simState}, ${phone.simOperator}, ${phone.networkOperator} (${phone.networkOperatorName}), roaming ${phone.isNetworkRoaming}"
            },
        )
        var dataType: Int? = null
        add(read("Data network type", { networkTypeName(it) }) { phone.dataNetworkType.also { dataType = it } })
        add(read("Voice network type", { networkTypeName(it) }) { phone.voiceNetworkType })
        add(read("Data connection state (0 off, 1 connecting, 2 connected, 3 suspended)") { phone.dataState })
        add(
            read("Service state, packet registration") {
                val state = phone.serviceState ?: return@read "null (nothing came back)"
                val ps = state.getNetworkRegistrationInfo(NetworkRegistrationInfo.DOMAIN_PS, AccessNetworkConstants.TRANSPORT_TYPE_WWAN)
                "state ${state.state}, roaming ${state.roaming}, " +
                    "technology ${ps?.let { networkTypeName(it.accessNetworkTechnology) } ?: "not reported"}, " +
                    "registration ${ps?.registrationState ?: "not reported"}, reject cause ${ps?.rejectCause ?: "not reported"}"
            },
        )
        var displayOverride: Int? = null
        add(
            read("Display info (what the status bar is told)") {
                val info = displayInfo(phone) ?: return@read "no answer within $DISPLAY_WAIT_SECONDS s"
                displayOverride = info.overrideNetworkType
                "network ${networkTypeName(info.networkType)}, override ${overrideName(info.overrideNetworkType)}"
            },
        )
        dataType?.let { add("Reading: ${summarise(it, displayOverride)}") }
        addAll(carrierConfigLines(context, subscriptionId))
    }

    /** One display-info report, waiting a few seconds for the phone to send it. Null when none arrives in time. */
    private fun displayInfo(phone: TelephonyManager): TelephonyDisplayInfo? {
        val latch = CountDownLatch(1)
        var info: TelephonyDisplayInfo? = null
        val callback = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
            override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                info = telephonyDisplayInfo
                latch.countDown()
            }
        }
        phone.registerTelephonyCallback(Executor { it.run() }, callback)
        try {
            latch.await(DISPLAY_WAIT_SECONDS, TimeUnit.SECONDS)
        } finally {
            phone.unregisterTelephonyCallback(callback)
        }
        return info
    }

    private fun carrierConfigLines(context: Context, subscriptionId: Int?): List<String> = buildList {
        if (subscriptionId == null) return@buildList
        add(
            read("Carrier settings read as this app, through CarrierConfigManager") {
                val config = context.getSystemService(CarrierConfigManager::class.java).getConfigForSubId(subscriptionId)
                    ?: return@read "null (nothing came back)"
                config.size().toString() + " settings"
            },
        )
        val config = runCatching { context.getSystemService(CarrierConfigManager::class.java).getConfigForSubId(subscriptionId) }.getOrNull()
        if (config != null && config.size() > 0) {
            DiagnosticsCollector.KEYS_OF_INTEREST.forEach { key ->
                add("  $key = ${if (config.containsKey(key)) DiagnosticsCollector.formatValue(config.get(key)) else "(not present)"}")
            }
        }
    }
}
