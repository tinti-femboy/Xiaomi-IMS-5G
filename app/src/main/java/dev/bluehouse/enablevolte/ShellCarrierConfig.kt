package dev.bluehouse.enablevolte

import android.os.Bundle

/**
 * Reads and writes carrier-config settings with the phone's own shell command (`cmd phone cc ...`),
 * run as the Shizuku user. It is a second way to the same settings for phones where the Binder
 * calls this app normally uses come back empty. What the command prints is not a documented format,
 * so everything here reads it loosely and keeps the raw text for the report.
 */
object ShellCarrierConfig {
    private const val READ_MARK = "@@read "
    private const val WRITE_MARK = "@@write "
    private const val EXIT_MARK = "@@exit "
    private const val WAIT_MS = 15_000L
    private const val OUTPUT_LIMIT = 200_000
    private const val MAX_SLOT = 9
    private val SAFE_KEY = Regex("^[A-Za-z0-9_.]{1,120}$")

    /** What the shell printed for one setting. */
    data class Answer(val key: String, val raw: String) {
        val boolean: Boolean? get() = parseBoolean(raw, key)
        val ints: IntArray? get() = parseIntArray(raw, key)

        /** The shell gave something this app understands as a boolean or a list of numbers. */
        val understood: Boolean get() = boolean != null || ints != null
    }

    /** How a change went: the settings the shell accepted, those it refused, and everything it printed. */
    data class WriteResult(val accepted: List<String>, val refused: List<String>, val raw: String) {
        val ok: Boolean get() = accepted.isNotEmpty() && refused.isEmpty()
    }

    // --- Reading ------------------------------------------------------------------------------------------------

    /** One script that prints each setting's answer under a marker line. Null when the slot or a key is not plain. */
    fun readScript(slot: Int, keys: List<String>): String? {
        if (slot !in 0..MAX_SLOT || keys.isEmpty() || keys.any { !SAFE_KEY.matches(it) }) return null
        return keys.joinToString("; ") { key -> "echo '$READ_MARK$key'; cmd phone cc get-value -s $slot $key" }
    }

    /** Splits what [readScript] printed into one text per key, in the order they were asked. */
    fun split(output: String): Map<String, String> {
        val answers = LinkedHashMap<String, StringBuilder>()
        var current: StringBuilder? = null
        for (line in output.lines()) {
            if (line.startsWith(READ_MARK)) {
                current = StringBuilder().also { answers[line.removePrefix(READ_MARK).trim()] = it }
            } else {
                current?.appendLine(line)
            }
        }
        return answers.mapValues { it.value.toString().trim() }
    }

    /**
     * Asks the phone's shell for [keys] on [slot]. Null when the command could not run at all; otherwise one
     * [Answer] per key, which may not be understood (see [Answer.understood]).
     */
    fun read(runner: CommandRunner, slot: Int, keys: List<String>): List<Answer>? {
        val script = readScript(slot, keys) ?: return null
        val result = runner.run(ShizukuShell.script(script), WAIT_MS, OUTPUT_LIMIT)
        if (result.startError != null || result.timedOut) return null
        val split = split(result.output)
        return keys.map { key -> Answer(key, split[key].orEmpty()) }
    }

    /** The part of one printed answer that holds the value: after `key =` when it is there, the whole first line otherwise. */
    fun valueText(raw: String, key: String): String {
        val first = raw.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        val named = Regex("^" + Regex.escape(key) + "\\s*[=:]\\s*(.*)$").find(first)
        if (named != null) return named.groupValues[1].trim()
        val equals = first.indexOf('=')
        return if (equals >= 0) first.substring(equals + 1).trim() else first
    }

    fun parseBoolean(raw: String, key: String): Boolean? = when (valueText(raw, key).trim('"', '\'').lowercase()) {
        "true" -> true
        "false" -> false
        else -> null
    }

    /** A list such as `[1, 2]`, `1 2` or `{1,2}`; an explicit empty list `[]` is an empty array. Null for anything else. */
    fun parseIntArray(raw: String, key: String): IntArray? {
        val text = valueText(raw, key)
        if (text.isEmpty()) return null
        val inner = text.trim().trim('[', ']', '{', '}', '(', ')')
        val parts = inner.split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return if (text.any { it == '[' || it == '{' }) IntArray(0) else null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        return numbers.toIntArray()
    }

