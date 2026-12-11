package dev.bluehouse.enablevolte

import java.io.File
import java.util.concurrent.TimeUnit

/** What one command printed and how it ended. */
data class CommandResult(
    val output: String,
    /** Null when the command did not finish or could not start. */
    val exitCode: Int?,
    val timedOut: Boolean = false,
    /** Why it could not start at all, for example that the binary does not exist. */
    val startError: String? = null,
)

/** The only place the diagnostics start a process, so the rules that read the results can be tested without one. */
fun interface CommandRunner {
    fun run(argv: List<String>, timeoutMs: Long, maxChars: Int): CommandResult
}

/**
 * How to start a process and how to wait for it. The process Shizuku hands out is a remote one that
 * answers `waitFor(timeout)` differently from a local one, so the two are told apart here and the
 * rest of the running, reading and cutting off is shared.
 */
class ProcessLauncher(
    val start: (List<String>) -> Process,
    val waitFor: (Process, Long) -> Boolean = { process, millis -> process.waitFor(millis, TimeUnit.MILLISECONDS) },
)

private const val READ_CHUNK = 2_048
private const val JOIN_AFTER_EXIT_MS = 1_000L

/** Starts [argv] through [launcher], reads what it prints (stderr included) up to [maxChars] and gives up after [timeoutMs]. */
fun runThrough(launcher: ProcessLauncher, argv: List<String>, timeoutMs: Long, maxChars: Int): CommandResult {
    val process = try {
        launcher.start(argv)
    } catch (error: Throwable) {
        return CommandResult("", null, startError = DiagnosticsReport.brief(error, frames = 0))
    }
    val output = StringBuilder()
    val reader = Thread {
        runCatching {
            process.inputStream.bufferedReader().use { stream ->
                val buffer = CharArray(READ_CHUNK)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    synchronized(output) {
                        val room = maxChars - output.length
                        if (room > 0) output.append(buffer, 0, minOf(count, room))
                    }
                }
            }
        }
    }
    reader.isDaemon = true
    reader.start()
    val finished = try {
        launcher.waitFor(process, timeoutMs)
    } catch (error: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }
    if (!finished) runCatching { process.destroyForcibly() }
    reader.join(JOIN_AFTER_EXIT_MS)
    val text = synchronized(output) { output.toString() }.trim()
    val code = if (finished) runCatching { process.exitValue() }.getOrNull() else null
    return CommandResult(text, code, timedOut = !finished)
}

/** Runs a command as this app's own user. It asks for nothing a plain process does not already have. */
object ProcessCommandRunner : CommandRunner {
    private val launcher = ProcessLauncher(
        start = { argv ->
            ProcessBuilder(argv)
                .redirectErrorStream(true)
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                .start()
        },
    )

    override fun run(argv: List<String>, timeoutMs: Long, maxChars: Int): CommandResult =
        runThrough(launcher, argv, timeoutMs, maxChars)
}

/**
 * Asks, from an ordinary process, what the phone's root setup does when an app calls `su`. The
 * app's own root start-up reports only that it "could not create a shell"; this shows what `su`
 * itself says, which is what tells a missing grant from a missing binary from a hidden prompt.
 * It changes nothing on the phone. Running `su` makes the root manager show its prompt, if it has one.
 */
object RootProbe {
    const val SU_WAIT_MS = 20_000L
    private const val QUICK_WAIT_MS = 6_000L
    private const val OUTPUT_LIMIT = 4_000

    private const val SHELL = "/system/bin/sh"

    /** Who this process is, which SELinux domain it runs in and every place a su binary could be. */
    private val ENVIRONMENT_SCRIPT = """
        echo "id: ${'$'}(id)"
        echo "selinux context: ${'$'}(cat /proc/self/attr/current 2>&1)"
        echo "PATH: ${'$'}PATH"
        echo "su on PATH: ${'$'}(command -v su 2>&1)"
        for p in /system/bin/su /system/xbin/su /sbin/su /debug_ramdisk/su /vendor/bin/su /product/bin/su /odm/bin/su; do
          [ -e "${'$'}p" ] && ls -l "${'$'}p" 2>&1
        done
        echo "end"
    """.trimIndent()

    enum class Reading {
        /** `su` ran a command as uid 0. */
        WORKS,

        /** No su binary this app can reach. */
        NOT_FOUND,

        /** `su` is there and said no. */
        DENIED,

