package dev.bluehouse.enablevolte

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One attempt to change a carrier setting and how it ended. */
data class TraceEntry(
    val timeMs: Long,
    val subscriptionId: Int,
    /** "direct" (the carrier-config service called as the shell user), "broker" (through an instrumentation) or "read-back". */
    val route: String,
    /** A short result such as "returned without error", "FAILED" or "timed out". */
    val outcome: String,
    val detail: String = "",
) {
    fun display(): String {
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(timeMs))
        return "$time sub=$subscriptionId $route: $outcome" + if (detail.isBlank()) "" else " ($detail)"
    }

    /** One line for storage; the separators cannot occur in the fields because [clean] removes them. */
    fun serialize(): String = listOf(timeMs.toString(), subscriptionId.toString(), clean(route), clean(outcome), clean(detail))
        .joinToString(SEPARATOR)

    companion object {
        private const val SEPARATOR = "\u001f"
        private const val FIELDS = 5

        private fun clean(text: String) = text.replace(SEPARATOR, " ").replace('\n', ' ')

        fun parse(line: String): TraceEntry? {
            val parts = line.split(SEPARATOR)
            if (parts.size != FIELDS) return null
            return TraceEntry(
                timeMs = parts[0].toLongOrNull() ?: return null,
                subscriptionId = parts[1].toIntOrNull() ?: return null,
                route = parts[2],
                outcome = parts[3],
                detail = parts[4],
            )
        }
    }
}

/**
 * The last few attempts to change carrier settings, kept on disk. HyperOS and MIUI end the app's
 * process often, and what a diagnosis needs is what happened a minute ago, not since the last restart.
 */
object OverrideTrace {
    private const val PREFS = "pixel_ims_override_trace"
    private const val KEY = "entries"
    private const val RECORD_SEPARATOR = "\u001e"
    const val MAX_ENTRIES = 30

    /** [existing] with [entry] added, keeping the newest [max] entries. */
    fun appended(existing: List<TraceEntry>, entry: TraceEntry, max: Int = MAX_ENTRIES): List<TraceEntry> =
        (existing + entry).takeLast(max)

    @Synchronized
    fun record(context: Context, subscriptionId: Int, route: String, outcome: String, detail: String = "") {
        val updated = appended(load(context), TraceEntry(System.currentTimeMillis(), subscriptionId, route, outcome, detail))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, updated.joinToString(RECORD_SEPARATOR) { it.serialize() })
            .apply()
    }

    @Synchronized
    fun load(context: Context): List<TraceEntry> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?.split(RECORD_SEPARATOR)
            ?.mapNotNull { TraceEntry.parse(it) }
            .orEmpty()

    /** The entries for one SIM from the last [windowMs], oldest first. */
    fun recent(
        context: Context,
        subscriptionId: Int,
        windowMs: Long = RECENT_WINDOW_MS,
        now: Long = System.currentTimeMillis(),
    ): List<TraceEntry> = load(context).filter { it.subscriptionId == subscriptionId && now - it.timeMs <= windowMs }

    private const val RECENT_WINDOW_MS = 120_000L
}
