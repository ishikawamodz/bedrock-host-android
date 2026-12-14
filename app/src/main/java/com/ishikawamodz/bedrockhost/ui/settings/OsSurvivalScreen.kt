package com.ishikawamodz.bedrockhost.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.SystemSettingsHelper
import com.ishikawamodz.bedrockhost.ui.components.copyToClipboard

@Composable
fun OsSurvivalScreen(
    viewModel: OsSurvivalViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.refreshSystemStatus(context)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemStatus(context)
    }

    OsSurvivalContent(
        state = state,
        sdkVersion = Build.VERSION.SDK_INT,
        onToggleItem = viewModel::toggleChecklistItem,
        onOpenBatterySettings = { SystemSettingsHelper.openBatteryOptimizationSettings(context) },
        onOpenNotificationSettings = { SystemSettingsHelper.openAppNotificationSettings(context) },
        onOpenDeveloperOptions = { SystemSettingsHelper.openDeveloperOptions(context) },
        onCopyCommand = { label, cmd ->
            if (copyToClipboard(context, label, cmd)) {
                onShowMessage("Copied $label")
            }
        },
        modifier = modifier,
    )
}

@Composable
fun OsSurvivalContent(
    state: OsSurvivalUiState,
    sdkVersion: Int,
    onToggleItem: (String, Boolean) -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onCopyCommand: (label: String, command: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "os-battery-card") {
            ChecklistCard(
                title = "1. Unrestricted Battery Usage",
                badgeText = if (state.batteryUnrestricted) "Unrestricted" else "Check OEM Settings",
                badgeOk = state.batteryUnrestricted,
                checked = state.batteryUnrestricted ||
                    OsSurvivalViewModel.ITEM_BATTERY in state.completedItems,
                onCheckedChange = { onToggleItem(OsSurvivalViewModel.ITEM_BATTERY, it) },
                description = "Set Bedrock Host to 'Unrestricted' (disable MIUI/HyperOS/OneUI adaptive battery throttling) so Android does not freeze the server process when screen is off.",
                primaryActionLabel = "Open Battery Settings",
                onPrimaryAction = onOpenBatterySettings,
            )
        }

        item(key = "os-recents-lock-card") {
            ChecklistCard(
                title = "2. Lock App in Recents (HyperOS / MIUI / OEM)",
                badgeText = if (OsSurvivalViewModel.ITEM_RECENTS_LOCK in state.completedItems) "Done" else "Recommended",
                badgeOk = OsSurvivalViewModel.ITEM_RECENTS_LOCK in state.completedItems,
                checked = OsSurvivalViewModel.ITEM_RECENTS_LOCK in state.completedItems,
                onCheckedChange = { onToggleItem(OsSurvivalViewModel.ITEM_RECENTS_LOCK, it) },
                description = "Open Android Recents, long-press or swipe down on Bedrock Host, and tap the Lock icon. Prevents aggressive OEM cleaners from killing hosting when clearing recent apps.",
            )
        }

        item(key = "os-ppk-card") {
            ChecklistCard(
                title = "3. Disable Child Process Restrictions (Android 12–16)",
                badgeText = if (OsSurvivalViewModel.ITEM_PPK in state.completedItems) {
                    "Configured"
                } else if (sdkVersion >= Build.VERSION_CODES.S) {
                    "Prevents Exit 137"
                } else {
                    "Android 12+"
                },
                badgeOk = OsSurvivalViewModel.ITEM_PPK in state.completedItems,
                checked = OsSurvivalViewModel.ITEM_PPK in state.completedItems,
                onCheckedChange = { onToggleItem(OsSurvivalViewModel.ITEM_PPK, it) },
                description = "Android's Phantom Process Killer (PPK) terminates PRoot/Box64 with SIGKILL (exit 137) under CPU load. In Developer Options enable 'Disable child process restrictions' (Android 14+), or apply via ADB:",
                commandPreview = OsSurvivalViewModel.ADB_PPK_COMMAND,
                primaryActionLabel = "Developer Options",
                onPrimaryAction = onOpenDeveloperOptions,
                secondaryActionLabel = "Copy ADB Command",
                onSecondaryAction = {
                    onCopyCommand("ADB PPK command", OsSurvivalViewModel.ADB_PPK_COMMAND)
                },
            )
        }

        item(key = "os-shizuku-card") {
            ChecklistCard(
                title = "4. Optional On-Device Shizuku PPK Setup",
                badgeText = if (OsSurvivalViewModel.ITEM_SHIZUKU in state.completedItems) "Done" else "No-PC Option",
                badgeOk = OsSurvivalViewModel.ITEM_SHIZUKU in state.completedItems,
                checked = OsSurvivalViewModel.ITEM_SHIZUKU in state.completedItems,
                onCheckedChange = { onToggleItem(OsSurvivalViewModel.ITEM_SHIZUKU, it) },
                description = "Without a PC, pair Shizuku via Wireless Debugging in Developer Options and run the shell command below in an elevated Shizuku terminal (e.g. aShell):",
                commandPreview = OsSurvivalViewModel.SHIZUKU_PPK_COMMAND,
                primaryActionLabel = "Copy Shell Command",
                onPrimaryAction = {
                    onCopyCommand("Shizuku shell command", OsSurvivalViewModel.SHIZUKU_PPK_COMMAND)
                },
            )
        }

        item(key = "os-notifications-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "5. Foreground Notifications (Android 13+)",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                        )
                        Text(
                            text = "Required to keep hosting status visible in the notification shade.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    StatusPill(
                        text = if (state.notificationsEnabled) "Enabled" else "Disabled",
                        containerColor = BedrockColors.GraphiteElevated,
                        borderColor = if (state.notificationsEnabled) {
                            BedrockColors.StatusOnline
                        } else {
                            BedrockColors.StatusWarning
                        },
                    )
                }
                OutlinedButton(
                    onClick = onOpenNotificationSettings,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Open Notification Settings")
                }
            }
        }
    }
}

@Composable
private fun ChecklistCard(
    title: String,
    badgeText: String,
    badgeOk: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String,
    commandPreview: String? = null,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = checked,
                    onCheckedChange = onCheckedChange,
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = BedrockColors.TextPrimary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            StatusPill(
                text = badgeText,
                containerColor = BedrockColors.GraphiteElevated,
                borderColor = if (badgeOk) BedrockColors.StatusOnline else BedrockColors.GraphiteBorder,
            )
        }

        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = BedrockColors.TextSecondary,
        )

        if (!commandPreview.isNullOrBlank()) {
            Surface(
                color = BedrockColors.GraphiteBase,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    text = commandPreview,
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextPrimary,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        if (primaryActionLabel != null && onPrimaryAction != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onPrimaryAction,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(primaryActionLabel)
                }
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    OutlinedButton(
                        onClick = onSecondaryAction,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Copy,
                            contentDescription = secondaryActionLabel,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(secondaryActionLabel)
                    }
                }
            }
        }
    }
}
