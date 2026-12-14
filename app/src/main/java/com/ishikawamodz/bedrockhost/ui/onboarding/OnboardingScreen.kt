package com.ishikawamodz.bedrockhost.ui.onboarding

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.runtime.ArtifactManifest
import com.ishikawamodz.bedrockhost.runtime.RuntimeInstallState
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.SystemSettingsHelper
import com.ishikawamodz.bedrockhost.ui.components.copyToClipboard
import com.ishikawamodz.bedrockhost.ui.components.formatBytes
import com.ishikawamodz.bedrockhost.ui.files.copySafUriToTempFile
import com.ishikawamodz.bedrockhost.ui.settings.OsSurvivalViewModel
import com.ishikawamodz.bedrockhost.ui.settings.PpkCheckStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun OnboardingScreen(
    viewModel: OnboardingViewModel,
    onCompleted: () -> Unit,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshSystemStatus(context)
        if (!granted) {
            SystemSettingsHelper.openAppNotificationSettings(context)
        }
    }

    val profileImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val staged = withContext(Dispatchers.IO) {
                copySafUriToTempFile(context.applicationContext, uri, fallbackName = "ImportedServer.zip")
            }
            staged.onSuccess { (tempFile, displayName) ->
                viewModel.importProfileZipTempFile(tempFile, displayName)
            }.onFailure { err ->
                onShowMessage(err.message ?: "Could not read profile archive")
            }
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshSystemStatus(context)
    }

    LaunchedEffect(Unit) {
        viewModel.messageEvents.collect { msg ->
            onShowMessage(msg)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.refreshSystemStatus(context)
    }

    BackHandler(enabled = state.currentStep != OnboardingStep.WELCOME && !state.isBusy) {
        viewModel.previousStep()
    }

    OnboardingContent(
        state = state,
        sdkVersion = Build.VERSION.SDK_INT,
        onBack = viewModel::previousStep,
        onNext = viewModel::nextStep,
        onSkipWizard = { viewModel.skipOnboarding(onCompleted) },
        onFinish = { viewModel.finishOnboarding(onCompleted) },
        onImportProfileZip = { profileImportLauncher.launch(arrayOf("application/zip", "*/*")) },
        onGrantNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                SystemSettingsHelper.openAppNotificationSettings(context)
            }
        },
        onGrantBattery = {
            SystemSettingsHelper.openBatteryOptimizationSettings(context)
        },
        onOpenDeveloperOptions = {
            SystemSettingsHelper.openDeveloperOptions(context)
        },
        onCopyAdbCommand = {
            if (copyToClipboard(context, "ADB PPK Command", OsSurvivalViewModel.ADB_PPK_COMMAND)) {
                onShowMessage("Copied ADB PPK command")
            }
        },
        onDownloadRuntime = viewModel::downloadAndVerifyRuntime,
        onInstallLatestBds = viewModel::installLatestBds,
        onToggleVanillaSafeOnFinish = viewModel::setApplyVanillaSafeOnFinish,
        onToggleLeanHostMode = viewModel::setLeanHostModeEnabled,
        onToggleAutoOledOnStart = viewModel::setAutoOledOnServerStart,
        snackbarHostState = snackbarHostState,
        modifier = modifier,
    )
}

