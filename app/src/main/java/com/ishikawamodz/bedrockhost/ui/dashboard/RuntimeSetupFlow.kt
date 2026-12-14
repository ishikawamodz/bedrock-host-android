package com.ishikawamodz.bedrockhost.ui.dashboard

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.runtime.ArtifactManifest
import com.ishikawamodz.bedrockhost.runtime.RuntimeInstallState
import com.ishikawamodz.bedrockhost.runtime.SelfCheckResult
import com.ishikawamodz.bedrockhost.ui.components.ActionBanner
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes

@Immutable
data class RuntimeSetupUiState(
    val installState: RuntimeInstallState,
    val isRuntimeReady: Boolean,
    val diagnostics: RuntimeDiagnostics?,
    val selfCheckResult: SelfCheckResult?,
    val isSelfChecking: Boolean,
    val persistedSelfCheckSucceeded: Boolean? = null,
    val persistedSelfCheckDegradedNoSeccomp: Boolean = false,
    val persistedSelfCheckOutput: String? = null,
)

@Composable
fun RuntimeSetupScreen(
    state: RuntimeSetupUiState,
    contentPadding: PaddingValues,
    onInstallAndVerify: () -> Unit,
    onRunSelfCheckOnly: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RuntimeSetupContent(
        state = state,
        contentPadding = contentPadding,
        onInstallAndVerify = onInstallAndVerify,
        onRunSelfCheckOnly = onRunSelfCheckOnly,
        onDone = onDone,
        modifier = modifier,
    )
}

