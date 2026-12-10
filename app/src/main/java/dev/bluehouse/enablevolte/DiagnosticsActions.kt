package dev.bluehouse.enablevolte

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent

/** Where a finished report goes: the clipboard, so it can be pasted straight into a chat, or the share sheet. */
object DiagnosticsActions {
    private const val LABEL = "Pixel IMS 5G diagnostics"

    fun copy(context: Context, report: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(LABEL, report))
    }

    fun share(context: Context, report: String) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, LABEL)
            .putExtra(Intent.EXTRA_TEXT, report)
        context.startActivity(Intent.createChooser(send, "Share diagnostics").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** The confirmation shown after a copy, with the size so a cut-off paste is easy to spot. */
    fun copiedMessage(report: String): String =
        "Diagnostics copied (${report.length / BYTES_PER_KB + 1} KB). Paste them into the chat."

    private const val BYTES_PER_KB = 1_000
}
