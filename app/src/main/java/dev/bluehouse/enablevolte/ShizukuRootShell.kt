package dev.bluehouse.enablevolte

import java.io.InputStream
import java.io.OutputStream

/**
 * A process started through Shizuku, dressed as the plain `java.lang.Process` that libsu expects from a shell.
 *
 * libsu asks a brand-new shell for exitValue() and reads IllegalThreadStateException as "still running". A Shizuku
 * remote process answers over Binder, and Binder hands every IllegalArgumentException (the parent of
 * IllegalThreadStateException) back as a plain IllegalArgumentException. Without this wrapper libsu's first check
 * would fail with that exception and no shell would ever be built.
 *
 * [stillRunning] says whether the process is alive without throwing: Shizuku's own `alive()` call.
 */
internal class RemoteShellProcess(
    private val remote: Process,
    private val stillRunning: () -> Boolean,
) : Process() {
    override fun getOutputStream(): OutputStream = remote.outputStream

    override fun getInputStream(): InputStream = remote.inputStream

    override fun getErrorStream(): InputStream = remote.errorStream

    override fun waitFor(): Int = remote.waitFor()

    override fun exitValue(): Int {
        if (stillRunning()) throw IllegalThreadStateException("The process has not exited")
        return try {
            remote.exitValue()
        } catch (error: IllegalThreadStateException) {
            throw error
        } catch (error: IllegalArgumentException) {
            throw IllegalThreadStateException(error.message)
        }
    }

    override fun destroy() {
        remote.destroy()
    }
}

/**
 * Which way to ask for a root shell, in the order to try them.
 *
 * Shizuku comes first when its server runs as root: it needs no prompt, and Magisk's prompt is the thing that cannot
 * appear on some phones (HyperOS blocks it), leaving su waiting until the shell start gives up.
 */
internal enum class RootRoute(val label: String) {
    SHIZUKU("Shizuku's root shell"),
    SU("su"),
}

internal fun rootRoutes(shizukuIsRoot: Boolean): List<RootRoute> =
    if (shizukuIsRoot) listOf(RootRoute.SHIZUKU, RootRoute.SU) else listOf(RootRoute.SU)

/**
 * What to tell the person when no route gave a root shell. [failures] holds the reason for each route that was tried,
 * in order; the last one is su.
 */
internal fun rootStartFailureText(failures: List<Pair<RootRoute, String?>>): String {
    val suDetail = failures.lastOrNull { it.first == RootRoute.SU }?.second
    val shizuku = failures.firstOrNull { it.first == RootRoute.SHIZUKU } ?: return rootShellFailureText(suDetail)
    return "Root through Shizuku failed (${shizuku.second ?: "no root shell"}). " + rootShellFailureText(suDetail)
}

/**
 * What to tell the person when a root shell opened but the root service never answered. The unfinished start can
 * block the next try (libsu keeps its "a root process was started" mark until the app's process ends), so the text
 * says to close the app first.
 */
internal fun rootServiceTimeoutText(route: RootRoute?, seconds: Long): String =
    "Root could not start: a root shell opened (${route?.label ?: "su"}), but the root service did not answer within " +
        "$seconds seconds. Close the app from the recent apps list and open it again before another try, because the " +
        "unfinished start can block the next one. Shizuku mode needs none of this."

/**
 * Whether a service Binder handed out by the root process answers. A Binder that exists but returns an empty reply
 * to the plainest request (its own interface name) answers nothing else either, so every read through it is blank.
 * [expected] is the name the same service gives to this app directly; an empty one means it could not be asked.
 */
internal fun forwardedBinderAnswers(descriptor: String?, expected: String?): Boolean =
    !descriptor.isNullOrEmpty() && (expected.isNullOrEmpty() || descriptor == expected)

/** One line for the diagnostics: which services reach the phone through Shizuku instead of the root process. */
internal fun rootForwardingLine(verdicts: Map<String, Boolean>): String? {
    val replaced = verdicts.filterValues { !it }.keys.sorted()
    if (replaced.isEmpty()) return null
    return "Root service replies were empty for ${replaced.joinToString(", ")}; this app reads and writes those " +
        "through Shizuku (which also runs as root) instead."
}
