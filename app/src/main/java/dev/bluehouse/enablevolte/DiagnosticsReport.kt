package dev.bluehouse.enablevolte

/** One block of the shared diagnostics: a title, its lines and, when collecting it failed, why. */
data class DiagnosticsSection(
    val title: String,
    val lines: List<String>,
    /** Set when the block could not be collected; [lines] is then empty or holds what was read before it failed. */
    val error: String? = null,
)

/**
 * The text a person pastes into a chat so a problem can be looked at from a distance. Nothing here
 * touches Android: it builds sections so one unreadable source cannot cost the rest, joins them,
 * and removes identifiers before the text leaves the phone.
 */
object DiagnosticsReport {
    /** A hard stop so a runaway source cannot make a report too large to paste. */
    const val MAX_CHARS = 150_000
    private const val MAX_LINE = 1_500
    private const val MAX_CAUSES = 4
    private const val CONTINUATION_INDENT = "    "

    /**
     * Runs [block] and keeps what it returns. If it throws, the section holds the failure instead,
     * so one source that is not available (a service that is not running, a hidden API this ROM
     * changed) never costs the rest of the report. Errors are caught as well: a missing hidden
     * method is a NoSuchMethodError, not an Exception.
     */
    fun section(title: String, block: () -> List<String>): DiagnosticsSection =
        try {
            DiagnosticsSection(title, block())
        } catch (error: Throwable) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            DiagnosticsSection(title, emptyList(), brief(error))
        }

    /** "Class: message <- Cause: message" plus the first few stack frames, on one line. */
    fun brief(error: Throwable, frames: Int = 3): String {
        val chain = generateSequence(error) { current -> current.cause?.takeIf { it !== current } }
            .take(MAX_CAUSES)
            .joinToString(" <- ") { "${it.javaClass.name}: ${it.message ?: "(no message)"}" }
        val where = error.stackTrace.take(frames).joinToString("") { " | at $it" }
        return (chain + where).replace('\n', ' ')
    }

    /**
     * One long value as several lines no wider than [width], broken at a space or comma where
     * possible. The first line starts with [label]; the others are indented.
     */
    fun wrap(label: String, value: String, width: Int = 150): List<String> {
        val flat = value.replace(WHITESPACE, " ").trim()
        if (label.length + flat.length <= width) return listOf(label + flat)
        val lines = mutableListOf<String>()
        var rest = flat
        while (rest.isNotEmpty()) {
            val prefix = if (lines.isEmpty()) label else CONTINUATION_INDENT
            val room = (width - prefix.length).coerceAtLeast(40)
            if (rest.length <= room) {
                lines += prefix + rest
                break
            }
            val breakAt = rest.lastIndexOfAny(charArrayOf(' ', ','), room - 1)
            val cut = if (breakAt < room / 2) room else breakAt + 1
            lines += prefix + rest.substring(0, cut).trimEnd()
            rest = rest.substring(cut).trimStart()
        }
        return lines
    }

    /** Joins the pieces and scrubs the result; this is the only way a report is turned into text. */
    fun render(header: List<String>, sections: List<DiagnosticsSection>, footer: List<String>): String {
        val out = StringBuilder()
        out.appendLine("=== Pixel IMS 5G diagnostics ===")
        header.forEach { appendClipped(out, it) }
        sections.forEach { section ->
            out.appendLine()
            out.appendLine("--- ${section.title} ---")
            section.lines.forEach { appendClipped(out, it) }
            section.error?.let { appendClipped(out, "COULD NOT READ THIS: $it") }
        }
        if (footer.isNotEmpty()) {
            out.appendLine()
            footer.forEach { appendClipped(out, it) }
        }
        out.appendLine("=== end of diagnostics ===")
        val text = DiagnosticsRedaction.scrub(out.toString())
        return if (text.length <= MAX_CHARS) text else text.take(MAX_CHARS) + "\n[report cut at $MAX_CHARS characters]\n"
    }

    private fun appendClipped(out: StringBuilder, text: String) {
        text.lineSequence().forEach { line ->
            out.appendLine(if (line.length <= MAX_LINE) line else line.take(MAX_LINE) + " [line cut]")
        }
    }

    private val WHITESPACE = Regex("\\s+")
}

/**
 * Removes what could identify the person or the place before a report leaves the phone. The
 * report is built not to contain these in the first place (no phone number, IMSI, ICCID, IMEI,
 * serial or cell identity is read); this is the second lock, for values that arrive inside text
 * the app does not control: a raw service state, a log line, an exception message.
 */
object DiagnosticsRedaction {
    private val NAMED_IDENTIFIER = Regex(
        "(?i)\\b(m?iccid|m?imsi|imei(?:sv)?|meid|msisdn|phone_?number|line1_?number|subscriber_?id|android_?id|" +
            "serial(?:_?no(?:umber)?)?)(\\s*[=:]\\s*)[^,\\s}\\])]+",
    )

    /** Cell identity fields of Android's own `toString()` output: with a tracking area they place a person. */
    private val CELL_IDENTITY = Regex(
        "\\b(mCi|mNci|mEci|mCid|mTac|mLac|mCpid|mBasestationId|mNetworkId|mSystemId|mLatitude|mLongitude)=[^,\\s}\\]]+",
    )

