package com.ishikawamodz.bedrockhost.ui.files

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.runtime.ArchiveLimits
import com.ishikawamodz.bedrockhost.storage.BackupEntry
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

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

    LaunchedEffect(serverId, state.isSelectedServerRunning) {
        viewModel.loadForSelectedServer()
    }

    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val staged = withContext(Dispatchers.IO) {
                copyUriToTempFile(context, uri)
            }
            staged.onSuccess { (tempFile, displayName) ->
                viewModel.importArchiveTempFile(tempFile, displayName)
            }.onFailure { err ->
                onShowMessage(err.message ?: "Could not read selected archive")
            }
        }
    }

    FilesScreenContent(
        state = state,
        onImportPackOrWorld = {
            documentPickerLauncher.launch(arrayOf("*/*"))
        },
        onCreateBackup = viewModel::createBackup,
        onRefresh = viewModel::refresh,
        onNavigateBreadcrumb = viewModel::navigateToBreadcrumb,
        onNavigateUp = viewModel::navigateUp,
        onEntryClick = viewModel::openFileForEdit,
        onCreateFolder = viewModel::createFolder,
        onCreateFile = viewModel::createFile,
        onRenameEntry = viewModel::renameEntry,
        onDeleteEntry = viewModel::deleteEntry,
        onUpdateEditorContent = viewModel::updateEditorContent,
        onDismissEditor = viewModel::dismissEditor,
        onSaveEditor = viewModel::saveEditor,
        onRestoreBackup = viewModel::restoreBackup,
        onDeleteBackup = viewModel::deleteBackup,
        modifier = modifier,
    )
}

