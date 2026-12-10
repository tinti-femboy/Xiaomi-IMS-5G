package dev.bluehouse.enablevolte

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings

/**
 * MIUI and HyperOS stop apps they do not know from starting themselves after a reboot ("Autostart")
 * and from running in the background. Fix 5G's settings are re-applied at boot by this app, so a
 * blocked Autostart means they are gone again after every restart.
 *
 * These screens are Xiaomi's own and differ between ROM versions; each is tried in turn and the
 * app's regular settings page is the fallback that always exists. Nothing here reads or changes a
 * setting: it only opens the screen for the person to decide.
 */
object XiaomiSettings {
    private const val SECURITY_CENTER = "com.miui.securitycenter"
    private const val AUTOSTART_ACTIVITY = "com.miui.permcenter.autostart.AutoStartManagementActivity"
    private const val POWER_KEEPER = "com.miui.powerkeeper"
    private const val BATTERY_ACTIVITY = "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"

    /** What [openAutostart] ended up showing. */
    enum class Opened(val label: String) {
        AUTOSTART("Autostart"),
        BATTERY("Battery saver"),
        APP_DETAILS("App settings"),
        NOTHING("nothing"),
    }

    /** Opens the first of Xiaomi's Autostart screen, its battery-saver screen and this app's settings page that the phone accepts. */
    fun openAutostart(context: Context): Opened {
        val candidates = listOf(
            Opened.AUTOSTART to Intent().setComponent(ComponentName(SECURITY_CENTER, AUTOSTART_ACTIVITY)),
            Opened.BATTERY to Intent().setComponent(ComponentName(POWER_KEEPER, BATTERY_ACTIVITY))
                .putExtra("package_name", context.packageName)
                .putExtra("package_label", context.applicationInfo.loadLabel(context.packageManager).toString()),
            Opened.APP_DETAILS to Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
        )
        for ((opened, intent) in candidates) {
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // A screen another vendor build does not have, or does not export, throws; try the next one.
            val started = runCatching { context.startActivity(intent) }.isSuccess
            if (started) return opened
        }
        return Opened.NOTHING
    }
}
