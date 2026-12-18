package com.ishikawamodz.bedrockhost.ui.config

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.bds.GameplayQuickPreset
import com.ishikawamodz.bedrockhost.bds.PropertyDiffEntry
import com.ishikawamodz.bedrockhost.bds.PropertyLine
import com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.ActionBanner
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes

@Composable
fun ConfigScreen(
    viewModel: ConfigViewModel,
    contentPadding: PaddingValues,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    filesContent: @Composable () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val serverId = state.selectedServer?.id

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LaunchedEffect(serverId) {
        viewModel.loadForSelectedServer()
    }

    ConfigScreenContent(
        state = state,
        contentPadding = contentPadding,
        onSelectSubSection = viewModel::selectSubSection,
        onSelectEditorMode = viewModel::selectEditorMode,
        onUpdateProperty = viewModel::updatePropertyValue,
        onAddCustomProperty = { key, value ->
            viewModel.addOrUpdateCustomProperty(key, value)
                .onFailure { onShowMessage(it.message ?: "Invalid property") }
        },
        onUpdateRawText = viewModel::updateRawText,
        onStageGameplayPreset = viewModel::stageGameplayPreset,
        onSaveProperties = viewModel::saveProperties,
        onOpenVanillaSafePreview = viewModel::openVanillaSafePreview,
        onDismissVanillaSafePreview = viewModel::dismissVanillaSafePreview,
        onConfirmApplyVanillaSafe = viewModel::confirmApplyVanillaSafe,
        onRequestBox64Preset = viewModel::requestBox64Preset,
        onUpdateCustomBox64Tuning = viewModel::updateCustomBox64Tuning,
        onResetCustomBox64Tuning = viewModel::resetCustomBox64Tuning,
        onSetRootChrootEnabled = viewModel::setRootChrootEnabled,
        onSetDynaCacheEnabled = viewModel::setDynaCacheEnabled,
        onSetDynarecPause = viewModel::setDynarecPause,
        onSetLink2SymlinkEnabled = viewModel::setLink2SymlinkEnabled,
        onSetForceNoSeccomp = viewModel::setForceNoSeccomp,
        onClearDynaCache = viewModel::clearDynaCache,
        filesContent = filesContent,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigScreenContent(
    state: ConfigUiState,
    contentPadding: PaddingValues,
    onSelectSubSection: (ConfigSubSection) -> Unit,
    onSelectEditorMode: (ConfigEditorMode) -> Unit,
    onUpdateProperty: (key: String, value: String) -> Unit,
    onAddCustomProperty: (key: String, value: String) -> Unit,
    onUpdateRawText: (String) -> Unit,
    onSaveProperties: () -> Unit,
    onOpenVanillaSafePreview: () -> Unit,
    onDismissVanillaSafePreview: () -> Unit,
    onConfirmApplyVanillaSafe: () -> Unit,
    onRequestBox64Preset: (Box64Preset) -> Unit,
    onSetDynaCacheEnabled: (Boolean) -> Unit,
    onSetDynarecPause: (Boolean) -> Unit,
    onSetLink2SymlinkEnabled: (Boolean) -> Unit,
    onSetForceNoSeccomp: (Boolean) -> Unit,
    onClearDynaCache: () -> Unit,
    modifier: Modifier = Modifier,
    onSetRootChrootEnabled: (Boolean) -> Unit = {},
    onUpdateCustomBox64Tuning: ((Box64CustomTuning) -> Box64CustomTuning) -> Unit = {},
    onResetCustomBox64Tuning: () -> Unit = {},
    onStageGameplayPreset: (GameplayQuickPreset) -> Unit = {},
    filesContent: @Composable () -> Unit = {},
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding)
            .fitInside(WindowInsetsRulers.Ime.current),
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            ConfigSubSection.entries.forEachIndexed { index, section ->
                SegmentedButton(
                    selected = state.subSection == section,
                    onClick = { onSelectSubSection(section) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = ConfigSubSection.entries.size,
                    ),
                ) {
                    Text(
                        text = section.label,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        when (state.subSection) {
            ConfigSubSection.PROPERTIES -> PropertiesEditorSection(
                state = state,
                onSelectEditorMode = onSelectEditorMode,
                onUpdateProperty = onUpdateProperty,
                onAddCustomProperty = onAddCustomProperty,
                onUpdateRawText = onUpdateRawText,
                onStageGameplayPreset = onStageGameplayPreset,
                onSaveProperties = onSaveProperties,
                onOpenVanillaSafePreview = onOpenVanillaSafePreview,
            )

            ConfigSubSection.FILES -> filesContent()

            ConfigSubSection.ENGINE_BOX64 -> EngineBox64Section(
                state = state,
                onRequestBox64Preset = onRequestBox64Preset,
                onUpdateCustomBox64Tuning = onUpdateCustomBox64Tuning,
                onResetCustomBox64Tuning = onResetCustomBox64Tuning,
                onSetRootChrootEnabled = onSetRootChrootEnabled,
                onSetDynaCacheEnabled = onSetDynaCacheEnabled,
                onSetDynarecPause = onSetDynarecPause,
                onSetLink2SymlinkEnabled = onSetLink2SymlinkEnabled,
                onSetForceNoSeccomp = onSetForceNoSeccomp,
                onClearDynaCache = onClearDynaCache,
            )
        }
    }

    if (state.vanillaSafePreview.visible) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismissVanillaSafePreview,
            sheetState = sheetState,
            containerColor = BedrockColors.GraphiteSurface,
            contentColor = BedrockColors.TextPrimary,
        ) {
            VanillaSafeDiffSheetContent(
                preview = state.vanillaSafePreview,
                onDismiss = onDismissVanillaSafePreview,
                onConfirmApply = onConfirmApplyVanillaSafe,
            )
        }
    }
}

@Composable
private fun PropertiesEditorSection(
    state: ConfigUiState,
    onSelectEditorMode: (ConfigEditorMode) -> Unit,
    onUpdateProperty: (String, String) -> Unit,
    onAddCustomProperty: (String, String) -> Unit,
    onUpdateRawText: (String) -> Unit,
    onStageGameplayPreset: (GameplayQuickPreset) -> Unit,
    onSaveProperties: () -> Unit,
    onOpenVanillaSafePreview: () -> Unit,
) {
    var showAddPropDialog by remember { mutableStateOf(false) }
    var filterQuery by remember { mutableStateOf("") }

    val entries = remember(state.document) {
        val deduped = linkedMapOf<String, PropertyLine.Entry>()
        for (line in state.document.lines) {
            if (line is PropertyLine.Entry) {
                deduped[line.key] = line
            }
        }
        deduped.values.toList()
    }
    val filteredEntries = remember(entries, filterQuery) {
        val needle = filterQuery.trim()
        if (needle.isEmpty()) {
            entries
        } else {
            entries.filter { entry ->
                entry.key.contains(needle, ignoreCase = true) ||
                    entry.value.contains(needle, ignoreCase = true)
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        item(key = "vanilla-safe-card") {
            SectionCard(
                containerColor = BedrockColors.CobaltMuted.copy(alpha = 0.25f),
                borderColor = BedrockColors.CobaltAccent,
                modifier = Modifier.padding(bottom = 12.dp),
            ) {
                Text(
                    text = "Opt-In Performance Preset",
                    style = MaterialTheme.typography.titleMedium,
                    color = BedrockColors.TextPrimary,
                )
                Text(
                    text = "Previews exact changes (compression-algorithm=snappy, compression-threshold=256, smart max-threads, content-log-file-enabled=false) before touching server.properties.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BedrockColors.TextSecondary,
                )
                Button(
                    onClick = onOpenVanillaSafePreview,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Optimize (Vanilla-Safe)",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        item(key = "properties-toolbar") {
            SectionCard(modifier = Modifier.padding(bottom = 12.dp)) {
                Text(
                    text = "Quick Setup",
                    style = MaterialTheme.typography.labelLarge,
                    color = BedrockColors.TextSecondary,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GameplayQuickPreset.entries.forEach { preset ->
                        AssistChip(
                            onClick = { onStageGameplayPreset(preset) },
                            label = {
                                Text(
                                    text = preset.displayName,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                        )
                    }
                }
                state.stagedPresetHint?.let { hint ->
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.CobaltAccent,
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    ConfigEditorMode.entries.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = state.editorMode == mode,
                            onClick = { onSelectEditorMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = ConfigEditorMode.entries.size,
                            ),
                        ) {
                            Text(
                                text = mode.label,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (state.editorMode == ConfigEditorMode.VISUAL) {
                        OutlinedButton(
                            onClick = { showAddPropDialog = true },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "+ Key",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Button(
                            onClick = onSaveProperties,
                            enabled = state.hasUnsavedChanges,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "Save",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    } else {
                        Button(
                            onClick = onSaveProperties,
                            enabled = state.hasUnsavedChanges,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Save",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                if (state.hasUnsavedChanges) {
                    Text(
                        text = "Safety copy kept as server.properties.bak on save.",
                        style = MaterialTheme.typography.labelSmall,
                        color = BedrockColors.TextSecondary,
                    )
                }
                if (state.isSelectedServerRunning) {
                    Text(
                        text = "Server is running: restart BDS after saving for changes to take effect.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }
                state.rawValidationError?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusError,
                    )
                }
            }
        }

        if (state.editorMode == ConfigEditorMode.RAW) {
            item(key = "raw-editor") {
                SectionCard(modifier = Modifier.padding(bottom = 12.dp)) {
                    OutlinedTextField(
                        value = state.rawText,
                        onValueChange = onUpdateRawText,
                        label = { Text("server.properties (raw lossless)") },
                        textStyle = BedrockNumericStyles.labelNumeric,
                        minLines = 14,
                        maxLines = 28,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            if (entries.isEmpty()) {
                item(key = "empty-props") {
                    SectionCard {
                        Text(
                            text = "No server.properties entries loaded yet. Install BDS or apply Vanilla-Safe / + Key to create properties.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                item(key = "props-group-header") {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = if (filteredEntries.isEmpty()) {
                            RoundedCornerShape(16.dp)
                        } else {
                            RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Properties (${filteredEntries.size}/${entries.size})",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            OutlinedTextField(
                                value = filterQuery,
                                onValueChange = { filterQuery = it },
                                placeholder = { Text("Filter properties…") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (filteredEntries.isEmpty()) {
                                Text(
                                    text = "No properties match \"$filterQuery\".",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                itemsIndexed(
                    items = filteredEntries,
                    key = { idx, entry -> "prop-$idx-${entry.key}" },
                ) { idx, entry ->
                    val isLast = idx == filteredEntries.lastIndex
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = if (isLast) {
                            RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
                        } else {
                            RoundedCornerShape(0.dp)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                            OutlinedTextField(
                                value = entry.value,
                                onValueChange = { next -> onUpdateProperty(entry.key, next) },
                                label = {
                                    Text(
                                        text = entry.key,
                                        style = BedrockNumericStyles.labelNumeric,
                                    )
                                },
                                textStyle = BedrockNumericStyles.bodyNumeric,
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = 16.dp,
                                        end = 16.dp,
                                        top = 10.dp,
                                        bottom = if (isLast) 16.dp else 10.dp,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAddPropDialog) {
        AddPropertyDialog(
            onConfirm = { k, v ->
                showAddPropDialog = false
                onAddCustomProperty(k, v)
            },
            onDismiss = { showAddPropDialog = false },
        )
    }
}

@Composable
fun VanillaSafeDiffSheetContent(
    preview: VanillaSafeDiffPreviewState,
    onDismiss: () -> Unit,
    onConfirmApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Vanilla-Safe Optimization Diff",
            style = MaterialTheme.typography.headlineMedium,
            color = BedrockColors.TextPrimary,
        )
        Text(
            text = "Targeted for ${preview.cpuCores} host CPU cores (${if (preview.isRootChroot) "Root Chroot" else "PRoot"}). Preserves all unrelated properties and comments.",
            style = MaterialTheme.typography.bodyMedium,
            color = BedrockColors.TextSecondary,
        )

        if (preview.diffs.isEmpty()) {
            SectionCard {
                Text(
                    text = "All Vanilla-Safe performance values are already applied.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BedrockColors.StatusOnline,
                )
            }
        } else {
            SectionCard {
                preview.diffs.forEachIndexed { idx, diff ->
                    if (idx > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = diff.key,
                            style = BedrockNumericStyles.titleNumeric,
                            color = BedrockColors.TextPrimary,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Before: ${diff.previousValue ?: "<unset>"}",
                                style = BedrockNumericStyles.labelNumeric,
                                color = BedrockColors.StatusWarning,
                            )
                            Text(
                                text = "After: ${diff.newValue}",
                                style = BedrockNumericStyles.labelNumeric,
                                color = BedrockColors.StatusOnline,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Cancel",
                    maxLines = 1,
                    softWrap = false,
                )
            }
            Button(
                onClick = onConfirmApply,
                enabled = preview.diffs.isNotEmpty(),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = "Apply Diff",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun EngineBox64Section(
    state: ConfigUiState,
    onRequestBox64Preset: (Box64Preset) -> Unit,
    onUpdateCustomBox64Tuning: ((Box64CustomTuning) -> Box64CustomTuning) -> Unit,
    onResetCustomBox64Tuning: () -> Unit,
    onSetRootChrootEnabled: (Boolean) -> Unit,
    onSetDynaCacheEnabled: (Boolean) -> Unit,
    onSetDynarecPause: (Boolean) -> Unit,
    onSetLink2SymlinkEnabled: (Boolean) -> Unit,
    onSetForceNoSeccomp: (Boolean) -> Unit,
    onClearDynaCache: () -> Unit,
) {
    val activePreset = state.selectedServer?.box64Preset ?: Box64Preset.BALANCED
    val settings = state.serverSettings
    val customTuning = settings.customBox64Tuning
    val isSafePreset = activePreset == Box64Preset.SAFE

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "execution-backend-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Execution Backend",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    val (pillBg, pillBorder, pillText) = when (state.backendBadge) {
                        ExecutionBackendBadge.PROOT_FALLBACK -> Triple(
                            BedrockColors.WarningContainer,
                            BedrockColors.StatusWarning,
                            BedrockColors.StatusWarning,
                        )
                        ExecutionBackendBadge.ROOT_CHROOT -> Triple(
                            BedrockColors.OnlineContainer,
                            BedrockColors.StatusOnline,
                            BedrockColors.StatusOnline,
                        )
                        ExecutionBackendBadge.ROOT_ARMED -> Triple(
                            BedrockColors.CobaltMuted,
                            BedrockColors.CobaltAccent,
                            BedrockColors.TextPrimary,
                        )
                        ExecutionBackendBadge.PROOT -> Triple(
                            BedrockColors.GraphiteElevated,
                            BedrockColors.GraphiteBorder,
                            BedrockColors.TextSecondary,
                        )
                    }
                    StatusPill(
                        text = state.backendBadge.label,
                        containerColor = pillBg,
                        borderColor = pillBorder,
                        textColor = pillText,
                    )
                }
                FlagSwitchRow(
                    title = "Root Native Chroot (Zero PRoot)",
                    subtitle = "Runs Box64 directly in an isolated mount namespace without PRoot syscall overhead. Auto-falls back to PRoot if root (su) is unavailable. Applies on next start.",
                    checked = state.rootChrootEnabled,
                    onCheckedChange = onSetRootChrootEnabled,
                )
                state.lastBackendFallbackReason?.let { fallbackReason ->
                    ActionBanner(
                        title = "PRoot Fallback Active",
                        message = fallbackReason,
                        containerColor = BedrockColors.GraphiteElevated,
                        borderColor = BedrockColors.StatusWarning,
                    )
                }
            }
        }

        item(key = "box64-preset-card") {
            SectionCard {
                Text(
                    text = "Box64 v0.4.4 DynaRec Preset",
                    style = MaterialTheme.typography.titleMedium,
                    color = BedrockColors.TextPrimary,
                )
                Text(
                    text = "Uses exact upstream Box64 v0.4.4 variables. Switching presets clears DynaCache while stopped and applies on next start.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BedrockColors.TextSecondary,
                )

                Box64Preset.entries.forEach { preset ->
                    val selected = activePreset == preset
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected) BedrockColors.GraphiteElevated else BedrockColors.GraphiteBase,
                        border = BorderStroke(
                            1.dp,
                            if (selected) BedrockColors.CobaltAccent else BedrockColors.GraphiteBorder,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRequestBox64Preset(preset) },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { onRequestBox64Preset(preset) },
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = preset.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = BedrockColors.TextPrimary,
                                    )
                                    if (preset == Box64Preset.BALANCED) {
                                        StatusPill(
                                            text = "Recommended",
                                            containerColor = BedrockColors.CobaltMuted,
                                            borderColor = BedrockColors.CobaltAccent,
                                        )
                                    } else if (preset == Box64Preset.PERFORMANCE) {
                                        StatusPill(
                                            text = "Opt-In",
                                            containerColor = BedrockColors.GraphiteElevated,
                                            borderColor = BedrockColors.CobaltAccent,
                                        )
                                    }
                                }
                                val desc = when (preset) {
                                    Box64Preset.BALANCED ->
                                        "Fastest safe — STRONGMEM=2, SAFEFLAGS=2, WEAKBARRIER=1, DynaCache on"
                                    Box64Preset.PERFORMANCE ->
                                        "Faster chunks — STRONGMEM=1, FORWARD=256, SAFEFLAGS=1, BIGBLOCK=0 • Auto-recovers to Safe"
                                    Box64Preset.SAFE ->
                                        "Strict fallback — DynaCache off, WEAKBARRIER=0, strict FP/flags"
                                }
                                Text(
                                    text = desc,
                                    style = BedrockNumericStyles.labelNumeric,
                                    color = BedrockColors.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "advanced-dynarec-tuning-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Advanced DynaRec Tuning",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    val tuneLabel = when {
                        isSafePreset && customTuning.enabled -> "Ignored (Safe)"
                        customTuning.enabled -> "Custom"
                        else -> "Off"
                    }
                    val (tuneBg, tuneBorder, tuneText) = when {
                        isSafePreset && customTuning.enabled -> Triple(
                            BedrockColors.WarningContainer,
                            BedrockColors.StatusWarning,
                            BedrockColors.StatusWarning,
                        )
                        customTuning.enabled -> Triple(
                            BedrockColors.CobaltMuted,
                            BedrockColors.CobaltAccent,
                            BedrockColors.TextPrimary,
                        )
                        else -> Triple(
                            BedrockColors.GraphiteElevated,
                            BedrockColors.GraphiteBorder,
                            BedrockColors.TextSecondary,
                        )
                    }
                    StatusPill(
                        text = tuneLabel,
                        containerColor = tuneBg,
                        borderColor = tuneBorder,
                        textColor = tuneText,
                    )
                }

                FlagSwitchRow(
                    title = "Enable Custom DynaRec Overrides",
                    subtitle = "Opt-in validated Box64 v0.4.4 flags. Always ignored when Safe preset or crash recovery is active.",
                    checked = customTuning.enabled,
                    enabled = !isSafePreset,
                    onCheckedChange = { enabled ->
                        onUpdateCustomBox64Tuning { it.copy(enabled = enabled) }
                    },
                )

                if (isSafePreset && customTuning.enabled) {
                    Text(
                        text = "Safe preset is active: custom overrides are ignored until switching to Default or Performance.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }

                AnimatedVisibility(visible = customTuning.enabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        TuningOptionChipRow(
                            label = "STRONGMEM",
                            hint = "Memory ordering (2 = safest, 1 = faster)",
                            options = Box64CustomTuning.ALLOWED_STRONGMEM,
                            selectedValue = customTuning.strongMem,
                            enabled = !isSafePreset,
                            onSelect = { v -> onUpdateCustomBox64Tuning { it.copy(strongMem = v) } },
                        )
                        TuningOptionChipRow(
                            label = "BIGBLOCK",
                            hint = "0 = BDS-safe (1–2 may crash on some builds)",
                            options = Box64CustomTuning.ALLOWED_BIGBLOCK,
                            selectedValue = customTuning.bigBlock,
                            enabled = !isSafePreset,
                            onSelect = { v -> onUpdateCustomBox64Tuning { it.copy(bigBlock = v) } },
                        )
                        TuningOptionChipRow(
                            label = "CALLRET",
                            hint = "0 = safe, 1 = fast, 2 = dirty-block safe return",
                            options = Box64CustomTuning.ALLOWED_CALLRET,
                            selectedValue = customTuning.callRet,
                            enabled = !isSafePreset,
                            onSelect = { v -> onUpdateCustomBox64Tuning { it.copy(callRet = v) } },
                        )
                        TuningOptionChipRow(
                            label = "SAFEFLAGS",
                            hint = "x86 flag preservation (1 = balanced, 2 = strictest)",
                            options = Box64CustomTuning.ALLOWED_SAFEFLAGS,
                            selectedValue = customTuning.safeFlags,
                            enabled = !isSafePreset,
                            onSelect = { v -> onUpdateCustomBox64Tuning { it.copy(safeFlags = v) } },
                        )
                        TuningOptionChipRow(
                            label = "FORWARD",
                            hint = "Max forward block scan instructions",
                            options = Box64CustomTuning.ALLOWED_FORWARD,
                            selectedValue = customTuning.forward,
                            enabled = !isSafePreset,
                            onSelect = { v -> onUpdateCustomBox64Tuning { it.copy(forward = v) } },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        FlagSwitchRow(
                            title = "Aligned Atomics (ALIGNED_ATOMICS=1)",
                            subtitle = "ARM64-only faster aligned atomic operations (clears DynaCache when changed)",
                            checked = customTuning.alignedAtomics,
                            enabled = !isSafePreset,
                            onCheckedChange = { checked ->
                                onUpdateCustomBox64Tuning { it.copy(alignedAtomics = checked) }
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        FlagSwitchRow(
                            title = "Read-Only DynaCache (DYNACACHE=2)",
                            subtitle = "Reads warmed JIT cache without disk writes (never wipes /box64_cache)",
                            checked = customTuning.dynaCacheReadOnly && settings.dynaCacheEnabled && !isSafePreset,
                            enabled = settings.dynaCacheEnabled && !isSafePreset,
                            onCheckedChange = { checked ->
                                onUpdateCustomBox64Tuning { it.copy(dynaCacheReadOnly = checked) }
                            },
                        )
                        OutlinedButton(
                            onClick = onResetCustomBox64Tuning,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Reset to Defaults",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }

        item(key = "engine-flags-card") {
            SectionCard {
                Text(
                    text = "PRoot & Box64 Runtime Flags",
                    style = MaterialTheme.typography.titleMedium,
                    color = BedrockColors.TextPrimary,
                )
                FlagSwitchRow(
                    title = "BOX64_DYNACACHE",
                    subtitle = "Cache translated JIT blocks (${formatBytes(state.dynaCacheSizeBytes)} used)",
                    checked = settings.dynaCacheEnabled && !isSafePreset,
                    enabled = !isSafePreset,
                    onCheckedChange = onSetDynaCacheEnabled,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FlagSwitchRow(
                    title = "BOX64_DYNAREC_PAUSE",
                    subtitle = "Throttle spinlocks via pause/yield handling",
                    checked = settings.dynarecPause,
                    onCheckedChange = onSetDynarecPause,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FlagSwitchRow(
                    title = "PRoot --link2symlink",
                    subtitle = "Emulate hardlinks inside Android app storage (recommended)",
                    checked = settings.link2SymlinkEnabled,
                    onCheckedChange = onSetLink2SymlinkEnabled,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                FlagSwitchRow(
                    title = "Manual PROOT_NO_SECCOMP",
                    subtitle = "Force seccomp filter off (fallback only if kernel blocks seccomp)",
                    checked = settings.forceNoSeccomp,
                    onCheckedChange = onSetForceNoSeccomp,
                )
                if (settings.forceNoSeccomp) {
                    ActionBanner(
                        title = "Manual No-Seccomp Override Active",
                        message = "Running without seccomp degrades PRoot syscall filtering performance.",
                        containerColor = BedrockColors.GraphiteElevated,
                        borderColor = BedrockColors.StatusWarning,
                    )
                }
            }
        }

        item(key = "dynacache-clear-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Box64 DynaCache Storage",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                        )
                        Text(
                            text = "Current size: ${formatBytes(state.dynaCacheSizeBytes)}",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    OutlinedButton(
                        onClick = onClearDynaCache,
                        enabled = !state.isSelectedServerRunning,
                    ) {
                        Text(
                            text = "Clear DynaCache",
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
private fun TuningOptionChipRow(
    label: String,
    hint: String,
    options: List<Int>,
    selectedValue: Int,
    enabled: Boolean,
    onSelect: (Int) -> Unit,
) {
    val contentAlpha = if (enabled) 1f else 0.48f
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = BedrockNumericStyles.bodyNumeric,
            color = BedrockColors.TextPrimary.copy(alpha = contentAlpha),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = hint,
            style = MaterialTheme.typography.labelSmall,
            color = BedrockColors.TextSecondary.copy(alpha = contentAlpha),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { value ->
                FilterChip(
                    selected = selectedValue == value,
                    enabled = enabled,
                    onClick = { onSelect(value) },
                    label = {
                        Text(
                            text = value.toString(),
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

@Composable
private fun FlagSwitchRow(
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
                style = BedrockNumericStyles.bodyNumeric,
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
private fun AddPropertyDialog(
    onConfirm: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    val valid = key.trim().isNotEmpty() && !key.contains('=') && !key.contains('\n') && !value.contains('\n')

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Add / Set Property") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("Key (e.g. view-distance)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("Value") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(key.trim(), value) },
                enabled = valid,
            ) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