@Composable
fun FilesScreenContent(
    state: FilesUiState,
    onImportPackOrWorld: () -> Unit,
    onCreateBackup: () -> Unit,
    onRefresh: () -> Unit,
    onNavigateBreadcrumb: (Int) -> Unit,
    onNavigateUp: () -> Unit,
    onEntryClick: (FileBrowserEntry) -> Unit,
    onCreateFolder: (String) -> Unit,
    onCreateFile: (String) -> Unit,
    onRenameEntry: (documentId: String, newName: String) -> Unit,
    onDeleteEntry: (documentId: String) -> Unit,
    onUpdateEditorContent: (String) -> Unit,
    onDismissEditor: () -> Unit,
    onSaveEditor: (triggerReload: Boolean) -> Unit,
    onRestoreBackup: (String) -> Unit,
    onDeleteBackup: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var showCreateFileDialog by remember { mutableStateOf(false) }
    var entryToRename by remember { mutableStateOf<FileBrowserEntry?>(null) }
    var entryToDelete by remember { mutableStateOf<FileBrowserEntry?>(null) }
    var backupToRestore by remember { mutableStateOf<BackupEntry?>(null) }
    var backupToDelete by remember { mutableStateOf<BackupEntry?>(null) }

    val busy = state.isImporting || state.isBackingUp || state.isRestoring

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Quick Actions Card
        item(key = "files-quick-actions") {
            SectionCard {
                Text(
                    text = "Content & Backups",
                    style = MaterialTheme.typography.titleMedium,
                    color = BedrockColors.TextPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onImportPackOrWorld,
                        enabled = !busy && state.selectedServer != null,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Upload,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.isImporting) "Importing…" else "Import Pack / World",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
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
                        val backupLabel = when {
                            state.isBackingUp -> "Backing up…"
                            state.isSelectedServerRunning -> "Hot Backup"
                            else -> "Create Backup"
                        }
                        Text(
                            text = backupLabel,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (busy) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = BedrockColors.CobaltAccent,
                        trackColor = BedrockColors.GraphiteElevated,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = BedrockColors.GraphiteElevated,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Tip: Bedrock Host is exposed directly in Android Files, MT Manager, and ZArchiver with automatic live LevelDB write protection.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.TextSecondary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }

        // 2. Server File Browser Card Header + Breadcrumbs
        item(key = "files-browser-header") {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Server Files",
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.isCurrentDirLiveLocked) {
                            StatusPill(
                                text = "Live Lock",
                                containerColor = BedrockColors.WarningContainer,
                                borderColor = BedrockColors.StatusWarning,
                                textColor = BedrockColors.StatusWarning,
                            )
                        }
                    }

                    // Breadcrumb navigation bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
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

                    // Toolbar actions: + Folder, + File, Up / Refresh
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { showCreateFolderDialog = true },
                            enabled = !state.isCurrentDirLiveLocked && state.selectedServer != null,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "+ Folder",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        OutlinedButton(
                            onClick = { showCreateFileDialog = true },
                            enabled = !state.isCurrentDirLiveLocked && state.selectedServer != null,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = "+ File",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        if (state.currentRelativePath.isNotEmpty()) {
                            FilledTonalButton(
                                onClick = onNavigateUp,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = BedrockColors.GraphiteElevated,
                                    contentColor = BedrockColors.TextPrimary,
                                ),
                            ) {
                                Text(
                                    text = "Up",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        } else {
                            FilledTonalButton(
                                onClick = onRefresh,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = BedrockColors.GraphiteElevated,
                                    contentColor = BedrockColors.TextPrimary,
                                ),
                            ) {
                                Text(
                                    text = "Refresh",
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    if (state.entries.isEmpty()) {
                        Text(
                            text = if (state.isLoading) "Loading files…" else "Empty directory.",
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
                                FileEntryRow(
                                    entry = entry,
                                    onClick = { onEntryClick(entry) },
                                    onRename = { entryToRename = entry },
                                    onDelete = { entryToDelete = entry },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Backups Section
        item(key = "backups-section-header") {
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
                    )
                    if (state.isSelectedServerRunning) {
                        Text(
                            text = "Stop server to restore",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.StatusWarning,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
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
                                deleteEnabled = !busy,
                                onRestoreClick = { backupToRestore = backup },
                                onDeleteClick = { backupToDelete = backup },
                            )
                        }
                    }
                }
            }
        }

        item(key = "files-bottom-spacer") {
            Spacer(modifier = Modifier.height(12.dp))
        }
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
        AlertDialog(
            onDismissRequest = { entryToDelete = null },
            containerColor = BedrockColors.GraphiteSurface,
            title = { Text("Delete ${target.name}?") },
            text = {
                Text(
                    text = if (target.isDirectory) {
                        "This permanently removes the folder and all files inside it."
                    } else {
                        "This permanently removes ${target.relativePath}."
                    },
                    color = BedrockColors.TextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        entryToDelete = null
                        onDeleteEntry(target.documentId)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BedrockColors.StatusError,
                        contentColor = BedrockColors.TextPrimary,
                    ),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { entryToDelete = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    backupToRestore?.let { target ->
        AlertDialog(
            onDismissRequest = { backupToRestore = null },
            containerColor = BedrockColors.GraphiteSurface,
            title = { Text("Restore Backup?") },
            text = {
                Text(
                    text = "Restoring ${target.fileName} replaces the current worlds/ folder atomically. Make sure you have backed up any recent changes first.",
                    color = BedrockColors.TextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        backupToRestore = null
                        onRestoreBackup(target.fileName)
                    },
                ) {
                    Text("Restore")
                }
            },
            dismissButton = {
                TextButton(onClick = { backupToRestore = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    backupToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { backupToDelete = null },
            containerColor = BedrockColors.GraphiteSurface,
            title = { Text("Delete Backup?") },
            text = {
                Text(
                    text = "Permanently delete ${target.fileName} (${formatBytes(target.sizeBytes)})?",
                    color = BedrockColors.TextSecondary,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        backupToDelete = null
                        onDeleteBackup(target.fileName)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BedrockColors.StatusError,
                        contentColor = BedrockColors.TextPrimary,
                    ),
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { backupToDelete = null }) {
                    Text("Cancel")
                }
            },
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

@Composable
private fun FileEntryRow(
    entry: FileBrowserEntry,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val canMutate = !entry.isLiveLocked && !entry.isAncestorOfLiveLock
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = when {
                entry.isLiveLocked -> BedrockIcons.Lock
                entry.isDirectory -> BedrockIcons.Folder
                else -> BedrockIcons.FileText
            },
            contentDescription = null,
            tint = when {
                entry.isLiveLocked -> BedrockColors.StatusWarning
                entry.isDirectory -> BedrockColors.CobaltAccent
                else -> BedrockColors.TextSecondary
            },
            modifier = Modifier.size(20.dp),
        )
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
                if (entry.isAncestorOfLiveLock) "Folder • Protected while running" else "Folder"
            } else {
                val editableHint = if (entry.isEditableText) " • Tap to edit" else ""
                "${formatBytes(entry.sizeBytes)}$editableHint"
            }
            Text(
                text = meta,
                style = BedrockNumericStyles.labelNumeric,
                color = BedrockColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(
            onClick = onRename,
            enabled = canMutate,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = BedrockIcons.Edit,
                contentDescription = "Rename ${entry.name}",
                tint = if (canMutate) BedrockColors.TextSecondary else BedrockColors.GraphiteBorder,
                modifier = Modifier.size(18.dp),
            )
        }
        IconButton(
            onClick = onDelete,
            enabled = canMutate,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = BedrockIcons.Delete,
                contentDescription = "Delete ${entry.name}",
                tint = if (canMutate) BedrockColors.StatusError else BedrockColors.GraphiteBorder,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun BackupEntryRow(
    backup: BackupEntry,
    restoreEnabled: Boolean,
    deleteEnabled: Boolean,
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
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onRestoreClick,
                enabled = restoreEnabled,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "Restore",
                    maxLines = 1,
                    softWrap = false,
                )
            }
            TextButton(
                onClick = onDeleteClick,
                enabled = deleteEnabled,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "Delete",
                    color = if (deleteEnabled) BedrockColors.StatusError else BedrockColors.TextSecondary,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun CodeEditorDialog(
    editor: FileEditorState,
    isServerRunning: Boolean,
    onContentChange: (String) -> Unit,
    onSave: () -> Unit,
    onSaveAndReload: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .background(BedrockColors.GraphiteBase)
                .safeDrawingPadding(),
            color = BedrockColors.GraphiteBase,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = editor.fileName,
                            style = MaterialTheme.typography.titleMedium,
                            color = BedrockColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = editor.relativePath,
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = BedrockIcons.Close,
                            contentDescription = "Close editor",
                            tint = BedrockColors.TextSecondary,
                        )
                    }
                }

                if (editor.isReadOnly) {
                    Text(
                        text = "Read-only: path is live-locked while server is running.",
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusWarning,
                    )
                }

                editor.errorMessage?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.StatusError,
                    )
                }

                Box(modifier = Modifier.weight(1f)) {
                    OutlinedTextField(
                        value = editor.content,
                        onValueChange = onContentChange,
                        readOnly = editor.isReadOnly,
                        textStyle = BedrockNumericStyles.labelNumeric.copy(color = BedrockColors.TextPrimary),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = BedrockColors.TerminalWell,
                            unfocusedContainerColor = BedrockColors.TerminalWell,
                            focusedBorderColor = BedrockColors.CobaltAccent,
                            unfocusedBorderColor = BedrockColors.GraphiteBorder,
                        ),
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onSave,
                        enabled = !editor.isReadOnly && !editor.isSaving && editor.hasChanges,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = if (editor.isSaving) "Saving…" else "Save",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (isServerRunning) {
                        Button(
                            onClick = onSaveAndReload,
                            enabled = !editor.isReadOnly && !editor.isSaving && editor.hasChanges,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "Save & /reload",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TextNameDialog(
    title: String,
    label: String,
    confirmLabel: String,
    initialValue: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    val clean = value.trim()
    val isValid = clean.isNotEmpty() &&
        clean != "." &&
        clean != ".." &&
        !clean.contains('/') &&
        !clean.contains('\\') &&
        !clean.contains('\u0000') &&
        clean.length <= 255

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(clean) },
                enabled = isValid,
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

private fun copyUriToTempFile(context: Context, uri: Uri): Result<Pair<File, String>> = runCatching {
    val resolver = context.contentResolver
    val displayName = queryDisplayName(context, uri) ?: "import.zip"
    val cacheStageDir = File(context.cacheDir, "imports").apply { mkdirs() }
    val tempFile = File(cacheStageDir, "import-${UUID.randomUUID()}.bin")
    val maxBytes = ArchiveLimits().maxTotalBytes

    try {
        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Selected archive exceeds maximum allowed size")
                    }
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        } ?: throw IOException("Unable to open selected document stream")
        tempFile to displayName
    } catch (t: Throwable) {
        tempFile.delete()
        throw t
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
            } else {
                null
            }
        }
    }.getOrNull()
}
