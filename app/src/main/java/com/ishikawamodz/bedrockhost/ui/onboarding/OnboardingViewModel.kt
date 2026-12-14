package com.ishikawamodz.bedrockhost.ui.onboarding

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.bds.BdsVersionManager
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.runtime.ProotRuntimeEngine
import com.ishikawamodz.bedrockhost.runtime.RuntimeInstallState
import com.ishikawamodz.bedrockhost.runtime.RuntimeProvisioner
import com.ishikawamodz.bedrockhost.runtime.SelfCheckResult
import com.ishikawamodz.bedrockhost.storage.WorldsAndProfileManager
import com.ishikawamodz.bedrockhost.ui.settings.OsSurvivalChecker
import com.ishikawamodz.bedrockhost.ui.settings.OsSurvivalStatus
import com.ishikawamodz.bedrockhost.ui.versions.BdsInstallProgressUi
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

enum class OnboardingStep(
    val stepNumber: Int,
    val title: String,
) {
    WELCOME(1, "Welcome"),
    PERMISSIONS(2, "Permissions & OS Survival"),
    RUNTIME_AND_BDS(3, "Runtime & BDS Engine"),
    DEFAULTS(4, "Hosting Defaults"),
    ;

    val totalSteps: Int get() = entries.size

    fun next(): OnboardingStep? = entries.getOrNull(ordinal + 1)

    fun previous(): OnboardingStep? = entries.getOrNull(ordinal - 1)
}

@Immutable
data class OnboardingUiState(
    val hasResolvedInitialOnboardingGate: Boolean = false,
    val shouldShowOnboarding: Boolean = false,
    val currentStep: OnboardingStep = OnboardingStep.WELCOME,
    val selectedServerName: String = ServerRepository.DEFAULT_SERVER_NAME,
    val osStatus: OsSurvivalStatus = OsSurvivalStatus(),
    val isRuntimeReady: Boolean = false,
    val runtimeInstallState: RuntimeInstallState = RuntimeInstallState.NotInstalled,
    val isSelfChecking: Boolean = false,
    val selfCheckResult: SelfCheckResult? = null,
    val selfCheckSucceeded: Boolean? = null,
    val selfCheckDegradedNoSeccomp: Boolean = false,
    val installedBdsVersion: String? = null,
    val isFetchingBds: Boolean = false,
    val bdsInstallProgress: BdsInstallProgressUi? = null,
    val bdsError: String? = null,
    val isImportingProfile: Boolean = false,
    val importedServerName: String? = null,
    val applyVanillaSafeOnFinish: Boolean = true,
    val hasServerProperties: Boolean = false,
    val leanHostModeEnabled: Boolean = false,
    val autoOledOnServerStart: Boolean = false,
    val isFinishing: Boolean = false,
) {
    val isRuntimeBusy: Boolean
        get() = runtimeInstallState is RuntimeInstallState.Installing || isSelfChecking

    val isBdsBusy: Boolean
        get() = isFetchingBds || bdsInstallProgress != null

    val isBusy: Boolean
        get() = isRuntimeBusy || isBdsBusy || isImportingProfile || isFinishing
}

private data class OnboardingLocalState(
    val hasResolvedInitialOnboardingGate: Boolean = false,
    val shouldShowOnboarding: Boolean = false,
    val currentStep: OnboardingStep = OnboardingStep.WELCOME,
    val osStatus: OsSurvivalStatus = OsSurvivalStatus(),
    val isRuntimeReady: Boolean = false,
    val isSelfChecking: Boolean = false,
    val selfCheckResult: SelfCheckResult? = null,
    val installedBdsVersion: String? = null,
    val isFetchingBds: Boolean = false,
    val bdsInstallProgress: BdsInstallProgressUi? = null,
    val bdsError: String? = null,
    val isImportingProfile: Boolean = false,
    val importedServerName: String? = null,
    val applyVanillaSafeOnFinish: Boolean = true,
    val hasServerProperties: Boolean = false,
    val isFinishing: Boolean = false,
)

/**
 * State holder for the 4-step Mihon-style First-Run Onboarding Wizard.
 *
 * Guarantees a zero-flash upgrade-safe startup gate by waiting for BOTH the first
 * persisted snapshot AND [checkRuntimeReady] before resolving [OnboardingUiState.hasResolvedInitialOnboardingGate].
 */
