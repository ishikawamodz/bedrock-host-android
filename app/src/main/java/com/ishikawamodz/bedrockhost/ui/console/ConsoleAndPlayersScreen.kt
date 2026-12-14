package com.ishikawamodz.bedrockhost.ui.console

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.fitInside
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.WindowInsetsRulers
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.bds.PlayerPermissionLevel
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.service.ConsoleLine
import com.ishikawamodz.bedrockhost.service.ConsoleLineTag
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.navigation.ConsoleSubTab

@Composable
fun ConsoleAndPlayersScreen(
    viewModel: ConsolePlayersViewModel,
    subTab: ConsoleSubTab,
    onSelectSubTab: (ConsoleSubTab) -> Unit,
    contentPadding: PaddingValues,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedServerId = state.selectedServer?.id

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LaunchedEffect(selectedServerId, subTab) {
        if (subTab == ConsoleSubTab.PLAYERS) {
            viewModel.refreshPlayersForSelectedServer()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding),
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            ConsoleSubTab.entries.forEachIndexed { index, tab ->
                SegmentedButton(
                    selected = subTab == tab,
                    onClick = { onSelectSubTab(tab) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = ConsoleSubTab.entries.size,
                    ),
                ) {
                    Text(tab.label)
                }
            }
        }

        when (subTab) {
            ConsoleSubTab.CONSOLE -> {
                val lines by viewModel.consoleSnapshotsFlow.collectAsStateWithLifecycle(
                    initialValue = emptyList(),
                    minActiveState = Lifecycle.State.RESUMED,
                )
                ConsoleTabContent(
                    state = state,
                    lines = lines,
                    onSearchQueryChange = viewModel::onSearchQueryChange,
                    onToggleScriptingFilter = viewModel::onToggleScriptingFilter,
                    onToggleAutoScroll = viewModel::onToggleAutoScroll,
                    onClearView = {
                        val lastSeq = lines.lastOrNull()?.sequenceId ?: state.clearedAfterSequenceId
                        viewModel.onClearConsoleView(lastSeq)
                    },
                    onCommandInputChange = viewModel::onCommandInputChange,
                    onSendCommand = viewModel::sendCurrentCommand,
                    onQuickCommand = viewModel::sendQuickCommand,
                )
            }

            ConsoleSubTab.PLAYERS -> {
                PlayersTabContent(
                    state = state,
                    onToggleAllowListProp = viewModel::setAllowListEnabledInProps,
                    onAddAllowlistPlayer = viewModel::addAllowlistPlayer,
                    onRemoveAllowlistPlayer = viewModel::removeAllowlistPlayer,
                    onToggleIgnoreLimit = viewModel::toggleIgnoresPlayerLimit,
                    onUpsertPermission = viewModel::upsertPermission,
                    onRemovePermission = viewModel::removePermission,
                    onKickPlayer = viewModel::kickOnlinePlayer,
                    onReloadLive = viewModel::reloadAllowlistAndPermissionsLive,
                )
            }
        }
    }
}

