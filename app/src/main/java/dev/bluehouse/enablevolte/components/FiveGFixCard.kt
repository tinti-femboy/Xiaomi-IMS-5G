package dev.bluehouse.enablevolte.components

import dev.bluehouse.enablevolte.ui.icons.AppIcons
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.bluehouse.enablevolte.BandReport
import dev.bluehouse.enablevolte.FindingTone
import dev.bluehouse.enablevolte.FiveGFixAction
import dev.bluehouse.enablevolte.FiveGFixUiState
import dev.bluehouse.enablevolte.FiveGFixViewModel
import dev.bluehouse.enablevolte.FiveGFixPlanner
import dev.bluehouse.enablevolte.NetworkTypeMasks
import dev.bluehouse.enablevolte.ShizukuFiveGNote
import dev.bluehouse.enablevolte.ReadinessRules
import dev.bluehouse.enablevolte.StandaloneReadiness
import dev.bluehouse.enablevolte.StandaloneVerdict
import dev.bluehouse.enablevolte.ui.theme.IosType

/** "Fix 5G on this device": the verdict, the one-tap fix and the manual patch options. */
@Composable
fun FiveGFixCard(viewModel: FiveGFixViewModel, carrierName: String) {
    val ui by viewModel.state.collectAsState()
    val context = LocalContext.current
    // The standalone test reads what the phone is registered on, which takes the Phone permission: ask before it starts.
    // Granted or not, the test then goes on to say what it could or could not do.
    val phonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { viewModel.confirm() }
    FiveGFixContent(
        ui = ui,
        carrierName = carrierName,
        onRequest = viewModel::request,
        onRefresh = viewModel::refresh,
        onDismiss = viewModel::dismissOutcome,
        onCheckStandalone = viewModel::checkStandalone,
    )
    ui.confirming?.let { action ->
        AlertDialog(
            onDismissRequest = viewModel::cancel,
            title = { Text(confirmTitle(action)) },
            text = { Text(confirmText(action, ui)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val needsPhone = action == FiveGFixAction.SA_TRIAL &&
                            context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED
                        if (needsPhone) phonePermission.launch(Manifest.permission.READ_PHONE_STATE) else viewModel.confirm()
                    },
                ) { Text(confirmButton(action)) }
            },
            dismissButton = { TextButton(onClick = viewModel::cancel) { Text("Cancel") } },
        )
    }
}

@Composable
internal fun FiveGFixContent(
    ui: FiveGFixUiState,
    carrierName: String,
    onRequest: (FiveGFixAction) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
    onCheckStandalone: () -> Unit,
) {
    // The patches and band reports below belong to Tensor Pixels; any other phone gets the standalone-5G view.
    if (ui.device.hasTensorModemTools) {
        TensorFixContent(ui, carrierName, onRequest, onRefresh, onDismiss)
    } else {
        StandaloneFixContent(ui, carrierName, onRequest, onDismiss, onCheckStandalone)
    }
}