    /** The same fields as radio logs and HAL dumps print them: `.tac = 12345`, `nci: 1234567`, `cid=0x1a2b`. */
    private val CELL_FIELD = Regex(
        "(?i)(?<![A-Za-z0-9_])(\\.?)(ci|cid|eci|nci|tac|lac|cpid|basestationid|latitude|longitude)(\\s*[=:]\\s*)-?[0-9a-fx.]+",
    )
    private val MAC = Regex("(?i)(?<![0-9a-f:])(?:[0-9a-f]{2}:){5}[0-9a-f]{2}(?![0-9a-f:])")
    private val IPV6 = Regex("(?i)(?<![0-9a-z:.])(?:[0-9a-f]{0,4}:){2,7}[0-9a-f]{0,4}(?![0-9a-z:])")
    private val IPV4 = Regex("(?<![0-9A-Za-z.])(?:[0-9]{1,3}\\.){3}[0-9]{1,3}(?!\\.?[0-9])")
    private val INTERNATIONAL_NUMBER = Regex("(?<![0-9A-Za-z])\\+[0-9]{7,15}(?![0-9])")

    /** IMEI and IMSI are 15 digits and an ICCID 19 or 20; nothing this report prints is that long. */
    private val LONG_DIGITS = Regex("(?<![0-9])[0-9]{14,}")

    /** Property names that hold an identifier: dropped whole, whatever their value looks like. */
    private val IDENTIFIER_PROPERTY = Regex(
        "(?i)iccid|imsi|imei|meid|msisdn|serial|subscriber|phonenumber|line1|android_?id|macaddr|bdaddr|\\.mac(?:\\.|$)",
    )
    private val PROPERTY_LINE = Regex("^\\[([^\\]]+)\\]: \\[(.*)\\]$")

    fun scrub(text: String): String {
        var out = NAMED_IDENTIFIER.replace(text) { "${it.groupValues[1]}${it.groupValues[2]}[redacted]" }
        out = CELL_IDENTITY.replace(out) { "${it.groupValues[1]}=[redacted]" }
        out = CELL_FIELD.replace(out) { "${it.groupValues[1]}${it.groupValues[2]}${it.groupValues[3]}[redacted]" }
        out = MAC.replace(out, "[mac]")
        out = IPV6.replace(out) { if (looksLikeIpv6(it.value)) "[ipv6]" else it.value }
        out = IPV4.replace(out) { if (it.value.split('.').all { part -> part.toInt() <= 255 }) "[ip]" else it.value }
        out = INTERNATIONAL_NUMBER.replace(out, "[number]")
        return LONG_DIGITS.replace(out, "[number]")
    }

    /** A time such as 23:32:01 has the same shape as a short IPv6 address; only `::` or eight groups is one. */
    private fun looksLikeIpv6(token: String): Boolean = "::" in token || token.count { it == ':' } >= 7

    /** Whether a `getprop` line names an identifier property. Lines that are not in getprop's format are not. */
    fun isIdentifierProperty(propertyLine: String): Boolean {
        val name = PROPERTY_LINE.matchEntire(propertyLine.trim())?.groupValues?.get(1) ?: return false
        return IDENTIFIER_PROPERTY.containsMatchIn(name)
    }
}

/** Picks the lines of this app's own log that a diagnosis needs, from `logcat -v threadtime` output. */
object DiagnosticsLog {
    private val THREADTIME = Regex("^\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d+\\s+\\d+\\s+\\d+\\s+([VDIWEFA])\\s+(.+?)\\s*: ")
    private val OWN_TAGS = setOf(
        "PrivilegeManager",
        "CarrierModer",
        "PrivilegedService",
        "HiddenApi",
        "BrokerInstrumentation",
        "FiveGFix",
        "ShizukuReapplyWorker",
        "HomeActivity:Home",
    )
    private val OWN_TAG_PREFIXES = listOf("Shizuku", "libsu", "RootService", "Components:")
    private val WARN_AND_ABOVE = setOf('W', 'E', 'F', 'A')

    /**
     * Warnings, errors and this app's own tags, newest [limit] lines, each cut to [width] characters. The two
     * lines Android writes for every call forwarded through Shizuku are left out and counted instead: they
     * are harmless, and there are hundreds of them, enough to push every useful line out of the window.
     */
    fun select(lines: List<String>, limit: Int = 300, width: Int = 320): List<String> {
        var omitted = 0
        val kept = lines.filter { line ->
            if (isForwardingNoise(line)) {
                omitted++
                false
            } else {
                keeps(line)
            }
        }
        val body = kept.takeLast(limit).map { if (it.length <= width) it else it.take(width) + " …" }
        return if (omitted == 0) {
            body
        } else {
            listOf(
                "($omitted log lines saying \"is not a Binder object\" or \"markForBinder\" left out: Android writes them " +
                    "for every call forwarded through Shizuku, and they do no harm)",
            ) + body
        }
    }

    private fun isForwardingNoise(line: String): Boolean {
        val tag = THREADTIME.find(line)?.groupValues?.get(2) ?: return false
        return (tag == "JavaBinder" && "is not a Binder object" in line) || (tag == "Parcel" && "markForBinder" in line)
    }

    private fun keeps(line: String): Boolean {
        val match = THREADTIME.find(line) ?: return false
        val level = match.groupValues[1].single()
        val tag = match.groupValues[2]
        return level in WARN_AND_ABOVE || tag in OWN_TAGS || OWN_TAG_PREFIXES.any { tag.startsWith(it) }
    }
}
