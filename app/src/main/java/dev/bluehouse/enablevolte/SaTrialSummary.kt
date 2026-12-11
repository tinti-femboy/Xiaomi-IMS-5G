package dev.bluehouse.enablevolte

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * What a reject cause the network sends back means. The numbers are 3GPP's: TS 24.501 for 5G (5GMM) and TS 24.301 for
 * 4G (EMM). Where the two differ only in the name of the service (7 is "5GS services not allowed" on 5G and "EPS
 * services not allowed" on 4G), the text says "services not allowed".
 */
object RejectCauses {
    private val names = mapOf(
        3 to "illegal UE",
        6 to "illegal ME",
        7 to "services not allowed for this SIM",
        8 to "5G (or 4G) and other services not allowed",
        9 to "the network cannot derive the phone's identity",
        10 to "implicitly de-registered",
        11 to "PLMN not allowed",
        12 to "tracking area not allowed",
        13 to "roaming not allowed in this tracking area",
        14 to "services not allowed in this PLMN",
        15 to "no suitable cells in this tracking area",
        22 to "congestion",
        27 to "N1 mode not allowed (standalone 5G not allowed for this SIM)",
        28 to "restricted service area",
        31 to "redirection to 4G required",
        62 to "no network slices available",
    )

    fun describe(cause: Int): String = names[cause]?.let { "#$cause $it" } ?: "#$cause"
}

/** Names for the packet-data registration states Android reports, so a report says "searching" and not "2". */
object RegistrationStates {
    fun name(state: Int?): String? = when (state) {
        null -> null
        0 -> "not registered"
        1 -> "registered (home)"
        2 -> "searching"
        3 -> "denied"
        4 -> "unknown"
        5 -> "registered (roaming)"
        6 -> "registered (emergency)"
        else -> "state $state"
    }
}

/** What a standalone test saw while it watched, turned into a few lines that say what the readings add up to. */
internal object SaTrialSummary {
    private const val TIMELINE_EVERY_SECONDS = 10
    private const val TIMELINE_ENTRIES = 8

    /** The facts, one per line. Empty when the readings carried nothing beyond "in service or not". */
    fun lines(samples: List<SaObservation>, everySeconds: Int): List<String> = buildList {
        val states = samples.mapNotNull { it.registration }.groupingBy { it }.eachCount()
        if (states.isNotEmpty()) {
            add("Packet-data registration the phone reported: " + states.entries.joinToString(", ") { "${it.key} ×${it.value}" })
        }
        val causes = samples.mapNotNull { it.rejectCause }.filter { it > 0 }.groupingBy { it }.eachCount()
        if (causes.isNotEmpty()) {
            add(
                "Reasons the network gave for refusing: " +
                    causes.entries.joinToString(", ") { "${RejectCauses.describe(it.key)} ×${it.value}" },
            )
        }
        val cells = samples.mapNotNull { it.nrCells }
        if (cells.isNotEmpty()) {
            val most = cells.max()
            add(
                if (most == 0) {
                    "5G cells the modem listed: none, at any of ${cells.size} readings"
                } else {
                    "5G cells the modem listed: up to $most (registered on ${samples.count { it.nrRegistered == true }} of ${cells.size} readings)"
                },
            )
        }
        if (samples.isNotEmpty()) add(timeline(samples, everySeconds))
    }

    private fun timeline(samples: List<SaObservation>, everySeconds: Int): String {
        val step = (TIMELINE_EVERY_SECONDS / everySeconds.coerceAtLeast(1)).coerceAtLeast(1)
        val picked = samples.withIndex().filter { (index, _) -> index == 0 || (index + 1) % step == 0 }.take(TIMELINE_ENTRIES)
        return "Readings: " + picked.joinToString("; ") { (index, sample) -> "${(index + 1) * everySeconds} s ${sample.describe()}" }
    }

    /**
     * What the readings say about why the phone did not register, or null when they say nothing more than "no
     * service" (the caller then falls back to the radio log). [carrierNote] is the operator-specific part, if there is one.
     */
    fun reading(samples: List<SaObservation>, carrierNote: String?): List<String>? {
        val causes = samples.mapNotNull { it.rejectCause }.filter { it > 0 }.distinct()
        val cells = samples.mapNotNull { it.nrCells }
        return when {
            causes.isNotEmpty() -> buildList {
                add("The network answered the phone's registration with a refusal: ${causes.joinToString("; ") { RejectCauses.describe(it) }}.")
                add("That is the network's decision about this SIM on this phone, so no setting on the phone can overrule it.")
                carrierNote?.let { add(it) }
            }
            cells.isNotEmpty() && cells.max() == 0 -> listOf(
                "The modem listed no 5G cells at any reading while only 5G was allowed. Either there is no standalone 5G coverage " +
                    "where you are, or the modem is not scanning for it. Try outdoors, near a site the operator lists for 5G, " +
                    "and run the test again.",
            )
            cells.isNotEmpty() -> listOf(
                "The modem listed 5G cells (up to ${cells.max()}) but never registered on one, and Android reported no refusal. " +
                    "The cells may only anchor 4G (non-standalone), or the refusal was not passed on. The radio log lines below may say more.",
            )
            else -> null
        }
    }
}

/** The last standalone test, kept so that Copy diagnostics can carry it (the screen shows the result only once). */
data class SaTrialLogEntry(
    val atMs: Long,
    /** The name of the [SaTrialVerdict], or "NOT_RUN" for a test that could not start. */
    val verdict: String,
    /** Whether the old network-type setting is confirmed back; null when the test did not touch it. */
    val restored: Boolean?,
    val lines: List<String>,
) {
    fun reportLines(nowMs: Long, zone: TimeZone = TimeZone.getDefault()): List<String> = buildList {
        val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = zone }.format(Date(atMs))
        add("Run at $clock (the phone's clock), ${ago(nowMs - atMs)}")
        add("Result: ${verdictWords(verdict)}")
        add(
            "Your network-type setting after it: " + when (restored) {
                true -> "confirmed back"
                false -> "NOT confirmed back, check Settings, SIM cards & mobile networks, Preferred network type"
                null -> "not touched"
            },
        )
        addAll(lines)
    }

    private fun ago(millis: Long): String {
        val seconds = (millis / MS_PER_SECOND).coerceAtLeast(0)
        return when {
            seconds < SECONDS_PER_MINUTE -> "just now"
            seconds < SECONDS_PER_HOUR -> "${seconds / SECONDS_PER_MINUTE} min ago"
            seconds < SECONDS_PER_DAY -> "${seconds / SECONDS_PER_HOUR} h ago"
            else -> "${seconds / SECONDS_PER_DAY} days ago"
        }
    }

    private fun verdictWords(name: String) = when (name) {
        SaTrialVerdict.SA_WORKED.name -> "standalone 5G worked"
        SaTrialVerdict.NO_SA.name -> "no standalone 5G"
        SaTrialVerdict.NO_READING.name -> "no reading, the test shows nothing either way"
        SaTrialVerdict.NOT_RUN.name -> "not run"
        else -> name
    }

    private companion object {
        const val MS_PER_SECOND = 1_000L
        const val SECONDS_PER_MINUTE = 60L
        const val SECONDS_PER_HOUR = 3_600L
        const val SECONDS_PER_DAY = 86_400L
    }
}