@Composable
private fun TensorFixContent(
    ui: FiveGFixUiState,
    carrierName: String,
    onRequest: (FiveGFixAction) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showManual by rememberSaveable { mutableStateOf(false) }
    val plan = ui.plan
    val report = plan?.report ?: BandReport.UNKNOWN
    val busy = ui.busy != null
    val shizukuNote = FiveGFixPlanner.shizukuNote(android.os.Build.DEVICE, ui.plmn)
    val title = when {
        ui.loading -> "Checking what this phone tells the tower…"
        !ui.rootMode && shizukuNote == ShizukuFiveGNote.SETTINGS_ENOUGH -> "Shizuku is enough for 5G here"
        !ui.rootMode && shizukuNote == ShizukuFiveGNote.NEEDS_ROOT_FOR_5G_BANDS -> "5G on this phone needs root"
        !ui.rootMode -> "Fix 5G settings with Shizuku"
        ui.rebootNeeded || report == BandReport.FIX_PENDING_REBOOT -> "Reboot to finish the fix"
        report == BandReport.HIDDEN -> "This phone hides its 5G bands"
        report == BandReport.FIXED_BY_PATCH -> "5G bands fixed"
        report == BandReport.OWN_REPORT || report == BandReport.CARRIER_PROFILE -> "This phone reports its 5G bands"
        else -> "5G capability not checked"
    }
    val network = listOfNotNull(carrierName.ifBlank { null }, ui.plmn?.let { "${it.take(3)}-${it.drop(3)}" }).joinToString(" · ")

    HeroCard(
        title = title,
        eyebrow = "Fix 5G" + if (network.isNotBlank()) " · $network" else "",
        body = when {
            ui.loading -> "Reading the modem's capability table for this SIM."
            !ui.rootMode -> "Fix 5G turns on VoLTE, VoNR, the LTE+ icon, LTE+ and 5G for this SIM. " +
                FiveGFixPlanner.shizukuMessage(shizukuNote)
            else -> plan?.explanation
        },
        footnote = "Proof on the network needs a 5G site: look for 5G NSA in Network, or run the Pixel 10 field run.",
    ) {
        Spacer(Modifier.size(8.dp))
        PrimaryPillButton(
            text = when (ui.busy) {
                FiveGFixAction.AUTO -> "Fixing 5G…"
                null -> "Fix 5G on this device"
                else -> "Working…"
            },
            onClick = { onRequest(FiveGFixAction.AUTO) },
            enabled = !busy && !ui.loading && ui.plmn != null,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!ui.rootMode && shizukuNote != ShizukuFiveGNote.SETTINGS_ENOUGH) {
            val context = androidx.compose.ui.platform.LocalContext.current
            Spacer(Modifier.size(6.dp))
            TonalPillButton(
                "Open the root & 5G guide",
                { dev.bluehouse.enablevolte.UpdateManager.open(context, dev.bluehouse.enablevolte.pages.GUIDE_URL) },
                Modifier.fillMaxWidth(),
            )
        }
        if (ui.rebootNeeded) {
            Spacer(Modifier.size(6.dp))
            TonalPillButton("Reboot now", { onRequest(FiveGFixAction.REBOOT) }, Modifier.fillMaxWidth(), enabled = !busy)
        }
    }

    if (ui.outcome.isNotEmpty()) {
        NoteBox(ui.outcome.joinToString("\n"), if (ui.outcome.any { it.startsWith("Stopped") }) StatusTone.DANGER else StatusTone.ACCENT)
        TonalPillButton("Dismiss", onDismiss, small = true)
    }

    GroupCard {
        ListRow(
            "Carrier settings",
            subtitle = "VoLTE, VoNR, LTE+ icon, LTE+ and 5G NSA + SA for this SIM. Works with root or Shizuku.",
            leading = { IconTile(AppIcons.SettingsSuggest, IosColors.blue) },
        ) { StatusPill("Always", StatusTone.ACCENT) }
        IconRowDivider()
        val carrier = ui.carrier
        ListRow(
            "Carrier database fix",
            subtitle = "The original fix (cfg.db) used on Pixel 6, 6a, 7, 7 Pro, 7a and 8.",
            leading = { IconTile(AppIcons.Storage, IosColors.indigo) },
        ) {
            when {
                !ui.rootMode -> StatusPill("Root", StatusTone.NEUTRAL)
                carrier == null -> StatusPill("Unknown", StatusTone.NEUTRAL)
                carrier.removalPending -> StatusPill("Removing", StatusTone.WARNING)
                carrier.installed && carrier.active -> StatusPill("Active", StatusTone.SUCCESS)
                carrier.installed -> StatusPill("Reboot", StatusTone.WARNING)
                plan?.needsCarrierPatch == true -> StatusPill("Needed", StatusTone.WARNING)
                else -> StatusPill("Not available", StatusTone.NEUTRAL)
            }
        }
        IconRowDivider()
        val capability = ui.capability
        ListRow(
            "5G band patch",
            subtitle = "New for Pixel 9 and 10: lists your country under a 5G capability profile so the modem tells the tower its 5G bands.",
            leading = { IconTile(AppIcons.Memory, IosColors.green) },
        ) {
            when {
                !ui.rootMode -> StatusPill("Root", StatusTone.NEUTRAL)
                capability == null || !capability.checked -> StatusPill("Unknown", StatusTone.NEUTRAL)
                capability.removalPending -> StatusPill("Removing", StatusTone.WARNING)
                capability.active -> StatusPill("Active", StatusTone.SUCCESS)
                capability.installed -> StatusPill("Reboot", StatusTone.WARNING)
                report == BandReport.HIDDEN -> StatusPill("Needed", StatusTone.DANGER)
                else -> StatusPill("Not needed", StatusTone.SUCCESS)
            }
        }
        IconRowDivider()
        ListRow(
            if (showManual) "Hide manual patches" else "Manual patches",
            subtitle = "Install one patch, both, or remove them",
            leading = { IconTile(AppIcons.Bolt, IosColors.orange) },
            onClick = { showManual = !showManual },
        ) {
            if (busy && ui.busy != FiveGFixAction.AUTO) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Chevron()
        }
    }

    if (showManual) {
        ManualPatches(ui, onRequest, onRefresh)
    }
}

