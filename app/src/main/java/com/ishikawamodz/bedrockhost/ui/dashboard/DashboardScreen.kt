package com.ishikawamodz.bedrockhost.ui.dashboard

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.service.KillCause
import com.ishikawamodz.bedrockhost.service.WatchdogDecision
import com.ishikawamodz.bedrockhost.ui.components.ActionBanner
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.CopyAddressPill
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.SystemSettingsHelper
import com.ishikawamodz.bedrockhost.ui.components.copyToClipboard
import com.ishikawamodz.bedrockhost.ui.components.formatClockTime

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    contentPadding: PaddingValues,
    onShowRuntimeSetup: () -> Unit,
    onOpenDiagnosticsSheet: () -> Unit,
    onOpenOledMode: () -> Unit,
    onNavigateToVersions: () -> Unit,
    onNavigateToConfig: () -> Unit,
    onNavigateToNetwork: () -> Unit,
    onNavigateToOsSurvival: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshNotificationStatus(context)
        if (!granted) {
            SystemSettingsHelper.openAppNotificationSettings(context)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LaunchedEffect(state.selectedServer?.id) {
        viewModel.refreshEnvironment(context)
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshEnvironment(context)
    }

    DashboardContent(
        state = state,
        contentPadding = contentPadding,
        onStartClick = {
            viewModel.startSelectedServer(
                context = context,
                onNeedsRuntimeSetup = onShowRuntimeSetup,
                onNeedsBdsVersion = onNavigateToVersions,
            )
        },
        onStopClick = { viewModel.stopActiveServer(context) },
        onRestartClick = { viewModel.restartSelectedServer(context) },
        onCopyAddressClick = {
            if (copyToClipboard(context, "Bedrock Server Address", state.activeAddress)) {
                onShowMessage("Copied ${state.activeAddress}")
            }
        },
        onOpenOledMode = onOpenOledMode,
        onOpenDiagnostics = {
            viewModel.refreshDiagnostics()
            onOpenDiagnosticsSheet()
        },
        onShowRuntimeSetup = onShowRuntimeSetup,
        onNavigateToVersions = onNavigateToVersions,
        onOpenNotificationSettings = {
            SystemSettingsHelper.openAppNotificationSettings(context)
        },
        onRequestNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            { notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        } else {
            null
        },
        onAcknowledgeLanDrift = viewModel::acknowledgeLanIpDrift,
        onNavigateToNetwork = onNavigateToNetwork,
        onNavigateToConfig = onNavigateToConfig,
        onNavigateToOsSurvival = onNavigateToOsSurvival,
        onRetrySigsegvSafe = { viewModel.retrySigsegvInSafeMode(context) },
        onClearWatchdogHalt = viewModel::clearWatchdogHalt,
        onDismissRecovery = viewModel::dismissRecoveryBanner,
        telemetryCard = {
            HardwareTelemetryCard(telemetryFlow = viewModel.telemetryFlow)
        },
        modifier = modifier,
    )
}