@Composable
fun OnboardingContent(
    state: OnboardingUiState,
    sdkVersion: Int,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onSkipWizard: () -> Unit,
    onFinish: () -> Unit,
    onImportProfileZip: () -> Unit,
    onGrantNotifications: () -> Unit,
    onGrantBattery: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onCopyAdbCommand: () -> Unit,
    onDownloadRuntime: () -> Unit,
    onInstallLatestBds: () -> Unit,
    onToggleVanillaSafeOnFinish: (Boolean) -> Unit,
    onToggleLeanHostMode: (Boolean) -> Unit,
    onToggleAutoOledOnStart: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    snackbarHostState: SnackbarHostState? = null,
) {
    val progress = state.currentStep.stepNumber.toFloat() / state.currentStep.totalSteps.toFloat()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = BedrockColors.GraphiteBase,
        snackbarHost = {
            if (snackbarHostState != null) {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        containerColor = BedrockColors.SnackbarSurface,
                        contentColor = BedrockColors.TextPrimary,
                        actionColor = BedrockColors.CobaltAccent,
                    )
                }
            }
        },
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (state.currentStep != OnboardingStep.WELCOME) {
                            IconButton(
                                onClick = onBack,
                                enabled = !state.isBusy,
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = BedrockIcons.ArrowBack,
                                    contentDescription = "Previous step",
                                    tint = BedrockColors.TextPrimary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                        Text(
                            text = "Step ${state.currentStep.stepNumber} of ${state.currentStep.totalSteps}",
                            style = BedrockNumericStyles.labelNumeric,
                            color = BedrockColors.TextSecondary,
                        )
                    }
                    Text(
                        text = state.currentStep.title,
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.CobaltAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp),
                    color = BedrockColors.CobaltAccent,
                    trackColor = BedrockColors.GraphiteBorder,
                )
            }
        },
        bottomBar = {
            Surface(
                color = BedrockColors.GraphiteBase,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val primaryLabel = when (state.currentStep) {
                        OnboardingStep.WELCOME -> "Get started"
                        OnboardingStep.PERMISSIONS -> "Next"
                        OnboardingStep.RUNTIME_AND_BDS -> "Next"
                        OnboardingStep.DEFAULTS -> if (state.isFinishing) "Finishing…" else "Finish Setup"
                    }
                    Button(
                        onClick = {
                            if (state.currentStep == OnboardingStep.DEFAULTS) {
                                onFinish()
                            } else {
                                onNext()
                            }
                        },
                        enabled = !state.isBusy,
                        shape = RoundedCornerShape(999.dp),
                        contentPadding = PaddingValues(vertical = 14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = primaryLabel,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    when (state.currentStep) {
                        OnboardingStep.WELCOME -> {
                            TextButton(
                                onClick = onSkipWizard,
                                enabled = !state.isBusy,
                            ) {
                                Text(
                                    text = "Skip for now",
                                    color = BedrockColors.TextSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        OnboardingStep.PERMISSIONS,
                        OnboardingStep.RUNTIME_AND_BDS,
                        -> {
                            TextButton(
                                onClick = onNext,
                                enabled = !state.isBusy,
                            ) {
                                Text(
                                    text = "Skip for now",
                                    color = BedrockColors.TextSecondary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        OnboardingStep.DEFAULTS -> Unit
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (state.currentStep) {
                OnboardingStep.WELCOME -> WelcomeStep(
                    state = state,
                    onImportProfileZip = onImportProfileZip,
                )

                OnboardingStep.PERMISSIONS -> PermissionsStep(
                    state = state,
                    sdkVersion = sdkVersion,
                    onGrantNotifications = onGrantNotifications,
                    onGrantBattery = onGrantBattery,
                    onOpenDeveloperOptions = onOpenDeveloperOptions,
                    onCopyAdbCommand = onCopyAdbCommand,
                )

                OnboardingStep.RUNTIME_AND_BDS -> RuntimeAndBdsStep(
                    state = state,
                    onDownloadRuntime = onDownloadRuntime,
                    onInstallLatestBds = onInstallLatestBds,
                )

                OnboardingStep.DEFAULTS -> DefaultsStep(
                    state = state,
                    onToggleVanillaSafeOnFinish = onToggleVanillaSafeOnFinish,
                    onToggleLeanHostMode = onToggleLeanHostMode,
                    onToggleAutoOledOnStart = onToggleAutoOledOnStart,
                )
            }
        }
    }
}

@Composable
private fun WelcomeStep(
    state: OnboardingUiState,
    onImportProfileZip: () -> Unit,
) {
    Spacer(modifier = Modifier.height(8.dp))
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = BedrockColors.CobaltMuted,
        border = BorderStroke(1.dp, BedrockColors.CobaltAccent),
        modifier = Modifier.size(64.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = BedrockIcons.Terminal,
                contentDescription = "Bedrock Host",
                tint = BedrockColors.TextPrimary,
                modifier = Modifier.size(32.dp),
            )
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Welcome!",
            style = MaterialTheme.typography.headlineLarge,
            color = BedrockColors.TextPrimary,
        )
        Text(
            text = "Let's set some things up first. You can always change these in Settings later.",
            style = MaterialTheme.typography.bodyLarge,
            color = BedrockColors.TextSecondary,
        )
    }

    SectionCard(containerColor = BedrockColors.GraphiteSurface) {
        Text(
            text = "Guided Setup",
            style = MaterialTheme.typography.titleMedium,
            color = BedrockColors.TextPrimary,
        )
        Text(
            text = "Configure Android hosting permissions, download the verified Ubuntu 24.04 + Box64 v0.4.4 runtime, optionally install the latest official Bedrock Dedicated Server, and pick your hosting defaults.",
            style = MaterialTheme.typography.bodyMedium,
            color = BedrockColors.TextSecondary,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(
            text = "Migrating from an existing host?",
            style = MaterialTheme.typography.labelMedium,
            color = BedrockColors.TextSecondary,
        )
        OutlinedButton(
            onClick = onImportProfileZip,
            enabled = !state.isImportingProfile,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.isImportingProfile) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Importing Profile…",
                    maxLines = 1,
                    softWrap = false,
                )
            } else {
                Icon(
                    imageVector = BedrockIcons.Upload,
                    contentDescription = "Import Profile Backup ZIP",
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Import Profile Backup ZIP",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        state.importedServerName?.let { importedName ->
            StatusPill(
                text = "Imported: $importedName",
                containerColor = BedrockColors.OnlineContainer,
                borderColor = BedrockColors.StatusOnline,
                textColor = BedrockColors.StatusOnline,
            )
        }
    }
}

@Composable
private fun PermissionsStep(
    state: OnboardingUiState,
    sdkVersion: Int,
    onGrantNotifications: () -> Unit,
    onGrantBattery: () -> Unit,
    onOpenDeveloperOptions: () -> Unit,
    onCopyAdbCommand: () -> Unit,
) {
    var ppkGuideExpanded by remember { mutableStateOf(false) }
    val status = state.osStatus

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Permissions & OS Survival",
            style = MaterialTheme.typography.headlineMedium,
            color = BedrockColors.TextPrimary,
        )
        Text(
            text = "Keep Android from suspending your Bedrock server while your screen is off. Status updates live when you return.",
            style = MaterialTheme.typography.bodyMedium,
            color = BedrockColors.TextSecondary,
        )
    }

    SectionCard(containerColor = BedrockColors.GraphiteSurface) {
        PermissionRow(
            title = "Foreground Notifications",
            subtitle = "Shows the ongoing server notification so Android keeps hosting alive.",
            granted = status.notificationsEnabled,
            onGrant = onGrantNotifications,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        PermissionRow(
            title = "Unrestricted Battery Usage",
            subtitle = "Exempts Bedrock Host from Doze and OEM background killers.",
            granted = status.batteryUnrestricted,
            onGrant = onGrantBattery,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        val (ppkBadge, ppkOk) = when (status.ppkStatus) {
            PpkCheckStatus.NOT_NEEDED -> "Not Needed" to true
            PpkCheckStatus.DISABLED_SAFE -> "Disabled (Safe)" to true
            PpkCheckStatus.DEFAULT_CHECK_MANUALLY -> "Check PPK" to false
            PpkCheckStatus.CHECK_MANUALLY -> "Check PPK" to false
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Phantom Process Killer (Android 12–16)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = BedrockColors.TextPrimary,
                    )
                    Text(
                        text = if (sdkVersion >= Build.VERSION_CODES.S) {
                            "Prevents exit 137 kills of PRoot/Box64 child processes."
                        } else {
                            "Not enforced on Android versions below 12."
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = BedrockColors.TextSecondary,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                StatusPill(
                    text = ppkBadge,
                    containerColor = if (ppkOk) BedrockColors.OnlineContainer else BedrockColors.WarningContainer,
                    borderColor = if (ppkOk) BedrockColors.StatusOnline else BedrockColors.StatusWarning,
                    textColor = if (ppkOk) BedrockColors.StatusOnline else BedrockColors.StatusWarning,
                )
            }

            if (sdkVersion >= Build.VERSION_CODES.S) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { ppkGuideExpanded = !ppkGuideExpanded },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = if (ppkGuideExpanded) "Hide Guide" else "Guide",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    FilledTonalButton(
                        onClick = onCopyAdbCommand,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = BedrockIcons.Copy,
                            contentDescription = "Copy ADB",
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Copy ADB",
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                AnimatedVisibility(visible = ppkGuideExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Run via PC ADB or Shizuku, then reboot (Android 14+ also requires keeping Developer Options enabled):",
                            style = MaterialTheme.typography.labelMedium,
                            color = BedrockColors.TextSecondary,
                        )
                        Surface(
                            color = BedrockColors.TerminalWell,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = OsSurvivalViewModel.ADB_PPK_COMMAND,
                                style = BedrockNumericStyles.labelNumeric.copy(
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp,
                                ),
                                color = BedrockColors.TextPrimary,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenDeveloperOptions,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Open Developer Options",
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
private fun PermissionRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    onGrant: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = BedrockColors.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = BedrockColors.TextSecondary,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        if (granted) {
            Surface(
                shape = CircleShape,
                color = BedrockColors.OnlineContainer,
                border = BorderStroke(1.dp, BedrockColors.StatusOnline),
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = BedrockIcons.Check,
                        contentDescription = "$title granted",
                        tint = BedrockColors.StatusOnline,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        } else {
            FilledTonalButton(
                onClick = onGrant,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "Grant",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun RuntimeAndBdsStep(
    state: OnboardingUiState,
    onDownloadRuntime: () -> Unit,
    onInstallLatestBds: () -> Unit,
) {
    val installingState = state.runtimeInstallState as? RuntimeInstallState.Installing

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Runtime & BDS Engine",
            style = MaterialTheme.typography.headlineMedium,
            color = BedrockColors.TextPrimary,
        )
        Text(
            text = "Install the pinned ARM64 Ubuntu rootfs + Box64 v0.4.4 engine, and optionally fetch the latest official Mojang BDS so you can press Start right away.",
            style = MaterialTheme.typography.bodyMedium,
            color = BedrockColors.TextSecondary,
        )
    }

    SectionCard(containerColor = BedrockColors.GraphiteSurface) {
        // Runtime block
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Ubuntu ${ArtifactManifest.ROOTFS_VERSION} Rootfs + Box64 ${ArtifactManifest.BOX64_VERSION}",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = BedrockColors.TextPrimary,
                )
                Text(
                    text = "~${formatBytes(ArtifactManifest.UBUNTU_ROOTFS_ARM64.expectedSizeBytes ?: 0L)} • SHA-256 verified",
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            val runtimeBadge = when {
                state.isRuntimeBusy -> "Working…"
                state.isRuntimeReady -> "Ready"
                state.runtimeInstallState is RuntimeInstallState.Error -> "Failed"
                else -> "Required"
            }
            StatusPill(
                text = runtimeBadge,
                containerColor = when {
                    state.isRuntimeReady -> BedrockColors.OnlineContainer
                    state.runtimeInstallState is RuntimeInstallState.Error -> BedrockColors.StatusErrorContainer
                    else -> BedrockColors.CobaltMuted
                },
                borderColor = when {
                    state.isRuntimeReady -> BedrockColors.StatusOnline
                    state.runtimeInstallState is RuntimeInstallState.Error -> BedrockColors.StatusError
                    else -> BedrockColors.CobaltAccent
                },
                textColor = if (state.isRuntimeReady) BedrockColors.StatusOnline else BedrockColors.TextPrimary,
            )
        }

        if (installingState != null) {
            val fraction = installingState.progressFraction
            if (fraction != null) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Text(
                text = installingState.step,
                style = BedrockNumericStyles.labelNumeric,
                color = BedrockColors.TextSecondary,
            )
        } else if (state.isSelfChecking) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = "Running one-shot PRoot + Box64 self-check…",
                style = MaterialTheme.typography.labelMedium,
                color = BedrockColors.TextSecondary,
            )
        }

        if (state.runtimeInstallState is RuntimeInstallState.Error && !state.isRuntimeReady) {
            Text(
                text = state.runtimeInstallState.message,
                style = MaterialTheme.typography.labelMedium,
                color = BedrockColors.StatusError,
            )
        }

        if (state.selfCheckSucceeded != null && !state.isRuntimeBusy) {
            val checkText = when {
                state.selfCheckSucceeded && state.selfCheckDegradedNoSeccomp ->
                    "Self-check passed (degraded no-seccomp fallback)"
                state.selfCheckSucceeded ->
                    "Self-check passed (${state.selfCheckResult?.diagnostics?.box64Version ?: "Box64 ${ArtifactManifest.BOX64_VERSION}"})"
                else ->
                    "Self-check failed (exit ${state.selfCheckResult?.exitCode ?: -1})"
            }
            Text(
                text = checkText,
                style = BedrockNumericStyles.labelNumeric,
                color = when {
                    state.selfCheckSucceeded && state.selfCheckDegradedNoSeccomp -> BedrockColors.StatusWarning
                    state.selfCheckSucceeded -> BedrockColors.StatusOnline
                    else -> BedrockColors.StatusError
                },
            )
        }

        if (state.isRuntimeReady) {
            OutlinedButton(
                onClick = onDownloadRuntime,
                enabled = !state.isRuntimeBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = BedrockIcons.Check,
                    contentDescription = "Runtime Ready",
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Re-verify Runtime",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        } else {
            Button(
                onClick = onDownloadRuntime,
                enabled = !state.isRuntimeBusy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = BedrockIcons.Download,
                    contentDescription = "Download & Verify Runtime",
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (state.isRuntimeBusy) "Installing Runtime…" else "Download & Verify Runtime",
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Optional Latest BDS block
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = "Minecraft Bedrock Dedicated Server",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = BedrockColors.TextPrimary,
                )
                Text(
                    text = "Installs Mojang official stable release into ${state.selectedServerName}.",
                    style = MaterialTheme.typography.labelMedium,
                    color = BedrockColors.TextSecondary,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            val bdsInstalled = !state.installedBdsVersion.isNullOrBlank()
            StatusPill(
                text = when {
                    state.isBdsBusy -> "Installing…"
                    bdsInstalled -> "BDS ${state.installedBdsVersion}"
                    else -> "Optional"
                },
                containerColor = if (bdsInstalled) BedrockColors.OnlineContainer else BedrockColors.GraphiteElevated,
                borderColor = if (bdsInstalled) BedrockColors.StatusOnline else BedrockColors.GraphiteBorder,
                textColor = if (bdsInstalled) BedrockColors.StatusOnline else BedrockColors.TextSecondary,
            )
        }

        if (state.isFetchingBds) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(
                text = "Fetching official Mojang stable release…",
                style = MaterialTheme.typography.labelMedium,
                color = BedrockColors.TextSecondary,
            )
        } else {
            state.bdsInstallProgress?.let { prog ->
                val frac = prog.fraction
                if (frac != null) {
                    LinearProgressIndicator(
                        progress = { frac },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                val bytesLabel = if (prog.totalBytes != null && prog.totalBytes > 0L) {
                    "${formatBytes(prog.bytesRead)} / ${formatBytes(prog.totalBytes)}"
                } else {
                    formatBytes(prog.bytesRead)
                }
                Text(
                    text = "Installing BDS ${prog.version} • $bytesLabel",
                    style = BedrockNumericStyles.labelNumeric,
                    color = BedrockColors.TextSecondary,
                )
            }
        }

        state.bdsError?.let { err ->
            Text(
                text = err,
                style = MaterialTheme.typography.labelMedium,
                color = BedrockColors.StatusError,
            )
        }

        val bdsAlreadyInstalled = !state.installedBdsVersion.isNullOrBlank()
        OutlinedButton(
            onClick = onInstallLatestBds,
            enabled = !state.isBdsBusy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                imageVector = if (bdsAlreadyInstalled) BedrockIcons.Check else BedrockIcons.Versions,
                contentDescription = "Install Latest BDS",
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = when {
                    state.isBdsBusy -> "Installing Latest BDS…"
                    bdsAlreadyInstalled -> "Re-install Latest BDS"
                    else -> "Install Latest BDS"
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun DefaultsStep(
    state: OnboardingUiState,
    onToggleVanillaSafeOnFinish: (Boolean) -> Unit,
    onToggleLeanHostMode: (Boolean) -> Unit,
    onToggleAutoOledOnStart: (Boolean) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = "Hosting Defaults",
            style = MaterialTheme.typography.headlineMedium,
            color = BedrockColors.TextPrimary,
        )
        Text(
            text = "Choose how Bedrock Host behaves when you start hosting. Every option can be toggled later in Settings.",
            style = MaterialTheme.typography.bodyMedium,
            color = BedrockColors.TextSecondary,
        )
    }

    SectionCard(containerColor = BedrockColors.GraphiteSurface) {
        OnboardingSwitchRow(
            title = "Vanilla-Safe server.properties Optimization",
            subtitle = if (state.hasServerProperties) {
                "Applies snappy compression, smart max-threads, and disables content log file."
            } else {
                "Will apply automatically if server.properties exists (install BDS first or optimize in Config)."
            },
            checked = state.applyVanillaSafeOnFinish,
            onCheckedChange = onToggleVanillaSafeOnFinish,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        OnboardingSwitchRow(
            title = "Lean Host Mode",
            subtitle = "Reduces in-app UI overhead while hosting by pausing Dashboard telemetry & live mini-output and slowing Console updates to 500 ms.",
            checked = state.leanHostModeEnabled,
            onCheckedChange = onToggleLeanHostMode,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        OnboardingSwitchRow(
            title = "Auto-Enter OLED Blackout on Start",
            subtitle = "Opens pitch-black OLED Desk Host Mode automatically when starting a server (auto-dims to pure black after 6s).",
            checked = state.autoOledOnServerStart,
            onCheckedChange = onToggleAutoOledOnStart,
        )
    }
}

@Composable
private fun OnboardingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = BedrockColors.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = BedrockColors.TextSecondary,
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}