    // --- Writing ------------------------------------------------------------------------------------------------

    private fun quote(text: String): String? =
        if (text.any { it == '\n' || it == '\r' || it == '\u0000' }) null else "'" + text.replace("'", "'\\''") + "'"

    /** The shell command that sets one setting, or null for a value this cannot send (an empty list, a nested bundle). */
    fun setCommand(slot: Int, key: String, value: Any?, persistent: Boolean = true): String? {
        if (slot !in 0..MAX_SLOT || !SAFE_KEY.matches(key)) return null
        val arguments: List<String> = when (value) {
            is Boolean -> listOf(value.toString())
            is Int -> listOf(value.toString())
            is Long -> listOf(value.toString())
            is Double -> listOf(value.toString())
            is String -> listOf(quote(value) ?: return null)
            is IntArray -> value.map { it.toString() }
            is LongArray -> value.map { it.toString() }
            is BooleanArray -> value.map { it.toString() }
            is Array<*> -> value.map { item -> (item as? String)?.let { quote(it) } ?: return null }
            else -> return null
        }
        if (arguments.isEmpty()) return null
        return "cmd phone cc set-value ${if (persistent) "-p " else ""}-s $slot $key ${arguments.joinToString(" ")}"
    }

    /** The shell command that removes every override on [slot]. */
    fun clearCommand(slot: Int): String? = if (slot in 0..MAX_SLOT) "cmd phone cc clear-values -s $slot" else null

    /** The settings in [bundle] that an override carries, without this app's own markers, in a fixed order. */
    fun settingsOf(bundle: Bundle): List<Pair<String, Any?>> =
        bundle.keySet().filterNot { it.startsWith("moder_") }.sorted().map { it to bundle.get(it) }

    /** Sends every setting in [bundle], or clears all overrides when it is null. Throws when the shell could not run. */
    fun write(runner: CommandRunner, slot: Int, bundle: Bundle?, persistent: Boolean = true): WriteResult {
        val commands: List<Pair<String, String?>> = if (bundle == null) {
            listOf("clear-values" to clearCommand(slot))
        } else {
            settingsOf(bundle).map { (key, value) -> key to setCommand(slot, key, value, persistent) }
        }
        val unsendable = commands.filter { it.second == null }.map { it.first }
        val runnable = commands.mapNotNull { (key, command) -> command?.let { key to it } }
        check(runnable.isNotEmpty()) { "Nothing in this change can be sent through the shell (${unsendable.joinToString()})." }

        val script = runnable.joinToString("; ") { (key, command) ->
            "echo '$WRITE_MARK$key'; $command; echo \"$EXIT_MARK\$?\""
        }
        val result = runner.run(ShizukuShell.script(script), WAIT_MS, OUTPUT_LIMIT)
        result.startError?.let { error("The shell could not start: $it") }
        check(!result.timedOut) { "The shell did not finish in ${WAIT_MS / 1000} s." }
        val parsed = parseWrite(result.output)
        val accepted = runnable.map { it.first }.filter { parsed[it]?.accepted == true }
        val refused = runnable.map { it.first }.filter { parsed[it]?.accepted != true } + unsendable
        return WriteResult(accepted, refused, result.output)
    }

    private class Printed(val accepted: Boolean)

    /** Reads the output of [write]: a setting went through when its command exited with 0 and printed no complaint. */
    private fun parseWrite(output: String): Map<String, Printed> {
        val results = LinkedHashMap<String, Printed>()
        var key: String? = null
        val text = StringBuilder()
        for (line in output.lines()) {
            when {
                line.startsWith(WRITE_MARK) -> {
                    key = line.removePrefix(WRITE_MARK).trim()
                    text.clear()
                }
                line.startsWith(EXIT_MARK) -> {
                    val code = line.removePrefix(EXIT_MARK).trim().toIntOrNull()
                    key?.let { results[it] = Printed(code == 0 && !complains(text.toString())) }
                    key = null
                }
                else -> text.appendLine(line)
            }
        }
        return results
    }

    private val COMPLAINT = Regex("(?i)\\b(exception|error|unknown|usage|invalid|denied|failed|not found|no such|unsupported)\\b")

    /** Whether text printed by a command that exited with 0 still reads as a refusal. */
    fun complains(text: String): Boolean = COMPLAINT.containsMatchIn(text)
}