@Composable
fun DashboardContent(
    state: DashboardUiState,
    contentPadding: PaddingValues,
    onStartClick: () -> Unit,
    onStopClick: () -> Unit,
    onRestartClick: () -> Unit,
    onCopyAddressClick: () -> Unit,
    onOpenOledMode: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onShowRuntimeSetup: () -> Unit,
    onNavigateToVersions: () -> Unit,
    onOpenNotificationSettings: () -> Unit,
    onRequestNotificationPermission: (() -> Unit)?,
    onAcknowledgeLanDrift: () -> Unit,
    onNavigateToNetwork: () -> Unit,
    onNavigateToConfig: () -> Unit,
    onNavigateToOsSurvival: () -> Unit,
    onRetrySigsegvSafe: () -> Unit,
    onClearWatchdogHalt: () -> Unit,
    onDismissRecovery: () -> Unit,
    telemetryCard: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = state.selectedServer
    val activeRunning = state.activeSelectedServerIsRunningOrStarting

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(contentPadding),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = contentPadding.calculateTopPadding() + 12.dp,
            bottom = contentPadding.calculateBottomPadding() + 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (!state.isRuntimeReady) {
            item(key = "banner-runtime-setup") {
                ActionBanner(
                    title = "Runtime Setup Required",
                    message = "Download and verify Ubuntu 24.04 ARM64 rootfs + Box64 v0.4.4 to host BDS.",
                    containerColor = BedrockColors.CobaltMuted.copy(alpha = 0.45f),
                    borderColor = BedrockColors.CobaltAccent,
                    primaryActionLabel = "Setup Runtime",
                    onPrimaryAction = onShowRuntimeSetup,
                )
            }
        } else if (selected != null && !state.bdsBinaryInstalled) {
            item(key = "banner-bds-missing") {
                ActionBanner(
                    title = "Bedrock Server Not Installed",
                    message = "Install an official or archived BDS release into ${selected.name} before starting.",
                    containerColor = BedrockColors.GraphiteElevated,
                    borderColor = BedrockColors.StatusWarning,
                    primaryActionLabel = "Open Versions",
                    onPrimaryAction = onNavigateToVersions,
                )
            }
        }

        if (!state.notificationsEnabled) {
            item(key = "banner-notifications-disabled") {
                ActionBanner(
                    title = "Notifications Disabled",
                    message = "Android 13+ hides foreground hosting status when notifications are off, increasing background kill risk.",
                    containerColor = BedrockColors.GraphiteElevated,
                    borderColor = BedrockColors.StatusWarning,
                    primaryActionLabel = "Notification Settings",
                    onPrimaryAction = onOpenNotificationSettings,
                    secondaryActionLabel = if (onRequestNotificationPermission != null) "Request" else null,
                    onSecondaryAction = onRequestNotificationPermission,
                )
            }
        }

        state.lanIpDrift?.let { drift ->
            item(key = "banner-lan-drift") {
                ActionBanner(
                    title = "Wi-Fi IPv4 Changed",
                    message = "LAN IPv4 drifted from ${drift.previousLanIp} to ${drift.currentLanIp}. Update your router port forward target to keep Port Forward reachable.",
                    containerColor = BedrockColors.GraphiteElevated,
                    borderColor = BedrockColors.StatusWarning,
                    primaryActionLabel = "Update Baseline",
                    onPrimaryAction = onAcknowledgeLanDrift,
                    secondaryActionLabel = "Network",
                    onSecondaryAction = onNavigateToNetwork,
                    onDismiss = onAcknowledgeLanDrift,
                )
            }
        }

        state.runtimeState.pendingRecovery?.let { recovery ->
            item(key = "banner-watchdog") {
                when (recovery) {
                    is WatchdogDecision.Halt -> ActionBanner(
                        title = "Crash Halted",
                        message = recovery.reason,
                        containerColor = BedrockColors.StatusErrorContainer,
                        borderColor = BedrockColors.StatusError,
                        primaryActionLabel = "Reset Watchdog",
                        onPrimaryAction = onClearWatchdogHalt,
                    )
                    is WatchdogDecision.RecoverSigsegv -> ActionBanner(
                        title = "SIGSEGV (Exit 139) Detected",
                        message = "Box64 DynaCache was wiped and SAFE preset is armed for one recovery launch.",
                        containerColor = BedrockColors.GraphiteElevated,
                        borderColor = BedrockColors.StatusWarning,
                        primaryActionLabel = "Retry in SAFE Mode",
                        onPrimaryAction = onRetrySigsegvSafe,
                        onDismiss = onDismissRecovery,
                    )
                    is WatchdogDecision.NotifySigkill -> ActionBanner(
                        title = "Server Killed (Exit 137)",
                        message = recovery.guidance,
                        containerColor = BedrockColors.StatusErrorContainer,
                        borderColor = BedrockColors.StatusError,
                        primaryActionLabel = if (recovery.cause == KillCause.LOW_MEMORY_LMKD) {
                            "Config & Preset"
                        } else {
                            "OS Survival Guide"
                        },
                        onPrimaryAction = if (recovery.cause == KillCause.LOW_MEMORY_LMKD) {
                            onNavigateToConfig
                        } else {
                            onNavigateToOsSurvival
                        },
                        onDismiss = onDismissRecovery,
                    )
                    is WatchdogDecision.RecordCrash -> ActionBanner(
                        title = "Abnormal Exit (${recovery.exitCode})",
                        message = recovery.message,
                        containerColor = BedrockColors.GraphiteElevated,
                        borderColor = BedrockColors.StatusWarning,
                        onDismiss = onDismissRecovery,
                    )
                }
            }
        }

        item(key = "server-control-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = selected?.name ?: "No Server Selected",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val versionTag = selected?.serverVersion?.takeIf { it.isNotBlank() }
                            ?: if (state.bdsBinaryInstalled) "installed" else "no BDS installed"
                        Text(
                            text = "BDS $versionTag • ${selected?.box64Preset?.displayName ?: "Balanced"}",
                            style = BedrockNumericStyles.labelNumeric,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    DashboardStatusPill(kind = state.statusKind)
                }

                when (val srvState = state.runtimeState.serverState) {
                    is ServerState.Preparing -> {
                        if (!state.anotherServerIsRunning) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = srvState.step,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ServerState.Starting -> {
                        if (!state.anotherServerIsRunning) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = "Starting PRoot + Box64 + bedrock_server…",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    ServerState.Stopping -> {
                        if (!state.anotherServerIsRunning) {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth(),
                                color = BedrockColors.StatusWarning,
                            )
                            Text(
                                text = "Sending graceful 'stop' command and flushing world data…",
                                style = MaterialTheme.typography.labelMedium,
                                color = BedrockColors.StatusWarning,
                            )
                        }
                    }
                    is ServerState.Running -> {
                        if (!state.anotherServerIsRunning) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Players ${srvState.onlinePlayers}/${srvState.maxPlayers}",
                                    style = BedrockNumericStyles.bodyNumeric,
                                    color = BedrockColors.TextPrimary,
                                )
                                Text(
                                    text = "PID ${srvState.pid} • Started ${formatClockTime(srvState.startedAtEpochMs)}",
                                    style = BedrockNumericStyles.labelNumeric,
                                    color = BedrockColors.TextSecondary,
                                )
                            }
                            if (state.runtimeState.acceptingClients || state.runtimeState.signalingReady) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (state.runtimeState.acceptingClients) {
                                        StatusPill(
                                            text = "Accepting Clients",
                                            containerColor = BedrockColors.GraphiteElevated,
                                            borderColor = BedrockColors.StatusOnline,
                                        )
                                    }
                                    if (state.runtimeState.signalingReady) {
                                        StatusPill(
                                            text = "Signaling Signed In",
                                            containerColor = BedrockColors.GraphiteElevated,
                                            borderColor = BedrockColors.CobaltAccent,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is ServerState.Failed -> {
                        if (!state.anotherServerIsRunning) {
                            Text(
                                text = srvState.reason,
                                style = MaterialTheme.typography.bodyMedium,
                                color = BedrockColors.StatusError,
                            )
                        }
                    }
                    ServerState.Stopped -> Unit
                }

                if (state.anotherServerIsRunning) {
                    Text(
                        text = "Another server (${state.runtimeState.activeServer?.name}) is currently active.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (activeRunning) {
                        Button(
                            onClick = onStopClick,
                            enabled = state.runtimeState.serverState !is ServerState.Stopping,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = BedrockColors.StatusErrorContainer,
                                contentColor = BedrockColors.TextPrimary,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = BedrockIcons.Stop,
                                contentDescription = "Stop",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (state.runtimeState.serverState is ServerState.Stopping) {
                                    "Stopping…"
                                } else {
                                    "Stop"
                                },
                            )
                        }
                        OutlinedButton(
                            onClick = onRestartClick,
                            enabled = state.runtimeState.serverState is ServerState.Running,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = BedrockIcons.Restart,
                                contentDescription = "Restart",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Restart")
                        }
                    } else {
                        Button(
                            onClick = onStartClick,
                            enabled = selected != null && !state.anotherServerIsRunning,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = BedrockIcons.Play,
                                contentDescription = "Start",
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Start Server")
                        }
                    }

                    OutlinedButton(
                        onClick = onOpenOledMode,
                        border = BorderStroke(1.dp, BedrockColors.GraphiteBorder),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.OledMoon,
                            contentDescription = "OLED Mode",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("OLED")
                    }
                }
            }
        }

        item(key = "copy-address-pill") {
            CopyAddressPill(
                addressText = state.activeAddress,
                subtitle = state.activeAddressSubtitle,
                onCopyClick = onCopyAddressClick,
            )
        }

        item(key = "hardware-telemetry-card") {
            telemetryCard()
        }

        item(key = "runtime-diagnostics-entry") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Runtime & Diagnostics",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val diag = state.diagnostics
                    Text(
                        text = when {
                            diag == null -> "Unprobed"
                            diag.isDegradedNoSeccomp -> "No Seccomp"
                            diag.isHostReady -> "PRoot + Box64 Ready"
                            else -> "Setup Pending"
                        },
                        style = BedrockNumericStyles.labelNumeric,
                        color = BedrockColors.TextSecondary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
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
                        Text("Diagnostics")
                    }
                    OutlinedButton(
                        onClick = onShowRuntimeSetup,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(if (state.isRuntimeReady) "Verify Setup" else "Runtime Setup")
                    }
                }
            }
        }
    }
}