class OnboardingViewModel(
    private val serverRepository: ServerRepository,
    private val runtimeInstallStateFlow: Flow<RuntimeInstallState>,
    private val checkRuntimeReady: suspend () -> Boolean,
    private val ensureRuntimeInstalled: suspend () -> Result<Unit>,
    private val runRuntimeSelfCheck: suspend () -> Result<SelfCheckResult>,
    private val bdsVersionManager: BdsVersionManager? = null,
    private val box64CacheDir: File? = null,
    private val worldsAndProfileManager: WorldsAndProfileManager? = null,
    private val systemChecker: (Context) -> OsSurvivalStatus = OsSurvivalChecker::check,
    private val cpuCoresProvider: () -> Int = { Runtime.getRuntime().availableProcessors().coerceAtLeast(1) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    private val localState = MutableStateFlow(OnboardingLocalState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()

    val uiState: StateFlow<OnboardingUiState> = combine(
        serverRepository.snapshot,
        runtimeInstallStateFlow,
        localState,
    ) { storeSnap, installState, local ->
        val ready = local.isRuntimeReady || installState is RuntimeInstallState.Ready
        val effectiveSelfCheckSucceeded = local.selfCheckResult?.succeeded
            ?: if (ready) storeSnap.lastSelfCheckSucceeded else null
        val effectiveDegraded = local.selfCheckResult?.isDegradedNoSeccomp
            ?: (ready && storeSnap.lastSelfCheckDegradedNoSeccomp)
        val selected = storeSnap.selectedServer
        OnboardingUiState(
            hasResolvedInitialOnboardingGate = local.hasResolvedInitialOnboardingGate,
            shouldShowOnboarding = local.shouldShowOnboarding,
            currentStep = local.currentStep,
            selectedServerName = selected?.name ?: ServerRepository.DEFAULT_SERVER_NAME,
            osStatus = local.osStatus,
            isRuntimeReady = ready,
            runtimeInstallState = installState,
            isSelfChecking = local.isSelfChecking,
            selfCheckResult = local.selfCheckResult,
            selfCheckSucceeded = effectiveSelfCheckSucceeded,
            selfCheckDegradedNoSeccomp = effectiveDegraded,
            installedBdsVersion = local.installedBdsVersion
                ?: selected?.serverVersion?.takeIf { it.isNotBlank() },
            isFetchingBds = local.isFetchingBds,
            bdsInstallProgress = local.bdsInstallProgress,
            bdsError = local.bdsError,
            isImportingProfile = local.isImportingProfile,
            importedServerName = local.importedServerName,
            applyVanillaSafeOnFinish = local.applyVanillaSafeOnFinish,
            hasServerProperties = local.hasServerProperties,
            leanHostModeEnabled = storeSnap.leanHostModeEnabled,
            autoOledOnServerStart = storeSnap.autoOledOnServerStart,
            isFinishing = local.isFinishing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = OnboardingUiState(),
    )

    /**
     * Resolves the initial onboarding gate once on cold start by awaiting BOTH the first
     * DataStore snapshot AND [checkRuntimeReady].
     *
     * Existing/upgrading installs where runtime is already present auto-complete onboarding
     * (`onboardingCompleted = true`) and skip straight to Dashboard with zero flash.
     */
    suspend fun resolveInitialGate(): Boolean {
        val snap = serverRepository.ensureDefaultServerIfEmpty()
        val runtimeReady = withContext(ioDispatcher) {
            runCatching { checkRuntimeReady() }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(false)
        }
        if (!snap.onboardingCompleted && runtimeReady) {
            serverRepository.setOnboardingCompleted(true)
        }
        val shouldShow = !snap.onboardingCompleted && !runtimeReady
        val selected = snap.selectedServer
        val (installedBds, hasProps) = inspectSelectedServer(selected?.id)
        localState.update {
            it.copy(
                hasResolvedInitialOnboardingGate = true,
                shouldShowOnboarding = shouldShow,
                isRuntimeReady = runtimeReady,
                installedBdsVersion = installedBds,
                hasServerProperties = hasProps,
            )
        }
        return shouldShow
    }

    fun prepareForManualRerun() {
        localState.update {
            it.copy(
                hasResolvedInitialOnboardingGate = true,
                shouldShowOnboarding = true,
                currentStep = OnboardingStep.WELCOME,
                bdsError = null,
            )
        }
        viewModelScope.launch {
            val snap = serverRepository.ensureDefaultServerIfEmpty()
            val runtimeReady = withContext(ioDispatcher) {
                runCatching { checkRuntimeReady() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(false)
            }
            val (installedBds, hasProps) = inspectSelectedServer(snap.selectedServer?.id)
            localState.update {
                it.copy(
                    isRuntimeReady = runtimeReady,
                    installedBdsVersion = installedBds,
                    hasServerProperties = hasProps,
                )
            }
        }
    }

    fun nextStep() {
        localState.update { state ->
            val next = state.currentStep.next() ?: return@update state
            state.copy(currentStep = next)
        }
    }

    fun previousStep() {
        localState.update { state ->
            val prev = state.currentStep.previous() ?: return@update state
            state.copy(currentStep = prev)
        }
    }

    fun goToStep(step: OnboardingStep) {
        localState.update { it.copy(currentStep = step) }
    }

    fun refreshSystemStatus(context: Context) {
        val status = systemChecker(context)
        localState.update { it.copy(osStatus = status) }
    }

    fun updateSystemStatus(status: OsSurvivalStatus) {
        localState.update { it.copy(osStatus = status) }
    }

    fun downloadAndVerifyRuntime() {
        if (localState.value.isSelfChecking) return
        viewModelScope.launch {
            val installRes = ensureRuntimeInstalled()
            if (installRes.isFailure) {
                val msg = installRes.exceptionOrNull()?.message ?: "Runtime installation failed"
                messages.trySend(msg)
                return@launch
            }
            localState.update { it.copy(isSelfChecking = true) }
            val selfCheck = runRuntimeSelfCheck()
            val runtimeReady = withContext(ioDispatcher) {
                runCatching { checkRuntimeReady() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrDefault(false)
            }
            val checkObj = selfCheck.getOrNull()
            if (checkObj != null && runtimeReady) {
                serverRepository.saveSelfCheckResult(
                    box64Version = checkObj.diagnostics.box64Version,
                    output = checkObj.diagnostics.selfCheckOutput,
                    succeeded = checkObj.succeeded,
                    degradedNoSeccomp = checkObj.isDegradedNoSeccomp,
                )
            }
            localState.update {
                it.copy(
                    isSelfChecking = false,
                    isRuntimeReady = runtimeReady,
                    selfCheckResult = checkObj,
                )
            }
            selfCheck.onSuccess { check ->
                if (check.succeeded) {
                    messages.trySend(
                        if (check.isDegradedNoSeccomp) {
                            "Runtime verified (degraded no-seccomp fallback)"
                        } else {
                            "Ubuntu rootfs & Box64 verified and ready"
                        },
                    )
                } else {
                    messages.trySend("Runtime self-check exited with code ${check.exitCode}")
                }
            }.onFailure { err ->
                messages.trySend(err.message ?: "Runtime self-check failed")
            }
        }
    }

    /**
     * Fetches Mojang's official stable BDS release strictly on user tap (never on cold start)
     * and installs it into the selected/default server.
     */
    fun installLatestBds() {
        val manager = bdsVersionManager ?: return
        val cacheDir = box64CacheDir ?: return
        val current = localState.value
        if (current.isFetchingBds || current.bdsInstallProgress != null) return

        viewModelScope.launch {
            localState.update { it.copy(isFetchingBds = true, bdsError = null) }
            val snap = serverRepository.ensureDefaultServerIfEmpty()
            val server = snap.selectedServer
            if (server == null) {
                localState.update {
                    it.copy(isFetchingBds = false, bdsError = "No default server available")
                }
                return@launch
            }

            val catalogResult = manager.fetchCatalog()
            val latest = catalogResult.getOrNull()?.let { catalog ->
                catalog.latestStable ?: catalog.stableVersions.firstOrNull()
            }
            if (latest == null) {
                val errMsg = catalogResult.exceptionOrNull()?.message
                    ?: "Could not fetch official Mojang BDS release"
                localState.update { it.copy(isFetchingBds = false, bdsError = errMsg) }
                messages.trySend(errMsg)
                return@launch
            }

            localState.update {
                it.copy(
                    isFetchingBds = false,
                    bdsInstallProgress = BdsInstallProgressUi(
                        version = latest.version,
                        bytesRead = 0L,
                        totalBytes = null,
                    ),
                )
            }

            val serverDir = serverRepository.serverDirectory(server.id)
            val freshOverrides = mapOf(
                "server-name" to server.name,
                "server-port" to server.ipv4Port.toString(),
                "server-portv6" to server.ipv6Port.toString(),
            )
            val installRes = manager.installOrUpgrade(
                downloadUrl = latest.downloadUrl,
                serverDir = serverDir,
                box64CacheDir = cacheDir,
                expectedVersion = latest.version,
                freshInstallOverrides = freshOverrides,
                onProgress = { read, total ->
                    localState.update {
                        it.copy(
                            bdsInstallProgress = BdsInstallProgressUi(
                                version = latest.version,
                                bytesRead = read,
                                totalBytes = total,
                            ),
                        )
                    }
                },
            )

            installRes.onSuccess { upgradeRes ->
                val resolvedVersion = upgradeRes.installedVersion ?: latest.version
                serverRepository.updateServerInstance(server.id) {
                    it.copy(serverVersion = resolvedVersion)
                }
                val hasProps = withContext(ioDispatcher) {
                    File(serverDir, "server.properties").isFile
                }
                localState.update {
                    it.copy(
                        installedBdsVersion = resolvedVersion,
                        bdsInstallProgress = null,
                        bdsError = null,
                        hasServerProperties = hasProps,
                    )
                }
                messages.trySend("Installed BDS $resolvedVersion into ${server.name}")
            }.onFailure { err ->
                localState.update {
                    it.copy(
                        bdsInstallProgress = null,
                        bdsError = err.message ?: "BDS install failed",
                    )
                }
                messages.trySend(err.message ?: "BDS install failed")
            }
        }
    }

    fun importProfileZipTempFile(tempZipFile: File, originalFileName: String) {
        val manager = worldsAndProfileManager ?: run {
            tempZipFile.delete()
            return
        }
        if (localState.value.isImportingProfile) {
            tempZipFile.delete()
            return
        }
        val cleanName = originalFileName
            .substringBeforeLast('.')
            .removeSuffix("-profile")
            .trim()
            .take(ServerRepository.MAX_SERVER_NAME_LENGTH)
            .ifEmpty { "Imported Server" }

        localState.update { it.copy(isImportingProfile = true) }
        viewModelScope.launch {
            try {
                manager.importServerProfileZip(tempZipFile, cleanName)
                    .onSuccess { imported ->
                        val (installedBds, hasProps) = inspectSelectedServer(imported.server.id)
                        localState.update {
                            it.copy(
                                importedServerName = imported.server.name,
                                installedBdsVersion = installedBds,
                                hasServerProperties = hasProps,
                            )
                        }
                        messages.trySend("Imported profile '${imported.server.name}'")
                    }
                    .onFailure { err ->
                        messages.trySend(err.message ?: "Failed to import profile backup")
                    }
            } finally {
                tempZipFile.delete()
                localState.update { it.copy(isImportingProfile = false) }
            }
        }
    }

    fun setApplyVanillaSafeOnFinish(enabled: Boolean) {
        localState.update { it.copy(applyVanillaSafeOnFinish = enabled) }
    }

    fun setLeanHostModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setLeanHostModeEnabled(enabled)
        }
    }

    fun setAutoOledOnServerStart(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setAutoOledOnServerStart(enabled)
        }
    }

    fun finishOnboarding(onCompleted: () -> Unit = {}) {
        if (localState.value.isFinishing) return
        localState.update { it.copy(isFinishing = true) }
        viewModelScope.launch {
            try {
                val applyVanilla = localState.value.applyVanillaSafeOnFinish
                if (applyVanilla) {
                    val selected = serverRepository.snapshot.first().selectedServer
                    if (selected != null) {
                        withContext(ioDispatcher) {
                            val propsFile = File(
                                serverRepository.serverDirectory(selected.id),
                                "server.properties",
                            )
                            if (propsFile.isFile) {
                                runCatching {
                                    ServerPropertiesStore.applyVanillaSafeOptimizationsToFile(
                                        file = propsFile,
                                        cpuCores = cpuCoresProvider().coerceAtLeast(1),
                                    )
                                }
                            }
                        }
                    }
                }
                serverRepository.setOnboardingCompleted(true)
                localState.update {
                    it.copy(
                        shouldShowOnboarding = false,
                        isFinishing = false,
                    )
                }
                onCompleted()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                localState.update { it.copy(isFinishing = false) }
                messages.trySend(t.message ?: "Failed to save setup defaults")
            }
        }
    }

    fun skipOnboarding(onCompleted: () -> Unit = {}) {
        if (localState.value.isFinishing) return
        viewModelScope.launch {
            serverRepository.setOnboardingCompleted(true)
            localState.update { it.copy(shouldShowOnboarding = false) }
            onCompleted()
        }
    }

    private suspend fun inspectSelectedServer(serverId: String?): Pair<String?, Boolean> {
        if (serverId == null) return null to false
        return withContext(ioDispatcher) {
            val dir = serverRepository.serverDirectory(serverId)
            val detected = serverRepository.detectInstalledBdsVersion(serverId)
            val hasProps = File(dir, "server.properties").isFile
            detected to hasProps
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val runtimeProvisioner: RuntimeProvisioner,
        private val prootRuntimeEngine: ProotRuntimeEngine,
        private val bdsVersionManager: BdsVersionManager,
        private val worldsAndProfileManager: WorldsAndProfileManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return OnboardingViewModel(
                serverRepository = serverRepository,
                runtimeInstallStateFlow = runtimeProvisioner.installState,
                checkRuntimeReady = { runtimeProvisioner.isRuntimeReady() },
                ensureRuntimeInstalled = { runtimeProvisioner.ensureInstalled().map { Unit } },
                runRuntimeSelfCheck = {
                    runCatching { prootRuntimeEngine.runSelfCheck() }
                        .onFailure { if (it is CancellationException) throw it }
                },
                bdsVersionManager = bdsVersionManager,
                box64CacheDir = prootRuntimeEngine.box64CacheDir,
                worldsAndProfileManager = worldsAndProfileManager,
            ) as T
        }
    }
}
