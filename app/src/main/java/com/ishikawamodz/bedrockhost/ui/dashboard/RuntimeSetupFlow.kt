package com.ishikawamodz.bedrockhost.ui.dashboard

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val isInstalling = state.installState is RuntimeInstallState.Installing || state.isSelfChecking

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
                        text = "First-Run Runtime Setup",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    val badgeText = when {
                        state.isRuntimeReady -> "Ready"
                        state.installState is RuntimeInstallState.Error -> "Failed"
                        else -> "Required"
                    }
                    val badgeContainer = when {
                        state.isRuntimeReady -> BedrockColors.GraphiteElevated
                        state.installState is RuntimeInstallState.Error -> BedrockColors.StatusErrorContainer
                        else -> BedrockColors.CobaltMuted
                    }
                    val badgeBorder = when {
                        state.isRuntimeReady -> BedrockColors.StatusOnline
                        state.installState is RuntimeInstallState.Error -> BedrockColors.StatusError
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
                )
                ArtifactRow(
                    name = ArtifactManifest.UBUNTU_ROOTFS_ARM64.fileName,
                    detail = "~${formatBytes(ArtifactManifest.UBUNTU_ROOTFS_ARM64.expectedSizeBytes ?: 0L)} • Box64 ${ArtifactManifest.BOX64_VERSION}",
                    status = if (state.isRuntimeReady) "Verified" else "Pending",
                )
                ArtifactRow(
                    name = "One-Shot Box64 Self-Check",
                    detail = "Probes seccomp & /usr/local/bin/box64 --version",
                    status = when {
                        state.isSelfChecking -> "Running…"
                        state.selfCheckResult?.succeeded == true ->
                            if (state.selfCheckResult.isDegradedNoSeccomp) "OK (No Seccomp)" else "Passed"
                        state.selfCheckResult != null -> "Exit ${state.selfCheckResult.exitCode}"
                        else -> "Not run"
                    },
                )
            }
        }

        if (state.installState is RuntimeInstallState.Installing) {
            item(key = "setup-progress") {
                SectionCard(
                    containerColor = BedrockColors.GraphiteElevated,
                    borderColor = BedrockColors.CobaltAccent,
                ) {
                    Text(
                        text = state.installState.step,
                        style = MaterialTheme.typography.titleMedium,
                        color = BedrockColors.TextPrimary,
                    )
                    val progress = state.installState.progressFraction
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "${(progress * 100f).toInt()}%",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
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

        state.selfCheckResult?.let { check ->
            item(key = "setup-selfcheck-output") {
                SectionCard {
                    Text(
                        text = "Self-Check Result (exit ${check.exitCode})",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (check.succeeded) BedrockColors.StatusOnline else BedrockColors.StatusError,
                    )
                    val combined = listOf(check.stdout.trim(), check.stderr.trim())
                        .filter { it.isNotEmpty() }
                        .joinToString("\n")
                        .ifEmpty { "(no output)" }
                    Text(
                        text = combined,
                        style = BedrockNumericStyles.labelNumeric,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item(key = "setup-actions") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = onInstallAndVerify,
                    enabled = !isInstalling,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (state.isRuntimeReady) {
                            "Re-Verify Runtime & Self-Check"
                        } else {
                            "Download Rootfs & Verify"
                        },
                    )
                }

                if (state.isRuntimeReady) {
                    OutlinedButton(
                        onClick = onRunSelfCheckOnly,
                        enabled = !isInstalling,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Run One-Shot Self-Check")
                    }

                    OutlinedButton(
                        onClick = onDone,
                        enabled = !isInstalling,
                        border = BorderStroke(1.dp, BedrockColors.StatusOnline),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Check,
                            contentDescription = "Done",
                            tint = BedrockColors.StatusOnline,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Return to Dashboard", color = BedrockColors.TextPrimary)
                    }
                } else {
                    OutlinedButton(
                        onClick = onDone,
                        enabled = !isInstalling,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Back to Dashboard")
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
            color = BedrockColors.CobaltAccent,
            maxLines = 1,
            softWrap = false,
        )
    }
}
