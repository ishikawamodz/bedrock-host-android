package com.ishikawamodz.bedrockhost.ui.navigation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.unit.dp
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.StatusPill

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSwitcherSheet(
    servers: List<ServerInstance>,
    selectedServerId: String?,
    runningServerId: String?,
    onSelectServer: (String) -> Unit,
    onCreateServer: (name: String, ipv4Port: Int, ipv6Port: Int) -> Unit,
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
            onSelectServer = onSelectServer,
            onCreateServer = onCreateServer,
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
    onSelectServer: (String) -> Unit,
    onCreateServer: (name: String, ipv4Port: Int, ipv6Port: Int) -> Unit,
    onRenameServer: (serverId: String, newName: String) -> Unit,
    onDeleteServer: (serverId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateDialog by remember { mutableStateOf(false) }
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
            Button(onClick = { showCreateDialog = true }) {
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

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp),
            contentPadding = PaddingValues(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                items = servers,
                key = { it.id },
            ) { server ->
                val isSelected = server.id == selectedServerId
                val isRunning = server.id == runningServerId
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isSelected) BedrockColors.GraphiteElevated else BedrockColors.GraphiteBase,
                    border = if (isSelected) BorderStroke(1.dp, BedrockColors.CobaltAccent) else null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectServer(server.id) },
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
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = server.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = BedrockColors.TextPrimary,
                                    maxLines = 1,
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
                            }
                            val ver = server.serverVersion.ifBlank { "No BDS" }
                            Text(
                                text = "$ver • Port ${server.ipv4Port} • ${server.networkMode.name}",
                                style = BedrockNumericStyles.labelNumeric,
                                color = BedrockColors.TextSecondary,
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { renameTarget = server }) {
                                Icon(
                                    imageVector = BedrockIcons.Edit,
                                    contentDescription = "Rename ${server.name}",
                                    tint = BedrockColors.TextSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(
                                onClick = { deleteTarget = server },
                                enabled = !isRunning && servers.size > 1,
                            ) {
                                Icon(
                                    imageVector = BedrockIcons.Delete,
                                    contentDescription = "Delete ${server.name}",
                                    tint = if (!isRunning && servers.size > 1) {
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

    renameTarget?.let { target ->
        RenameServerDialog(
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
private fun RenameServerDialog(
    initialName: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BedrockColors.GraphiteSurface,
        title = { Text("Rename Server") },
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
                onClick = { onConfirm(name.trim()) },
                enabled = name.trim().isNotEmpty(),
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
