package com.ishikawamodz.bedrockhost.ui.settings

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    onOpenBatterySettings: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onCopyCommand: (label: String, command: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = state.status
    val allPassed = status.passedVerifiableChecksCount == status.totalVerifiableChecksCount

    var recentsExpanded by remember { mutableStateOf(false) }
    var shizukuExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "os-summary-header") {
            SectionCard(
                containerColor = if (allPassed) BedrockColors.OnlineContainer else BedrockColors.GraphiteElevated,
                borderColor = if (allPassed) BedrockColors.StatusOnline.copy(alpha = 0.5f) else null,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "OS Survival",
                        style = MaterialTheme.typography.headlineMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        text = "${status.passedVerifiableChecksCount}/${status.totalVerifiableChecksCount} Passed",
                        containerColor = if (allPassed) BedrockColors.OnlineContainer else BedrockColors.CobaltMuted,
                        borderColor = if (allPassed) BedrockColors.StatusOnline else BedrockColors.CobaltAccent,
                        textColor = if (allPassed) BedrockColors.StatusOnline else BedrockColors.TextPrimary,
                    )
                }
                Text(
                    text = "${status.passedVerifiableChecksCount} of ${status.totalVerifiableChecksCount} verifiable checks passed",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BedrockColors.TextPrimary,
                )
                Text(
                    text = "System states are verified live on every resume.",
                    style = MaterialTheme.typography.labelMedium,
                    color = BedrockColors.TextSecondary,
                )
            }
        }

        item(key = "os-battery-card") {
            LiveCheckCard(
                title = "1. Unrestricted Battery",
                badgeText = if (status.batteryUnrestricted) "Unrestricted" else "Optimized",
                badgeOk = status.batteryUnrestricted,
                description = "Allow Bedrock Host to ignore battery optimizations so HyperOS, MIUI, OneUI, or Pixel Doze never suspends BDS when the screen is locked.",
                actionLabel = if (status.batteryUnrestricted) "Battery Settings" else "Fix in Settings",
                usePrimaryAction = !status.batteryUnrestricted,
                onAction = onOpenBatterySettings,
            )
        }

        item(key = "os-notifications-card") {
            LiveCheckCard(
                title = "2. Foreground Notifications",
                badgeText = if (status.notificationsEnabled) "Enabled" else "Disabled",
                badgeOk = status.notificationsEnabled,
                description = "Required so Android displays the persistent hosting foreground service notification without silently demoting the process.",
                actionLabel = if (status.notificationsEnabled) "Notification Settings" else "Enable",
                usePrimaryAction = !status.notificationsEnabled,
                onAction = onOpenNotificationSettings,
            )
        }

        item(key = "os-ppk-card") {
            val (ppkBadge, ppkOk) = when (status.ppkStatus) {
                PpkCheckStatus.NOT_NEEDED -> "Not Needed (<Android 12)" to true
                PpkCheckStatus.DISABLED_SAFE -> "Disabled (Safe)" to true
                PpkCheckStatus.DEFAULT_CHECK_MANUALLY -> "Default (Check PPK)" to false
                PpkCheckStatus.CHECK_MANUALLY -> "Check Manually" to false
            }

            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "3. Child Process Restrictions / PPK",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    LiveStatusBadge(text = ppkBadge, ok = ppkOk)
                }

                val extraNote = if (sdkVersion >= Build.VERSION_CODES.S) {
                    "Android 12–16's Phantom Process Killer terminates PRoot/Box64 with exit 137. " +
                        "Android hides device_config from normal apps unless the settings put global flag below is also applied. " +
                        "Reboot after running; on Android 14+, disabling Developer Options resets the toggle."
                } else {
                    "Android versions below 12 do not enforce Phantom Process Killer limits."
                }
                Text(
                    text = extraNote,
                    style = MaterialTheme.typography.bodyMedium,
                    color = BedrockColors.TextSecondary,
                )

                if (sdkVersion >= Build.VERSION_CODES.S) {
                    Surface(
                        color = BedrockColors.TerminalWell,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = OsSurvivalViewModel.ADB_PPK_COMMAND,
                            style = BedrockNumericStyles.labelNumeric.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            ),
                            color = BedrockColors.TextPrimary,
                            modifier = Modifier.padding(10.dp),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onOpenDeveloperOptions,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "Developer Options",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onCopyCommand("ADB PPK command", OsSurvivalViewModel.ADB_PPK_COMMAND)
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = BedrockIcons.Copy,
                                contentDescription = "Copy ADB",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Copy ADB",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        item(key = "os-recents-guide-card") {
            SectionCard(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { recentsExpanded = !recentsExpanded },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Lock App in Recents (HyperOS / MIUI / OEM)",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (recentsExpanded) "Tap to collapse" else "Tap to expand manual OEM guide",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        text = "Manual (OEM)",
                        containerColor = BedrockColors.GraphiteElevated,
                        borderColor = BedrockColors.GraphiteBorder,
                        textColor = BedrockColors.TextSecondary,
                    )
                }
                AnimatedVisibility(visible = recentsExpanded) {
                    Text(
                        text = "Open Android Recents, long-press or swipe down on the Bedrock Host card, and tap the Lock icon. This prevents HyperOS/MIUI/ColorOS memory cleaners from killing the host when clearing recent tasks.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                }
            }
        }

        item(key = "os-shizuku-guide-card") {
            SectionCard(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .clickable { shizukuExpanded = !shizukuExpanded },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Shizuku Setup (No-PC)",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (shizukuExpanded) "Tap to collapse" else "Tap for Wireless Debugging shell steps",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        text = if (status.shizukuInstalled) "Installed" else "Not Installed",
                        containerColor = if (status.shizukuInstalled) {
                            BedrockColors.OnlineContainer
                        } else {
                            BedrockColors.GraphiteElevated
                        },
                        borderColor = if (status.shizukuInstalled) {
                            BedrockColors.StatusOnline
                        } else {
                            BedrockColors.GraphiteBorder
                        },
                        textColor = if (status.shizukuInstalled) {
                            BedrockColors.StatusOnline
                        } else {
                            BedrockColors.TextSecondary
                        },
                    )
                }
                AnimatedVisibility(visible = shizukuExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Without a PC, pair Shizuku with Wireless Debugging in Developer Options and run the shell command below inside a Shizuku terminal (e.g., aShell), then reboot:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = BedrockColors.TextSecondary,
                        )
                        Surface(
                            color = BedrockColors.TerminalWell,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = OsSurvivalViewModel.SHIZUKU_PPK_COMMAND,
                                style = BedrockNumericStyles.labelNumeric.copy(
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = BedrockColors.TextPrimary,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                onCopyCommand("Shizuku shell command", OsSurvivalViewModel.SHIZUKU_PPK_COMMAND)
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = BedrockIcons.Copy,
                                contentDescription = "Copy",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Copy",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveCheckCard(
    title: String,
    badgeText: String,
    badgeOk: Boolean,
    description: String,
    actionLabel: String,
    usePrimaryAction: Boolean,
    onAction: () -> Unit,
) {
    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = BedrockColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            LiveStatusBadge(text = badgeText, ok = badgeOk)
        }
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = BedrockColors.TextSecondary,
        )
        if (usePrimaryAction) {
            Button(
                onClick = onAction,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = actionLabel,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        } else {
            OutlinedButton(
                onClick = onAction,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = actionLabel,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun LiveStatusBadge(
    text: String,
    ok: Boolean,
) {
    val bg: Color = if (ok) BedrockColors.OnlineContainer else BedrockColors.WarningContainer
    val border: Color = if (ok) BedrockColors.StatusOnline else BedrockColors.StatusWarning
    val textColor: Color = if (ok) BedrockColors.StatusOnline else BedrockColors.StatusWarning
    StatusPill(
        text = text,
        containerColor = bg,
        borderColor = border,
        textColor = textColor,
    )
}
