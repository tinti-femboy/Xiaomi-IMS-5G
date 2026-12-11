package dev.bluehouse.enablevolte

import android.content.Context

/** What the phone said about its registration at one moment of the standalone test. */
data class SaObservation(
    /** True or false when Android says so, null when it did not answer. */
    val inService: Boolean?,
    /** The data technology Android reports, such as "NR" or "LTE"; null when it did not answer. */
    val dataRat: String?,
    /** How the packet-data registration stands in words ("searching", "denied", …); null when it was not read. */
    val registration: String? = null,
    /** The 3GPP reason of the network's last refusal; null or 0 when there is none or it was not read. */
    val rejectCause: Int? = null,
    /** How many 5G cells the modem lists right now; null when the list could not be read. */
    val nrCells: Int? = null,
    /** Whether the phone is registered on one of those 5G cells; null when the list could not be read. */
    val nrRegistered: Boolean? = null,
) {
    fun onNr(): Boolean = inService == true && dataRat == "NR"

    /** False when Android gave nothing at all, which says nothing about the radio either way. */
    fun answered(): Boolean = inService != null || dataRat != null || registration != null

    fun describe(): String {
        val base = when {
            inService == null && dataRat == null && registration == null -> "no answer"
            inService == false -> "no service"
            inService == null && dataRat == null -> "no service state"
            else -> "in service on ${dataRat ?: "an unknown technology"}"
        }
        val extras = buildList {
            registration?.let { add(it) }
            rejectCause?.takeIf { it > 0 }?.let { add("refused: ${RejectCauses.describe(it)}") }
            nrCells?.let { add(if (it == 0) "no 5G cells listed" else "$it 5G cell${if (it == 1) "" else "s"} listed") }
        }
        return if (extras.isEmpty()) base else "$base (${extras.joinToString(", ")})"
    }
}

/** The setting an unfinished test has to put back. */
data class SaTrialPending(val subId: Int, val slot: Int, val original: Long, val startedAtMs: Long)

/** Where an unfinished test is remembered, so the next start of the app can finish it. */
interface SaTrialStore {
    fun read(): SaTrialPending?
    fun save(pending: SaTrialPending)
    fun clear()
}

class PreferencesSaTrialStore(context: Context) : SaTrialStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun read(): SaTrialPending? {
        if (!prefs.getBoolean(PENDING, false)) return null
        val original = prefs.getLong(ORIGINAL, 0L)
        if (original == 0L) return null
        return SaTrialPending(prefs.getInt(SUB, -1), prefs.getInt(SLOT, -1), original, prefs.getLong(STARTED, 0L))
    }

    override fun save(pending: SaTrialPending) {
        prefs.edit()
            .putBoolean(PENDING, true)
            .putInt(SUB, pending.subId)
            .putInt(SLOT, pending.slot)
            .putLong(ORIGINAL, pending.original)
            .putLong(STARTED, pending.startedAtMs)
            .commit()
    }

    override fun clear() {
        prefs.edit().clear().commit()
    }

    private companion object {
        const val PREFS = "pixel_ims_5g_sa_trial"
        const val PENDING = "pending"
        const val SUB = "sub"
        const val SLOT = "slot"
        const val ORIGINAL = "original_user_mask"
        const val STARTED = "started_at_ms"
    }
}

/** How a standalone test ended. [lines] are shown to the person; [restored] says whether their setting is back. */
data class SaTrialResult(
    val verdict: SaTrialVerdict,
    val restored: Boolean,
    val lines: List<String>,
)

enum class SaTrialVerdict {
    /** The phone registered on 5G with nothing else allowed, which can only be standalone. */
    SA_WORKED,

    /** Registration on 5G alone never came within the time allowed. */
    NO_SA,

    /** The phone gave no answer at any reading, so the test shows nothing either way (for example no Phone permission). */
    NO_READING,

    /** The test could not start, or could not change the setting; nothing was changed or it was put back at once. */
    NOT_RUN,
}