@Composable
private fun DashboardStatusPill(kind: DashboardStatusKind) {
    val (bg, border, text) = when (kind) {
        DashboardStatusKind.STOPPED ->
            Triple(BedrockColors.GraphiteElevated, BedrockColors.GraphiteBorder, BedrockColors.TextSecondary)
        DashboardStatusKind.PREPARING,
        DashboardStatusKind.STARTING,
        -> Triple(BedrockColors.CobaltMuted, BedrockColors.CobaltAccent, BedrockColors.TextPrimary)
        DashboardStatusKind.ONLINE ->
            Triple(BedrockColors.GraphiteElevated, BedrockColors.StatusOnline, BedrockColors.StatusOnline)
        DashboardStatusKind.DEGRADED_NO_SECCOMP,
        DashboardStatusKind.STOPPING,
        -> Triple(BedrockColors.GraphiteElevated, BedrockColors.StatusWarning, BedrockColors.StatusWarning)
        DashboardStatusKind.CRASH_HALTED,
        DashboardStatusKind.FAILED,
        -> Triple(BedrockColors.StatusErrorContainer, BedrockColors.StatusError, BedrockColors.TextPrimary)
    }
    StatusPill(
        text = kind.label,
        containerColor = bg,
        borderColor = border,
        textColor = text,
    )
}
