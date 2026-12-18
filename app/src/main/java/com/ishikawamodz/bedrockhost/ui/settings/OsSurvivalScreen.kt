package com.ishikawamodz.bedrockhost.ui.settings

import android.content.Context
import android.os.Build
import android.os.PowerManager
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import com.ishikawamodz.bedrockhost.runtime.ArtifactManifest
import com.ishikawamodz.bedrockhost.service.ServerAutomationController
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.SystemSettingsHelper
import com.ishikawamodz.bedrockhost.ui.components.copyToClipboard
import com.ishikawamodz.bedrockhost.ui.components.formatBytes

@Composable
fun OsSurvivalScreen(
    viewModel: OsSurvivalViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSetupWizard: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val sustainedSupported = remember(context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        pm?.isSustainedPerformanceModeSupported == true
    }

    LaunchedEffect(Unit) {
        viewModel.refreshSystemStatus(context)
    }

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemStatus(context)
    }

    OsSurvivalContent(
        state = state,
        sdkVersion = Build.VERSION.SDK_INT,
        sustainedPerformanceSupported = sustainedSupported,
        onOpenBatterySettings = { SystemSettingsHelper.openBatteryOptimizationSettings(context) },
        onOpenNotificationSettings = { SystemSettingsHelper.openAppNotificationSettings(context) },
        onOpenDndPolicySettings = { SystemSettingsHelper.openNotificationPolicyAccessSettings(context) },
        onOpenDeveloperOptions = { SystemSettingsHelper.openDeveloperOptions(context) },
        onCopyCommand = { label, cmd ->
            if (copyToClipboard(context, label, cmd)) {
                onShowMessage("Copied $label")
            }
        },
        onToggleLeanHostMode = viewModel::setLeanHostModeEnabled,
        onToggleAutoOledOnStart = viewModel::setAutoOledOnServerStart,
        onToggleSustainedPerformance = viewModel::setSustainedPerformancePreferred,
        onToggleFocusPriorityMode = viewModel::setFocusPriorityModeEnabled,
        onToggleFocusAutoDnd = viewModel::setFocusAutoDndEnabled,
        onToggleRootPriorityBoost = viewModel::setRootPriorityBoostEnabled,
        onTestRootAccess = viewModel::testRootAccess,
        onToggleRootPinBigCores = viewModel::setRootPinBigCoresEnabled,
        onToggleRootTrimBackgroundApps = viewModel::setRootTrimBackgroundAppsEnabled,
        onToggleRootPerformanceGovernor = viewModel::setRootPerformanceGovernorEnabled,
        onSelectScheduledBackupHours = viewModel::setScheduledHotBackupIntervalHours,
        onSelectAutoStopIdleMinutes = viewModel::setAutoStopIdleMinutes,
        onOpenSetupWizard = onOpenSetupWizard,
        onOpenDiagnostics = onOpenDiagnostics,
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
    sustainedPerformanceSupported: Boolean = false,
    onOpenDndPolicySettings: () -> Unit = {},
    onToggleLeanHostMode: (Boolean) -> Unit = {},
    onToggleAutoOledOnStart: (Boolean) -> Unit = {},
    onToggleSustainedPerformance: (Boolean) -> Unit = {},
    onToggleFocusPriorityMode: (Boolean) -> Unit = {},
    onToggleFocusAutoDnd: (Boolean) -> Unit = {},
    onToggleRootPriorityBoost: (Boolean) -> Unit = {},
    onTestRootAccess: () -> Unit = {},
    onToggleRootPinBigCores: (Boolean) -> Unit = {},
    onToggleRootTrimBackgroundApps: (Boolean) -> Unit = {},
    onToggleRootPerformanceGovernor: (Boolean) -> Unit = {},
    onSelectScheduledBackupHours: (Int) -> Unit = {},
    onSelectAutoStopIdleMinutes: (Int) -> Unit = {},
    onOpenSetupWizard: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {},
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

        item(key = "host-tuning-card") {
            SectionCard {
                Text(
                    text = "Host Tuning",
                    style = MaterialTheme.typography.titleMedium,
                    color = BedrockColors.TextPrimary,
                )
                HostTuningSwitchRow(
                    title = "Lean Host Mode",
                    subtitle = "Reduces in-app UI overhead while hosting by pausing Dashboard hardware telemetry & mini live output and slowing Console updates to 500 ms. Automatically prefers Sustained Performance in OLED mode (when supported).",
                    checked = state.leanHostModeEnabled,
                    onCheckedChange = onToggleLeanHostMode,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HostTuningSwitchRow(
                    title = "Auto-enter OLED Mode on Start",
                    subtitle = "Opens pitch-black OLED Desk Host Mode automatically when starting a server (auto-blacks out after 6s).",
                    checked = state.autoOledOnServerStart,
                    onCheckedChange = onToggleAutoOledOnStart,
                )
                if (sustainedPerformanceSupported) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    HostTuningSwitchRow(
                        title = "Sustained Performance Mode",
                        subtitle = "Requests Android's sustained thermal window hint during OLED Desk Host sessions.",
                        checked = state.sustainedPerformancePreferred,
                        onCheckedChange = onToggleSustainedPerformance,
                    )
                }
            }
        }

        item(key = "focus-priority-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Focus & Priority Mode",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    StatusPill(
                        text = if (state.focusPriorityModeEnabled) "Armed" else "Off",
                        containerColor = if (state.focusPriorityModeEnabled) {
                            BedrockColors.OnlineContainer
                        } else {
                            BedrockColors.GraphiteElevated
                        },
                        borderColor = if (state.focusPriorityModeEnabled) {
                            BedrockColors.StatusOnline
                        } else {
                            BedrockColors.GraphiteBorder
                        },
                        textColor = if (state.focusPriorityModeEnabled) {
                            BedrockColors.StatusOnline
                        } else {
                            BedrockColors.TextSecondary
                        },
                    )
                }

                HostTuningSwitchRow(
                    title = "Focus Mode",
                    subtitle = "Activates Lean Host optimizations plus optional Auto-DND and Root OS priority actions while hosting.",
                    checked = state.focusPriorityModeEnabled,
                    onCheckedChange = onToggleFocusPriorityMode,
                )

                if (!state.focusPriorityModeEnabled) {
                    Text(
                        text = "Enable Focus Mode above to activate Auto-DND and Root tuning options.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                HostTuningSwitchRow(
                    title = "Auto-DND",
                    subtitle = "Silences distractions while BDS is running and restores your previous Do Not Disturb state on stop.",
                    checked = state.focusAutoDndEnabled,
                    enabled = state.focusPriorityModeEnabled,
                    onCheckedChange = onToggleFocusAutoDnd,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiveStatusBadge(
                        text = if (state.status.dndAccessGranted) "DND Access Granted" else "DND Access Needed",
                        ok = state.status.dndAccessGranted,
                    )
                    OutlinedButton(onClick = onOpenDndPolicySettings) {
                        Text(
                            text = if (state.status.dndAccessGranted) "Settings" else "Grant",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                HostTuningSwitchRow(
                    title = "Root OS Priority Boost",
                    subtitle = "Optional su boost: renice -10, ionice, oom_score_adj -200 on PRoot/Box64/BDS. Zero su calls unless enabled or tested.",
                    checked = state.rootPriorityBoostEnabled,
                    enabled = state.focusPriorityModeEnabled,
                    onCheckedChange = onToggleRootPriorityBoost,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val rootStatusLabel = when {
                        state.isTestingRoot -> "Testing su…"
                        state.rootProbeResult == true -> "Root Verified (uid=0)"
                        state.rootProbeResult == false -> "Root Unavailable"
                        else -> "Not Tested"
                    }
                    StatusPill(
                        text = rootStatusLabel,
                        containerColor = when (state.rootProbeResult) {
                            true -> BedrockColors.OnlineContainer
                            false -> BedrockColors.WarningContainer
                            null -> BedrockColors.GraphiteElevated
                        },
                        borderColor = when (state.rootProbeResult) {
                            true -> BedrockColors.StatusOnline
                            false -> BedrockColors.StatusWarning
                            null -> BedrockColors.GraphiteBorder
                        },
                        textColor = when (state.rootProbeResult) {
                            true -> BedrockColors.StatusOnline
                            false -> BedrockColors.StatusWarning
                            null -> BedrockColors.TextSecondary
                        },
                    )
                    OutlinedButton(
                        onClick = onTestRootAccess,
                        enabled = !state.isTestingRoot,
                    ) {
                        Text(
                            text = if (state.isTestingRoot) "Testing…" else "Test Root",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                AnimatedVisibility(visible = state.rootPriorityBoostEnabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        HostTuningSwitchRow(
                            title = "Pin Big Cores",
                            subtitle = "Pins server threads to performance cores on devices with 4+ big cores (automatically skipped on 2-big-core chips so chunk workers keep all cores).",
                            checked = state.rootPinBigCoresEnabled,
                            enabled = state.focusPriorityModeEnabled,
                            onCheckedChange = onToggleRootPinBigCores,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        HostTuningSwitchRow(
                            title = "Trim Background Apps",
                            subtitle = "Runs 'am kill-all' once on server start to reclaim cached background RAM.",
                            checked = state.rootTrimBackgroundAppsEnabled,
                            enabled = state.focusPriorityModeEnabled,
                            onCheckedChange = onToggleRootTrimBackgroundApps,
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                HostTuningSwitchRow(
                    title = "Lock CPU Governor (performance)",
                    subtitle = "Optional su lock: pins CPU clocks at max while hosting and restores prior governor on stop (independent of Priority Boost). Recommended with active cooling.",
                    checked = state.rootPerformanceGovernorEnabled,
                    enabled = state.focusPriorityModeEnabled,
                    onCheckedChange = onToggleRootPerformanceGovernor,
                )
            }
        }

        item(key = "server-automation-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Automation",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!state.selectedServerName.isNullOrBlank()) {
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            text = state.selectedServerName,
                            containerColor = BedrockColors.GraphiteElevated,
                            borderColor = BedrockColors.GraphiteBorder,
                            textColor = BedrockColors.TextSecondary,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Scheduled Hot Backup",
                        style = MaterialTheme.typography.titleSmall,
                        color = BedrockColors.TextPrimary,
                    )
                    Text(
                        text = "Runs a BDS hot backup on interval only when players have joined since the last backup.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.TextSecondary,
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = ServerAutomationController.SCHEDULED_BACKUP_HOUR_PRESETS,
                            key = { hours -> "backup-$hours" },
                        ) { hours ->
                            FilterChip(
                                selected = state.scheduledHotBackupIntervalHours == hours,
                                onClick = { onSelectScheduledBackupHours(hours) },
                                label = {
                                    Text(
                                        text = if (hours == 0) "Off" else "${hours}h",
                                        style = BedrockNumericStyles.labelNumeric,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                },
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Idle Auto-Stop",
                        style = MaterialTheme.typography.titleSmall,
                        color = BedrockColors.TextPrimary,
                    )
                    Text(
                        text = "Gracefully stops the server after staying empty with 0 online players.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.TextSecondary,
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = ServerAutomationController.AUTO_STOP_IDLE_MINUTE_PRESETS,
                            key = { minutes -> "idle-$minutes" },
                        ) { minutes ->
                            FilterChip(
                                selected = state.autoStopIdleMinutes == minutes,
                                onClick = { onSelectAutoStopIdleMinutes(minutes) },
                                label = {
                                    Text(
                                        text = if (minutes == 0) "Off" else "${minutes}m",
                                        style = BedrockNumericStyles.labelNumeric,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }

        item(key = "container-runtime-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Container Runtime",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    LiveStatusBadge(
                        text = if (state.isRuntimeReady) "Ready" else "Not Installed",
                        ok = state.isRuntimeReady,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Ubuntu ${ArtifactManifest.ROOTFS_VERSION} Rootfs + Box64",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                    Text(
                        text = formatBytes(state.rootfsFootprintBytes),
                        style = BedrockNumericStyles.bodyNumeric,
                        color = BedrockColors.TextPrimary,
                    )
                }
                Text(
                    text = state.box64VersionSummary,
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenSetupWizard,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = "Re-run Setup Wizard",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenDiagnostics,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Diagnostics,
                            contentDescription = "Diagnostics",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Diagnostics",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HostTuningSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    val contentAlpha = if (enabled) 1f else 0.48f
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = BedrockColors.TextPrimary.copy(alpha = contentAlpha),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = BedrockColors.TextSecondary.copy(alpha = contentAlpha),
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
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