/**
 * Fix 5G on a phone that is not a Tensor Pixel (for example a Xiaomi 12): no modem patches, only the
 * Android-side settings, plus a live check of whether the phone is on 5G standalone and, if not, why.
 */
@Composable
private fun StandaloneFixContent(
    ui: FiveGFixUiState,
    carrierName: String,
    onRequest: (FiveGFixAction) -> Unit,
    onDismiss: () -> Unit,
    onCheckStandalone: () -> Unit,
) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val sa = ui.standalone
    val busy = ui.busy != null
    val network = listOfNotNull(carrierName.ifBlank { null }, ui.plmn?.let { "${it.take(3)}-${it.drop(3)}" }).joinToString(" · ")
    val (pillText, pillTone) = standalonePill(sa, ui.loading)

    HeroCard(
        title = when {
            ui.loading -> "Reading the live 5G state…"
            sa != null -> sa.headline
            else -> "Fix 5G settings"
        },
        eyebrow = "Fix 5G · ${ui.device.displayName}" + if (network.isNotBlank()) " · $network" else "",
        body = when {
            ui.loading -> "Checking what this SIM and the modem report."
            sa != null -> sa.summary
            else -> "The live 5G state could not be read. Fix 5G still applies the settings. " +
                FiveGFixPlanner.shizukuMessage(ShizukuFiveGNote.NOT_TENSOR)
        },
        footnote = "Standalone 5G needs the phone, its modem profile and the network to agree. This app opens the phone side only.",
    ) {
        Spacer(Modifier.size(8.dp))
        PrimaryPillButton(
            text = when (ui.busy) {
                FiveGFixAction.AUTO -> "Fixing 5G…"
                null -> "Fix 5G on this device"
                else -> "Working…"
            },
            onClick = { onRequest(FiveGFixAction.AUTO) },
            enabled = !busy && !ui.loading && ui.plmn != null,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.size(6.dp))
        TonalPillButton(
            if (ui.checkingStandalone) "Checking…" else "Check SA now",
            onCheckStandalone,
            Modifier.fillMaxWidth(),
            enabled = !busy && !ui.loading && !ui.checkingStandalone,
        )
        if (ui.canReattach) {
            Spacer(Modifier.size(6.dp))
            TonalPillButton(
                if (ui.busy == FiveGFixAction.REATTACH) "Re-attaching…" else "Re-attach (airplane mode, 10 s)",
                { onRequest(FiveGFixAction.REATTACH) },
                Modifier.fillMaxWidth(),
                enabled = !busy && !ui.loading,
            )
        }
        if (ui.canTrial) {
            Spacer(Modifier.size(6.dp))
            TonalPillButton(
                if (ui.busy == FiveGFixAction.SA_TRIAL) "Testing standalone 5G…" else "Test standalone 5G (about 1 minute)",
                { onRequest(FiveGFixAction.SA_TRIAL) },
                Modifier.fillMaxWidth(),
                enabled = !busy && !ui.loading && ui.trialPending == null,
            )
        }
        if (ui.canRestartModem) {
            Spacer(Modifier.size(6.dp))
            TonalPillButton(
                if (ui.busy == FiveGFixAction.RESTART_MODEM) "Restarting the modem…" else "Restart modem",
                { onRequest(FiveGFixAction.RESTART_MODEM) },
                Modifier.fillMaxWidth(),
                enabled = !busy && !ui.loading && ui.trialPending == null,
            )
        }
    }

    if (ui.busy == FiveGFixAction.SA_TRIAL && ui.trialStatus != null) {
        NoteBox(ui.trialStatus, StatusTone.ACCENT)
    }
    if (ui.trialPending != null && ui.busy != FiveGFixAction.SA_TRIAL) {
        NoteBox(
            "An earlier standalone test did not finish, so the network type of this SIM may still be set to 5G only " +
                "(${NetworkTypeMasks.names(ui.trialPending.original)} is the setting to go back to). Restore it now.",
            StatusTone.DANGER,
        )
        PrimaryPillButton(
            text = if (ui.busy == FiveGFixAction.SA_RESTORE) "Restoring…" else "Restore my network setting",
            onClick = { onRequest(FiveGFixAction.SA_RESTORE) },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }

    if (ui.outcome.isNotEmpty()) {
        NoteBox(ui.outcome.joinToString("\n"), if (ui.outcome.any { it.startsWith("Stopped") }) StatusTone.DANGER else StatusTone.ACCENT)
        TonalPillButton("Dismiss", onDismiss, small = true)
    }

    GroupCard {
        ListRow(
            "Carrier settings",
            subtitle = "VoLTE, VoNR, LTE+ icon and 5G NSA + SA for this SIM. Works with root or Shizuku.",
            leading = { IconTile(AppIcons.SettingsSuggest, IosColors.blue) },
        ) { StatusPill("Always", StatusTone.ACCENT) }
        IconRowDivider()
        ListRow(
            "5G standalone (SA)",
            subtitle = if (sa == null) "Not read yet" else if (showDetails) "Hide the checks" else "Tap for the checks and what to do next",
            leading = { IconTile(AppIcons.SignalCellularAlt, IosColors.green) },
            onClick = if (sa != null) ({ showDetails = !showDetails }) else null,
        ) {
            if (ui.checkingStandalone) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                StatusPill(pillText, pillTone)
            }
        }
        IconRowDivider()
        ListRow(
            "Modem patches",
            subtitle = "The carrier database and 5G band patches are for Google Tensor Pixels. " +
                "${ui.device.modem.label} modems keep their own carrier profile.",
            leading = { IconTile(AppIcons.Memory, IosColors.gray) },
        ) { StatusPill("Not used", StatusTone.NEUTRAL) }
    }

    if (showDetails && sa != null) StandaloneDetails(sa)
}

