package dev.bluehouse.enablevolte.pages

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.bluehouse.enablevolte.AppLinks
import dev.bluehouse.enablevolte.BuildConfig
import dev.bluehouse.enablevolte.CarrierModer
import dev.bluehouse.enablevolte.ImsStatusBarController
import dev.bluehouse.enablevolte.PrivilegeManager
import dev.bluehouse.enablevolte.PrivilegeMode
import dev.bluehouse.enablevolte.R
import dev.bluehouse.enablevolte.WhatsNewStore
import dev.bluehouse.enablevolte.components.BrandBlue
import dev.bluehouse.enablevolte.components.BuiltBy
import dev.bluehouse.enablevolte.components.Chevron
import dev.bluehouse.enablevolte.components.ClearSwitch
import dev.bluehouse.enablevolte.components.ContentCard
import dev.bluehouse.enablevolte.components.GroupCard
import dev.bluehouse.enablevolte.components.GroupLabel
import dev.bluehouse.enablevolte.components.IconRowDivider
import dev.bluehouse.enablevolte.components.IconTile
import dev.bluehouse.enablevolte.components.IosColors
import dev.bluehouse.enablevolte.components.ListRow
import dev.bluehouse.enablevolte.components.NnMark
import dev.bluehouse.enablevolte.components.PageEnd
import dev.bluehouse.enablevolte.components.RowValue
import dev.bluehouse.enablevolte.components.WhatsNewDialog
import dev.bluehouse.enablevolte.ui.icons.AppIcons
import dev.bluehouse.enablevolte.ui.theme.IosType

private const val GITHUB_PROFILE = "https://github.com/barrylk"
private const val FACEBOOK_PROFILE = "https://www.facebook.com/nirmalafromslk/"
private const val WEBSITE = "https://nirmala.is-a.dev/"
private const val LINKEDIN = "https://linkedin.com/in/nadeejanirmala"
private const val UPSTREAM_PROJECT = "https://github.com/kyujin-cho/pixel-volte-patch"
private const val MODEM_PATCH_REFERENCE = "https://github.com/vchikalkin/Pixel-Modem-Fix"
private const val GPL = "https://www.gnu.org/licenses/gpl-3.0.html"

/** The Pixel IMS 5G root and 5G guide (firmware, rooting, Play Integrity, Fix 5G). */
const val GUIDE_URL = "https://barrylk.github.io/pixel-ims-5g-guide/"

