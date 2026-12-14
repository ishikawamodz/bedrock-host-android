package com.ishikawamodz.bedrockhost.ui.network

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fitInside
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.WindowInsetsRulers
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.network.NetworkAddressClassifier
import com.ishikawamodz.bedrockhost.network.PlayitTunnelMode
import com.ishikawamodz.bedrockhost.ui.components.ActionBanner
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill

@Composable
fun NetworkScreen(
    viewModel: NetworkViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val playitLogs by viewModel.playitRecentLogsFlow.collectAsStateWithLifecycle()
    val serverId = state.selectedServer?.id

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LaunchedEffect(serverId) {
        viewModel.refreshForSelectedServer()
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshForSelectedServer()
    }

    NetworkScreenContent(
        state = state,
        playitLogs = playitLogs,
        onSelectMode = viewModel::selectNetworkMode,
        onSetFixedUdpEnabled = viewModel::setFixedUdpMappingEnabled,
        onUpdateFixedUdpDraft = viewModel::updateFixedUdpDraft,
        onApplyFixedUdp = viewModel::applyFixedUdpMapping,
        onUpdatePublicAddressDraft = viewModel::updatePublicAddressDraft,
        onSavePublicAddressOverride = { viewModel.savePublicAddressOverride() },
        onUseDetectedPublicIp = viewModel::savePublicAddressOverride,
        onProbeLocalJoin = viewModel::probeLocalJoinEndpoint,
        onCheckPublicReachability = viewModel::checkPublicIpAndReachability,
        onDownloadPlayit = viewModel::downloadPlayitBinary,
        onUpdatePlayitSecretDraft = viewModel::updatePlayitSecretDraft,
        onSavePlayitSecret = viewModel::savePlayitSecret,
        onClearPlayitSecret = viewModel::clearPlayitSecret,
        onSelectPlayitTunnelMode = viewModel::selectPlayitTunnelMode,
        onSetAutoStartPlayitOnBoot = viewModel::setAutoStartPlayitOnBoot,
        onUpdatePlayitPublicAddressDraft = viewModel::updatePlayitPublicAddressDraft,
        onSavePlayitPublicAddress = viewModel::savePlayitPublicAddress,
        onUpdatePlayitUdpRangeDraft = viewModel::updatePlayitUdpRangeDraft,
        onApplyDualTunnelMapping = viewModel::applyDualTunnelUdpMapping,
        onStartPlayit = viewModel::startPlayitTunnel,
        onStopPlayit = viewModel::stopPlayitTunnel,
        modifier = modifier,
    )
}

