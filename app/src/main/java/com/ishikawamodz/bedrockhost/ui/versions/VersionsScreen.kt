package com.ishikawamodz.bedrockhost.ui.versions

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.bds.BdsReleaseChannel
import com.ishikawamodz.bedrockhost.bds.BdsReleaseInfo
import com.ishikawamodz.bedrockhost.bds.BdsVersion
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.ActionBanner
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes

@Composable
fun VersionsScreen(
    viewModel: VersionsViewModel,
    contentPadding: PaddingValues,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val serverId = state.selectedServer?.id

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LaunchedEffect(serverId) {
        viewModel.refresh(forceCatalogRefresh = false)
    }

    VersionsContent(
        state = state,
        contentPadding = contentPadding,
        onSelectChannel = viewModel::selectChannel,
        onRefreshCatalog = { viewModel.refresh(forceCatalogRefresh = true) },
        onInstallOrUpgrade = viewModel::installOrUpgrade,
        modifier = modifier,
    )
}

@Composable
fun VersionsContent(
    state: VersionsUiState,
    contentPadding: PaddingValues,
    onSelectChannel: (BdsReleaseChannel) -> Unit,
    onRefreshCatalog: () -> Unit,
    onInstallOrUpgrade: (BdsReleaseInfo) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingRelease by remember { mutableStateOf<BdsReleaseInfo?>(null) }
    val canMutate = !state.isSelectedServerRunning && state.installProgress == null && state.selectedServer != null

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
        item(key = "versions-header") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "BDS Version Manager",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        val installed = state.installedVersion ?: "Not installed"
                        Text(
                            text = "${state.selectedServer?.name ?: "Server"} • Installed: $installed",
                            style = BedrockNumericStyles.labelNumeric,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = onRefreshCatalog,
                        enabled = !state.isLoadingCatalog,
                    ) {
                        if (state.isLoadingCatalog) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Text("Refresh")
                        }
                    }
                }

                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    BdsReleaseChannel.entries.forEachIndexed { index, channel ->
                        SegmentedButton(
                            selected = state.channel == channel,
                            onClick = { onSelectChannel(channel) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = BdsReleaseChannel.entries.size,
                            ),
                        ) {
                            Text(if (channel == BdsReleaseChannel.STABLE) "Stable" else "Preview")
                        }
                    }
                }
            }
        }

        if (state.isSelectedServerRunning) {
            item(key = "versions-running-warning") {
                ActionBanner(
                    title = "Server Currently Running",
                    message = "Stop ${state.selectedServer?.name ?: "the server"} before installing or upgrading BDS.",
                    containerColor = BedrockColors.GraphiteElevated,
                    borderColor = BedrockColors.StatusWarning,
                )
            }
        }

        state.installProgress?.let { progress ->
            item(key = "versions-install-progress") {
                SectionCard(
                    containerColor = BedrockColors.GraphiteElevated,
                    borderColor = BedrockColors.CobaltAccent,
                ) {
                    Text(
                        text = "Installing BDS ${progress.version}…",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                    )
                    val fraction = progress.fraction
                    if (fraction != null) {
                        LinearProgressIndicator(
                            progress = { fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "${formatBytes(progress.bytesRead)} / ${formatBytes(progress.totalBytes ?: 0L)}",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "Downloaded ${formatBytes(progress.bytesRead)} • Extracting & wiping DynaCache…",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                }
            }
        }

        state.lastUpgradeResult?.let { result ->
            item(key = "versions-upgrade-result") {
                SectionCard(
                    containerColor = BedrockColors.GraphiteElevated,
                    borderColor = BedrockColors.StatusOnline,
                ) {
                    Text(
                        text = "Installed BDS ${result.installedVersion ?: "Successfully"}",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.StatusOnline,
                    )
                    val backupText = result.backupArchive?.let { "worlds/ backed up to ${it.name}" }
                        ?: "No existing worlds/ needed pre-upgrade zip"
                    Text(
                        text = "$backupText • Wiped ${result.wipedBox64CacheFiles} Box64 DynaCache file(s).",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextPrimary,
                    )
                    if (result.preservedPaths.isNotEmpty()) {
                        Text(
                            text = "Preserved: ${result.preservedPaths.joinToString(", ")}",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                }
            }
        }

        state.catalogError?.let { error ->
            item(key = "versions-catalog-error") {
                ActionBanner(
                    title = "Catalog Fetch Failed",
                    message = error,
                    containerColor = BedrockColors.StatusErrorContainer,
                    borderColor = BedrockColors.StatusError,
                    primaryActionLabel = "Retry",
                    onPrimaryAction = onRefreshCatalog,
                )
            }
        }

        state.officialLatest?.let { latest ->
            item(key = "versions-official-latest") {
                SectionCard(
                    containerColor = BedrockColors.CobaltMuted.copy(alpha = 0.25f),
                    borderColor = BedrockColors.CobaltAccent,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "Official Latest",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = BedrockColors.TextPrimary,
                                )
                                StatusPill(
                                    text = latest.channel.name,
                                    containerColor = BedrockColors.CobaltMuted,
                                    borderColor = BedrockColors.CobaltAccent,
                                )
                            }
                            Text(
                                text = "BDS ${latest.version}",
                                style = BedrockNumericStyles.titleNumeric,
                                color = BedrockColors.TextPrimary,
                            )
                            val isNetherNet = BdsVersion.parseOrNull(latest.version)?.isNetherNetDefault == true
                            if (isNetherNet) {
                                Text(
                                    text = "NetherNet default (26.60+ / 1.26.60+)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BedrockColors.StatusOnline,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Button(
                            onClick = { pendingRelease = latest },
                            enabled = canMutate,
                        ) {
                            Text(if (state.installedVersion == null) "Install" else "Upgrade")
                        }
                    }
                }
            }
        }

        item(key = "versions-archive-heading") {
            Text(
                text = "Bedrock-OSS/BDS-Versions (${state.versionsForChannel.size})",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        items(
            items = state.versionsForChannel,
            key = { "${it.channel.name}-${it.version}" },
        ) { release ->
            val isInstalled = state.installedVersion == release.version
            val isNetherNet = BdsVersion.parseOrNull(release.version)?.isNetherNetDefault == true
            SectionCard(
                borderColor = if (isInstalled) BedrockColors.StatusOnline else MaterialTheme.colorScheme.outline,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = release.version,
                                style = BedrockNumericStyles.titleNumeric,
                                color = BedrockColors.TextPrimary,
                            )
                            if (isInstalled) {
                                StatusPill(
                                    text = "Installed",
                                    containerColor = BedrockColors.GraphiteElevated,
                                    borderColor = BedrockColors.StatusOnline,
                                    textColor = BedrockColors.StatusOnline,
                                )
                            }
                        }
                        Text(
                            text = if (isNetherNet) "NetherNet 26.60+ capable" else "Legacy RakNet / BDS Linux x86_64",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    OutlinedButton(
                        onClick = { pendingRelease = release },
                        enabled = canMutate,
                        border = BorderStroke(
                            1.dp,
                            if (isInstalled) BedrockColors.GraphiteBorder else BedrockColors.CobaltAccent,
                        ),
                    ) {
                        Text(
                            text = when {
                                isInstalled -> "Reinstall"
                                state.installedVersion != null -> "Upgrade"
                                else -> "Install"
                            },
                        )
                    }
                }
            }
        }
    }

    pendingRelease?.let { release ->
        val isUpgrade = state.installedVersion != null
        AlertDialog(
            onDismissRequest = { pendingRelease = null },
            containerColor = BedrockColors.GraphiteSurface,
            title = {
                Text(if (isUpgrade) "Safe In-Place Upgrade to ${release.version}?" else "Install BDS ${release.version}?")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isUpgrade) {
                            "Upgrades ${state.selectedServer?.name ?: "server"} safely in place:"
                        } else {
                            "Downloads official Linux BDS ${release.version} over HTTPS into ${state.selectedServer?.name ?: "server"}."
                        },
                    )
                    HorizontalDivider(color = BedrockColors.GraphiteBorder)
                    Text(
                        text = "• Automatically backs up worlds/ into backups/pre-upgrade-*.zip before modifying files.\n" +
                            "• Preserves worlds/, keys/, server.properties, allowlist.json, permissions.json, behavior_packs/, and resource_packs/.\n" +
                            "• Wipes Box64 DynaCache to prevent stale translation crashes.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingRelease = null
                        onInstallOrUpgrade(release)
                    },
                ) {
                    Text(if (isUpgrade) "Backup & Upgrade" else "Download & Install")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRelease = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}
