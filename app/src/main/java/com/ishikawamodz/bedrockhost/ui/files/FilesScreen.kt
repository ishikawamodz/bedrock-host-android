package com.ishikawamodz.bedrockhost.ui.files

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.storage.BackupEntry
import com.ishikawamodz.bedrockhost.storage.BedrockPackCategory
import com.ishikawamodz.bedrockhost.storage.ConflictPolicy
import com.ishikawamodz.bedrockhost.storage.ExtractMode
import com.ishikawamodz.bedrockhost.storage.InstalledBedrockPack
import com.ishikawamodz.bedrockhost.storage.WorldEntry
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.CompactInlineBanner
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun FilesScreen(
    viewModel: FilesViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val serverId = state.selectedServer?.id

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.shareEvents.collect { event ->
            val ok = shareStagedFile(context, event.file, event.mimeType)
            if (!ok) {
                onShowMessage("No app available to share ${event.file.name}")
            }
        }
    }

    LaunchedEffect(serverId, state.isSelectedServerRunning) {
        viewModel.loadForSelectedServer()
    }

    val importPackOrWorldLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val staged = withContext(Dispatchers.IO) {
                copySafUriToTempFile(context, uri, fallbackName = "import.zip")
            }
            staged.onSuccess { (tempFile, displayName) ->
                viewModel.importArchiveTempFile(tempFile, displayName)
            }.onFailure { err ->
                onShowMessage(err.message ?: "Could not read selected archive")
            }
        }
    }

    val uploadFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val appContext = context.applicationContext
        scope.launch {
            val items = withContext(Dispatchers.IO) {
                uris.mapIndexed { idx, uri ->
                    val name = querySafDisplayName(
                        context = appContext,
                        uri = uri,
                        fallback = "upload_${idx + 1}.bin",
                    )
                    QueuedUploadItem(
                        displayName = name,
                        openInputStream = { appContext.contentResolver.openInputStream(uri) },
                    )
                }
            }
            viewModel.enqueueUploads(items)
        }
    }

    val saveToDeviceLauncher = rememberLauncherForActivityResult(
        contract = SaveToDeviceContract(),
    ) { targetUri: Uri? ->
        if (targetUri == null) {
            viewModel.cancelPendingDeviceExport()
        } else {
            viewModel.completePendingDeviceExport(context.applicationContext, targetUri)
        }
    }

    FilesScreenContent(
        state = state,
        onSelectSubTab = viewModel::selectSubTab,
        onSearchQueryChange = viewModel::updateSearchQuery,
        onSelectSortMode = viewModel::selectSortMode,
        onUploadFiles = { uploadFilesLauncher.launch(arrayOf("*/*")) },
        onImportPackOrWorld = { importPackOrWorldLauncher.launch(arrayOf("*/*")) },
        onCreateBackup = viewModel::createBackup,
        onRefresh = viewModel::refresh,
        onNavigateBreadcrumb = viewModel::navigateToBreadcrumb,
        onNavigateUp = viewModel::navigateUp,
        onEntryClick = viewModel::openFileForEdit,
        onToggleSelection = viewModel::toggleEntrySelection,
        onClearSelection = viewModel::clearSelection,
        onCreateFolder = viewModel::createFolder,
        onCreateFile = viewModel::createFile,
        onRenameEntry = viewModel::renameEntry,
        onDeleteEntry = viewModel::deleteEntry,
        onDeleteSelected = viewModel::deleteSelectedEntries,
        onDuplicateEntry = viewModel::duplicateEntry,
        onStageClipboard = viewModel::stageClipboard,
        onPasteClipboard = viewModel::pasteClipboardHere,
        onCancelClipboard = viewModel::cancelClipboard,
        onArchiveEntries = viewModel::archiveEntries,
        onExtractArchive = viewModel::extractArchive,
        onSaveEntryToDevice = { entry ->
            viewModel.beginEntryDeviceExport(entry)?.let { req ->
                saveToDeviceLauncher.launch(req)
            }
        },
        onSaveSelectedToDevice = {
            viewModel.beginSelectedDeviceExport()?.let { req ->
                saveToDeviceLauncher.launch(req)
            }
        },
        onShareEntry = viewModel::requestShareEntry,
        onResolveUploadConflict = viewModel::resolveUploadConflict,
        onSetActiveWorld = viewModel::setActiveWorld,
        onSaveWorldToDevice = { world ->
            viewModel.beginWorldDeviceExport(world)?.let { req ->
                saveToDeviceLauncher.launch(req)
            }
        },
        onDuplicateWorld = viewModel::duplicateWorld,
        onRenameWorld = viewModel::renameWorld,
        onDeleteWorld = viewModel::deleteWorld,
        onSelectPackWorld = viewModel::selectPackWorld,
        onSelectPackCategory = viewModel::selectPackCategory,
        onSetShowStockPacks = viewModel::setShowStockPacks,
        onTogglePackEnabled = viewModel::togglePackEnabled,
        onDeleteCustomPack = viewModel::deleteCustomPack,
        onSaveBackupToDevice = { backup ->
            viewModel.beginBackupDeviceExport(backup)?.let { req ->
                saveToDeviceLauncher.launch(req)
            }
        },
        onShareBackup = viewModel::requestShareBackup,
        onRestoreBackup = viewModel::restoreBackup,
        onDeleteBackup = viewModel::deleteBackup,
        onUpdateEditorContent = viewModel::updateEditorContent,
        onDismissEditor = viewModel::dismissEditor,
        onSaveEditor = viewModel::saveEditor,
        modifier = modifier,
    )
}

