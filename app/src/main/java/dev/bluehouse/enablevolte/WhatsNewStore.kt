package dev.bluehouse.enablevolte

import android.content.Context

/**
 * The "What's new" screen for the installed version, and the mark that it has been shown.
 *
 * The text comes from the catalog inside the app. Nothing is downloaded and no release is looked up anywhere.
 */
object WhatsNewStore {
    // The file name is the one the old updater used, so a version already marked as shown stays marked.
    private const val PREFS = "github_updater"
    private const val LAST_SHOWN = "last_shown_changelog"

    /** The installed version's changelog, unless the person has already seen it. */
    fun changelogToShow(context: Context): InstalledChangelog? {
        val shown = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(LAST_SHOWN, null)
        return if (shown == BuildConfig.VERSION_NAME) null else currentChangelog()
    }

    fun currentChangelog(): InstalledChangelog? = ReleaseChangelogCatalog.forVersion(BuildConfig.VERSION_NAME)

    fun markShown(context: Context, version: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(LAST_SHOWN, version).apply()
    }

    /** Forgets what was shown, as "Restore all" always did. */
    fun forget(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