private fun standalonePill(sa: StandaloneReadiness?, loading: Boolean): Pair<String, StatusTone> = when {
    loading || sa == null -> "Unknown" to StatusTone.NEUTRAL
    else -> when (sa.verdict) {
        StandaloneVerdict.SA_CONNECTED -> "Connected" to StatusTone.SUCCESS
        StandaloneVerdict.NSA_CONNECTED -> "NSA only" to StatusTone.WARNING
        StandaloneVerdict.NO_SERVICE -> "No service" to StatusTone.DANGER
        StandaloneVerdict.PHONE_BLOCKS_SA -> "Blocked" to StatusTone.DANGER
        StandaloneVerdict.PHONE_OPEN_NOT_ON_SA -> "Not on SA" to StatusTone.WARNING
        StandaloneVerdict.UNKNOWN -> "Unknown" to StatusTone.NEUTRAL
    }
}

@Composable
private fun StandaloneDetails(sa: StandaloneReadiness) {
    ContentCard {
        sa.findings.forEach { finding ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                when (finding.tone) {
                    FindingTone.GOOD -> StatusPill("OK", StatusTone.SUCCESS)
                    FindingTone.WARNING -> StatusPill("Check", StatusTone.WARNING)
                    FindingTone.BAD -> StatusPill("Blocked", StatusTone.DANGER)
                    FindingTone.INFO -> StatusPill("Info", StatusTone.NEUTRAL)
                }
                Column(Modifier.weight(1f)) {
                    Text(finding.title, style = IosType.Subhead)
                    Text(finding.detail, style = IosType.Footnote, color = IosColors.secondaryLabel)
                }
            }
        }
        Text("Next steps", style = IosType.Subhead.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(top = 6.dp))
        sa.nextSteps.forEachIndexed { index, step ->
            Text("${index + 1}. $step", style = IosType.Footnote, color = IosColors.secondaryLabel)
        }
    }
}

