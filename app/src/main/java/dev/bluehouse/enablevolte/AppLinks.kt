package dev.bluehouse.enablevolte

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Web links the app hands to the browser. The app itself makes no network request to follow them. */
object AppLinks {
    const val REPOSITORY_URL = "https://github.com/barrylk/Pixel-IMS-5G"
    const val ISSUES_URL = "$REPOSITORY_URL/issues"

    fun open(context: Context, url: String) {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }
}