        /** `su` did not answer in time, for example because its prompt never appeared. */
        NO_ANSWER,

        /** `su` answered, but not with uid 0 and not with a refusal. */
        UNCLEAR,
    }

    fun run(runner: CommandRunner, appLabel: String): List<String> {
        val lines = mutableListOf<String>()
        val environment = runner.run(listOf(SHELL, "-c", ENVIRONMENT_SCRIPT), QUICK_WAIT_MS, OUTPUT_LIMIT)
        lines += describe("Environment", environment)

        // These two print a version and do not ask for root, so they say which root solution this is.
        val version = runner.run(listOf(SHELL, "-c", "exec su -v 2>&1"), QUICK_WAIT_MS, OUTPUT_LIMIT)
        lines += describe("su -v (version, asks for nothing)", version)
        val versionCode = runner.run(listOf(SHELL, "-c", "exec su -V 2>&1"), QUICK_WAIT_MS, OUTPUT_LIMIT)
        lines += describe("su -V (version code, asks for nothing)", versionCode)

        // The same call the app's own root start-up makes, with the output kept.
        val request = runner.run(listOf(SHELL, "-c", "exec su -c id 2>&1"), SU_WAIT_MS, OUTPUT_LIMIT)
        lines += describe("su -c id (asks for root; your root manager may show a prompt)", request)

        lines += "Reading: ${explain(read(request, version), appLabel)}"
        return lines
    }

    /** Decides what the `su -c id` attempt means. [version] is only used to tell "no su at all" from "su refused". */
    fun read(request: CommandResult, version: CommandResult): Reading {
        val text = request.output.lowercase()
        return when {
            request.timedOut -> Reading.NO_ANSWER
            "uid=0" in text -> Reading.WORKS
            request.startError != null -> Reading.NOT_FOUND
            request.exitCode == EXIT_NOT_FOUND ||
                "not found" in text ||
                "no such file" in text ||
                "inaccessible" in text -> if (versionAnswered(version)) Reading.DENIED else Reading.NOT_FOUND
            "denied" in text || "not allowed" in text || "refus" in text || "unauthori" in text -> Reading.DENIED
            request.exitCode != 0 && text.isBlank() -> Reading.DENIED
            else -> Reading.UNCLEAR
        }
    }

    private fun versionAnswered(version: CommandResult): Boolean {
        val text = version.output.lowercase()
        return version.exitCode == 0 && text.isNotBlank() && "not found" !in text && "inaccessible" !in text
    }

    fun explain(reading: Reading, appLabel: String): String = when (reading) {
        Reading.WORKS -> "su works from a plain process (uid 0), so root itself is fine. The app's own root start-up " +
            "failed anyway: the line 'Last root start-up error' above says why. Send me this report."
        Reading.NOT_FOUND -> "no su binary can be reached by this app. Either the phone is not rooted, root is hidden from " +
            "this app, or the root manager has not authorised it yet: KernelSU and APatch hide su from every app that is " +
            "not on their Superuser list, and Magisk hides it from apps on its DenyList. In the root manager, open " +
            "Superuser, find '$appLabel', allow it (and take it off the DenyList), then retry."
        Reading.DENIED -> "su is there and refused this app. In the root manager's Superuser list, allow '$appLabel', " +
            "then retry. If it is already allowed, restart the root manager and try again."
        Reading.NO_ANSWER -> "su did not answer within ${SU_WAIT_MS / 1000} s. Magisk asks on " +
            "screen: on Xiaomi / HyperOS allow 'Display pop-up windows while running in the background' for the Magisk " +
            "app (App info > Other permissions), or allow '$appLabel' in Magisk's Superuser tab first, then retry."
        Reading.UNCLEAR -> "su answered, but with neither uid 0 nor a refusal. The output above is the whole answer."
    }

    private fun describe(title: String, result: CommandResult): List<String> {
        val head = when {
            result.startError != null -> "could not start: ${result.startError}"
            result.timedOut -> "no answer within the time allowed (stopped)"
            else -> "exit ${result.exitCode}"
        }
        val body = result.output.lineSequence().filter { it.isNotBlank() }.take(MAX_BODY_LINES).toList()
        return buildList {
            add("$title: $head")
            body.forEach { add("    $it") }
        }
    }

    private const val EXIT_NOT_FOUND = 127
    private const val MAX_BODY_LINES = 25
}