@Composable
private fun ManualPatches(ui: FiveGFixUiState, onRequest: (FiveGFixAction) -> Unit, onRefresh: () -> Unit) {
    val busy = ui.busy != null || !ui.rootMode
    val carrier = ui.carrier
    val capability = ui.capability
    val capabilityPossible = capability?.tablePresent == true && capability.targetProfileAvailable && capability.managerAvailable
    ContentCard {
        if (!ui.rootMode) {
            NoteBox("Manual patches need root (Magisk, KernelSU or APatch).", StatusTone.NEUTRAL)
        }
        if (capability?.checked == true && !capability.tablePresent) {
            NoteBox("This phone has no capability table, so the 5G band patch does not apply. The carrier database fix is the one to use.", StatusTone.NEUTRAL)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TonalPillButton(
                "Install carrier database fix only",
                { onRequest(FiveGFixAction.CARRIER_PATCH) },
                Modifier.fillMaxWidth(),
                enabled = !busy && carrier != null && (ReadinessRules.canInstallPatch(carrier) || ReadinessRules.canRevalidatePatch(carrier)),
            )
            TonalPillButton(
                "Install 5G band patch only",
                { onRequest(FiveGFixAction.CAPABILITY_PATCH) },
                Modifier.fillMaxWidth(),
                enabled = !busy && capabilityPossible && ui.plmn != null,
            )
            TonalPillButton(
                "Install both patches",
                { onRequest(FiveGFixAction.BOTH_PATCHES) },
                Modifier.fillMaxWidth(),
                enabled = !busy && capabilityPossible && ui.plmn != null,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TonalPillButton(
                    "Remove carrier fix",
                    { onRequest(FiveGFixAction.REMOVE_CARRIER_PATCH) },
                    Modifier.weight(1f),
                    enabled = !busy && carrier != null && ReadinessRules.canRemovePatch(carrier),
                    danger = true,
                    small = true,
                )
                TonalPillButton(
                    "Remove 5G band patch",
                    { onRequest(FiveGFixAction.REMOVE_CAPABILITY_PATCH) },
                    Modifier.weight(1f),
                    enabled = !busy && capability?.installed == true && !capability.removalPending,
                    danger = true,
                    small = true,
                )
            }
            QuietButton("Check again", onRefresh, Modifier.padding(start = 4.dp))
        }
        listOfNotNull(
            capability?.message?.takeIf { it.isNotBlank() }?.let { "5G band patch: $it" },
            capability?.patchedMccs?.takeIf { it.isNotEmpty() }?.let { "Countries added: ${it.joinToString(", ")}" },
            carrier?.message?.takeIf { it.isNotBlank() }?.let { "Carrier fix: $it" },
        ).forEach { Text(it, style = IosType.Footnote, color = IosColors.secondaryLabel) }
    }
}

private fun confirmTitle(action: FiveGFixAction) = when (action) {
    FiveGFixAction.AUTO -> "Fix 5G on this device?"
    FiveGFixAction.CARRIER_PATCH -> "Install the carrier database fix?"
    FiveGFixAction.CAPABILITY_PATCH -> "Install the 5G band patch?"
    FiveGFixAction.BOTH_PATCHES -> "Install both patches?"
    FiveGFixAction.REMOVE_CARRIER_PATCH -> "Remove the carrier database fix?"
    FiveGFixAction.REMOVE_CAPABILITY_PATCH -> "Remove the 5G band patch?"
    FiveGFixAction.REBOOT -> "Reboot now?"
    FiveGFixAction.REATTACH -> "Re-attach to the network?"
    FiveGFixAction.SA_TRIAL -> "Test standalone 5G?"
    FiveGFixAction.SA_RESTORE -> "Put your network setting back?"
    FiveGFixAction.RESTART_MODEM -> "Restart the modem?"
}