@Composable
fun FilesScreenContent(
    state: FilesUiState,
    onSelectSubTab: (FilesSubTab) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onSelectSortMode: (FileSortMode) -> Unit,
    onUploadFiles: () -> Unit,
    onImportPackOrWorld: () -> Unit,
    onCreateBackup: () -> Unit,
    onRefresh: () -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUp: () -> Unit,
    onEntryClick: (FileBrowserEntry) -> Unit,
    onToggleSelection: (String) -> Unit,
    onClearSelection: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onCreateFile: (String) -> Unit,
    onRenameEntry: (documentId: String, newName: String) -> Unit,
    onDeleteEntry: (documentId: String) -> Unit,
    onDeleteSelected: () -> Unit,
    onDuplicateEntry: (relativePath: String) -> Unit,
    onStageClipboard: (List<String>, ClipboardOpMode) -> Unit,
    onPasteClipboard: () -> Unit,
    onCancelClipboard: () -> Unit,
    onArchiveEntries: (List<String>, String) -> Unit,
    onExtractArchive: (String, ExtractMode, ConflictPolicy) -> Unit,
    onSaveEntryToDevice: (FileBrowserEntry) -> Unit,
    onSaveSelectedToDevice: () -> Unit,
    onShareEntry: (FileBrowserEntry) -> Unit,
    onResolveUploadConflict: (UploadConflictResolution) -> Unit,
    onSetActiveWorld: (String) -> Unit,
    onSaveWorldToDevice: (WorldEntry) -> Unit,
    onDuplicateWorld: (String) -> Unit,
    onRenameWorld: (String, String) -> Unit,
    onDeleteWorld: (String) -> Unit,
    onSelectPackWorld: (String) -> Unit,
    onSelectPackCategory: (BedrockPackCategory) -> Unit,
    onSetShowStockPacks: (Boolean) -> Unit,
    onTogglePackEnabled: (InstalledBedrockPack, Boolean) -> Unit,
    onDeleteCustomPack: (InstalledBedrockPack) -> Unit,
    onSaveBackupToDevice: (BackupEntry) -> Unit,
    onShareBackup: (BackupEntry) -> Unit,
    onRestoreBackup: (String) -> Unit,
    onDeleteBackup: (String) -> Unit,
    onUpdateEditorContent: (String) -> Unit,
    onDismissEditor: () -> Unit,
    onSaveEditor: (triggerReload: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var showCreateFileDialog by remember { mutableStateOf(false) }
    var entryToRename by remember { mutableStateOf<FileBrowserEntry?>(null) }
    var entryToDelete by remember { mutableStateOf<FileBrowserEntry?>(null) }
    var showDeleteSelectedConfirm by remember { mutableStateOf(false) }
    var archiveTargets by remember { mutableStateOf<Pair<List<String>, String>?>(null) }
    var entryToExtract by remember { mutableStateOf<FileBrowserEntry?>(null) }
    var worldToRename by remember { mutableStateOf<WorldEntry?>(null) }
    var worldToDelete by remember { mutableStateOf<WorldEntry?>(null) }
    var packToDelete by remember { mutableStateOf<InstalledBedrockPack?>(null) }
    var backupToRestore by remember { mutableStateOf<BackupEntry?>(null) }
    var backupToDelete by remember { mutableStateOf<BackupEntry?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        // Compact scrollable FilterChip sub-tab row (never a second stacked SegmentedButtonRow)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilesSubTab.entries.forEach { tab ->
                val countSuffix = when (tab) {
                    FilesSubTab.BROWSE -> ""
                    FilesSubTab.WORLDS -> if (state.worlds.isNotEmpty()) " (${state.worlds.size})" else ""
                    FilesSubTab.PACKS -> ""
                    FilesSubTab.BACKUPS -> if (state.backups.isNotEmpty()) " (${state.backups.size})" else ""
                }
                FilterChip(
                    selected = state.subTab == tab,
                    onClick = { onSelectSubTab(tab) },
                    label = {
                        Text(
                            text = "${tab.label}$countSuffix",
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = BedrockColors.CobaltMuted,
                        selectedLabelColor = BedrockColors.TextPrimary,
                        containerColor = BedrockColors.GraphiteSurface,
                        labelColor = BedrockColors.TextSecondary,
                    ),
                )
            }
        }

        if (state.isAnyOperationBusy) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val busyLabel = state.busyOperationLabel ?: when {
                    state.isImporting -> "Importing archive…"
                    state.isBackingUp -> "Creating backup…"
                    state.isRestoring -> "Restoring worlds…"
                    else -> "Working…"
                }
                Text(
                    text = busyLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = BedrockColors.CobaltAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = BedrockColors.CobaltAccent,
                    trackColor = BedrockColors.GraphiteElevated,
                )
            }
        }

        when (state.subTab) {
            FilesSubTab.BROWSE -> BrowseTabContent(
                state = state,
                onSearchQueryChange = onSearchQueryChange,
                onSelectSortMode = onSelectSortMode,
                onUploadFiles = onUploadFiles,
                onImportPackOrWorld = onImportPackOrWorld,
                onRefresh = onRefresh,
                onNavigateBreadcrumb = onNavigateBreadcrumb,
                onNavigateUp = onNavigateUp,
                onOpenCreateFolder = { showCreateFolderDialog = true },
                onOpenCreateFile = { showCreateFileDialog = true },
                onEntryClick = onEntryClick,
                onToggleSelection = onToggleSelection,
                onClearSelection = onClearSelection,
                onArchiveSingle = { entry ->
                    archiveTargets = listOf(entry.relativePath) to "${entry.name}.zip"
                },
                onArchiveSelected = {
                    val selected = state.selectedRelativePaths.toList()
                    if (selected.isNotEmpty()) {
                        val defaultName = if (selected.size == 1) {
                            "${selected[0].substringAfterLast('/')}.zip"
                        } else {
                            "archive.zip"
                        }
                        archiveTargets = selected to defaultName
                    }
                },
                onExtractEntry = { entryToExtract = it },
                onSaveEntryToDevice = onSaveEntryToDevice,
                onSaveSelectedToDevice = onSaveSelectedToDevice,
                onShareEntry = onShareEntry,
                onDuplicateEntry = onDuplicateEntry,
                onCopyEntry = { onStageClipboard(listOf(it.relativePath), ClipboardOpMode.COPY) },
                onMoveEntry = { onStageClipboard(listOf(it.relativePath), ClipboardOpMode.MOVE) },
                onCopySelected = {
                    onStageClipboard(state.selectedRelativePaths.toList(), ClipboardOpMode.COPY)
                },
                onMoveSelected = {
                    onStageClipboard(state.selectedRelativePaths.toList(), ClipboardOpMode.MOVE)
                },
                onPasteClipboard = onPasteClipboard,
                onCancelClipboard = onCancelClipboard,
                onRenameEntry = { entryToRename = it },
                onDeleteEntry = { entryToDelete = it },
                onDeleteSelected = { showDeleteSelectedConfirm = true },
            )

            FilesSubTab.WORLDS -> WorldsTabContent(
                state = state,
                onCreateBackup = onCreateBackup,
                onImportWorld = onImportPackOrWorld,
                onSetActiveWorld = onSetActiveWorld,
                onSaveWorldToDevice = onSaveWorldToDevice,
                onDuplicateWorld = onDuplicateWorld,
                onRenameWorld = { worldToRename = it },
                onDeleteWorld = { worldToDelete = it },
            )

            FilesSubTab.PACKS -> PacksTabContent(
                state = state,
                onImportPack = onImportPackOrWorld,
                onSelectPackWorld = onSelectPackWorld,
                onSelectPackCategory = onSelectPackCategory,
                onSetShowStockPacks = onSetShowStockPacks,
                onTogglePackEnabled = onTogglePackEnabled,
                onDeletePack = { packToDelete = it },
            )

            FilesSubTab.BACKUPS -> BackupsTabContent(
                state = state,
                onCreateBackup = onCreateBackup,
                onSaveBackupToDevice = onSaveBackupToDevice,
                onShareBackup = onShareBackup,
                onRestoreBackup = { backupToRestore = it },
                onDeleteBackup = { backupToDelete = it },
            )
        }
    }

    // ---- Dialogs ----

    state.uploadConflict?.let { conflict ->
        UploadConflictDialog(
            conflict = conflict,
            onResolve = onResolveUploadConflict,
        )
    }

    if (showCreateFolderDialog) {
        TextNameDialog(
            title = "New Folder",
            label = "Folder name",
            confirmLabel = "Create",
            initialValue = "",
            onConfirm = { name ->
                showCreateFolderDialog = false
                onCreateFolder(name)
            },
            onDismiss = { showCreateFolderDialog = false },
        )
    }

    if (showCreateFileDialog) {
        TextNameDialog(
            title = "New File",
            label = "File name (e.g. notes.txt, config.json)",
            confirmLabel = "Create",
            initialValue = "",
            onConfirm = { name ->
                showCreateFileDialog = false
                onCreateFile(name)
            },
            onDismiss = { showCreateFileDialog = false },
        )
    }

    entryToRename?.let { target ->
        TextNameDialog(
            title = "Rename",
            label = "New name",
            confirmLabel = "Rename",
            initialValue = target.name,
            onConfirm = { newName ->
                entryToRename = null
                onRenameEntry(target.documentId, newName)
            },
            onDismiss = { entryToRename = null },
        )
    }

    entryToDelete?.let { target ->
        ConfirmDangerDialog(
            title = "Delete ${target.name}?",
            body = if (target.isDirectory) {
                "This permanently removes the folder and all files inside it."
            } else {
                "This permanently removes ${target.relativePath}."
            },
            confirmLabel = "Delete",
            onConfirm = {
                entryToDelete = null
                onDeleteEntry(target.documentId)
            },
            onDismiss = { entryToDelete = null },
        )
    }

    if (showDeleteSelectedConfirm) {
        val count = state.selectedRelativePaths.size
        ConfirmDangerDialog(
            title = "Delete $count selected item(s)?",
            body = "This permanently removes the selected files and folders from server storage.",
            confirmLabel = "Delete",
            onConfirm = {
                showDeleteSelectedConfirm = false
                onDeleteSelected()
            },
            onDismiss = { showDeleteSelectedConfirm = false },
        )
    }

    archiveTargets?.let { (paths, suggestedName) ->
        TextNameDialog(
            title = "Archive (.zip)",
            label = "Archive filename",
            confirmLabel = "Create ZIP",
            initialValue = suggestedName,
            onConfirm = { archiveName ->
                archiveTargets = null
                onArchiveEntries(paths, archiveName)
            },
            onDismiss = { archiveTargets = null },
        )
    }

    entryToExtract?.let { archiveEntry ->
        ExtractArchiveDialog(
            archiveName = archiveEntry.name,
            onConfirm = { mode, policy ->
                entryToExtract = null
                onExtractArchive(archiveEntry.relativePath, mode, policy)
            },
            onDismiss = { entryToExtract = null },
        )
    }

    worldToRename?.let { target ->
        TextNameDialog(
            title = "Rename World",
            label = "World folder name",
            confirmLabel = "Rename",
            initialValue = target.folderName,
            onConfirm = { newName ->
                worldToRename = null
                onRenameWorld(target.folderName, newName)
            },
            onDismiss = { worldToRename = null },
        )
    }

    worldToDelete?.let { target ->
        ConfirmDangerDialog(
            title = "Delete world '${target.displayName}'?",
            body = "Permanently deletes worlds/${target.folderName} (${formatBytes(target.sizeBytes)}). Back up first if needed.",
            confirmLabel = "Delete World",
            onConfirm = {
                worldToDelete = null
                onDeleteWorld(target.folderName)
            },
            onDismiss = { worldToDelete = null },
        )
    }

    packToDelete?.let { target ->
        ConfirmDangerDialog(
            title = "Delete pack '${target.name}'?",
            body = "Removes ${target.relativePath} and unregisters it from world pack JSON files.",
            confirmLabel = "Delete Pack",
            onConfirm = {
                packToDelete = null
                onDeleteCustomPack(target)
            },
            onDismiss = { packToDelete = null },
        )
    }

    backupToRestore?.let { target ->
        ConfirmDangerDialog(
            title = "Restore Backup?",
            body = "Restoring ${target.fileName} replaces the current worlds/ folder atomically. Make sure you have backed up recent changes.",
            confirmLabel = "Restore",
            destructive = false,
            onConfirm = {
                backupToRestore = null
                onRestoreBackup(target.fileName)
            },
            onDismiss = { backupToRestore = null },
        )
    }

    backupToDelete?.let { target ->
        ConfirmDangerDialog(
            title = "Delete Backup?",
            body = "Permanently delete ${target.fileName} (${formatBytes(target.sizeBytes)})?",
            confirmLabel = "Delete",
            onConfirm = {
                backupToDelete = null
                onDeleteBackup(target.fileName)
            },
            onDismiss = { backupToDelete = null },
        )
    }

    state.editor?.let { editorState ->
        CodeEditorDialog(
            editor = editorState,
            isServerRunning = state.isSelectedServerRunning,
            onContentChange = onUpdateEditorContent,
            onSave = { onSaveEditor(false) },
            onSaveAndReload = { onSaveEditor(true) },
            onDismiss = onDismissEditor,
        )
    }
}

