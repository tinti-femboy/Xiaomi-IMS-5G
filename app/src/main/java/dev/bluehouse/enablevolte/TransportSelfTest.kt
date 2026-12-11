package dev.bluehouse.enablevolte

import android.content.Context
import android.os.IBinder
import android.os.Parcel
import android.os.PersistableBundle
import android.os.ServiceManager
import android.telephony.ServiceState
import com.android.internal.telephony.ICarrierConfigLoader
import com.android.internal.telephony.ISub
import com.android.internal.telephony.ITelephony

/**
 * Calls the services this app depends on twice, once the way the app does (through Shizuku or the root
 * bridge) and once straight from the app, and prints both. A phone whose reads come back empty can then be
 * told apart: either the forwarding drops the reply, or the service itself answers nothing to that caller.
 * It only reads.
 */
object TransportSelfTest {
    /** What one raw transaction sent to a service came back with. */
    data class RawReply(val bytes: Int, val text: String?) {
        fun describe(): String = when {
            bytes == 0 -> "an EMPTY reply (0 bytes)"
            text != null -> "$bytes bytes, \"$text\""
            else -> "$bytes bytes that are not a name"
        }
    }

    enum class Finding {
        /** The raw transaction came back whole and the typed call answered with content. */
        FORWARDING_WORKS,

        /** The raw transaction through the forwarding came back with nothing in it. */
        FORWARDING_DROPS_REPLIES,

        /** The raw transaction came back whole, but the typed call got no content from the service. */
        SERVICE_ANSWERS_NOTHING,

        /** Not enough was readable to say. */
        UNDECIDED,
    }

    /**
     * [wrapped] is the raw transaction through the app's own route (null when it threw), [directDescriptor] the
     * name the service gives itself when asked straight, and [typedAnswered] whether a typed call through the app's
     * route returned content (null when it was not tried).
     */
    fun reading(wrapped: RawReply?, directDescriptor: String?, typedAnswered: Boolean?): Finding = when {
        wrapped == null -> Finding.UNDECIDED
        wrapped.bytes == 0 -> Finding.FORWARDING_DROPS_REPLIES
        wrapped.text == null -> Finding.UNDECIDED
        directDescriptor != null && wrapped.text != directDescriptor -> Finding.UNDECIDED
        typedAnswered == false -> Finding.SERVICE_ANSWERS_NOTHING
        typedAnswered == true -> Finding.FORWARDING_WORKS
        else -> Finding.UNDECIDED
    }

    fun explain(finding: Finding): String = when (finding) {
        Finding.FORWARDING_WORKS ->
            "replies come back through this route, and the carrier service answers with content."
        Finding.FORWARDING_DROPS_REPLIES ->
            "a request goes through this route but the reply comes back empty. Everything read through it is blank, " +
                "whatever the phone really says. The Shizuku shell sections below do not use it."
        Finding.SERVICE_ANSWERS_NOTHING ->
            "replies do come back through this route, but the carrier service gives this caller nothing. The caller's " +
                "identity or the calling package name is what it rejects; see the variants above."
        Finding.UNDECIDED -> "not enough could be read to tell which part is at fault."
    }

