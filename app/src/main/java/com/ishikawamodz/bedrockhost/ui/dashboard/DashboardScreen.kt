package com.ishikawamodz.bedrockhost.ui.dashboard

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.service.ConsoleLine
import com.ishikawamodz.bedrockhost.service.ConsoleLineTag
import com.ishikawamodz.bedrockhost.service.KillCause
import com.ishikawamodz.bedrockhost.service.WatchdogDecision
import com.ishikawamodz.bedrockhost.ui.components.ActionBanner
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.CompactInlineBanner
import com.ishikawamodz.bedrockhost.ui.components.CopyAddressPill
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.SystemSettingsHelper
import com.ishikawamodz.bedrockhost.ui.components.copyToClipboard
import com.ishikawamodz.bedrockhost.ui.components.formatUptimeCompact
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    consoleSnapshotsFlow: Flow<List<ConsoleLine>>,
    contentPadding: PaddingValues,
    onShowRuntimeSetup: () -> Unit,
    onNavigateToConsole: () -> Unit,
    onNavigateToVersions: () -> Unit,
    onNavigateToConfig: () -> Unit,
    onNavigateToNetwork: () -> Unit,
    onNavigateToOsSurvival: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onAutoEnterOled: () -> Unit = {},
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
        consoleSnapshotsFlow = consoleSnapshotsFlow,
        contentPadding = contentPadding,
        onStartClick = {
            viewModel.startSelectedServer(
                context = context,
                onNeedsRuntimeSetup = onShowRuntimeSetup,
                onNeedsBdsVersion = onNavigateToVersions,
                onAutoEnterOled = onAutoEnterOled,
            )
        },
        onStopClick = { viewModel.stopActiveServer(context) },
        onRestartClick = { viewModel.restartSelectedServer(context) },
        onCopyAddressClick = {
            if (state.isCopyableAddress &&
                copyToClipboard(context, "Bedrock Server Address", state.activeAddress)
            ) {
                onShowMessage("Copied ${state.activeAddress}")
            }
        },
        onNavigateToConsole = onNavigateToConsole,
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
            if (state.isLeanHostActive) {
                LeanHostTelemetryPausedCard()
            } else {
                HardwareTelemetryCard(telemetryFlow = viewModel.telemetryFlow)
            }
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
    consoleSnapshotsFlow: Flow<List<ConsoleLine>> = emptyFlow(),
    onNavigateToConsole: () -> Unit = {},
) {
    val selected = state.selectedServer
    val activeRunning = state.activeSelectedServerIsRunningOrStarting

    val heroBorderColor = when (state.statusKind) {
        DashboardStatusKind.ONLINE -> BedrockColors.StatusOnline.copy(alpha = 0.50f)
        DashboardStatusKind.PREPARING,
        DashboardStatusKind.STARTING,
        -> BedrockColors.CobaltAccent.copy(alpha = 0.65f)
        DashboardStatusKind.FAILED,
        DashboardStatusKind.CRASH_HALTED,
        -> BedrockColors.StatusError.copy(alpha = 0.60f)
        DashboardStatusKind.DEGRADED_NO_SECCOMP,
        DashboardStatusKind.STOPPING,
        -> BedrockColors.StatusWarning.copy(alpha = 0.55f)
        DashboardStatusKind.STOPPED -> BedrockColors.CobaltAccent.copy(alpha = 0.30f)
    }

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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!state.isRuntimeReady) {
            item(key = "banner-runtime-setup") {
                CompactInlineBanner(
                    title = "Runtime setup required",
                    subtitle = "Ubuntu rootfs + Box64 v0.4.4 needed",
                    accentColor = BedrockColors.CobaltAccent,
                    actionLabel = "Setup",
                    onAction = onShowRuntimeSetup,
                )
            }
        } else if (selected != null && !state.bdsBinaryInstalled) {
            item(key = "banner-bds-missing") {
                CompactInlineBanner(
                    title = "No BDS installed",
                    subtitle = "Install a Bedrock release into ${selected.name}",
                    accentColor = BedrockColors.StatusWarning,
                    actionLabel = "Versions",
                    onAction = onNavigateToVersions,
                )
            }
        }

        if (!state.notificationsEnabled) {
            item(key = "banner-notifications-disabled") {
                CompactInlineBanner(
                    title = "Notifications disabled",
                    subtitle = "Enable to keep foreground hosting visible",
                    accentColor = BedrockColors.StatusWarning,
                    actionLabel = if (onRequestNotificationPermission != null) "Enable" else "Settings",
                    onAction = onRequestNotificationPermission ?: onOpenNotificationSettings,
                )
            }
        }

        state.lanIpDrift?.let { drift ->
            item(key = "banner-lan-drift") {
                ActionBanner(
                    title = "Wi-Fi IPv4 Changed",
                    message = "LAN IPv4 drifted from ${drift.previousLanIp} to ${drift.currentLanIp}. Update your router port forward target to keep Port Forward reachable.",
                    containerColor = BedrockColors.WarningContainer,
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
                    is WatchdogDecision.RecoverSigsegv -> {
                        val failedCode = (state.runtimeState.serverState as? ServerState.Failed)?.exitCode
                        ActionBanner(
                            title = if (failedCode == 1) {
                                "BDS CrashReporter Exit Detected"
                            } else {
                                "SIGSEGV (Exit 139) Detected"
                            },
                            message = "Box64 DynaCache was wiped and SAFE preset is armed for one recovery launch.",
                            containerColor = BedrockColors.WarningContainer,
                            borderColor = BedrockColors.StatusWarning,
                            primaryActionLabel = "Retry in SAFE Mode",
                            onPrimaryAction = onRetrySigsegvSafe,
                            onDismiss = onDismissRecovery,
                        )
                    }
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
                        containerColor = BedrockColors.WarningContainer,
                        borderColor = BedrockColors.StatusWarning,
                        onDismiss = onDismissRecovery,
                    )
                }
            }
        }

        item(key = "server-control-card") {
            SectionCard(
                containerColor = BedrockColors.GraphiteElevated,
                borderColor = heroBorderColor,
                contentPadding = PaddingValues(18.dp),
                verticalSpacing = 12.dp,
            ) {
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = state.serverSubtitle,
                            style = BedrockNumericStyles.labelNumeric,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    DashboardStatusPill(kind = state.statusKind)
                }

                val srvState = state.runtimeState.serverState
                val showSelectedRuntimeDetails = !state.anotherServerIsRunning && (
                    srvState is ServerState.Preparing ||
                        srvState is ServerState.Starting ||
                        srvState is ServerState.Stopping ||
                        srvState is ServerState.Running ||
                        srvState is ServerState.Failed
                    )

                if (showSelectedRuntimeDetails) {
                    when (srvState) {
                        is ServerState.Preparing -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = srvState.step,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ServerState.Starting -> {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Text(
                                text = "Starting Box64 + bedrock_server…",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ServerState.Stopping -> {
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
                        is ServerState.Running -> {
                            if (state.runtimeState.acceptingClients || state.runtimeState.signalingReady) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (state.runtimeState.acceptingClients) {
                                        StatusPill(
                                            text = "Accepting Clients",
                                            containerColor = BedrockColors.OnlineContainer,
                                            borderColor = BedrockColors.StatusOnline,
                                            textColor = BedrockColors.StatusOnline,
                                        )
                                    }
                                    if (state.runtimeState.signalingReady) {
                                        StatusPill(
                                            text = "Signaling Signed In",
                                            containerColor = BedrockColors.CobaltMuted,
                                            borderColor = BedrockColors.CobaltAccent,
                                        )
                                    }
                                }
                            }
                        }
                        is ServerState.Failed -> {
                            Text(
                                text = srvState.reason,
                                style = MaterialTheme.typography.bodyMedium,
                                color = BedrockColors.StatusError,
                            )
                        }
                        ServerState.Stopped -> Unit
                    }

                    if (srvState is ServerState.Preparing ||
                        srvState is ServerState.Starting ||
                        srvState is ServerState.Running ||
                        srvState is ServerState.Failed
                    ) {
                        LiveMetadataStrip(
                            serverState = srvState,
                            selected = selected,
                            state = state,
                        )
                        if (!state.isLeanHostActive) {
                            MiniLiveOutputWell(
                                consoleSnapshotsFlow = consoleSnapshotsFlow,
                                onNavigateToConsole = onNavigateToConsole,
                            )
                        }
                    }
                }

                if (state.anotherServerIsRunning) {
                    Text(
                        text = "Another server (${state.runtimeState.activeServer?.name}) is currently active.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }

                if (activeRunning) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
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
                                maxLines = 1,
                                softWrap = false,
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
                            Text(
                                text = "Restart",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                } else {
                    Button(
                        onClick = onStartClick,
                        enabled = selected != null && !state.anotherServerIsRunning,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Play,
                            contentDescription = "Start",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Start Server",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        item(key = "copy-address-pill") {
            CopyAddressPill(
                addressText = state.activeAddress,
                subtitle = state.activeAddressSubtitle,
                onCopyClick = onCopyAddressClick,
                copyEnabled = state.isCopyableAddress,
            )
        }

        item(key = "hardware-telemetry-card") {
            telemetryCard()
        }
    }
}

@Composable
private fun LiveMetadataStrip(
    serverState: ServerState,
    selected: ServerInstance?,
    state: DashboardUiState,
) {
    val startedAt = (serverState as? ServerState.Running)?.startedAtEpochMs
    var nowMs by remember(startedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    if (startedAt != null) {
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(lifecycleOwner, startedAt) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    nowMs = System.currentTimeMillis()
                    delay(15_000L)
                }
            }
        }
    }

    val uptimeText = if (startedAt != null) {
        formatUptimeCompact((nowMs - startedAt).coerceAtLeast(0L))
    } else {
        "—"
    }
    val playersText = if (serverState is ServerState.Running) {
        "${serverState.onlinePlayers}/${serverState.maxPlayers}"
    } else {
        "0/—"
    }
    val effectivePreset = state.runtimeState.presetOverride ?: selected?.box64Preset
    val presetName = effectivePreset?.displayName ?: Box64Preset.BALANCED.displayName
    val degradedSeccomp = (state.diagnostics?.isDegradedNoSeccomp == true) ||
        state.persistedSelfCheckDegradedNoSeccomp ||
        state.serverSettings.forceNoSeccomp
    val engineMetadataLine = formatDashboardEngineMetadata(
        presetDisplayName = presetName,
        isRootChrootActive = state.isRootChrootActive,
        degradedNoSeccomp = degradedSeccomp,
    )
    val portText = ":${selected?.ipv4Port ?: 19132}"

    Surface(
        color = BedrockColors.TerminalWell,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Uptime $uptimeText • Players $playersText",
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Port $portText",
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.CobaltAccent,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Text(
                text = engineMetadataLine,
                style = BedrockNumericStyles.labelNumeric,
                color = BedrockColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val EMPTY_TIMESTAMP_BDS_LINE_REGEX = Regex(
    """^\[\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}:\d{3}\s+[A-Z]+\]$""",
)

fun filterMeaningfulMiniLogLines(
    lines: List<ConsoleLine>,
    maxLines: Int = 3,
): List<ConsoleLine> {
    if (lines.isEmpty() || maxLines <= 0) return emptyList()
    val meaningful = lines.filter { line ->
        val trimmed = line.text.trim()
        trimmed.isNotEmpty() &&
            !EMPTY_TIMESTAMP_BDS_LINE_REGEX.matches(trimmed) &&
            !trimmed.all { ch ->
                ch == '#' || ch == '=' || ch == '-' || ch == '*' || ch == '_' || ch == ' '
            }
    }
    return if (meaningful.isNotEmpty()) {
        meaningful.takeLast(maxLines)
    } else {
        lines.takeLast(maxLines)
    }
}

@Composable
private fun MiniLiveOutputWell(
    consoleSnapshotsFlow: Flow<List<ConsoleLine>>,
    onNavigateToConsole: () -> Unit,
) {
    val lines by consoleSnapshotsFlow.collectAsStateWithLifecycle(
        initialValue = emptyList(),
        minActiveState = Lifecycle.State.RESUMED,
    )
    val tailLines = remember(lines) { filterMeaningfulMiniLogLines(lines, maxLines = 3) }

    Surface(
        color = BedrockColors.TerminalWell,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onNavigateToConsole),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Live Output",
                    style = MaterialTheme.typography.labelMedium,
                    color = BedrockColors.TextSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = "Open Console ›",
                    style = MaterialTheme.typography.labelMedium,
                    color = BedrockColors.CobaltAccent,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            if (tailLines.isEmpty()) {
                Text(
                    text = "Waiting for server log output…",
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                tailLines.forEach { entry ->
                    val lineColor = when (entry.tag) {
                        ConsoleLineTag.HOST -> BedrockColors.CobaltAccent
                        ConsoleLineTag.SCRIPTING -> BedrockColors.ScriptingBlue
                        ConsoleLineTag.ERROR -> BedrockColors.StatusError
                        ConsoleLineTag.SERVER_STARTED,
                        ConsoleLineTag.ACCEPTING_CLIENTS,
                        ConsoleLineTag.PLAYER_JOIN,
                        -> BedrockColors.StatusOnline
                        else -> BedrockColors.TextPrimary
                    }
                    Text(
                        text = entry.text,
                        style = BedrockNumericStyles.labelNumeric,
                        color = lineColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
            Triple(BedrockColors.OnlineContainer, BedrockColors.StatusOnline, BedrockColors.StatusOnline)
        DashboardStatusKind.DEGRADED_NO_SECCOMP,
        DashboardStatusKind.STOPPING,
        -> Triple(BedrockColors.WarningContainer, BedrockColors.StatusWarning, BedrockColors.StatusWarning)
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