@Composable
fun ConsoleTabContent(
    state: ConsolePlayersUiState,
    lines: List<ConsoleLine>,
    onSearchQueryChange: (String) -> Unit,
    onToggleScriptingFilter: () -> Unit,
    onToggleAutoScroll: () -> Unit,
    onClearView: () -> Unit,
    onCommandInputChange: (String) -> Unit,
    onSendCommand: () -> Unit,
    onQuickCommand: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filteredLines = remember(
        lines,
        state.clearedAfterSequenceId,
        state.scriptingFilterOnly,
        state.searchQuery,
    ) {
        val query = state.searchQuery.trim()
        lines.filter { line ->
            line.sequenceId > state.clearedAfterSequenceId &&
                (!state.scriptingFilterOnly || line.tag == ConsoleLineTag.SCRIPTING) &&
                (query.isEmpty() || line.text.contains(query, ignoreCase = true))
        }
    }

    val listState = rememberLazyListState()
    val lastSequence = filteredLines.lastOrNull()?.sequenceId
    LaunchedEffect(lastSequence, state.autoScrollEnabled) {
        if (state.autoScrollEnabled && filteredLines.isNotEmpty()) {
            listState.animateScrollToItem(filteredLines.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .fitInside(WindowInsetsRulers.Ime.current)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = state.searchQuery,
            onValueChange = onSearchQueryChange,
            label = { Text("Search logs") },
            singleLine = true,
            trailingIcon = {
                if (state.searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(
                            imageVector = BedrockIcons.Close,
                            contentDescription = "Clear search",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChip(
                selected = state.scriptingFilterOnly,
                onClick = onToggleScriptingFilter,
                label = { Text("[Scripting] (${state.scriptingLineCount})") },
            )
            FilterChip(
                selected = state.autoScrollEnabled,
                onClick = onToggleAutoScroll,
                label = { Text("Auto-scroll") },
            )
            OutlinedButton(onClick = onClearView) {
                Text("Clear")
            }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(12.dp),
            color = BedrockColors.GraphiteBase,
            border = BorderStroke(1.dp, BedrockColors.GraphiteBorder),
        ) {
            if (filteredLines.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (lines.isEmpty()) {
                            "No console lines yet. Start a server to stream BDS output."
                        } else {
                            "No lines match the current filter."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(
                        items = filteredLines,
                        key = { it.sequenceId },
                    ) { line ->
                        val color = when (line.tag) {
                            ConsoleLineTag.ERROR -> BedrockColors.StatusError
                            ConsoleLineTag.SCRIPTING -> BedrockColors.CobaltAccent
                            ConsoleLineTag.PLAYER_JOIN,
                            ConsoleLineTag.SERVER_STARTED,
                            ConsoleLineTag.ACCEPTING_CLIENTS,
                            -> BedrockColors.StatusOnline
                            ConsoleLineTag.PLAYER_LEAVE,
                            ConsoleLineTag.SIGNALING_READY,
                            -> BedrockColors.StatusWarning
                            ConsoleLineTag.GENERAL -> BedrockColors.TextPrimary
                        }
                        Text(
                            text = line.text,
                            style = BedrockNumericStyles.labelNumeric,
                            color = color,
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf("list", "reload", "save query", "stop").forEach { cmd ->
                AssistChip(
                    onClick = { onQuickCommand(cmd) },
                    label = {
                        Text(
                            text = cmd,
                            style = BedrockNumericStyles.labelNumeric,
                        )
                    },
                    enabled = state.isSelectedServerRunning,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = state.commandInput,
                onValueChange = onCommandInputChange,
                label = { Text("BDS command") },
                singleLine = true,
                isError = state.commandError != null,
                supportingText = state.commandError?.let { err -> { Text(err) } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSendCommand() }),
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onSendCommand,
                enabled = state.isSelectedServerRunning && state.commandInput.isNotBlank(),
            ) {
                Icon(
                    imageVector = BedrockIcons.Send,
                    contentDescription = "Send command",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun PlayersTabContent(
    state: ConsolePlayersUiState,
    onToggleAllowListProp: (Boolean) -> Unit,
    onAddAllowlistPlayer: (name: String, xuid: String?, ignoresLimit: Boolean) -> Unit,
    onRemoveAllowlistPlayer: (String) -> Unit,
    onToggleIgnoreLimit: (String, Boolean) -> Unit,
    onUpsertPermission: (xuid: String, level: PlayerPermissionLevel) -> Unit,
    onRemovePermission: (String) -> Unit,
    onKickPlayer: (String) -> Unit,
    onReloadLive: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showAddAllowlistDialog by remember { mutableStateOf(false) }
    var showAddPermissionDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "online-players-header") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Online Players (${state.onlinePlayers.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (state.isSelectedServerRunning) {
                        OutlinedButton(onClick = onReloadLive) {
                            Text("Reload Live")
                        }
                    }
                }
                if (state.onlinePlayers.isEmpty()) {
                    Text(
                        text = if (state.isSelectedServerRunning) {
                            "No players currently connected."
                        } else {
                            "Start the server to track live player connections."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(
            items = state.onlinePlayers,
            key = { "online-${it.name.lowercase()}" },
        ) { player ->
            SectionCard(containerColor = BedrockColors.GraphiteElevated) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = player.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                        )
                        Text(
                            text = player.xuid?.let { "XUID $it" } ?: "XUID unavailable",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { onAddAllowlistPlayer(player.name, player.xuid, false) },
                        ) {
                            Text("Allow")
                        }
                        if (player.xuid != null) {
                            OutlinedButton(
                                onClick = { onUpsertPermission(player.xuid, PlayerPermissionLevel.OPERATOR) },
                            ) {
                                Text("OP")
                            }
                        }
                        if (state.isSelectedServerRunning) {
                            TextButton(onClick = { onKickPlayer(player.name) }) {
                                Text("Kick", color = BedrockColors.StatusError)
                            }
                        }
                    }
                }
            }
        }

        item(key = "allowlist-header") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Allowlist (allowlist.json)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "server.properties allow-list=${state.allowListEnabledInProps}",
                            style = BedrockNumericStyles.labelNumeric,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = state.allowListEnabledInProps,
                        onCheckedChange = onToggleAllowListProp,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${state.allowlistEntries.size} player(s)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { showAddAllowlistDialog = true }) {
                        Icon(
                            imageVector = BedrockIcons.Add,
                            contentDescription = "Add Allowlist Player",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Player")
                    }
                }
            }
        }

        items(
            items = state.allowlistEntries,
            key = { "allow-${it.name.lowercase()}" },
        ) { entry ->
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                        )
                        Text(
                            text = entry.xuid?.let { "XUID $it" } ?: "Matched by Gamertag",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    IconButton(onClick = { onRemoveAllowlistPlayer(entry.name) }) {
                        Icon(
                            imageVector = BedrockIcons.Delete,
                            contentDescription = "Remove ${entry.name}",
                            tint = BedrockColors.StatusError,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Ignore player limit",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Switch(
                        checked = entry.ignoresPlayerLimit,
                        onCheckedChange = { checked ->
                            onToggleIgnoreLimit(entry.name, checked)
                        },
                    )
                }
            }
        }

        item(key = "permissions-header") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Permissions (permissions.json)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Roles assigned by numeric Xbox XUID",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(onClick = { showAddPermissionDialog = true }) {
                        Icon(
                            imageVector = BedrockIcons.Add,
                            contentDescription = "Add Permission",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add Role")
                    }
                }
            }
        }

        items(
            items = state.permissionEntries,
            key = { "perm-${it.xuid}" },
        ) { entry ->
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "XUID ${entry.xuid}",
                            style = BedrockNumericStyles.titleNumeric,
                            color = BedrockColors.TextPrimary,
                        )
                        Spacer(modifier = Modifier.size(4.dp))
                        StatusPill(
                            text = entry.permission.displayName,
                            containerColor = BedrockColors.GraphiteElevated,
                            borderColor = when (entry.permission) {
                                PlayerPermissionLevel.OPERATOR -> BedrockColors.StatusWarning
                                PlayerPermissionLevel.MEMBER -> BedrockColors.CobaltAccent
                                PlayerPermissionLevel.VISITOR -> BedrockColors.GraphiteBorder
                            },
                        )
                    }
                    IconButton(onClick = { onRemovePermission(entry.xuid) }) {
                        Icon(
                            imageVector = BedrockIcons.Delete,
                            contentDescription = "Remove permission ${entry.xuid}",
                            tint = BedrockColors.StatusError,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlayerPermissionLevel.entries.forEach { level ->
                        FilterChip(
                            selected = entry.permission == level,
                            onClick = { onUpsertPermission(entry.xuid, level) },
                            label = { Text(level.displayName) },
                        )
                    }
                }
            }
        }
    }

    if (showAddAllowlistDialog) {
        AddAllowlistDialog(
            onConfirm = { name, xuid, ignore ->
                showAddAllowlistDialog = false
                onAddAllowlistPlayer(name, xuid, ignore)
            },
            onDismiss = { showAddAllowlistDialog = false },
        )
    }

    if (showAddPermissionDialog) {
        AddPermissionDialog(
            onConfirm = { xuid, level ->
                showAddPermissionDialog = false
                onUpsertPermission(xuid, level)
            },
            onDismiss = { showAddPermissionDialog = false },
        )
    }
}

@Composable
private fun AddAllowlistDialog(
    onConfirm: (name: String, xuid: String?, ignoresLimit: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var xuid by remember { mutableStateOf("") }
    var ignoreLimit by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Add Allowlist Player") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Gamertag") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = xuid,
                    onValueChange = { xuid = it },
                    label = { Text("XUID (optional)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Ignore player limit")
                    Switch(checked = ignoreLimit, onCheckedChange = { ignoreLimit = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name.trim(), xuid.trim().ifEmpty { null }, ignoreLimit) },
                enabled = name.trim().isNotEmpty(),
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun AddPermissionDialog(
    onConfirm: (xuid: String, level: PlayerPermissionLevel) -> Unit,
    onDismiss: () -> Unit,
) {
    var xuid by remember { mutableStateOf("") }
    var level by remember { mutableStateOf(PlayerPermissionLevel.OPERATOR) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Assign Player Role") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = xuid,
                    onValueChange = { xuid = it },
                    label = { Text("Numeric XUID") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PlayerPermissionLevel.entries.forEach { option ->
                        FilterChip(
                            selected = level == option,
                            onClick = { level = option },
                            label = { Text(option.displayName) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(xuid.trim(), level) },
                enabled = xuid.trim().isNotEmpty() && xuid.trim().all { it.isDigit() },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
