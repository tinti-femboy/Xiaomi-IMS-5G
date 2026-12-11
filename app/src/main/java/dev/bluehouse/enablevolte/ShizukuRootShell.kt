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
