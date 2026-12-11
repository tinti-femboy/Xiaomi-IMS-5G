package dev.bluehouse.enablevolte

/**
 * Magisk keeps one row per app in its own small database (the "policies" table): which user id may use `su`, and what
 * the answer was. The prompt Magisk shows is what writes that row. When the prompt cannot appear (HyperOS keeps a
 * background app from opening a window unless "Display pop-up windows while running in the background" is allowed, and
 * a Magisk app that is newer than its daemon may not answer at all), no row is ever written, `su` waits until it gives
 * up, and the app never shows in Magisk's Superuser list.
 *
 * This writes the same row, through a root shell that already exists (Shizuku's, when its server runs as root). It is
 * what tapping Allow in the prompt would have done, nothing more: the row is visible in Magisk's Superuser list and can
 * be removed there at any time. Magisk only. KernelSU and APatch keep their grants elsewhere.
 */
object MagiskGrant {
    /** The value Magisk stores for "allow"; 1 is "deny" and 0 is "ask". */
    const val ALLOW = 2
    const val DENY = 1
    const val ASK = 0

    private const val OUTPUT_LIMIT = 6_000
    private const val WAIT_MS = 15_000L
    private const val FIRST_APP_UID = 10_000

    /** Printed by [FIND_MAGISK] when it finds nothing, so the caller can tell that apart from a failing command. */
    const val NO_MAGISK = "no magisk binary found"

    /**
     * Sets `M` to a magisk binary this shell can run. The binary moved over the years (`/sbin`, then `/debug_ramdisk`,
     * and `su` is the same program under another name), so the usual places are tried in turn.
     */
    private val FIND_MAGISK = """
        M=""
        for c in magisk /debug_ramdisk/magisk /product/bin/magisk /system/bin/magisk /sbin/magisk /data/adb/magisk/magisk /system/xbin/magisk; do
          if [ "${'$'}c" = magisk ]; then p="${'$'}(command -v magisk 2>/dev/null)"; else p="${'$'}c"; fi
          if [ -n "${'$'}p" ] && [ -x "${'$'}p" ]; then M="${'$'}p"; break; fi
        done
        [ -n "${'$'}M" ] || { echo "$NO_MAGISK"; exit 3; }
    """.trimIndent()

    private fun requireAppUid(uid: Int): Int {
        require(uid >= FIRST_APP_UID) { "$uid is not an app's user id" }
        return uid
    }

    /** What Magisk says, read only: its version, the row for [uid] and the settings that decide who may use `su`. */
    fun statusScript(uid: Int): String {
        val app = requireAppUid(uid)
        return """
            $FIND_MAGISK
            echo "binary: ${'$'}M"
            echo "program version: ${'$'}("${'$'}M" -c 2>&1)"
            echo "running daemon: ${'$'}("${'$'}M" -v 2>&1) (${'$'}("${'$'}M" -V 2>&1))"
            echo "row for uid $app:"
            "${'$'}M" --sqlite "SELECT uid,policy,until,logging,notification FROM policies WHERE uid=$app" 2>&1
            echo "rows in all: ${'$'}("${'$'}M" --sqlite "SELECT COUNT(*) FROM policies" 2>&1)"
            echo "settings:"
            "${'$'}M" --sqlite "SELECT key,value FROM settings WHERE key IN ('root_access','multiuser_mode','mnt_ns','zygisk','denylist')" 2>&1
        """.trimIndent()
    }

    /** Writes the allow row for [uid] and reads it back. */
    fun grantScript(uid: Int): String {
        val app = requireAppUid(uid)
        return """
            $FIND_MAGISK
            "${'$'}M" --sqlite "REPLACE INTO policies (uid,policy,until,logging,notification) VALUES($app,$ALLOW,0,1,1)" 2>&1
            echo "row now:"
            "${'$'}M" --sqlite "SELECT uid,policy,until FROM policies WHERE uid=$app" 2>&1
            echo "access setting:"
            "${'$'}M" --sqlite "SELECT key,value FROM settings WHERE key='root_access'" 2>&1
        """.trimIndent()
    }

    /** What the row for an app says. [until] is 0 for "no end". */
    data class Policy(val uid: Int, val policy: Int, val until: Long) {
        val allowed: Boolean get() = policy == ALLOW && (until == 0L)
        val denied: Boolean get() = policy == DENY

        fun describe(): String = when {
            allowed -> "allowed with no end date"
            policy == ALLOW -> "allowed until $until (seconds since 1970)"
            denied -> "denied"
            policy == ASK -> "ask each time"
            else -> "policy $policy"
        }
    }

