package com.ishikawamodz.bedrockhost.ui.console

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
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
import androidx.compose.foundation.layout.fitInside
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.WindowInsetsRulers
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.bds.PlayerPermissionLevel
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.data.ConsoleMacro
import com.ishikawamodz.bedrockhost.service.ConsoleLine
import com.ishikawamodz.bedrockhost.service.ConsoleLineTag
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.files.SaveFileRequest
import com.ishikawamodz.bedrockhost.ui.files.SaveToDeviceContract
import com.ishikawamodz.bedrockhost.ui.files.shareStagedFile
import com.ishikawamodz.bedrockhost.ui.navigation.ConsoleSubTab
import kotlinx.coroutines.launch

@Composable
fun ConsoleAndPlayersScreen(
    viewModel: ConsolePlayersViewModel,
    subTab: ConsoleSubTab,
    onSelectSubTab: (ConsoleSubTab) -> Unit,
    contentPadding: PaddingValues,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedServerId = state.selectedServer?.id

    val saveLogLauncher = rememberLauncherForActivityResult(
        contract = SaveToDeviceContract(),
    ) { targetUri: Uri? ->
        if (targetUri != null) {
            viewModel.saveSanitizedLogToSafUri(context.applicationContext, targetUri)
        }
    }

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
                    Text(
                        text = tab.label,
                        maxLines = 1,
                        softWrap = false,
                    )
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
                    onShareSanitizedLog = {
                        scope.launch {
                            viewModel.prepareSanitizedLogForShare()
                                .onSuccess { stagedFile ->
                                    if (!shareStagedFile(context, stagedFile, "text/plain")) {
                                        onShowMessage("No compatible app found to share console log")
                                    }
                                }
                                .onFailure { err ->
                                    onShowMessage(err.message ?: "Failed to prepare sanitized console log")
                                }
                        }
                    },
                    onSaveSanitizedLog = {
                        saveLogLauncher.launch(
                            SaveFileRequest(
                                suggestedFileName = ConsolePlayersViewModel.suggestedLogFileName(),
                                mimeType = "text/plain",
                            ),
                        )
                    },
                    onCommandInputChange = viewModel::onCommandInputChange,
                    onSendCommand = viewModel::sendCurrentCommand,
                    onQuickCommand = viewModel::sendQuickCommand,
                    onUpsertMacro = viewModel::upsertMacro,
                    onDeleteMacro = viewModel::deleteMacro,
                    onResetMacros = viewModel::resetMacrosToDefaults,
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
    onShareSanitizedLog: () -> Unit = {},
    onSaveSanitizedLog: () -> Unit = {},
    onUpsertMacro: (existingId: String?, label: String, command: String) -> Result<ConsoleMacro> = { _, _, _ ->
        Result.failure(IllegalStateException("Not wired"))
    },
    onDeleteMacro: (String) -> Unit = {},
    onResetMacros: () -> Unit = {},
) {
    var searchExpanded by remember { mutableStateOf(false) }
    var showExportLogsDialog by remember { mutableStateOf(false) }
    var showManageMacrosDialog by remember { mutableStateOf(false) }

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
            listState.scrollToItem(filteredLines.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .fitInside(WindowInsetsRulers.Ime.current)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = state.scriptingFilterOnly,
                    onClick = onToggleScriptingFilter,
                    label = {
                        Text(
                            text = "[Scripting] (${state.scriptingLineCount})",
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                )
                FilterChip(
                    selected = state.autoScrollEnabled,
                    onClick = onToggleAutoScroll,
                    label = {
                        Text(
                            text = "Follow",
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        if (searchExpanded && state.searchQuery.isEmpty()) {
                            searchExpanded = false
                        } else if (searchExpanded) {
                            onSearchQueryChange("")
                            searchExpanded = false
                        } else {
                            searchExpanded = true
                        }
                    },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = if (searchExpanded) BedrockIcons.Close else BedrockIcons.Search,
                        contentDescription = if (searchExpanded) "Close log search" else "Search logs",
                        tint = if (searchExpanded || state.searchQuery.isNotEmpty()) {
                            BedrockColors.CobaltAccent
                        } else {
                            BedrockColors.TextSecondary
                        },
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = { showExportLogsDialog = true },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = BedrockIcons.Share,
                        contentDescription = "Share or export sanitized logs",
                        tint = BedrockColors.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onClearView,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = BedrockIcons.Delete,
                        contentDescription = "Clear console view",
                        tint = BedrockColors.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }

        if (searchExpanded || state.searchQuery.isNotEmpty()) {
            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text("Search logs…") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = BedrockColors.GraphiteSurface,
                    unfocusedContainerColor = BedrockColors.GraphiteSurface,
                ),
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
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(14.dp),
            color = BedrockColors.TerminalWell,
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
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    itemsIndexed(
                        items = filteredLines,
                        key = { _, line -> line.sequenceId },
                    ) { _, line ->
                        val color = when (line.tag) {
                            ConsoleLineTag.HOST -> BedrockColors.CobaltAccent
                            ConsoleLineTag.ERROR -> BedrockColors.StatusError
                            ConsoleLineTag.SCRIPTING -> BedrockColors.ScriptingBlue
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
                            style = BedrockNumericStyles.labelNumeric.copy(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            ),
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
            verticalAlignment = Alignment.CenterVertically,
        ) {
            state.consoleMacros.forEach { macro ->
                AssistChip(
                    onClick = { onQuickCommand(macro.command) },
                    label = {
                        Text(
                            text = macro.label,
                            style = BedrockNumericStyles.labelNumeric,
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                    enabled = state.canSendCommands,
                )
            }
            AssistChip(
                onClick = { onQuickCommand("stop") },
                label = {
                    Text(
                        text = "stop",
                        style = BedrockNumericStyles.labelNumeric,
                        maxLines = 1,
                        softWrap = false,
                    )
                },
                enabled = state.canSendCommands,
                colors = AssistChipDefaults.assistChipColors(
                    containerColor = BedrockColors.StatusErrorContainer,
                    labelColor = BedrockColors.StatusError,
                    disabledContainerColor = BedrockColors.StatusErrorContainer.copy(alpha = 0.45f),
                    disabledLabelColor = BedrockColors.StatusError.copy(alpha = 0.55f),
                ),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (state.canSendCommands) {
                        BedrockColors.StatusError
                    } else {
                        BedrockColors.StatusError.copy(alpha = 0.4f)
                    },
                ),
            )
            AssistChip(
                onClick = { showManageMacrosDialog = true },
                leadingIcon = {
                    Icon(
                        imageVector = BedrockIcons.Edit,
                        contentDescription = "Edit console macros",
                        modifier = Modifier.size(16.dp),
                    )
                },
                label = {
                    Text(
                        text = "Edit",
                        maxLines = 1,
                        softWrap = false,
                    )
                },
            )
        }

        OutlinedTextField(
            value = state.commandInput,
            onValueChange = onCommandInputChange,
            placeholder = { Text("Enter BDS command…") },
            singleLine = true,
            isError = state.commandError != null,
            supportingText = state.commandError?.let { err -> { Text(err) } },
            shape = RoundedCornerShape(22.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = BedrockColors.GraphiteSurface,
                unfocusedContainerColor = BedrockColors.GraphiteSurface,
                errorContainerColor = BedrockColors.GraphiteSurface,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSendCommand() }),
            trailingIcon = {
                val sendEnabled = state.canSendCommands && state.commandInput.isNotBlank()
                IconButton(
                    onClick = onSendCommand,
                    enabled = sendEnabled,
                ) {
                    Icon(
                        imageVector = BedrockIcons.Send,
                        contentDescription = "Send command",
                        tint = if (sendEnabled) BedrockColors.CobaltAccent else BedrockColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
        )
    }

    if (showExportLogsDialog) {
        ExportConsoleLogsDialog(
            lineCount = lines.size,
            onShareLog = {
                showExportLogsDialog = false
                onShareSanitizedLog()
            },
            onSaveLog = {
                showExportLogsDialog = false
                onSaveSanitizedLog()
            },
            onDismiss = { showExportLogsDialog = false },
        )
    }

    if (showManageMacrosDialog) {
        ManageMacrosDialog(
            macros = state.consoleMacros,
            onUpsertMacro = onUpsertMacro,
            onDeleteMacro = onDeleteMacro,
            onResetDefaults = onResetMacros,
            onDismiss = { showManageMacrosDialog = false },
        )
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
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.canSendCommands) {
                        OutlinedButton(onClick = onReloadLive) {
                            Text(
                                text = "Reload Live",
                                maxLines = 1,
                                softWrap = false,
                            )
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

        itemsIndexed(
            items = state.onlinePlayers,
            key = { idx, player -> "online-$idx-${player.name.lowercase()}" },
        ) { _, player ->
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = player.xuid?.let { "XUID $it" } ?: "XUID unavailable",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = { onAddAllowlistPlayer(player.name, player.xuid, false) },
                        ) {
                            Text(
                                text = "Allow",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        if (player.xuid != null) {
                            OutlinedButton(
                                onClick = { onUpsertPermission(player.xuid, PlayerPermissionLevel.OPERATOR) },
                            ) {
                                Text(
                                    text = "OP",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                        if (state.canSendCommands) {
                            TextButton(onClick = { onKickPlayer(player.name) }) {
                                Text(
                                    text = "Kick",
                                    color = BedrockColors.StatusError,
                                    maxLines = 1,
                                    softWrap = false,
                                )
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "server.properties allow-list=${state.allowListEnabledInProps}",
                            style = BedrockNumericStyles.labelNumeric,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                        Text(
                            text = "Add Player",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        itemsIndexed(
            items = state.allowlistEntries,
            key = { idx, entry -> "allow-$idx-${entry.name.lowercase()}" },
        ) { _, entry ->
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = entry.xuid?.let { "XUID $it" } ?: "Matched by Gamertag",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Roles assigned by numeric Xbox XUID",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Button(onClick = { showAddPermissionDialog = true }) {
                        Icon(
                            imageVector = BedrockIcons.Add,
                            contentDescription = "Add Permission",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Add Role",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        itemsIndexed(
            items = state.permissionEntries,
            key = { idx, entry -> "perm-$idx-${entry.xuid}" },
        ) { _, entry ->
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
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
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
                            label = {
                                Text(
                                    text = level.displayName,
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

@Composable
private fun ExportConsoleLogsDialog(
    lineCount: Int,
    onShareLog: () -> Unit,
    onSaveLog: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Export Sanitized Console Logs") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Exports $lineCount buffered log line(s). Public IPs, LAN IPs, IPv6 addresses, and Playit secrets are automatically redacted before export.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BedrockColors.TextSecondary,
                )
                Button(
                    onClick = onShareLog,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = BedrockIcons.Share,
                        contentDescription = "Share Log",
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Share Log",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                OutlinedButton(
                    onClick = onSaveLog,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        imageVector = BedrockIcons.Download,
                        contentDescription = "Save Log to Device",
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Save Log to Device",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun ManageMacrosDialog(
    macros: List<ConsoleMacro>,
    onUpsertMacro: (existingId: String?, label: String, command: String) -> Result<ConsoleMacro>,
    onDeleteMacro: (String) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit,
) {
    var editingId by remember { mutableStateOf<String?>(null) }
    var labelDraft by remember { mutableStateOf("") }
    var commandDraft by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Manage Console Macros") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = if (editingId == null) "Add Macro" else "Edit Macro",
                    style = MaterialTheme.typography.labelLarge,
                    color = BedrockColors.CobaltAccent,
                )
                OutlinedTextField(
                    value = labelDraft,
                    onValueChange = {
                        labelDraft = it
                        validationError = null
                    },
                    label = { Text("Chip Label (e.g. Day)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = commandDraft,
                    onValueChange = {
                        commandDraft = it
                        validationError = null
                    },
                    label = { Text("BDS Command (e.g. time set day)") },
                    textStyle = BedrockNumericStyles.labelNumeric,
                    singleLine = true,
                    isError = validationError != null,
                    supportingText = validationError?.let { err -> { Text(err) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = {
                            onUpsertMacro(editingId, labelDraft, commandDraft)
                                .onSuccess {
                                    editingId = null
                                    labelDraft = ""
                                    commandDraft = ""
                                    validationError = null
                                }
                                .onFailure { err ->
                                    validationError = err.message ?: "Invalid macro"
                                }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = if (editingId == null) "Add Macro" else "Update",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (editingId != null) {
                        OutlinedButton(
                            onClick = {
                                editingId = null
                                labelDraft = ""
                                commandDraft = ""
                                validationError = null
                            },
                        ) {
                            Text("Cancel")
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (macros.isEmpty()) {
                    Text(
                        text = "No custom macros configured. Tap Reset Defaults below to restore built-in macros.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                } else {
                    macros.forEach { macro ->
                        Surface(
                            color = BedrockColors.GraphiteElevated,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = macro.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = BedrockColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = macro.command,
                                        style = BedrockNumericStyles.labelNumeric,
                                        color = BedrockColors.TextSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Row {
                                    IconButton(
                                        onClick = {
                                            editingId = macro.id
                                            labelDraft = macro.label
                                            commandDraft = macro.command
                                            validationError = null
                                        },
                                    ) {
                                        Icon(
                                            imageVector = BedrockIcons.Edit,
                                            contentDescription = "Edit ${macro.label}",
                                            tint = BedrockColors.CobaltAccent,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            if (editingId == macro.id) {
                                                editingId = null
                                                labelDraft = ""
                                                commandDraft = ""
                                            }
                                            onDeleteMacro(macro.id)
                                        },
                                    ) {
                                        Icon(
                                            imageVector = BedrockIcons.Delete,
                                            contentDescription = "Delete ${macro.label}",
                                            tint = BedrockColors.StatusError,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
        dismissButton = {
            TextButton(onClick = onResetDefaults) {
                Text(
                    text = "Reset Defaults",
                    color = BedrockColors.TextSecondary,
                )
            }
        },
    )
}