@Composable
fun RuntimeSetupContent(
    state: RuntimeSetupUiState,
    contentPadding: PaddingValues,
    onInstallAndVerify: () -> Unit,
    onRunSelfCheckOnly: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val installingState = state.installState as? RuntimeInstallState.Installing
    val isBusy = installingState != null || state.isSelfChecking

    val effectiveSelfCheckSucceeded: Boolean? = state.selfCheckResult?.succeeded
        ?: if (state.isRuntimeReady) state.persistedSelfCheckSucceeded else null
    val effectiveDegradedNoSeccomp: Boolean = if (state.selfCheckResult != null) {
        state.selfCheckResult.isDegradedNoSeccomp
    } else {
        state.isRuntimeReady && state.persistedSelfCheckDegradedNoSeccomp
    }
    val effectiveSelfCheckOutput: String? = state.selfCheckResult?.let { check ->
        listOf(check.stdout.trim(), check.stderr.trim())
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .ifEmpty { "(no output)" }
    } ?: if (state.isRuntimeReady) state.persistedSelfCheckOutput?.trim()?.takeIf { it.isNotEmpty() } else null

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
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "setup-header") {
            SectionCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Runtime Setup",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    val badgeText = when {
                        state.installState is RuntimeInstallState.Error && !state.isRuntimeReady -> "Failed"
                        state.isRuntimeReady -> "Ready"
                        else -> "Required"
                    }
                    val badgeContainer = when {
                        state.installState is RuntimeInstallState.Error && !state.isRuntimeReady ->
                            BedrockColors.StatusErrorContainer
                        state.isRuntimeReady -> BedrockColors.OnlineContainer
                        else -> BedrockColors.CobaltMuted
                    }
                    val badgeBorder = when {
                        state.installState is RuntimeInstallState.Error && !state.isRuntimeReady ->
                            BedrockColors.StatusError
                        state.isRuntimeReady -> BedrockColors.StatusOnline
                        else -> BedrockColors.CobaltAccent
                    }
                    val badgeTextColor = when {
                        state.isRuntimeReady -> BedrockColors.StatusOnline
                        else -> BedrockColors.TextPrimary
                    }
                    StatusPill(
                        text = badgeText,
                        containerColor = badgeContainer,
                        borderColor = badgeBorder,
                        textColor = badgeTextColor,
                    )
                }
                Text(
                    text = "Downloads the pinned Ubuntu ${ArtifactManifest.ROOTFS_VERSION} ARM64 rootfs " +
                        "(with Box64 ${ArtifactManifest.BOX64_VERSION} baked inside), verifies SHA-256 " +
                        "constant-time digests, extracts safely in pure Kotlin, and runs a one-shot PRoot self-check.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item(key = "setup-artifacts") {
            SectionCard {
                Text(
                    text = "Pinned Runtime Components (${ArtifactManifest.RELEASE_TAG})",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ArtifactRow(
                    name = "Bionic PRoot + Loader",
                    detail = "Bundled in nativeLibraryDir (16 KB aligned)",
                    status = if (state.diagnostics?.prootPresent == true &&
                        state.diagnostics.prootLoaderPresent
                    ) {
                        "Ready"
                    } else {
                        "Missing APK jniLibs"
                    },
                    statusColor = if (state.diagnostics?.prootPresent == true &&
                        state.diagnostics.prootLoaderPresent
                    ) {
                        BedrockColors.StatusOnline
                    } else {
                        BedrockColors.StatusError
                    },
                )
                val rootfsActiveDetail = if (installingState != null) {
                    installingState.step
                } else {
                    "~${formatBytes(ArtifactManifest.UBUNTU_ROOTFS_ARM64.expectedSizeBytes ?: 0L)} • Box64 ${ArtifactManifest.BOX64_VERSION}"
                }
                val rootfsStatus = when {
                    installingState != null -> installingState.progressFraction?.let { "${(it * 100f).toInt()}%" } ?: "Working…"
                    state.isRuntimeReady -> "Verified"
                    else -> "Pending"
                }
                ArtifactRow(
                    name = ArtifactManifest.UBUNTU_ROOTFS_ARM64.fileName,
                    detail = rootfsActiveDetail,
                    status = rootfsStatus,
                    statusColor = when {
                        installingState != null -> BedrockColors.CobaltAccent
                        state.isRuntimeReady -> BedrockColors.StatusOnline
                        else -> BedrockColors.TextSecondary
                    },
                )
                if (installingState != null) {
                    val progress = installingState.progressFraction
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                val selfCheckDetail = if (state.isSelfChecking) {
                    "Executing one-shot PRoot + Box64 probe…"
                } else {
                    "Probes seccomp & /usr/local/bin/box64 --version"
                }
                val selfCheckStatus = when {
                    state.isSelfChecking -> "Running…"
                    effectiveSelfCheckSucceeded == true ->
                        if (effectiveDegradedNoSeccomp) "OK (No Seccomp)" else "Passed"
                    state.selfCheckResult != null -> "Exit ${state.selfCheckResult.exitCode}"
                    effectiveSelfCheckSucceeded == false -> "Failed"
                    else -> "Not run"
                }
                val selfCheckColor = when {
                    state.isSelfChecking -> BedrockColors.CobaltAccent
                    effectiveSelfCheckSucceeded == true && effectiveDegradedNoSeccomp -> BedrockColors.StatusWarning
                    effectiveSelfCheckSucceeded == true -> BedrockColors.StatusOnline
                    effectiveSelfCheckSucceeded == false -> BedrockColors.StatusError
                    else -> BedrockColors.TextSecondary
                }
                ArtifactRow(
                    name = "One-Shot Box64 Self-Check",
                    detail = selfCheckDetail,
                    status = selfCheckStatus,
                    statusColor = selfCheckColor,
                )
            }
        }

        if (state.installState is RuntimeInstallState.Error) {
            item(key = "setup-error") {
                ActionBanner(
                    title = "Setup Failed",
                    message = state.installState.message,
                    containerColor = BedrockColors.StatusErrorContainer,
                    borderColor = BedrockColors.StatusError,
                )
            }
        }

        if (!effectiveSelfCheckOutput.isNullOrBlank()) {
            item(key = "setup-selfcheck-output") {
                SectionCard {
                    val title = when {
                        state.selfCheckResult != null -> "Self-Check Result (exit ${state.selfCheckResult.exitCode})"
                        effectiveSelfCheckSucceeded == true -> "Verified Self-Check Output"
                        else -> "Last Self-Check Output"
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (effectiveSelfCheckSucceeded == true) {
                            BedrockColors.StatusOnline
                        } else {
                            BedrockColors.StatusError
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        color = BedrockColors.TerminalWell,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = effectiveSelfCheckOutput,
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextPrimary,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
        }

        item(key = "setup-actions") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (state.isRuntimeReady) {
                    Button(
                        onClick = onDone,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Check,
                            contentDescription = "Done",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Return to Dashboard",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = onInstallAndVerify,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "Re-verify",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        OutlinedButton(
                            onClick = onRunSelfCheckOnly,
                            enabled = !isBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(
                                text = "Self-Check",
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                } else {
                    Button(
                        onClick = onInstallAndVerify,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Download & Setup Runtime",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    TextButton(
                        onClick = onDone,
                        enabled = !isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Back to Dashboard",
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
private fun ArtifactRow(
    name: String,
    detail: String,
    status: String,
    statusColor: androidx.compose.ui.graphics.Color = BedrockColors.CobaltAccent,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = status,
            style = BedrockNumericStyles.labelNumeric,
            color = statusColor,
            maxLines = 1,
            softWrap = false,
        )
    }
}