    /**
     * Reads the row for [uid] out of what `magisk --sqlite` printed: one line per row, `column=value` pairs joined by
     * `|`. Null when there is no such row.
     */
    fun parsePolicy(output: String, uid: Int): Policy? {
        for (line in output.lines()) {
            val fields = line.trim().split('|').mapNotNull { pair ->
                val at = pair.indexOf('=')
                if (at <= 0) null else pair.substring(0, at).trim() to pair.substring(at + 1).trim()
            }.toMap()
            if (fields["uid"]?.toIntOrNull() != uid) continue
            val policy = fields["policy"]?.toIntOrNull() ?: continue
            return Policy(uid, policy, fields["until"]?.toLongOrNull() ?: 0L)
        }
        return null
    }

    private val ROOT_ACCESS = Regex("key=root_access\\|value=(-?\\d+)")

    /**
     * Magisk's "Superuser access" setting out of what `magisk --sqlite` printed: 0 disabled, 1 apps only, 2 ADB only,
     * 3 apps and ADB. Null when the row is not there, which Magisk treats as its default (apps and ADB).
     */
    fun parseRootAccess(output: String): Int? =
        output.lineSequence().mapNotNull { ROOT_ACCESS.find(it)?.groupValues?.get(1)?.toIntOrNull() }.firstOrNull()

    /** Whether apps may use `su` at all under that setting. An unknown setting is not held against the phone. */
    fun appsMayUseRoot(access: Int?): Boolean = access == null || access == 1 || access == 3

    fun accessName(access: Int): String = when (access) {
        0 -> "disabled"
        1 -> "apps only"
        2 -> "ADB only"
        3 -> "apps and ADB"
        else -> "setting $access"
    }

    /** How a grant ended. [lines] are for the person; [granted] is true only when the row was read back as allowed. */
    data class Outcome(val granted: Boolean, val lines: List<String>)

    fun grant(runner: CommandRunner, uid: Int): Outcome {
        val result = runner.run(ShizukuShell.script(grantScript(uid)), WAIT_MS, OUTPUT_LIMIT)
        result.startError?.let { return Outcome(false, listOf("The command could not start: $it")) }
        if (NO_MAGISK in result.output) {
            return Outcome(
                false,
                listOf("No Magisk program was found that the Shizuku shell can run, so nothing was written. This only works with Magisk."),
            )
        }
        if (result.timedOut) return Outcome(false, listOf("Magisk did not answer within ${WAIT_MS / 1000} s, so nothing is known about the row."))
        val policy = parsePolicy(result.output, uid)
        val access = parseRootAccess(result.output)
        return when {
            policy?.allowed == true && !appsMayUseRoot(access) -> Outcome(
                false,
                listOf(
                    "Magisk now lists this app as ${policy.describe()}, but its Superuser access setting is " +
                        "\"${accessName(requireNotNull(access))}\", so apps still cannot get root. In the Magisk app open " +
                        "Settings, Superuser access, and choose Apps only or Apps and ADB.",
                ),
            )
            policy?.allowed == true -> Outcome(true, listOf("Magisk now lists this app as ${policy.describe()}."))
            policy != null -> Outcome(false, listOf("Magisk's row for this app reads: ${policy.describe()}. It was not changed to allow."))
            else -> Outcome(
                false,
                listOf("Magisk printed no row for this app after the write, so the grant is not confirmed.") +
                    result.output.lines().filter { it.isNotBlank() }.take(MAX_ECHO).map { it.take(MAX_LINE) },
            )
        }
    }

    /** The lines for the report: what Magisk knows about [uid], or why that could not be read. */
    fun status(runner: CommandRunner, uid: Int): List<String> {
        if (uid < FIRST_APP_UID) return listOf("Not read: this app's user id ($uid) is not an app user id.")
        val result = runner.run(ShizukuShell.script(statusScript(uid)), WAIT_MS, OUTPUT_LIMIT)
        result.startError?.let { return listOf("Not read: the command could not start ($it).") }
        if (NO_MAGISK in result.output) {
            return listOf("Not read: no Magisk program was found that this shell can run (this phone may use KernelSU or APatch).")
        }
        val policy = parsePolicy(result.output, uid)
        return buildList {
            if (result.timedOut) add("(stopped after ${WAIT_MS / 1000} s; what it had printed by then is used)")
            addAll(result.output.lines().filter { it.isNotBlank() }.take(MAX_ECHO).map { it.take(MAX_LINE) })
            parseRootAccess(result.output)?.takeIf { !appsMayUseRoot(it) }?.let {
                add("Reading: Magisk's Superuser access setting is \"${accessName(it)}\", so apps cannot get root whatever their row says.")
            }
            add(
                when {
                    policy == null ->
                        "Reading: Magisk has no row for this app (uid $uid), so it has never recorded an answer for it. " +
                            "Its prompt did not appear or was not answered, which is why the app is not in the Superuser list."
                    policy.allowed -> "Reading: Magisk allows this app (${policy.describe()}); su should answer at once."
                    else -> "Reading: Magisk's row for this app says ${policy.describe()}."
                },
            )
        }
    }

    private const val MAX_ECHO = 24
    private const val MAX_LINE = 200
}