/** Where the last test is kept. */
interface SaTrialLog {
    fun last(): SaTrialLogEntry?
    fun record(entry: SaTrialLogEntry)
}

/** Its own preferences file: [PreferencesSaTrialStore] wipes its file when a test is finished, and this must outlive that. */
class PreferencesSaTrialLog(context: Context) : SaTrialLog {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun last(): SaTrialLogEntry? {
        val at = prefs.getLong(AT, 0L)
        if (at == 0L) return null
        val restored = if (prefs.contains(RESTORED)) prefs.getBoolean(RESTORED, false) else null
        return SaTrialLogEntry(
            atMs = at,
            verdict = prefs.getString(VERDICT, "").orEmpty(),
            restored = restored,
            lines = prefs.getString(LINES, "").orEmpty().lines().filter { it.isNotEmpty() },
        )
    }

    override fun record(entry: SaTrialLogEntry) {
        prefs.edit().apply {
            putLong(AT, entry.atMs)
            putString(VERDICT, entry.verdict)
            if (entry.restored == null) remove(RESTORED) else putBoolean(RESTORED, entry.restored)
            putString(LINES, entry.lines.joinToString("\n").take(MAX_CHARS))
        }.commit()
    }

    private companion object {
        const val PREFS = "pixel_ims_5g_sa_trial_log"
        const val AT = "at_ms"
        const val VERDICT = "verdict"
        const val RESTORED = "restored"
        const val LINES = "lines"
        const val MAX_CHARS = 8_000
    }
}