@Composable
fun NetworkScreenContent(
    state: NetworkUiState,
    playitLogs: List<Pair<Long, String>>,
    onSelectMode: (NetworkMode) -> Unit,
    onSetFixedUdpEnabled: (Boolean) -> Unit,
    onUpdateFixedUdpDraft: (String, String, String) -> Unit,
    onApplyFixedUdp: () -> Unit,
    onUpdatePublicAddressDraft: (String) -> Unit,
    onSavePublicAddressOverride: () -> Unit,
    onUseDetectedPublicIp: (String) -> Unit,
    onProbeLocalJoin: () -> Unit,
    onCheckPublicReachability: () -> Unit,
    onDownloadPlayit: () -> Unit,
    onUpdatePlayitSecretDraft: (String) -> Unit,
    onSavePlayitSecret: () -> Unit,
    onClearPlayitSecret: () -> Unit,
    onSelectPlayitTunnelMode: (PlayitTunnelMode) -> Unit,
    onSetAutoStartPlayitOnBoot: (Boolean) -> Unit,
    onUpdatePlayitPublicAddressDraft: (String) -> Unit,
    onSavePlayitPublicAddress: () -> Unit,
    onUpdatePlayitUdpRangeDraft: (String) -> Unit,
    onApplyDualTunnelMapping: () -> Unit,
    onStartPlayit: () -> Unit,
    onStopPlayit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeMode = state.selectedServer?.networkMode ?: NetworkMode.LAN_ONLY
    val port = state.selectedServer?.ipv4Port ?: 19132
    val networkPresentation = NetworkAddressClassifier.describeActiveNetwork(state.activeNetwork, port)

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .fitInside(WindowInsetsRulers.Ime.current),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "network-mode-selector") {
            SectionCard {
                Text(
                    text = "Transport & Networking Mode",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = networkPresentation.summaryLine,
                    style = BedrockNumericStyles.labelNumeric,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                networkPresentation.advisoryNote?.let { advisory ->
                    Text(
                        text = advisory,
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    val modes = listOf(
                        NetworkMode.LAN_ONLY to "LAN Only",
                        NetworkMode.PORT_FORWARD to "Port Fwd",
                        NetworkMode.PLAYIT to "Playit.gg",
                    )
                    modes.forEachIndexed { index, (mode, label) ->
                        SegmentedButton(
                            selected = activeMode == mode,
                            onClick = { onSelectMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = modes.size,
                            ),
                        ) {
                            Text(
                                text = label,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        when (activeMode) {
            NetworkMode.LAN_ONLY -> {
                item(key = "lan-only-panel") {
                    SectionCard {
                        Text(
                            text = "LAN Only Hosting",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                        )
                        Text(
                            text = if (networkPresentation.isWifiLanReady) {
                                "Devices on the same Wi-Fi network can join directly via ${state.activeNetwork.ipv4}:$port. No router port forwarding or external tunnel daemon is used."
                            } else {
                                "LAN Only hosting requires a standard Wi-Fi connection. Switch to Wi-Fi for local LAN play, or select Playit.gg to host over cellular/CGNAT."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                }
            }

            NetworkMode.PORT_FORWARD -> {
                item(key = "pf-nethernet-guide") {
                    SectionCard(
                        containerColor = BedrockColors.CobaltMuted.copy(alpha = 0.25f),
                        borderColor = BedrockColors.CobaltAccent,
                    ) {
                        Text(
                            text = "BDS 26.60+ NetherNet Port Forward Guide",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                        )
                        val routerTarget = if (networkPresentation.isWifiLanReady) {
                            state.activeNetwork.ipv4
                        } else {
                            "connect Wi-Fi & set static DHCP"
                        }
                        Text(
                            text = "• Mode applies transport=nethernet & server-port=$port.\n" +
                                "• Forward BOTH TCP $port (/v1/join signaling) and UDP $port on your router to your phone's DHCP-reserved LAN IP ($routerTarget).\n" +
                                "• Leave server-udp-ports unset by default unless you map a custom external UDP port range.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                }

                item(key = "pf-join-health") {
                    val health = state.joinEndpointHealth
                    SectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Local /v1/join Endpoint",
                                style = MaterialTheme.typography.titleMedium,
                                color = BedrockColors.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            StatusPill(
                                text = when {
                                    health == null -> "Unchecked"
                                    health.isReady -> "Ready (${health.httpStatusCode ?: 200})"
                                    health.tcpReachable -> "Listening (${health.httpStatusCode ?: "TCP"})"
                                    else -> "Offline"
                                },
                                containerColor = BedrockColors.GraphiteElevated,
                                borderColor = when {
                                    health?.isReady == true -> BedrockColors.StatusOnline
                                    health?.tcpReachable == true -> BedrockColors.StatusWarning
                                    else -> BedrockColors.GraphiteBorder
                                },
                            )
                        }
                        Text(
                            text = "Probes http://127.0.0.1:$port/v1/join paired with BDS 'Accepting clients' output.",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.TextSecondary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedButton(
                                onClick = onProbeLocalJoin,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = "Probe /v1/join",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Button(
                                onClick = onCheckPublicReachability,
                                enabled = !state.isCheckingReachability,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (state.isCheckingReachability) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(
                                    text = "Check Public IP",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        state.publicReachabilityReport?.let { report ->
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            val localIpKind = if (report.activeNetwork.isWifiLanCapable) "LAN" else "Device"
                            Text(
                                text = "Public IP: ${report.publicIp ?: "Lookup failed"} • $localIpKind: ${report.lanIp ?: "none"}",
                                style = BedrockNumericStyles.bodyNumeric,
                                color = BedrockColors.TextPrimary,
                            )
                            report.errorMessage?.let { err ->
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BedrockColors.StatusError,
                                )
                            }
                            report.publicIp?.let { ip ->
                                OutlinedButton(
                                    onClick = { onUseDetectedPublicIp(ip) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text("Use $ip:$port for Copy Address Pill")
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = state.publicAddressDraft,
                                onValueChange = onUpdatePublicAddressDraft,
                                label = { Text("Public IP / Host for Copy Pill") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = onSavePublicAddressOverride) {
                                Text(
                                    text = "Save",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                item(key = "pf-fixed-udp") {
                    SectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Fixed UDP Mapping (Optional)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = BedrockColors.TextPrimary,
                                )
                                Text(
                                    text = "Sets server-udp-ports=<numeric-ip>:<ext>:<int>. Rejects DNS names to avoid Bedrock error 'Door'.",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BedrockColors.TextSecondary,
                                )
                            }
                            Switch(
                                checked = state.serverSettings.fixedUdpMappingEnabled,
                                onCheckedChange = onSetFixedUdpEnabled,
                            )
                        }

                        if (state.serverSettings.fixedUdpMappingEnabled) {
                            OutlinedTextField(
                                value = state.fixedUdpIpDraft,
                                onValueChange = { ip ->
                                    onUpdateFixedUdpDraft(ip, state.fixedUdpExtDraft, state.fixedUdpIntDraft)
                                },
                                label = { Text("Numeric IPv4 or IPv6 literal") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = state.fixedUdpExtDraft,
                                    onValueChange = { ext ->
                                        onUpdateFixedUdpDraft(state.fixedUdpIpDraft, ext, state.fixedUdpIntDraft)
                                    },
                                    label = { Text("External range") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = state.fixedUdpIntDraft,
                                    onValueChange = { internal ->
                                        onUpdateFixedUdpDraft(state.fixedUdpIpDraft, state.fixedUdpExtDraft, internal)
                                    },
                                    label = { Text("Internal range") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            state.fixedUdpValidationError?.let { err ->
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BedrockColors.StatusError,
                                )
                            }
                            Button(
                                onClick = onApplyFixedUdp,
                                enabled = state.fixedUdpValidationError == null && state.fixedUdpIpDraft.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Validate & Apply server-udp-ports")
                            }
                        }
                    }
                }
            }

            NetworkMode.PLAYIT -> {
                item(key = "playit-binary-card") {
                    SectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Playit.gg Agent (playitd v2.1.0)",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = BedrockColors.TextPrimary,
                                )
                                Text(
                                    text = "Static ARM64 binary downloaded on demand & SHA-256 verified.",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BedrockColors.TextSecondary,
                                )
                            }
                            StatusPill(
                                text = if (state.playitBinaryInstalled) "Installed" else "Not Installed",
                                containerColor = BedrockColors.GraphiteElevated,
                                borderColor = if (state.playitBinaryInstalled) {
                                    BedrockColors.StatusOnline
                                } else {
                                    BedrockColors.StatusWarning
                                },
                            )
                        }
                        if (!state.playitBinaryInstalled) {
                            Button(
                                onClick = onDownloadPlayit,
                                enabled = !state.isDownloadingPlayit,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (state.isDownloadingPlayit) "Downloading playitd…" else "Download playitd")
                            }
                        }
                    }
                }

                item(key = "playit-secret-card") {
                    SectionCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Headless playit.toml Secret (--secret-path)",
                                style = MaterialTheme.typography.titleMedium,
                                color = BedrockColors.TextPrimary,
                                modifier = Modifier.weight(1f),
                            )
                            StatusPill(
                                text = if (state.playitSecretConfigured) "0600 Set" else "Missing",
                                containerColor = BedrockColors.GraphiteElevated,
                                borderColor = if (state.playitSecretConfigured) {
                                    BedrockColors.StatusOnline
                                } else {
                                    BedrockColors.StatusWarning
                                },
                            )
                        }
                        OutlinedTextField(
                            value = state.playitSecretDraft,
                            onValueChange = onUpdatePlayitSecretDraft,
                            label = { Text("Agent Secret Key") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onSavePlayitSecret,
                                enabled = state.playitSecretDraft.isNotBlank(),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = "Save Secret (0600)",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            if (state.playitSecretConfigured) {
                                OutlinedButton(onClick = onClearPlayitSecret) {
                                    Text(
                                        text = "Clear",
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = state.playitPublicAddressDraft,
                                onValueChange = onUpdatePlayitPublicAddressDraft,
                                label = { Text("Playit Tunnel Address (Copy Pill)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = onSavePlayitPublicAddress) {
                                Text(
                                    text = "Save",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                item(key = "playit-tunnel-mode-card") {
                    SectionCard {
                        Text(
                            text = "Tunnel Topology Helper",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilterChip(
                                selected = state.serverSettings.playitTunnelMode ==
                                    PlayitTunnelMode.NETHERNET_WITH_SIGNALING,
                                onClick = {
                                    onSelectPlayitTunnelMode(PlayitTunnelMode.NETHERNET_WITH_SIGNALING)
                                },
                                label = { Text("NetherNet Signaling") },
                            )
                            FilterChip(
                                selected = state.serverSettings.playitTunnelMode ==
                                    PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE,
                                onClick = {
                                    onSelectPlayitTunnelMode(PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE)
                                },
                                label = { Text("Free 2-Tunnel") },
                            )
                        }
                        if (state.serverSettings.playitTunnelMode ==
                            PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE
                        ) {
                            Text(
                                text = "Maps Playit's assigned UDP range 1:1 to ${state.lanIpv4 ?: "<LAN IP>"} in server-udp-ports.",
                                style = MaterialTheme.typography.labelMedium,
                                color = BedrockColors.TextSecondary,
                            )
                            OutlinedTextField(
                                value = state.playitUdpRangeDraft,
                                onValueChange = onUpdatePlayitUdpRangeDraft,
                                label = { Text("Assigned UDP Port Range (e.g. 25000-25010)") },
                                singleLine = true,
                                isError = state.playitDualValidationError != null,
                                supportingText = state.playitDualValidationError?.let { e -> { Text(e) } },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedButton(
                                onClick = onApplyDualTunnelMapping,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("Apply 2-Tunnel UDP Range")
                            }
                        } else {
                            Text(
                                text = "Uses BDS NetherNet signaling over TCP $port without requiring server-udp-ports.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = BedrockColors.TextSecondary,
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Auto-start Playit tunnel on server boot",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = BedrockColors.TextPrimary,
                                )
                                Text(
                                    text = "Automatically launches playitd when this server starts (requires saved secret).",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BedrockColors.TextSecondary,
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Switch(
                                checked = state.serverSettings.autoStartPlayitOnBoot,
                                onCheckedChange = onSetAutoStartPlayitOnBoot,
                            )
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusPill(
                                text = if (state.playitStatus.running) {
                                    "Running (${state.playitStatus.backend?.name ?: "NATIVE"})"
                                } else {
                                    "Stopped"
                                },
                                containerColor = BedrockColors.GraphiteElevated,
                                borderColor = if (state.playitStatus.running) {
                                    BedrockColors.StatusOnline
                                } else {
                                    BedrockColors.GraphiteBorder
                                },
                            )
                            if (state.playitStatus.running) {
                                Button(
                                    onClick = onStopPlayit,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = BedrockColors.StatusErrorContainer,
                                        contentColor = BedrockColors.TextPrimary,
                                    ),
                                ) {
                                    Text("Stop Tunnel")
                                }
                            } else {
                                Button(
                                    onClick = onStartPlayit,
                                    enabled = state.playitBinaryInstalled && state.playitSecretConfigured,
                                ) {
                                    Text("Start Tunnel")
                                }
                            }
                        }

                        state.playitStatus.lastError?.let { err ->
                            ActionBanner(
                                title = "Playit Error",
                                message = err,
                                containerColor = BedrockColors.StatusErrorContainer,
                                borderColor = BedrockColors.StatusError,
                            )
                        }
                    }
                }

                if (playitLogs.isNotEmpty()) {
                    item(key = "playit-logs-well") {
                        SectionCard {
                            Text(
                                text = "Playit Agent Logs (Redacted)",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = BedrockColors.TerminalWell,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    playitLogs.forEach { (_, line) ->
                                        Text(
                                            text = line,
                                            style = BedrockNumericStyles.labelNumeric.copy(
                                                fontSize = 12.sp,
                                                lineHeight = 16.sp,
                                            ),
                                            color = BedrockColors.TextPrimary,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
