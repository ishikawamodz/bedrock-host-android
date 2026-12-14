package com.ishikawamodz.bedrockhost.ui.navigation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSwitcherSheet(
    servers: List<ServerInstance>,
    selectedServerId: String?,
    runningServerId: String?,
    diskUsageBytesByServerId: Map<String, Long>,
    isBusy: Boolean,
    onSelectServer: (String) -> Unit,
    onCreateServer: (name: String, ipv4Port: Int, ipv6Port: Int) -> Unit,
    onImportProfileZip: () -> Unit,
    onDuplicateServer: (serverId: String, newName: String) -> Unit,
    onExportProfileZip: (ServerInstance) -> Unit,
    onRenameServer: (serverId: String, newName: String) -> Unit,
    onDeleteServer: (serverId: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BedrockColors.GraphiteSurface,
        contentColor = BedrockColors.TextPrimary,
    ) {
        ServerSwitcherContent(
            servers = servers,
            selectedServerId = selectedServerId,
            runningServerId = runningServerId,
            diskUsageBytesByServerId = diskUsageBytesByServerId,
            isBusy = isBusy,
            onSelectServer = onSelectServer,
            onCreateServer = onCreateServer,
            onImportProfileZip = onImportProfileZip,
            onDuplicateServer = onDuplicateServer,
            onExportProfileZip = onExportProfileZip,
            onRenameServer = onRenameServer,
            onDeleteServer = onDeleteServer,
        )
    }
}

