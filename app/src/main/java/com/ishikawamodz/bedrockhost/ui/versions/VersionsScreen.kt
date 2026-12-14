package com.ishikawamodz.bedrockhost.ui.versions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.bds.BdsReleaseChannel
import com.ishikawamodz.bedrockhost.bds.BdsReleaseInfo
import com.ishikawamodz.bedrockhost.bds.BdsVersion
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.ActionBanner
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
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
        onSelectPickerVersion = viewModel::selectPickerVersion,
        onRefreshCatalog = { viewModel.refresh(forceCatalogRefresh = true) },
        onInstallOrUpgrade = viewModel::installOrUpgrade,
        onDismissUpgradeResult = viewModel::dismissLastUpgradeResult,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VersionsContent(
    state: VersionsUiState,
    contentPadding: PaddingValues,
    onSelectChannel: (BdsReleaseChannel) -> Unit,
    onSelectPickerVersion: (String) -> Unit,
    onRefreshCatalog: () -> Unit,
    onInstallOrUpgrade: (BdsReleaseInfo) -> Unit,
    onDismissUpgradeResult: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingRelease by remember { mutableStateOf<BdsReleaseInfo?>(null) }
    var showPickerSheet by remember { mutableStateOf(false) }
    val canMutate = !state.isSelectedServerRunning && state.installProgress == null && state.selectedServer != null
    val selectedRelease = state.selectedPickerRelease
    val officialLatest = state.officialLatest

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
        item(key = "versions-status-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "BDS Versions",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val installedLabel = state.installedVersion ?: "Not installed"
                        Text(
                            text = "${state.selectedServer?.name ?: "Server"} • Installed: $installedLabel",
                            style = BedrockNumericStyles.labelNumeric,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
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
                            Text(
                                text = "Refresh",
                                maxLines = 1,
                                softWrap = false,
                            )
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
                            Text(
                                text = if (channel == BdsReleaseChannel.STABLE) "Stable" else "Preview",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                when (state.updateStatus) {
                    BdsUpdateStatus.UP_TO_DATE -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusPill(
                                text = "Up to date",
                                containerColor = BedrockColors.OnlineContainer,
                                borderColor = BedrockColors.StatusOnline,
                                textColor = BedrockColors.StatusOnline,
                            )
                            officialLatest?.let { latest ->
                                Text(
                                    text = "Latest ${latest.version}",
                                    style = BedrockNumericStyles.labelNumeric,
                                    color = BedrockColors.TextSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    BdsUpdateStatus.UPDATE_AVAILABLE -> {
                        val latest = officialLatest
                        if (latest != null) {
                            Surface(
                                color = BedrockColors.CobaltMuted.copy(alpha = 0.28f),
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, BedrockColors.CobaltAccent),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Update Available",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = BedrockColors.TextPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${state.installedVersion} → ${latest.version}",
                                            style = BedrockNumericStyles.labelNumeric,
                                            color = BedrockColors.CobaltAccent,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Button(
                                        onClick = { pendingRelease = latest },
                                        enabled = canMutate,
                                    ) {
                                        Text(
                                            text = "Update Now",
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    BdsUpdateStatus.UNKNOWN_INSTALLED -> {
                        StatusPill(
                            text = "Unknown Installed Version",
                            containerColor = BedrockColors.WarningContainer,
                            borderColor = BedrockColors.StatusWarning,
                            textColor = BedrockColors.StatusWarning,
                        )
                    }
                    BdsUpdateStatus.NOT_INSTALLED -> {
                        Text(
                            text = "No BDS binary found in this server slot. Pick a release below to install.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (state.isSelectedServerRunning) {
            item(key = "versions-running-warning") {
                ActionBanner(
                    title = "Server Currently Running",
                    message = "Stop ${state.selectedServer?.name ?: "the server"} before installing or switching BDS.",
                    containerColor = BedrockColors.WarningContainer,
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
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
                    containerColor = BedrockColors.OnlineContainer,
                    borderColor = BedrockColors.StatusOnline,
                    contentPadding = PaddingValues(14.dp),
                    verticalSpacing = 6.dp,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Installed BDS ${result.installedVersion ?: "Successfully"}",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.StatusOnline,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismissUpgradeResult,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = BedrockIcons.Close,
                                contentDescription = "Dismiss",
                                tint = BedrockColors.TextSecondary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    val backupText = result.backupArchive?.let { "worlds/ backed up (${it.name})" }
                        ?: "Clean install"
                    Text(
                        text = "$backupText • Wiped ${result.wipedBox64CacheFiles} DynaCache file(s)",
                        style = BedrockNumericStyles.labelNumeric,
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

        item(key = "versions-picker-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Version Picker",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${state.versionsForChannel.size} builds",
                        style = BedrockNumericStyles.labelNumeric,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                Surface(
                    color = BedrockColors.GraphiteElevated,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BedrockColors.GraphiteBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = state.versionsForChannel.isNotEmpty() && !state.isLoadingCatalog) {
                            showPickerSheet = true
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Selected Version",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = selectedRelease?.version
                                        ?: if (state.isLoadingCatalog) "Loading catalog…" else "Tap Refresh to load",
                                    style = BedrockNumericStyles.titleNumeric,
                                    color = BedrockColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (selectedRelease != null && selectedRelease.version == officialLatest?.version) {
                                    StatusPill(
                                        text = "Latest",
                                        containerColor = BedrockColors.CobaltMuted,
                                        borderColor = BedrockColors.CobaltAccent,
                                    )
                                }
                                if (selectedRelease != null && selectedRelease.version == state.installedVersion) {
                                    StatusPill(
                                        text = "Installed",
                                        containerColor = BedrockColors.OnlineContainer,
                                        borderColor = BedrockColors.StatusOnline,
                                        textColor = BedrockColors.StatusOnline,
                                    )
                                }
                            }
                            if (selectedRelease != null) {
                                val isNetherNet = BdsVersion.parseOrNull(selectedRelease.version)?.isNetherNetDefault == true
                                Text(
                                    text = if (isNetherNet) {
                                        "NetherNet default (26.60+)"
                                    } else {
                                        "Legacy RakNet • Linux x86_64"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isNetherNet) BedrockColors.StatusOnline else BedrockColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Browse",
                            style = MaterialTheme.typography.labelLarge,
                            color = BedrockColors.CobaltAccent,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                val isSelectedInstalled = selectedRelease != null && selectedRelease.version == state.installedVersion
                val primaryLabel = when {
                    isSelectedInstalled -> "Reinstall"
                    state.installedVersion != null -> "Switch Version"
                    else -> "Install Selected"
                }
                Button(
                    onClick = { selectedRelease?.let { pendingRelease = it } },
                    enabled = canMutate && selectedRelease != null,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = primaryLabel,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }

    if (showPickerSheet) {
        VersionPickerBottomSheet(
            channel = state.channel,
            versions = state.versionsForChannel,
            installedVersion = state.installedVersion,
            latestVersion = officialLatest?.version,
            selectedVersion = selectedRelease?.version,
            onSelectVersion = { version ->
                onSelectPickerVersion(version)
                showPickerSheet = false
            },
            onDismiss = { showPickerSheet = false },
        )
    }

    pendingRelease?.let { release ->
        val isUpgrade = state.installedVersion != null
        AlertDialog(
            onDismissRequest = { pendingRelease = null },
            containerColor = BedrockColors.GraphiteSurface,
            title = {
                Text(
                    text = if (isUpgrade) {
                        "Switch to BDS ${release.version}?"
                    } else {
                        "Install BDS ${release.version}?"
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (isUpgrade) {
                            "Safely updates ${state.selectedServer?.name ?: "server"} in place:"
                        } else {
                            "Downloads official Linux BDS ${release.version} over HTTPS into ${state.selectedServer?.name ?: "server"}."
                        },
                    )
                    HorizontalDivider(color = BedrockColors.GraphiteBorder)
                    Text(
                        text = "• Automatically backs up worlds/ into backups/pre-upgrade-*.zip before modifying files.\n" +
                            "• Preserves worlds/, keys/, config/, server.properties, allowlist.json, permissions.json, custom packs, and valid_known_packs.json.\n" +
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
                    Text(
                        text = if (isUpgrade) "Backup & Install" else "Download & Install",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRelease = null }) {
                    Text(
                        text = "Cancel",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VersionPickerBottomSheet(
    channel: BdsReleaseChannel,
    versions: List<BdsReleaseInfo>,
    installedVersion: String?,
    latestVersion: String?,
    selectedVersion: String?,
    onSelectVersion: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var searchQuery by remember { mutableStateOf("") }
    val filtered = remember(versions, searchQuery) {
        val needle = searchQuery.trim()
        if (needle.isEmpty()) versions else versions.filter { it.version.contains(needle, ignoreCase = true) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BedrockColors.GraphiteSurface,
        contentColor = BedrockColors.TextPrimary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Select ${if (channel == BdsReleaseChannel.STABLE) "Stable" else "Preview"} Version",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                singleLine = true,
                placeholder = { Text("Search version (e.g. 1.26)") },
                modifier = Modifier.fillMaxWidth(),
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                itemsIndexed(
                    items = filtered,
                    key = { index, rel -> "${rel.channel.name}-${rel.version}-$index" },
                ) { _, release ->
                    val isInstalled = release.version == installedVersion
                    val isLatest = release.version == latestVersion
                    val isSelected = release.version == selectedVersion
                    val isNetherNet = BdsVersion.parseOrNull(release.version)?.isNetherNetDefault == true

                    Surface(
                        color = if (isSelected) BedrockColors.CobaltMuted.copy(alpha = 0.25f) else BedrockColors.GraphiteElevated,
                        shape = RoundedCornerShape(12.dp),
                        border = if (isSelected) BorderStroke(1.dp, BedrockColors.CobaltAccent) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelectVersion(release.version) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = release.version,
                                    style = BedrockNumericStyles.titleNumeric,
                                    color = BedrockColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (isNetherNet) "NetherNet 26.60+ capable" else "Legacy RakNet • Linux x86_64",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = BedrockColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (isLatest) {
                                    StatusPill(
                                        text = "Latest",
                                        containerColor = BedrockColors.CobaltMuted,
                                        borderColor = BedrockColors.CobaltAccent,
                                    )
                                }
                                if (isInstalled) {
                                    StatusPill(
                                        text = "Installed",
                                        containerColor = BedrockColors.OnlineContainer,
                                        borderColor = BedrockColors.StatusOnline,
                                        textColor = BedrockColors.StatusOnline,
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