/**
 * Sets the phone to "5G only" for a short time to find out whether it can register on 5G standalone at all, and puts
 * the old setting back. Nothing else is touched.
 *
 * It works through `cmd phone`, run as the Shizuku user, because that does not depend on the forwarded calls that come
 * back empty on some ROMs. Three things keep the phone from being left without service:
 *  - before anything is changed, a timer is started in a shell of its own that restores the old setting even when the
 *    app is closed or killed (HyperOS does that often),
 *  - the old setting is also written down here, and the next start of the app finishes an unfinished test,
 *  - the old setting is read back after it is restored; only a verified restore clears the note.
 */
class SaTrial(
    private val runner: CommandRunner,
    private val store: SaTrialStore,
    private val observe: () -> SaObservation,
    private val radioLog: () -> List<String> = { emptyList() },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val now: () -> Long = System::currentTimeMillis,
    private val progress: (String) -> Unit = {},
    /** Said after a refusal by the network, for an operator this app has guidance for; null for any other. */
    private val carrierNote: String? = null,
) {
    /** One read of the user mask through the shell: the mask (null when it is not a list of known types) and what was printed. */
    private fun readMask(slot: Int): Pair<Long?, String> {
        val result = runShell(SaTrialScripts.read(slot))
        val line = result.output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val mask = if (result.exitCode == 0) NetworkTypeMasks.parse(line) else null
        return mask to line.ifEmpty { result.startError ?: "it printed nothing (exit ${result.exitCode})" }
    }

    private fun runShell(script: String): CommandResult = runner.run(ShizukuShell.script(script), SHELL_WAIT_MS, OUTPUT_LIMIT)

    private fun writeMask(slot: Int, mask: Long): Boolean {
        val result = runShell(SaTrialScripts.write(slot, mask))
        // The platform prints "completed" or "failed"; a ROM that prints nothing is still judged by the read-back that follows.
        return result.exitCode == 0 && "failed" !in result.output
    }

    /** A pause that an interrupted thread cannot cut short: a restore must still be tried after one. */
    private fun pause(millis: Long) {
        try {
            sleep(millis)
        } catch (_: InterruptedException) {
            // Deliberately ignored: the setting still has to be put back.
        }
    }

    /** Writes [mask] and reads it back, up to [attempts] times. */
    private fun setAndVerify(slot: Int, mask: Long, attempts: Int): Boolean {
        repeat(attempts) { attempt ->
            if (attempt > 0) pause(RETRY_PAUSE_MS)
            if (writeMask(slot, mask) && readMask(slot).first == mask) return true
        }
        return false
    }

    /**
     * Puts [pending]'s setting back, verifies it and only then forgets the note (and stops the timer).
     * Returns the lines to show.
     */
    fun restore(pending: SaTrialPending): List<String> {
        if (setAndVerify(pending.slot, pending.original, RESTORE_ATTEMPTS)) {
            runShell(SaTrialScripts.cancelTimer())
            store.clear()
            return listOf("Your network-type setting is back: ${NetworkTypeMasks.names(pending.original)} (read back to confirm).")
        }
        return listOf(
            "The old network-type setting could NOT be confirmed: ${NetworkTypeMasks.names(pending.original)}.",
            "Set it yourself: Settings, SIM cards & mobile networks, your SIM, Preferred network type, then choose " +
                "the 5G/4G/3G/2G (automatic) entry. Or tap Restore here again.",
        )
    }

    fun run(subId: Int, slot: Int, durationSeconds: Int = DURATION_SECONDS): SaTrialResult {
        store.read()?.let { unfinished ->
            val lines = listOf("An earlier test never finished, so it was finished first.") + restore(unfinished)
            return SaTrialResult(SaTrialVerdict.NOT_RUN, restored = store.read() == null, lines = lines)
        }
        val (original, said) = readMask(slot)
        if (original == null) {
            return notRun("The current network-type setting could not be read ($said), so nothing was changed.")
        }
        if (!NetworkTypeMasks.allowsNr(original)) {
            return notRun("5G is not allowed in the current network-type setting (${NetworkTypeMasks.names(original)}). Run Fix 5G first.")
        }
        if (NetworkTypeMasks.isNrOnly(original)) {
            return notRun("The phone is already set to 5G only, so there is nothing to test. Change it back in Settings first.")
        }

        // The safety net first: nothing is changed until a timer that restores the setting is running.
        val timer = runShell(SaTrialScripts.startTimer(slot, original, durationSeconds + WATCHDOG_EXTRA_SECONDS))
        if (timer.startError != null || timer.exitCode != 0 || SaTrialScripts.TIMER_STARTED !in timer.output) {
            val why = timer.startError ?: timer.output.take(NOTE_CHARS).ifBlank { "exit ${timer.exitCode}" }
            return notRun("The safety timer could not be started ($why), so nothing was changed.")
        }
        store.save(SaTrialPending(subId, slot, original, now()))

        val lines = mutableListOf<String>()
        var verdict = SaTrialVerdict.NOT_RUN
        var watched = Watch(false, emptyList(), 0)
        var log = emptyList<String>()
        try {
            progress("Switching to 5G only…")
            if (setAndVerify(slot, NetworkTypeMasks.NR, SWITCH_ATTEMPTS)) {
                watched = watch(durationSeconds)
                verdict = when {
                    watched.worked -> SaTrialVerdict.SA_WORKED
                    watched.samples.none { it.answered() } -> SaTrialVerdict.NO_READING
                    else -> SaTrialVerdict.NO_SA
                }
                // Read before the setting goes back, so the log is about the test and not about the return to 4G.
                log = runCatching(radioLog).getOrDefault(emptyList())
            } else {
                lines += "The phone did not accept 5G only, so the test did not start."
            }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            lines += "The test was interrupted."
        } catch (error: Exception) {
            lines += "The test stopped: ${error.message ?: error.javaClass.simpleName}."
        }
        progress("Putting your setting back…")
        val restoreLines = restore(SaTrialPending(subId, slot, original, 0L))
        lines += describe(verdict, watched, durationSeconds, log)
        lines += restoreLines
        return SaTrialResult(verdict, restored = store.read() == null, lines = lines)
    }

    private class Watch(val worked: Boolean, val samples: List<SaObservation>, val elapsedSeconds: Int)

    private fun watch(durationSeconds: Int): Watch {
        val samples = mutableListOf<SaObservation>()
        var consecutive = 0
        var seconds = 0
        while (seconds < durationSeconds) {
            sleep(SAMPLE_EVERY_MS)
            seconds += (SAMPLE_EVERY_MS / MS_PER_SECOND).toInt()
            val sample = runCatching(observe).getOrDefault(SaObservation(null, null))
            samples += sample
            consecutive = if (sample.onNr()) consecutive + 1 else 0
            progress("5G only: ${durationSeconds - seconds} s left, the phone says: ${sample.describe()}")
            if (consecutive >= STABLE_SAMPLES) return Watch(true, samples, seconds)
        }
        return Watch(false, samples, seconds)
    }

    private fun describe(verdict: SaTrialVerdict, watched: Watch, limit: Int, log: List<String>): List<String> = when (verdict) {
        SaTrialVerdict.SA_WORKED -> listOf(
            "Standalone 5G WORKED: with only 5G allowed, the phone registered on 5G within ${watched.elapsedSeconds} s.",
            "So this phone, its modem and the network can do SA. If it stays on 4G with 5G and 4G both allowed, " +
                "the modem or the network prefers 4G plus 5G NSA; the next report shows which.",
        )
        SaTrialVerdict.NO_SA -> buildList {
            val last = watched.samples.lastOrNull()?.describe() ?: "none"
            add("No standalone 5G: with only 5G allowed the phone did not register within $limit s (last reading: $last).")
            addAll(SaTrialSummary.lines(watched.samples, (SAMPLE_EVERY_MS / MS_PER_SECOND).toInt()))
            val reasons = registrationLines(log)
            val reading = SaTrialSummary.reading(watched.samples, carrierNote)
            when {
                reading != null -> addAll(reading)
                reasons.isEmpty() -> add(
                    "The radio log shows no 5G registration attempt or rejection. The modem probably never tried: " +
                        "standalone 5G looks switched off in its carrier profile for this SIM.",
                )
            }
            if (reasons.isNotEmpty()) {
                add("What the radio log says about 5G registration (newest last):")
                reasons.forEach { add("  $it") }
            }
        }
        SaTrialVerdict.NO_READING -> buildList {
            add(
                "The test shows nothing either way: the phone gave no answer about what it was registered on at any of " +
                    "the ${watched.samples.size} readings, so it cannot be told whether standalone 5G was reached.",
            )
            add("Allow this app's Phone permission (Settings, Apps, this app, Permissions) and run the test again.")
            val reasons = registrationLines(log)
            if (reasons.isNotEmpty()) {
                add("The radio log did say this about 5G registration (newest last):")
                reasons.forEach { add("  $it") }
            }
        }
        SaTrialVerdict.NOT_RUN -> emptyList()
    }

    private fun registrationLines(log: List<String>): List<String> =
        log.filter { SaTrialScripts.REJECT_LINE.containsMatchIn(it) }.takeLast(REASON_LINES)

    private fun notRun(reason: String) = SaTrialResult(SaTrialVerdict.NOT_RUN, restored = true, lines = listOf(reason))

    companion object {
        const val DURATION_SECONDS = 60
        const val WATCHDOG_EXTRA_SECONDS = 90
        private const val SAMPLE_EVERY_MS = 2_000L
        private const val MS_PER_SECOND = 1_000L
        private const val STABLE_SAMPLES = 2
        private const val SWITCH_ATTEMPTS = 2
        private const val RESTORE_ATTEMPTS = 4
        private const val RETRY_PAUSE_MS = 1_000L
        private const val SHELL_WAIT_MS = 10_000L
        private const val OUTPUT_LIMIT = 4_000
        private const val NOTE_CHARS = 120
        private const val REASON_LINES = 12
    }
}

