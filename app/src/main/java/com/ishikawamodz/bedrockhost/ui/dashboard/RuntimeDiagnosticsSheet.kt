package com.ishikawamodz.bedrockhost.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes

@Immutable
data class RuntimeDiagnosticsUiState(
    val diagnostics: RuntimeDiagnostics?,
    val activePreset: Box64Preset,
    val dynaCacheEnabled: Boolean,
    val isSelfChecking: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RuntimeDiagnosticsSheet(
    state: RuntimeDiagnosticsUiState,
    onDismiss: () -> Unit,
    onRunSelfCheck: () -> Unit,
    onCopyDiagnostics: (String) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = BedrockColors.GraphiteSurface,
        contentColor = BedrockColors.TextPrimary,
    ) {
        RuntimeDiagnosticsContent(
            state = state,
            onRunSelfCheck = onRunSelfCheck,
            onCopyDiagnostics = onCopyDiagnostics,
        )
    }
}

@Composable
fun RuntimeDiagnosticsContent(
    state: RuntimeDiagnosticsUiState,
    onRunSelfCheck: () -> Unit,
    onCopyDiagnostics: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val diag = state.diagnostics
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Runtime Diagnostics",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val ready = diag?.isHostReady == true
            StatusPill(
                text = if (ready) "Host Ready" else "Incomplete",
                containerColor = if (ready) BedrockColors.OnlineContainer else BedrockColors.StatusErrorContainer,
                borderColor = if (ready) BedrockColors.StatusOnline else BedrockColors.StatusError,
                textColor = if (ready) BedrockColors.StatusOnline else BedrockColors.TextPrimary,
            )
        }

        if (diag == null) {
            Text(
                text = "Collecting one-shot host diagnostics...",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            SectionCard(containerColor = BedrockColors.GraphiteElevated) {
                DiagRow("Device ABI", diag.deviceAbi)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "Host Page Size",
                    value = if (diag.pageSizeBytes == 4096) {
                        "4 KB (4096 B)"
                    } else {
                        "${diag.pageSizeBytes / 1024} KB (${diag.pageSizeBytes} B)"
                    },
                )
                diag.nonStandardPageSizeNote?.let { note ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = BedrockColors.WarningContainer,
                        border = BorderStroke(1.dp, BedrockColors.StatusWarning),
                    ) {
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.StatusWarning,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "Execution Backend",
                    value = if (diag.activeBackendId == "root-chroot-box64") {
                        "Root Chroot"
                    } else {
                        "PRoot + Box64"
                    },
                )
                diag.backendFallbackReason?.takeIf { it.isNotBlank() }?.let { fallback ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = BedrockColors.WarningContainer,
                        border = BorderStroke(1.dp, BedrockColors.StatusWarning),
                    ) {
                        Text(
                            text = fallback,
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.StatusWarning,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "PRoot Binaries",
                    value = "proot=${yesNo(diag.prootPresent)} • loader=${yesNo(diag.prootLoaderPresent)}",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "Seccomp State",
                    value = when {
                        diag.isDegradedNoSeccomp -> "Fallback (No Seccomp)"
                        diag.seccompEnabled -> "Enabled (Default)"
                        else -> "Disabled"
                    },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "Ubuntu Rootfs",
                    value = if (diag.rootfsInstalled) "Installed & Verified" else "Not Installed",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "Box64 Version / Preset",
                    value = formatBox64Summary(diag.box64Version, state.activePreset.displayName),
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "DynaCache",
                    value = "${if (state.dynaCacheEnabled) "Enabled" else "Disabled"} • ${formatBytes(diag.dynaCacheSizeBytes)}",
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                DiagRow(
                    label = "Playit Daemon",
                    value = if (diag.playitInstalled) "Installed (0700)" else "On-demand",
                )
            }

            if (!diag.selfCheckOutput.isNullOrBlank()) {
                SectionCard(containerColor = BedrockColors.GraphiteElevated) {
                    Text(
                        text = "Last Self-Check Output",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        color = BedrockColors.TerminalWell,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = diag.selfCheckOutput,
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextPrimary,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onRunSelfCheck,
                enabled = !state.isSelfChecking && diag?.rootfsInstalled == true,
                modifier = Modifier.weight(1f),
            ) {
                if (state.isSelfChecking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Checking…",
                        maxLines = 1,
                        softWrap = false,
                    )
                } else {
                    Text(
                        text = "Run Self-Check",
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            Button(
                onClick = {
                    val report = diag?.buildSanitizedDiagnosticsReport(
                        additionalContext = "Preset=${state.activePreset.name}, DynaCache=${state.dynaCacheEnabled}",
                    ) ?: "Bedrock Host Diagnostics unavailable"
                    onCopyDiagnostics(report)
                },
                enabled = diag != null,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = BedrockIcons.Copy,
                    contentDescription = "Copy Report",
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Copy Report",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
    }
}

@Composable
private fun DiagRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = BedrockNumericStyles.bodyNumeric,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

internal fun formatBox64Summary(
    rawVersion: String?,
    presetDisplayName: String,
): String {
    val clean = rawVersion?.trim().orEmpty()
    if (clean.isEmpty()) {
        return "v0.4.4 (unprobed) • $presetDisplayName"
    }
    val versionMatch = Regex("""v?\d+(?:\.\d+)+""").find(clean)?.value
        ?.let { if (it.startsWith('v', ignoreCase = true)) it else "v$it" }
    val hasDynarec = clean.contains("Dynarec", ignoreCase = true)
    val summary = when {
        versionMatch != null && hasDynarec -> "$versionMatch (Dynarec)"
        versionMatch != null -> versionMatch
        else -> clean.lineSequence().first().take(28)
    }
    return "$summary • $presetDisplayName"
}

private fun yesNo(flag: Boolean): String = if (flag) "OK" else "Missing"