@Composable
fun ServerSwitcherContent(
    servers: List<ServerInstance>,
    selectedServerId: String?,
    runningServerId: String?,
    diskUsageBytesByServerId: Map<String, Long>,
    isBusy: Boolean,
    onSelectServer: (String) -> Unit,
    onCreateServer: (name: String, ipv4Port: Int, ipv6Port: Int) -> Unit,
    onImportProfileZip: () -> Unit,
    onDuplicateServer: (serverId: String, newName: String) -> Unit,
    onExportProfileZip: (ServerInstance) -> Unit,
    onRenameServer: (serverId: String, newName: String) -> Unit,
    onDeleteServer: (serverId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var duplicateTarget by remember { mutableStateOf<ServerInstance?>(null) }
    var renameTarget by remember { mutableStateOf<ServerInstance?>(null) }
    var deleteTarget by remember { mutableStateOf<ServerInstance?>(null) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Servers",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { showCreateDialog = true },
                enabled = !isBusy,
            ) {
                Icon(
                    imageVector = BedrockIcons.Add,
                    contentDescription = "New Server",
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "New Server",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        OutlinedButton(
            onClick = onImportProfileZip,
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = BedrockIcons.Upload,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Import Profile ZIP",
                maxLines = 1,
                softWrap = false,
            )
        }

        if (isBusy) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = BedrockColors.CobaltAccent,
                trackColor = BedrockColors.GraphiteElevated,
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                items = servers,
                key = { it.id },
            ) { server ->
                val isSelected = server.id == selectedServerId
                val isRunning = server.id == runningServerId
                val diskBytes = diskUsageBytesByServerId[server.id]
                var menuExpanded by remember(server.id) { mutableStateOf(false) }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) BedrockColors.GraphiteElevated else BedrockColors.GraphiteBase,
                    border = if (isSelected) BorderStroke(1.dp, BedrockColors.CobaltAccent) else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !isBusy) { onSelectServer(server.id) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = server.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = BedrockColors.TextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (isRunning) {
                                    StatusPill(
                                        text = "Running",
                                        containerColor = BedrockColors.OnlineContainer,
                                        borderColor = BedrockColors.StatusOnline,
                                        textColor = BedrockColors.StatusOnline,
                                    )
                                }
                                if (diskBytes != null) {
                                    StatusPill(
                                        text = formatBytes(diskBytes),
                                        containerColor = BedrockColors.GraphiteSurface,
                                        borderColor = BedrockColors.GraphiteBorder,
                                        textColor = BedrockColors.TextSecondary,
                                    )
                                }
                            }
                            val ver = server.serverVersion.ifBlank { "No BDS" }
                            Text(
                                text = "$ver • Port ${server.ipv4Port} • ${server.networkMode.name}",
                                style = BedrockNumericStyles.labelNumeric,
                                color = BedrockColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Box {
                            IconButton(
                                onClick = { menuExpanded = true },
                                enabled = !isBusy,
                            ) {
                                Icon(
                                    imageVector = BedrockIcons.MoreVert,
                                    contentDescription = "Actions for ${server.name}",
                                    tint = BedrockColors.TextSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false },
                                containerColor = BedrockColors.GraphiteElevated,
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Duplicate") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = BedrockIcons.FolderCopy,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    enabled = !isRunning && !isBusy,
                                    onClick = {
                                        menuExpanded = false
                                        duplicateTarget = server
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Export Profile ZIP") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = BedrockIcons.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    enabled = !isRunning && !isBusy,
                                    onClick = {
                                        menuExpanded = false
                                        onExportProfileZip(server)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = BedrockIcons.Edit,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    enabled = !isBusy,
                                    onClick = {
                                        menuExpanded = false
                                        renameTarget = server
                                    },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = "Delete",
                                            color = if (!isRunning && servers.size > 1) {
                                                BedrockColors.StatusError
                                            } else {
                                                BedrockColors.TextSecondary
                                            },
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = BedrockIcons.Delete,
                                            contentDescription = null,
                                            tint = if (!isRunning && servers.size > 1) {
                                                BedrockColors.StatusError
                                            } else {
                                                BedrockColors.TextSecondary
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    enabled = !isRunning && servers.size > 1 && !isBusy,
                                    onClick = {
                                        menuExpanded = false
                                        deleteTarget = server
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        CreateServerDialog(
            onConfirm = { name, v4, v6 ->
                showCreateDialog = false
                onCreateServer(name, v4, v6)
            },
            onDismiss = { showCreateDialog = false },
        )
    }

    duplicateTarget?.let { target ->
        ServerNameInputDialog(
            title = "Duplicate ${target.name}",
            confirmLabel = "Duplicate",
            initialName = "${target.name} Copy".take(48),
            onConfirm = { newName ->
                duplicateTarget = null
                onDuplicateServer(target.id, newName)
            },
            onDismiss = { duplicateTarget = null },
        )
    }

    renameTarget?.let { target ->
        ServerNameInputDialog(
            title = "Rename Server",
            confirmLabel = "Save",
            initialName = target.name,
            onConfirm = { newName ->
                renameTarget = null
                onRenameServer(target.id, newName)
            },
            onDismiss = { renameTarget = null },
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            containerColor = BedrockColors.GraphiteSurface,
            title = { Text("Delete ${target.name}?") },
            text = {
                Text(
                    "This permanently removes the server instance directory, worlds, backups, and properties from internal storage.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        deleteTarget = null
                        onDeleteServer(target.id)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = BedrockColors.StatusErrorContainer,
                        contentColor = BedrockColors.TextPrimary,
                    ),
                ) {
                    Text("Delete Server", maxLines = 1, softWrap = false)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("Cancel", maxLines = 1, softWrap = false)
                }
            },
        )
    }
}

@Composable
private fun CreateServerDialog(
    onConfirm: (name: String, ipv4Port: Int, ipv6Port: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var ipv4PortText by remember { mutableStateOf("19132") }
    var ipv6PortText by remember { mutableStateOf("19133") }

    val parsedV4 = ipv4PortText.toIntOrNull()?.takeIf { it in 1..65535 }
    val parsedV6 = ipv6PortText.toIntOrNull()?.takeIf { it in 1..65535 }
    val portsEqual = parsedV4 != null && parsedV6 != null && parsedV4 == parsedV6
    val valid = name.trim().isNotEmpty() && parsedV4 != null && parsedV6 != null && !portsEqual

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Create Server") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Server Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ipv4PortText,
                    onValueChange = { ipv4PortText = it },
                    label = { Text("IPv4 Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = parsedV4 == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = ipv6PortText,
                    onValueChange = { ipv6PortText = it },
                    label = { Text("IPv6 Port") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = parsedV6 == null || portsEqual,
                    supportingText = if (portsEqual) {
                        { Text("IPv4 and IPv6 ports must differ") }
                    } else {
                        null
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedName = name.trim()
                    if (trimmedName.isNotEmpty() && parsedV4 != null && parsedV6 != null && parsedV4 != parsedV6) {
                        onConfirm(trimmedName, parsedV4, parsedV6)
                    }
                },
                enabled = valid,
            ) {
                Text("Create", maxLines = 1, softWrap = false)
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
private fun ServerNameInputDialog(
    title: String,
    confirmLabel: String,
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val clean = name.trim()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Server Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(clean) },
                enabled = clean.isNotEmpty() && clean.length <= 48,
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