/** The shell text the test runs. Kept apart so that every command can be checked without a phone. */
object SaTrialScripts {
    /** A file that exists only while an unfinished test's timer should still restore the setting. */
    const val TOKEN = "/data/local/tmp/pixel_ims_5g_sa_trial.token"

    /** What the timer script prints once the timer is running. */
    const val TIMER_STARTED = "timer started"

    /** Radio-log lines that say something about registering on 5G. */
    val REJECT_LINE = Regex(
        "(?i)5GMM|5GS|reject|cause|REGISTRATION_STATE|NR5G|\\bSA\\b|standalone|NGC|no service|limited service",
    )

    fun read(slot: Int): String = "cmd phone get-allowed-network-types-for-users -s ${slot.coerceIn(0, MAX_SLOT)}"

    fun write(slot: Int, mask: Long): String =
        "cmd phone set-allowed-network-types-for-users -s ${slot.coerceIn(0, MAX_SLOT)} ${NetworkTypeMasks.binary(mask)}"

    /**
     * Writes the token and starts a timer in a shell of its own: after [seconds], if the token is still there, it writes
     * [mask] and removes the token. The timer keeps no output open, so it outlives this app and the shell that started it.
     */
    fun startTimer(slot: Int, mask: Long, seconds: Int): String = """
        echo 1 > $TOKEN || { echo "cannot write the token"; exit 1; }
        ( sleep ${seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)}
          if [ -e $TOKEN ]; then ${write(slot, mask)}; rm -f $TOKEN; fi ) >/dev/null 2>&1 </dev/null &
        echo "$TIMER_STARTED"
    """.trimIndent()

    /** Stops the timer from doing anything, once the setting has been verified. */
    fun cancelTimer(): String = "rm -f $TOKEN"

    private const val MAX_SLOT = 9
    private const val MIN_SECONDS = 20
    private const val MAX_SECONDS = 600
}