    /** One raw INTERFACE_TRANSACTION: every Binder service answers it with its own name, whatever else it checks. */
    fun rawDescriptor(binder: IBinder): RawReply {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            binder.transact(IBinder.INTERFACE_TRANSACTION, data, reply, 0)
            reply.setDataPosition(0)
            val size = reply.dataSize()
            val text = if (size >= Int.SIZE_BYTES) runCatching { reply.readString() }.getOrNull() else null
            return RawReply(size, text)
        } finally {
            reply.recycle()
            data.recycle()
        }
    }

    private fun <T> attempt(block: () -> T): Result<T> = runCatching(block)

    private fun <T> Result<T>.show(format: (T) -> String): String =
        fold(onSuccess = { format(it) }, onFailure = { "threw ${DiagnosticsReport.brief(it, frames = 0)}" })

    private fun bundleText(bundle: PersistableBundle?): String =
        if (bundle == null) "null (nothing came back)" else "a bundle of ${bundle.size()} settings"

    private fun quoted(text: String?): String = if (text == null) "null" else "\"$text\""

    private fun serviceStateText(state: ServiceState?): String = if (state == null) "null (nothing came back)" else "state ${state.state}"

    /**
     * The lines of the "Transport self-test" section. [slot] is the SIM's slot index, null when it is not known.
     * [appPath] makes the calls the app itself makes (through its own interfaces) and says what each returned.
     */
    fun run(context: Context, subscriptionId: Int?, slot: Int?, appPath: () -> List<String> = { emptyList() }): List<String> = buildList {
        add("Route under test: ${PrivilegeManager.activeMode}. \"wrapped\" is the route this app reads through; \"direct\" is a call made as this app.")
        val carrierConfig = ServiceManager.getService("carrier_config")
        val phone = ServiceManager.getService("phone")
        val subscription = ServiceManager.getService("isub")

        var forwarding: RawReply? = null
        var directName: String? = null
        for ((name, binder) in listOf("carrier_config" to carrierConfig, "phone" to phone, "isub" to subscription)) {
            if (binder == null) {
                add("$name: not registered with the service manager")
                continue
            }
            val direct = attempt { rawDescriptor(binder) }
            val wrappedBinder = attempt { PrivilegeManager.wrapService(name, binder) }
            val wrapped = wrappedBinder.mapCatching { rawDescriptor(it) }
            add(
                "$name raw name request: direct ${direct.show { it.describe() }}; wrapped ${wrapped.show { it.describe() }}",
            )
            if (name == "carrier_config") {
                forwarding = wrapped.getOrNull()
                directName = direct.getOrNull()?.text
            }
        }

        var typedAnswered: Boolean? = null
        if (carrierConfig != null) {
            val wrappedLoader = attempt {
                ICarrierConfigLoader.Stub.asInterface(PrivilegeManager.wrapService("carrier_config", carrierConfig))
            }
            val directLoader = ICarrierConfigLoader.Stub.asInterface(carrierConfig)
            val defaultPackage = wrappedLoader.mapCatching { it.defaultCarrierServicePackageName }
            val directPackage = attempt { directLoader.defaultCarrierServicePackageName }
            add(
                "carrier_config getDefaultCarrierServicePackageName: wrapped ${defaultPackage.show { quoted(it) }}; " +
                    "direct ${directPackage.show { quoted(it) }}",
            )
            if (subscriptionId != null) {
                // The first variant is exactly what the app sends: the package name the service gave it, which is null
                // when that reply came back empty.
                val packages: List<String?> = listOf(defaultPackage.getOrNull(), "com.android.shell", context.packageName, "android").distinct()
                packages.forEachIndexed { index, pkg ->
                    val bundle = wrappedLoader.mapCatching { it.getConfigForSubIdWithFeature(subscriptionId, pkg, "") }
                    val label = if (index == 0) "package ${quoted(pkg)}, as this app sends it" else "package ${quoted(pkg)}"
                    add("carrier_config getConfigForSubIdWithFeature(sub $subscriptionId, $label): wrapped ${bundle.show { bundleText(it) }}")
                    if (index == 0) typedAnswered = bundle.getOrNull()?.let { it.size() > 0 } ?: false
                }
                add(
                    "carrier_config getConfigForSubIdWithFeature(sub $subscriptionId, package \"${context.packageName}\"): " +
                        "direct ${attempt { directLoader.getConfigForSubIdWithFeature(subscriptionId, context.packageName, "") }.show { bundleText(it) }}",
                )
            }
        }

        if (subscription != null && subscriptionId != null) {
            val wrappedSub = attempt { ISub.Stub.asInterface(PrivilegeManager.wrapService("isub", subscription)) }
            val directSub = ISub.Stub.asInterface(subscription)
            add(
                "isub getSlotIndex(sub $subscriptionId): wrapped ${wrappedSub.mapCatching { it.getSlotIndex(subscriptionId) }.show { it.toString() }}; " +
                    "direct ${attempt { directSub.getSlotIndex(subscriptionId) }.show { it.toString() }}",
            )
        }

        if (phone != null && slot != null) {
            val wrappedPhone = attempt { ITelephony.Stub.asInterface(PrivilegeManager.wrapService("phone", phone)) }
            val directPhone = ITelephony.Stub.asInterface(phone)
            listOf("com.android.shell", context.packageName).forEach { pkg ->
                add(
                    "phone getServiceStateForSlot(slot $slot, package \"$pkg\"): wrapped " +
                        wrappedPhone.mapCatching { it.getServiceStateForSlot(slot, false, false, pkg, null) }.show { serviceStateText(it) },
                )
            }
            add(
                "phone getServiceStateForSlot(slot $slot, package \"${context.packageName}\"): direct " +
                    attempt { directPhone.getServiceStateForSlot(slot, false, false, context.packageName, null) }.show { serviceStateText(it) },
            )
        }

        add("Reading: ${explain(reading(forwarding, directName, typedAnswered))}")

        val own = runCatching(appPath).getOrElse { listOf("the app's own calls could not be made: ${DiagnosticsReport.brief(it, frames = 1)}") }
        if (own.isNotEmpty()) {
            add("The app's own path (what Home and Fix 5G read through; compare with the calls above):")
            own.forEach { add("  $it") }
        }
    }
}
