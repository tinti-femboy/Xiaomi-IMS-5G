package dev.bluehouse.enablevolte

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app does not look for updates: it asks GitHub for no release, downloads no APK and shows no update
 * notification. These tests read the sources, so a merge from the original project cannot bring the checker back
 * without someone noticing.
 */
class NoUpdateCheckerTest {
    /** Gradle runs unit tests in the module folder; an IDE may run them from the project root. */
    private val module: File = listOf(File("."), File("app")).first { File(it, "src/main/AndroidManifest.xml").isFile }

    private val mainSources: List<File>
        get() = File(module, "src/main/java").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun theSourceTreeWasFound() {
        assertTrue("found only ${mainSources.size} Kotlin files under ${module.canonicalPath}", mainSources.size > 50)
    }

    @Test
    fun noSourceAsksGitHubForAReleaseOrDownloadsAnApk() {
        val forbidden = listOf(
            "api.github.com",
            "releases/latest",
            "DownloadManager",
            "ACTION_INSTALL_PACKAGE",
            "vnd.android.package-archive",
        )
        mainSources.forEach { file ->
            val text = file.readText()
            forbidden.forEach { marker ->
                assertFalse("${file.name} contains \"$marker\"", marker in text)
            }
        }
    }

    @Test
    fun theUpdateClassesAreGone() {
        val names = mainSources.map { it.name }.toSet()
        listOf("UpdateManager.kt", "UpdateNotificationWorker.kt").forEach { assertFalse("$it is back", it in names) }
    }

    @Test
    fun theManifestAsksForNoInstallOrNotificationPermissionAndHasNoUpdateReceiver() {
        val manifest = File(module, "src/main/AndroidManifest.xml").readText()
        listOf("REQUEST_INSTALL_PACKAGES", "POST_NOTIFICATIONS", "UpdateDownloadReceiver", "UpdateNotification").forEach {
            assertFalse("the manifest mentions $it", it in manifest)
        }
    }

    @Test
    fun noStringTellsThePersonAboutAnUpdateCheckThatDoesNotExist() {
        val strings = File(module, "src/main/res/values/strings.xml").readText()
        listOf("check_updates", "update_available", "up_to_date", "download_install", "update_check_failed").forEach {
            assertFalse("strings.xml still has $it", "name=\"$it\"" in strings)
        }
    }

    @Test
    fun theLinksTheAppHandsToTheBrowserAreOrdinaryAddressesAndNeedNoRequest() {
        assertTrue(AppLinks.REPOSITORY_URL.startsWith("https://"))
        assertEquals("${AppLinks.REPOSITORY_URL}/issues", AppLinks.ISSUES_URL)
    }
}