private fun confirmButton(action: FiveGFixAction) = when (action) {
    FiveGFixAction.AUTO -> "Fix 5G"
    FiveGFixAction.REBOOT -> "Reboot"
    FiveGFixAction.REATTACH -> "Re-attach"
    FiveGFixAction.SA_TRIAL -> "Start the test"
    FiveGFixAction.SA_RESTORE -> "Restore"
    FiveGFixAction.RESTART_MODEM -> "Restart"
    FiveGFixAction.REMOVE_CARRIER_PATCH, FiveGFixAction.REMOVE_CAPABILITY_PATCH -> "Remove"
    else -> "Install"
}

private fun confirmText(action: FiveGFixAction, ui: FiveGFixUiState): String {
    val plan = ui.plan
    val country = ui.plmn?.take(3) ?: "this SIM's country"
    return when (action) {
        FiveGFixAction.AUTO -> buildString {
            if (!ui.device.hasTensorModemTools) {
                append("This turns on VoLTE, VoNR, the LTE+ icon and 5G NSA + SA for this SIM, ")
                append("and adds 5G to the network-type policy only if it is missing there. ")
                append("It changes nothing in the modem. Undo in Controls restores the previous network-type and 5G settings.")
                return@buildString
            }
            append("This turns on VoLTE, VoNR, the LTE+ icon, LTE+ and 5G NSA + SA for this SIM. Undo in Controls restores the previous settings.")
            if (ui.rootMode && plan != null) {
                if (plan.needsCarrierPatch) append("\n\nIt also installs the original carrier database fix.")
                if (plan.needsCapabilityPatch) append("\n\nThis phone hides its 5G bands, so it also installs the 5G band patch for MCC $country.")
                if (plan.needsCarrierPatch || plan.needsCapabilityPatch) {
                    append(" These are systemless modules you can remove here; the modem reads them after a reboot.")
                }
            }
        }
        FiveGFixAction.CARRIER_PATCH ->
            "Installs the original systemless cfg.db fix. Reboot afterwards. You can remove it here."
        FiveGFixAction.CAPABILITY_PATCH ->
            "Adds MCC $country to the modem's 5G capability profile with a systemless module. Verified on the Pixel 10 Pro XL in Sri Lanka; elsewhere it is a test. Reboot afterwards. You can remove it here."
        FiveGFixAction.BOTH_PATCHES ->
            "Installs the original carrier database fix and the 5G band patch for MCC $country. Reboot afterwards. You can remove them here."
        FiveGFixAction.REMOVE_CARRIER_PATCH -> "The stock carrier database returns after the next reboot."
        FiveGFixAction.REMOVE_CAPABILITY_PATCH -> "The stock capability table returns after the next reboot."
        FiveGFixAction.REBOOT -> "The phone restarts now so the modem loads the patches. Save anything open first."
        FiveGFixAction.REATTACH ->
            "Turns airplane mode on for 10 seconds and off again so the modem registers with the new settings. " +
                "Calls and data stop for that time. If it fails half way, the app turns airplane mode off again."
        FiveGFixAction.SA_TRIAL ->
            "For about a minute this sets the SIM to 5G only. A phone that can use standalone 5G here registers on it; " +
                "if it cannot, calls and mobile data stop until the test ends, then everything comes back. " +
                "Run Fix 5G first, and do not start this if you may need to call in the next few minutes.\n\n" +
                "Your current setting is saved first and put back afterwards, and a timer in a shell of its own " +
                "restores it even if this app is closed. If a restore ever fails: Settings, SIM cards & mobile networks, " +
                "your SIM, Preferred network type, then the 5G/4G/3G/2G (automatic) entry."
        FiveGFixAction.SA_RESTORE ->
            "Writes back the network-type setting this SIM had before the standalone test, and reads it back to confirm."
        FiveGFixAction.RESTART_MODEM ->
            "Restarts the phone's modem through Android's own telephony service, the same call as `cmd phone restart-modem`. " +
                "The modem starts again and picks its carrier profile for the SIM from scratch. Calls and mobile data are down " +
                "for about half a minute, and an emergency call cannot be made in that time. Nothing is written to the modem."
    }
}