@Composable
private fun BrowseTabContent(
    state: FilesUiState,
    onSearchQueryChange: (String) -> Unit,
    onSelectSortMode: (FileSortMode) -> Unit,
    onUploadFiles: () -> Unit,
    onImportPackOrWorld: () -> Unit,
    onRefresh: () -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUp: () -> Unit,
    onOpenCreateFolder: () -> Unit,
    onOpenCreateFile: () -> Unit,
    onEntryClick: (FileBrowserEntry) -> Unit,
    onToggleSelection: (String) -> Unit,
    onClearSelection: () -> Unit,
    onArchiveSingle: (FileBrowserEntry) -> Unit,
    onArchiveSelected: () -> Unit,
    onExtractEntry: (FileBrowserEntry) -> Unit,
    onSaveEntryToDevice: (FileBrowserEntry) -> Unit,
    onSaveSelectedToDevice: () -> Unit,
    onShareEntry: (FileBrowserEntry) -> Unit,
    onDuplicateEntry: (String) -> Unit,
    onCopyEntry: (FileBrowserEntry) -> Unit,
    onMoveEntry: (FileBrowserEntry) -> Unit,
    onCopySelected: () -> Unit,
    onMoveSelected: () -> Unit,
    onPasteClipboard: () -> Unit,
    onCancelClipboard: () -> Unit,
    onRenameEntry: (FileBrowserEntry) -> Unit,
    onDeleteEntry: (FileBrowserEntry) -> Unit,
    onDeleteSelected: () -> Unit,
) {
    val inSelectionMode = state.selectedRelativePaths.isNotEmpty()
    val busy = state.isAnyOperationBusy

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Pending Paste / Move banner
        state.clipboard?.let { clip ->
            item(key = "clipboard-banner") {
                val modeLabel = if (clip.mode == ClipboardOpMode.COPY) "copy" else "move"
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = BedrockColors.CobaltMuted.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, BedrockColors.CobaltAccent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "${clip.relativePaths.size} item(s) ready to $modeLabel",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = BedrockColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalButton(
                            onClick = onPasteClipboard,
                            enabled = !busy && !state.isCurrentDirLiveLocked,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text("Paste Here", maxLines = 1, softWrap = false)
                        }
                        TextButton(
                            onClick = onCancelClipboard,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                        ) {
                            Text("Cancel", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // Main Browser Card
        item(key = "browse-card") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Breadcrumbs + Live Lock pill
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            BreadcrumbChip(
                                label = state.selectedServer?.name ?: "Server",
                                selected = state.breadcrumbs.isEmpty(),
                                onClick = { onNavigateBreadcrumb(-1) },
                            )
                            state.breadcrumbs.forEachIndexed { idx, segment ->
                                Text(
                                    text = "/",
                                    style = BedrockNumericStyles.labelNumeric,
                                    color = BedrockColors.TextSecondary,
                                )
                                BreadcrumbChip(
                                    label = segment,
                                    selected = idx == state.breadcrumbs.lastIndex,
                                    onClick = { onNavigateBreadcrumb(idx) },
                                )
                            }
                        }
                        if (state.isCurrentDirLiveLocked) {
                            StatusPill(
                                text = "Live Lock",
                                containerColor = BedrockColors.WarningContainer,
                                borderColor = BedrockColors.StatusWarning,
                                textColor = BedrockColors.StatusWarning,
                            )
                        }
                    }

                    // Search + Sort chips
                    OutlinedTextField(
                        value = state.searchQuery,
                        onValueChange = onSearchQueryChange,
                        placeholder = { Text("Search files in this folder…", maxLines = 1) },
                        leadingIcon = {
                            Icon(
                                imageVector = BedrockIcons.Search,
                                contentDescription = null,
                                tint = BedrockColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        trailingIcon = if (state.searchQuery.isNotEmpty()) {
                            {
                                IconButton(onClick = { onSearchQueryChange("") }) {
                                    Icon(
                                        imageVector = BedrockIcons.Close,
                                        contentDescription = "Clear search",
                                        tint = BedrockColors.TextSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        } else {
                            null
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FileSortMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.sortMode == mode,
                                onClick = { onSelectSortMode(mode) },
                                label = { Text(mode.label, maxLines = 1, softWrap = false) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = BedrockColors.CobaltMuted,
                                    selectedLabelColor = BedrockColors.TextPrimary,
                                    containerColor = BedrockColors.GraphiteElevated,
                                    labelColor = BedrockColors.TextSecondary,
                                ),
                            )
                        }
                        Spacer(modifier = Modifier.width(4.dp))
                        if (state.currentRelativePath.isNotEmpty()) {
                            TextButton(
                                onClick = onNavigateUp,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Up", maxLines = 1, softWrap = false)
                            }
                        } else {
                            TextButton(
                                onClick = onRefresh,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("Refresh", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    // Compact Single-Line Toolbar or Multi-Select Action Bar
                    if (inSelectionMode) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = BedrockColors.GraphiteElevated,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${state.selectedRelativePaths.size} selected",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = BedrockColors.CobaltAccent,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                    TextButton(
                                        onClick = onClearSelection,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    ) {
                                        Text("Clear", maxLines = 1, softWrap = false)
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilledTonalButton(
                                        onClick = onArchiveSelected,
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text("Archive", maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        onClick = onSaveSelectedToDevice,
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text("Save To…", maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        onClick = onCopySelected,
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text("Copy", maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        onClick = onMoveSelected,
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Text("Move", maxLines = 1, softWrap = false)
                                    }
                                    OutlinedButton(
                                        onClick = onDeleteSelected,
                                        enabled = !busy,
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            contentColor = BedrockColors.StatusError,
                                        ),
                                    ) {
                                        Text("Delete", maxLines = 1, softWrap = false)
                                    }
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = onUploadFiles,
                                enabled = !busy && !state.isCurrentDirLiveLocked && state.selectedServer != null,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    imageVector = BedrockIcons.Upload,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Upload", maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = onOpenCreateFolder,
                                enabled = !busy && !state.isCurrentDirLiveLocked && state.selectedServer != null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text("+ Folder", maxLines = 1, softWrap = false)
                            }
                            OutlinedButton(
                                onClick = onOpenCreateFile,
                                enabled = !busy && !state.isCurrentDirLiveLocked && state.selectedServer != null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                Text("+ File", maxLines = 1, softWrap = false)
                            }
                            FilledTonalButton(
                                onClick = onImportPackOrWorld,
                                enabled = !busy && state.selectedServer != null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = BedrockColors.CobaltMuted,
                                    contentColor = BedrockColors.TextPrimary,
                                ),
                            ) {
                                Text("Import Pack/World", maxLines = 1, softWrap = false)
                            }
                        }
                    }

                    // File list
                    if (state.entries.isEmpty()) {
                        Text(
                            text = when {
                                state.isLoading -> "Loading files…"
                                state.searchQuery.isNotBlank() -> "No files match '${state.searchQuery}'."
                                else -> "Empty directory. Tap Upload, + Folder, or + File."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = BedrockColors.TextSecondary,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    } else {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            state.entries.forEachIndexed { idx, entry ->
                                if (idx > 0) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                                val isSelected = entry.relativePath in state.selectedRelativePaths
                                FileEntryRow(
                                    entry = entry,
                                    isSelected = isSelected,
                                    inSelectionMode = inSelectionMode,
                                    busy = busy,
                                    onTap = {
                                        if (inSelectionMode) {
                                            onToggleSelection(entry.relativePath)
                                        } else {
                                            onEntryClick(entry)
                                        }
                                    },
                                    onLongPress = { onToggleSelection(entry.relativePath) },
                                    onEdit = { onEntryClick(entry) },
                                    onExtract = { onExtractEntry(entry) },
                                    onArchive = { onArchiveSingle(entry) },
                                    onSaveToDevice = { onSaveEntryToDevice(entry) },
                                    onShare = { onShareEntry(entry) },
                                    onCopy = { onCopyEntry(entry) },
                                    onMove = { onMoveEntry(entry) },
                                    onDuplicate = { onDuplicateEntry(entry.relativePath) },
                                    onRename = { onRenameEntry(entry) },
                                    onDelete = { onDeleteEntry(entry) },
                                )
                            }
                        }
                    }
                }
            }
        }

        item(key = "saf-tip") {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = BedrockColors.GraphiteSurface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "Tip: Long-press files for multi-select, or browse directly in Android Files / MT Manager via SAF with live LevelDB write protection.",
                    style = MaterialTheme.typography.labelMedium,
                    color = BedrockColors.TextSecondary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
        }

        item(key = "browse-bottom-spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun WorldsTabContent(
    state: FilesUiState,
    onCreateBackup: () -> Unit,
    onImportWorld: () -> Unit,
    onSetActiveWorld: (String) -> Unit,
    onSaveWorldToDevice: (WorldEntry) -> Unit,
    onDuplicateWorld: (String) -> Unit,
    onRenameWorld: (WorldEntry) -> Unit,
    onDeleteWorld: (WorldEntry) -> Unit,
) {
    val busy = state.isAnyOperationBusy
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "worlds-actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onImportWorld,
                    enabled = !busy && !state.isSelectedServerRunning && state.selectedServer != null,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = BedrockIcons.Upload,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import .mcworld", maxLines = 1, softWrap = false)
                }
                FilledTonalButton(
                    onClick = onCreateBackup,
                    enabled = !busy && state.selectedServer != null,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = BedrockColors.CobaltMuted,
                        contentColor = BedrockColors.TextPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = BedrockIcons.Archive,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (state.isSelectedServerRunning) "Hot Backup" else "Backup Worlds",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        if (state.isSelectedServerRunning) {
            item(key = "worlds-running-notice") {
                CompactInlineBanner(
                    title = "Server is running",
                    subtitle = "Stop the server to switch active world, duplicate, rename, or delete. Save .mcworld uses live Hot Backup automatically.",
                    accentColor = BedrockColors.StatusWarning,
                )
            }
        }

        if (state.worlds.isEmpty()) {
            item(key = "worlds-empty") {
                SectionCard {
                    Text(
                        text = "No worlds found yet.",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                    )
                    Text(
                        text = "Start the server once to generate a default world, or import a .mcworld archive above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                }
            }
        } else {
            state.worlds.forEach { world ->
                item(key = "world-${world.folderName}") {
                    WorldEntryCard(
                        world = world,
                        isServerRunning = state.isSelectedServerRunning,
                        busy = busy,
                        onSetActive = { onSetActiveWorld(world.folderName) },
                        onBackup = onCreateBackup,
                        onSaveMcworld = { onSaveWorldToDevice(world) },
                        onDuplicate = { onDuplicateWorld(world.folderName) },
                        onRename = { onRenameWorld(world) },
                        onDelete = { onDeleteWorld(world) },
                    )
                }
            }
        }

        item(key = "worlds-bottom-spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun WorldEntryCard(
    world: WorldEntry,
    isServerRunning: Boolean,
    busy: Boolean,
    onSetActive: () -> Unit,
    onBackup: () -> Unit,
    onSaveMcworld: () -> Unit,
    onDuplicate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    SectionCard(
        borderColor = if (world.isActive) BedrockColors.CobaltAccent else null,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = world.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (world.isActive) {
                        StatusPill(
                            text = "Active",
                            containerColor = BedrockColors.OnlineContainer,
                            borderColor = BedrockColors.StatusOnline,
                            textColor = BedrockColors.StatusOnline,
                        )
                    }
                }
                Text(
                    text = "worlds/${world.folderName} • ${formatBytes(world.sizeBytes)}",
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    enabled = !busy,
                ) {
                    Icon(
                        imageVector = BedrockIcons.MoreVert,
                        contentDescription = "World actions",
                        tint = BedrockColors.TextSecondary,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = BedrockColors.GraphiteElevated,
                ) {
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        enabled = !isServerRunning && !busy,
                        onClick = {
                            menuExpanded = false
                            onDuplicate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        enabled = !isServerRunning && !busy,
                        onClick = {
                            menuExpanded = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                "Delete",
                                color = if (!isServerRunning && !busy) BedrockColors.StatusError else BedrockColors.TextSecondary,
                            )
                        },
                        enabled = !isServerRunning && !busy,
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!world.isActive) {
                Button(
                    onClick = onSetActive,
                    enabled = !isServerRunning && !busy,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("Set Active", maxLines = 1, softWrap = false)
                }
            }
            FilledTonalButton(
                onClick = onSaveMcworld,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = BedrockColors.CobaltMuted,
                    contentColor = BedrockColors.TextPrimary,
                ),
            ) {
                Icon(
                    imageVector = BedrockIcons.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save .mcworld", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = onBackup,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = if (isServerRunning) "Hot Backup" else "Backup",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun PacksTabContent(
    state: FilesUiState,
    onImportPack: () -> Unit,
    onSelectPackWorld: (String) -> Unit,
    onSelectPackCategory: (BedrockPackCategory) -> Unit,
    onSetShowStockPacks: (Boolean) -> Unit,
    onTogglePackEnabled: (InstalledBedrockPack, Boolean) -> Unit,
    onDeletePack: (InstalledBedrockPack) -> Unit,
) {
    val busy = state.isAnyOperationBusy
    val inventory = state.packInventory
    val availableWorlds = inventory?.availableWorlds ?: emptyList()
    val targetWorld = state.selectedPackWorld ?: inventory?.targetWorldName ?: "Bedrock level"
    var worldMenuExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "packs-header") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Target World",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.TextSecondary,
                        )
                        Box {
                            TextButton(
                                onClick = { if (availableWorlds.size > 1) worldMenuExpanded = true },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = targetWorld,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = BedrockColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (availableWorlds.size > 1) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(
                                        imageVector = BedrockIcons.ChevronDown,
                                        contentDescription = "Select target world",
                                        tint = BedrockColors.TextSecondary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = worldMenuExpanded,
                                onDismissRequest = { worldMenuExpanded = false },
                                containerColor = BedrockColors.GraphiteElevated,
                            ) {
                                availableWorlds.forEach { worldName ->
                                    DropdownMenuItem(
                                        text = { Text(worldName) },
                                        onClick = {
                                            worldMenuExpanded = false
                                            onSelectPackWorld(worldName)
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Button(
                        onClick = onImportPack,
                        enabled = !busy && state.selectedServer != null,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Extension,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Import Pack", maxLines = 1, softWrap = false)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = state.packCategoryFilter == BedrockPackCategory.BEHAVIOR,
                            onClick = { onSelectPackCategory(BedrockPackCategory.BEHAVIOR) },
                            label = { Text("Behavior", maxLines = 1, softWrap = false) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = BedrockColors.CobaltMuted,
                                selectedLabelColor = BedrockColors.TextPrimary,
                            ),
                        )
                        FilterChip(
                            selected = state.packCategoryFilter == BedrockPackCategory.RESOURCE,
                            onClick = { onSelectPackCategory(BedrockPackCategory.RESOURCE) },
                            label = { Text("Resource", maxLines = 1, softWrap = false) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = BedrockColors.CobaltMuted,
                                selectedLabelColor = BedrockColors.TextPrimary,
                            ),
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "Stock",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.TextSecondary,
                        )
                        Switch(
                            checked = state.showStockPacks,
                            onCheckedChange = onSetShowStockPacks,
                        )
                    }
                }
            }
        }

        if (state.isSelectedServerRunning) {
            item(key = "packs-restart-notice") {
                CompactInlineBanner(
                    title = "Restart server to apply pack changes",
                    subtitle = "World pack JSON updates take effect on the next BDS start.",
                    accentColor = BedrockColors.StatusWarning,
                )
            }
        }

        val packs = state.visiblePacks
        if (packs.isEmpty()) {
            item(key = "packs-empty") {
                SectionCard {
                    val kindLabel = if (state.packCategoryFilter == BedrockPackCategory.BEHAVIOR) {
                        "behavior"
                    } else {
                        "resource"
                    }
                    Text(
                        text = "No custom $kindLabel packs installed.",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                    )
                    Text(
                        text = "Import a .mcpack or .mcaddon archive, or enable Stock packs above to inspect built-in BDS packs.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                }
            }
        } else {
            packs.forEach { pack ->
                item(key = "pack-${pack.relativePath}") {
                    PackEntryCard(
                        pack = pack,
                        isServerRunning = state.isSelectedServerRunning,
                        busy = busy,
                        onToggleEnabled = { enabled -> onTogglePackEnabled(pack, enabled) },
                        onDelete = { onDeletePack(pack) },
                    )
                }
            }
        }

        item(key = "packs-bottom-spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun PackEntryCard(
    pack: InstalledBedrockPack,
    isServerRunning: Boolean,
    busy: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    SectionCard(
        borderColor = if (pack.isEnabledInTargetWorld) BedrockColors.CobaltAccent.copy(alpha = 0.6f) else null,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = pack.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (pack.isDevelopmentPack) {
                        StatusPill(
                            text = "Dev",
                            containerColor = BedrockColors.CobaltMuted,
                            borderColor = BedrockColors.CobaltAccent,
                            textColor = BedrockColors.TextPrimary,
                        )
                    }
                    if (pack.isStockPack) {
                        StatusPill(
                            text = "Stock",
                            containerColor = BedrockColors.GraphiteElevated,
                            borderColor = BedrockColors.GraphiteBorder,
                            textColor = BedrockColors.TextSecondary,
                        )
                    }
                }
                Text(
                    text = "v${pack.versionLabel} • ${pack.uuid.take(8)}…",
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextSecondary,
                    maxLines = 1,
                )
                if (pack.description.isNotBlank()) {
                    Text(
                        text = pack.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = BedrockColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Switch(
                checked = pack.isEnabledInTargetWorld,
                onCheckedChange = onToggleEnabled,
                enabled = !busy,
            )

            if (!pack.isStockPack) {
                IconButton(
                    onClick = onDelete,
                    enabled = !isServerRunning && !busy,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = BedrockIcons.Delete,
                        contentDescription = "Delete ${pack.name}",
                        tint = if (!isServerRunning && !busy) {
                            BedrockColors.StatusError
                        } else {
                            BedrockColors.GraphiteBorder
                        },
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun BackupsTabContent(
    state: FilesUiState,
    onCreateBackup: () -> Unit,
    onSaveBackupToDevice: (BackupEntry) -> Unit,
    onShareBackup: (BackupEntry) -> Unit,
    onRestoreBackup: (BackupEntry) -> Unit,
    onDeleteBackup: (BackupEntry) -> Unit,
) {
    val busy = state.isAnyOperationBusy
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "backups-action-card") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "World Backups (${state.backups.size})",
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = onCreateBackup,
                        enabled = !busy && state.selectedServer != null,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Archive,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        val label = when {
                            state.isBackingUp -> "Backing up…"
                            state.isSelectedServerRunning -> "Hot Backup"
                            else -> "Create Backup"
                        }
                        Text(label, maxLines = 1, softWrap = false)
                    }
                }
                if (state.isSelectedServerRunning) {
                    Text(
                        text = "Hot Backup runs save hold / save query / save resume safely. Stop the server to restore.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }

                if (state.backups.isEmpty()) {
                    Text(
                        text = "No backups yet. Tap Create Backup (or Hot Backup while running) to snapshot worlds/.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextSecondary,
                    )
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        state.backups.forEachIndexed { idx, backup ->
                            if (idx > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            BackupEntryRow(
                                backup = backup,
                                restoreEnabled = !state.isSelectedServerRunning && !busy,
                                actionEnabled = !busy,
                                onSaveToDevice = { onSaveBackupToDevice(backup) },
                                onShare = { onShareBackup(backup) },
                                onRestoreClick = { onRestoreBackup(backup) },
                                onDeleteClick = { onDeleteBackup(backup) },
                            )
                        }
                    }
                }
            }
        }

        item(key = "backups-bottom-spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun BreadcrumbChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) BedrockColors.CobaltMuted else BedrockColors.GraphiteElevated,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = BedrockColors.TextPrimary,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileEntryRow(
    entry: FileBrowserEntry,
    isSelected: Boolean,
    inSelectionMode: Boolean,
    busy: Boolean,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onEdit: () -> Unit,
    onExtract: () -> Unit,
    onArchive: () -> Unit,
    onSaveToDevice: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onDuplicate: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val canMutate = !entry.isLiveLocked && !entry.isAncestorOfLiveLock && !busy
    val canExportOrShare = !entry.isLiveLocked && !entry.isAncestorOfLiveLock && !busy
    var menuExpanded by remember { mutableStateOf(false) }

    val (icon, tint) = iconAndTintForEntry(entry)
    val formattedTime = remember(entry.lastModifiedEpochMs) {
        if (entry.lastModifiedEpochMs <= 0L) "" else {
            SimpleDateFormat("MMM d HH:mm", Locale.US).format(Date(entry.lastModifiedEpochMs))
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = onTap,
                onLongClick = onLongPress,
            )
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (inSelectionMode) {
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onLongPress() },
                modifier = Modifier.size(24.dp),
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = BedrockColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (entry.isLiveLocked) {
                    StatusPill(
                        text = "Live Lock",
                        containerColor = BedrockColors.WarningContainer,
                        borderColor = BedrockColors.StatusWarning,
                        textColor = BedrockColors.StatusWarning,
                    )
                }
            }
            val meta = if (entry.isDirectory) {
                val base = if (entry.isAncestorOfLiveLock) "Folder • Protected while running" else "Folder"
                if (formattedTime.isNotEmpty()) "$base • $formattedTime" else base
            } else {
                val sizeStr = formatBytes(entry.sizeBytes)
                if (formattedTime.isNotEmpty()) "$sizeStr • $formattedTime" else sizeStr
            }
            Text(
                text = meta,
                style = BedrockNumericStyles.labelNumeric,
                color = BedrockColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Visible Edit (pencil) IconButton on every editable text file
        if (entry.isEditableText && !inSelectionMode) {
            IconButton(
                onClick = onEdit,
                enabled = !busy,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    imageVector = BedrockIcons.Edit,
                    contentDescription = "Edit ${entry.name}",
                    tint = BedrockColors.CobaltAccent,
                    modifier = Modifier.size(18.dp),
                )
            }
        }

        if (!inSelectionMode) {
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    enabled = !busy,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = BedrockIcons.MoreVert,
                        contentDescription = "More actions for ${entry.name}",
                        tint = BedrockColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = BedrockColors.GraphiteElevated,
                ) {
                    if (entry.isEditableText) {
                        DropdownMenuItem(
                            text = { Text("Edit") },
                            leadingIcon = {
                                Icon(
                                    imageVector = BedrockIcons.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onEdit()
                            },
                        )
                    }
                    if (entry.isExtractableArchive) {
                        DropdownMenuItem(
                            text = { Text("Extract…") },
                            leadingIcon = {
                                Icon(
                                    imageVector = BedrockIcons.Extract,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            enabled = !busy,
                            onClick = {
                                menuExpanded = false
                                onExtract()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Archive (.zip)…") },
                        leadingIcon = {
                            Icon(
                                imageVector = BedrockIcons.Archive,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canExportOrShare,
                        onClick = {
                            menuExpanded = false
                            onArchive()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Save to Device…") },
                        leadingIcon = {
                            Icon(
                                imageVector = BedrockIcons.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canExportOrShare,
                        onClick = {
                            menuExpanded = false
                            onSaveToDevice()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Share…") },
                        leadingIcon = {
                            Icon(
                                imageVector = BedrockIcons.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canExportOrShare,
                        onClick = {
                            menuExpanded = false
                            onShare()
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = {
                            Icon(
                                imageVector = BedrockIcons.FolderCopy,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canExportOrShare,
                        onClick = {
                            menuExpanded = false
                            onCopy()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Move") },
                        enabled = canMutate,
                        onClick = {
                            menuExpanded = false
                            onMove()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Duplicate") },
                        enabled = canExportOrShare,
                        onClick = {
                            menuExpanded = false
                            onDuplicate()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        enabled = canMutate,
                        onClick = {
                            menuExpanded = false
                            onRename()
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Delete",
                                color = if (canMutate) BedrockColors.StatusError else BedrockColors.TextSecondary,
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = BedrockIcons.Delete,
                                contentDescription = null,
                                tint = if (canMutate) BedrockColors.StatusError else BedrockColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        enabled = canMutate,
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}

private fun iconAndTintForEntry(entry: FileBrowserEntry): Pair<ImageVector, Color> {
    if (entry.isLiveLocked) return BedrockIcons.Lock to BedrockColors.StatusWarning
    if (entry.isDirectory) return BedrockIcons.Folder to BedrockColors.CobaltAccent
    val lower = entry.name.lowercase()
    return when {
        entry.isExtractableArchive -> BedrockIcons.Archive to BedrockColors.StatusWarning
        lower.endsWith(".js") || lower.endsWith(".ts") || lower.endsWith(".mcfunction") ->
            BedrockIcons.Terminal to BedrockColors.ScriptingBlue
        lower.endsWith(".json") || lower.endsWith(".mcmeta") ->
            BedrockIcons.FileText to BedrockColors.StatusOnline
        else -> BedrockIcons.FileText to BedrockColors.TextSecondary
    }
}

@Composable
private fun BackupEntryRow(
    backup: BackupEntry,
    restoreEnabled: Boolean,
    actionEnabled: Boolean,
    onSaveToDevice: () -> Unit,
    onShare: () -> Unit,
    onRestoreClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val formattedDate = remember(backup.lastModifiedEpochMs) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(backup.lastModifiedEpochMs))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = backup.fileName,
                    style = BedrockNumericStyles.bodyNumeric.copy(fontWeight = FontWeight.Medium),
                    color = BedrockColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (backup.isPreUpgrade) {
                    StatusPill(
                        text = "Pre-upgrade",
                        containerColor = BedrockColors.GraphiteElevated,
                        borderColor = BedrockColors.GraphiteBorder,
                        textColor = BedrockColors.TextSecondary,
                    )
                }
            }
            Text(
                text = "$formattedDate • ${formatBytes(backup.sizeBytes)}",
                style = BedrockNumericStyles.labelNumeric,
                color = BedrockColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = onSaveToDevice,
                enabled = actionEnabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = BedrockColors.CobaltMuted,
                    contentColor = BedrockColors.TextPrimary,
                ),
            ) {
                Icon(
                    imageVector = BedrockIcons.Download,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text("Save to Device", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = onShare,
                enabled = actionEnabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Icon(
                    imageVector = BedrockIcons.Share,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text("Share", maxLines = 1, softWrap = false)
            }
            OutlinedButton(
                onClick = onRestoreClick,
                enabled = restoreEnabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text("Restore", maxLines = 1, softWrap = false)
            }
            TextButton(
                onClick = onDeleteClick,
                enabled = actionEnabled,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "Delete",
                    color = if (actionEnabled) BedrockColors.StatusError else BedrockColors.TextSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
