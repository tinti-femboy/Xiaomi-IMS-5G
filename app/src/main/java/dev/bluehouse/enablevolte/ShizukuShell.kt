package dev.bluehouse.enablevolte

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuRemoteProcess
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.TimeUnit

/**
 * Runs commands as whoever Shizuku's server runs as: root when it was started from a root manager,
 * the adb shell user when it was started over adb.
 *
 * Every other Shizuku call in this app goes through ShizukuBinderWrapper, which makes the server
 * forward one Binder transaction. This asks the server for a process instead. It does not depend on
 * that forwarding, so it still works on a phone where the forwarded calls come back empty, and it
 * can run the system's own commands (`cmd phone`, `dumpsys`, `logcat -b radio`).
 */
object ShizukuShell {
    private const val SHELL = "/system/bin/sh"

    /** Shizuku is running and this app has been allowed to use it. */
    fun available(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (error: Throwable) {
        false
    }

    /**
     * `cmd phone cc` (the carrier-config command) can be used: Shizuku answers, and the ROM is not built as "user".
     * Android's own source refuses that command on a user build, even to root.
     */
    fun carrierConfigCommandUsable(): Boolean = available() && android.os.Build.TYPE != "user"

    /** The server's user id: 0 for root, 2000 for the adb shell. Null when it cannot be read. */
    fun serverUid(): Int? = runCatching { Shizuku.getUid() }.getOrNull()

    /** Shizuku is usable and its server runs as root, so a shell started through it is a root shell. */
    fun rootAvailable(): Boolean = available() && serverUid() == 0

    /** Shizuku's API keeps this method private since 13.1, so it is reached by name. */
    private val newProcess by lazy {
        Shizuku::class.java
            .getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
            .apply { isAccessible = true }
    }

    private fun start(argv: List<String>): Process = try {
        newProcess.invoke(null, argv.toTypedArray(), null, null) as Process
    } catch (error: InvocationTargetException) {
        throw error.targetException ?: error
    }

    /**
     * An interactive shell as the Shizuku user, wrapped so libsu accepts it as a shell (see [RemoteShellProcess]).
     * With a root server this is a root shell: root mode starts its service in it without su.
     */
    fun openShell(): Process {
        val remote = start(listOf(SHELL))
        return RemoteShellProcess(remote) { (remote as? ShizukuRemoteProcess)?.alive() ?: remote.isAlive }
    }

    /** A remote process does not answer the plain waitFor(timeout): Shizuku offers its own. */
    private fun waitFor(process: Process, millis: Long): Boolean =
        if (process is ShizukuRemoteProcess) {
            process.waitForTimeout(millis, TimeUnit.MILLISECONDS)
        } else {
            process.waitFor(millis, TimeUnit.MILLISECONDS)
        }

    private val launcher = ProcessLauncher(start = { argv -> start(argv) }, waitFor = { process, millis -> waitFor(process, millis) })

    /**
     * One command at a time. Started side by side on a Xiaomi 12, the commands came back with each other's output
     * (the text of one command under the heading of another) or with none at all.
     */
    private val oneAtATime = Any()

    /** Runs the argument list as the Shizuku user. */
    val runner: CommandRunner = CommandRunner { argv, timeoutMs, maxChars ->
        synchronized(oneAtATime) { runThrough(launcher, argv, timeoutMs, maxChars) }
    }

    /**
     * The arguments that run [text] as a shell script with its error output merged into the normal
     * output and nothing to read from, so a command that waits for input cannot hang.
     */
    fun script(text: String): List<String> = listOf(SHELL, "-c", "($text) 2>&1 </dev/null")

    /**
     * Airplane mode on for [offSeconds], then off again, as a background group of its own that keeps no output
     * open. It finishes even when this app is ended in the middle (HyperOS ends background apps often), so the
     * phone is never left offline by it.
     */
    fun airplaneCycleScript(offSeconds: Int): String {
        val seconds = offSeconds.coerceIn(MIN_AIRPLANE_SECONDS, MAX_AIRPLANE_SECONDS)
        return "(cmd connectivity airplane-mode enable; sleep $seconds; cmd connectivity airplane-mode disable) " +
            ">/dev/null 2>&1 </dev/null &"
    }

    const val MIN_AIRPLANE_SECONDS = 3
    const val MAX_AIRPLANE_SECONDS = 30
}