@Composable
fun About() {
    val context = LocalContext.current
    var showCurrentChangelog by rememberSaveable { mutableStateOf(false) }
    var statusIndicatorsEnabled by rememberSaveable { mutableStateOf(ImsStatusBarController.isEnabled(context)) }
    val currentChangelog = remember { WhatsNewStore.currentChangelog() }
    val open: (String) -> Unit = { AppLinks.open(context, it) }

    Column(
        modifier = Modifier.padding(horizontal = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Brand: the NN mark, the product and its maker.
        ContentCard {
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                NnMark(width = 132.dp)
                Spacer(Modifier.height(16.dp))
                Text(
                    buildAnnotatedString {
                        append("Pixel IMS ")
                        withStyle(SpanStyle(color = BrandBlue)) { append("5G") }
                    },
                    style = IosType.Title1,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(4.dp))
                BuiltBy()
                Spacer(Modifier.height(8.dp))
                Text(
                    "Version ${BuildConfig.VERSION_NAME} · IMS, 5G and radio tools for Google Tensor Pixels",
                    style = IosType.Footnote,
                    color = IosColors.secondaryLabel,
                    textAlign = TextAlign.Center,
                )
            }
        }

        GroupLabel("Guide")
        GroupCard {
            ListRow(
                "Root & 5G guide",
                subtitle = "Find your firmware, root with Magisk or KernelSU Next, check Play Integrity and set up 5G",
                onClick = { open(GUIDE_URL) },
                leading = { IconTile(AppIcons.MenuBook, IosColors.blue) },
            ) { Icon(AppIcons.ExternalLink, null, tint = IosColors.tertiaryLabel) }
        }

        GroupLabel(stringResource(R.string.privileged_access))
        GroupCard {
            ListRow(
                stringResource(R.string.current_access_mode),
                leading = { IconTile(AppIcons.AdminPanelSettings, IosColors.indigo) },
            ) {
                RowValue(
                    PrivilegeManager.selectedMode(context)?.name?.lowercase()?.replaceFirstChar { it.uppercase() }
                        ?: stringResource(R.string.not_selected),
                )
            }
            IconRowDivider()
            ListRow(
                stringResource(R.string.change_access_mode),
                onClick = {
                    PrivilegeManager.clearMode(context)
                    (context as? Activity)?.recreate()
                },
                leading = { IconTile(AppIcons.Refresh, IosColors.gray) },
            ) { Chevron() }
        }

        GroupLabel(stringResource(R.string.status_bar_indicators))
        GroupCard {
            ListRow(
                stringResource(R.string.status_bar_indicators_toggle),
                subtitle = stringResource(R.string.status_bar_indicators_description),
                leading = { IconTile(AppIcons.Signal, IosColors.green) },
            ) {
                ClearSwitch(statusIndicatorsEnabled, {
                    statusIndicatorsEnabled = it
                    val subscriptionIds =
                        if (PrivilegeManager.activeMode == PrivilegeMode.ROOT && PrivilegeManager.isRootReady()) {
                            runCatching { CarrierModer(context).subscriptions.map { s -> s.subscriptionId }.toIntArray() }
                                .getOrDefault(intArrayOf())
                        } else {
                            intArrayOf()
                        }
                    ImsStatusBarController.setEnabled(context, it, subscriptionIds)
                })
            }
        }

        GroupLabel(stringResource(R.string.developer))
        GroupCard {
            ListRow("Website", subtitle = "nirmala.is-a.dev", onClick = { open(WEBSITE) }, leading = { IconTile(AppIcons.Globe, IosColors.blue) }) { Chevron() }
            IconRowDivider()
            ListRow("GitHub", subtitle = "barrylk", onClick = { open(GITHUB_PROFILE) }, leading = { IconTile(AppIcons.Github, Color(0xFF24292F)) }) { Chevron() }
            IconRowDivider()
            ListRow("Facebook", subtitle = "nirmalafromslk", onClick = { open(FACEBOOK_PROFILE) }, leading = { IconTile(AppIcons.Facebook, Color(0xFF1877F2)) }) { Chevron() }
            IconRowDivider()
            ListRow("LinkedIn", subtitle = "nadeejanirmala", onClick = { open(LINKEDIN) }, leading = { IconTile(AppIcons.Linkedin, Color(0xFF0A66C2)) }) { Chevron() }
            IconRowDivider()
            ListRow(
                stringResource(R.string.report_bug),
                onClick = { open(AppLinks.ISSUES_URL) },
                leading = { IconTile(AppIcons.Bug, IosColors.red) },
            ) { Chevron() }
        }

        SupportSections()

        GroupLabel(stringResource(R.string.version_section))
        GroupCard {
            ListRow(stringResource(R.string.installed_version), leading = { IconTile(AppIcons.Package, IosColors.gray) }) {
                RowValue(BuildConfig.VERSION_NAME)
            }
            currentChangelog?.let {
                IconRowDivider()
                ListRow(
                    stringResource(R.string.view_whats_new, it.version),
                    onClick = { showCurrentChangelog = true },
                    leading = { IconTile(AppIcons.AutoAwesome, IosColors.orange) },
                ) { Chevron() }
            }
        }

        GroupLabel(stringResource(R.string.credits))
        GroupCard {
            ListRow(
                "Pixel IMS / pixel-volte-patch",
                subtitle = stringResource(R.string.upstream_credit),
                onClick = { open(UPSTREAM_PROJECT) },
            ) { Chevron() }
            IconRowDivider()
            ListRow(
                "Tensor cfg.db research",
                subtitle = stringResource(R.string.modem_patch_credit),
                onClick = { open(MODEM_PATCH_REFERENCE) },
            ) { Chevron() }
            IconRowDivider()
            ListRow(
                stringResource(R.string.license),
                subtitle = "GNU General Public License v3.0 · Icons: Lucide (ISC)",
                onClick = { open(GPL) },
            ) { Chevron() }
        }
        Text(
            stringResource(R.string.unofficial_notice),
            style = IosType.Footnote,
            color = IosColors.secondaryLabel,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        PageEnd()
    }
    if (showCurrentChangelog) {
        currentChangelog?.let { WhatsNewDialog(changelog = it, onDismiss = { showCurrentChangelog = false }) }
    }
}
