package com.ishikawamodz.bedrockhost.ui.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.storage.ConflictPolicy
import com.ishikawamodz.bedrockhost.storage.ExtractMode
import com.ishikawamodz.bedrockhost.storage.FileArchiveManager
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons

@Composable
internal fun CodeEditorDialog(
    editor: FileEditorState,
    isServerRunning: Boolean,
    onContentChange: (String) -> Unit,
    onSave: () -> Unit,
    onSaveAndReload: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showDiscardConfirm by remember(editor.documentId) { mutableStateOf(false) }

    val requestClose = {
        if (editor.hasChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = requestClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(enabled = true) {
            requestClose()
        }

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
                            text = if (editor.hasChanges) "${editor.fileName} •" else editor.fileName,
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
                    IconButton(onClick = requestClose) {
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

        if (showDiscardConfirm) {
            AlertDialog(
                onDismissRequest = { showDiscardConfirm = false },
                containerColor = BedrockColors.GraphiteSurface,
                title = { Text("Discard unsaved changes?") },
                text = {
                    Text(
                        text = "You have unsaved edits in ${editor.fileName}. Close without saving?",
                        color = BedrockColors.TextSecondary,
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            showDiscardConfirm = false
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BedrockColors.StatusError,
                            contentColor = BedrockColors.TextPrimary,
                        ),
                    ) {
                        Text("Discard", maxLines = 1, softWrap = false)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDiscardConfirm = false }) {
                        Text("Keep Editing", maxLines = 1, softWrap = false)
                    }
                },
            )
        }
    }
}

@Composable
internal fun UploadConflictDialog(
    conflict: UploadConflictState,
    onResolve: (UploadConflictResolution) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onResolve(UploadConflictResolution.SKIP) },
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("File Already Exists") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "'${conflict.fileName}' already exists in this folder." +
                        if (conflict.remainingCount > 1) {
                            " (${conflict.remainingCount} files left in upload queue)"
                        } else {
                            ""
                        },
                    color = BedrockColors.TextSecondary,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = { onResolve(UploadConflictResolution.REPLACE) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Replace", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = { onResolve(UploadConflictResolution.KEEP_BOTH) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Keep Both", maxLines = 1, softWrap = false)
                    }
                    if (conflict.remainingCount > 1) {
                        OutlinedButton(
                            onClick = { onResolve(UploadConflictResolution.REPLACE_ALL) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Replace All", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onResolve(UploadConflictResolution.SKIP) }) {
                Text("Skip", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(onClick = { onResolve(UploadConflictResolution.CANCEL_ALL) }) {
                Text(
                    text = "Cancel All",
                    color = BedrockColors.StatusError,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        },
    )
}

@Composable
internal fun ExtractArchiveDialog(
    archiveName: String,
    onConfirm: (ExtractMode, ConflictPolicy) -> Unit,
    onDismiss: () -> Unit,
) {
    var mode by remember(archiveName) { mutableStateOf(ExtractMode.EXTRACT_TO_SUBFOLDER) }
    var conflictPolicy by remember(archiveName) { mutableStateOf(ConflictPolicy.KEEP_BOTH) }
    val subfolderPreview = remember(archiveName) {
        FileArchiveManager.stripArchiveExtension(archiveName)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Extract $archiveName") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Destination",
                    style = MaterialTheme.typography.labelLarge,
                    color = BedrockColors.TextPrimary,
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { mode = ExtractMode.EXTRACT_TO_SUBFOLDER },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = mode == ExtractMode.EXTRACT_TO_SUBFOLDER,
                        onClick = { mode = ExtractMode.EXTRACT_TO_SUBFOLDER },
                    )
                    Text(
                        text = "Extract to subfolder ($subfolderPreview/)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextPrimary,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { mode = ExtractMode.EXTRACT_HERE },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = mode == ExtractMode.EXTRACT_HERE,
                        onClick = { mode = ExtractMode.EXTRACT_HERE },
                    )
                    Text(
                        text = "Extract here (merge into current folder)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = BedrockColors.TextPrimary,
                    )
                }

                if (mode == ExtractMode.EXTRACT_HERE) {
                    Text(
                        text = "If files already exist",
                        style = MaterialTheme.typography.labelLarge,
                        color = BedrockColors.TextPrimary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    listOf(
                        ConflictPolicy.KEEP_BOTH to "Keep both (rename new)",
                        ConflictPolicy.SKIP to "Skip existing files",
                        ConflictPolicy.REPLACE to "Replace existing files",
                    ).forEach { (policy, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { conflictPolicy = policy },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = conflictPolicy == policy,
                                onClick = { conflictPolicy = policy },
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = BedrockColors.TextSecondary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(mode, conflictPolicy) }) {
                Text("Extract", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", maxLines = 1, softWrap = false)
            }
        },
    )
}

@Composable
internal fun TextNameDialog(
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
                Text(confirmLabel, maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", maxLines = 1, softWrap = false)
            }
        },
    )
}

@Composable
internal fun ConfirmDangerDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = true,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text(title) },
        text = {
            Text(
                text = body,
                color = BedrockColors.TextSecondary,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (destructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = BedrockColors.StatusError,
                        contentColor = BedrockColors.TextPrimary,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(confirmLabel, maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", maxLines = 1, softWrap = false)
            }
        },
    )
}
