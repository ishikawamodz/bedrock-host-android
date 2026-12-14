package com.ishikawamodz.bedrockhost.ui.dashboard

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.data.HostStoreSnapshot
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.data.ServerSettings
import com.ishikawamodz.bedrockhost.network.ActiveNetworkInfo
import com.ishikawamodz.bedrockhost.network.ActiveNetworkTransport
import com.ishikawamodz.bedrockhost.network.LanIpDriftResult
import com.ishikawamodz.bedrockhost.network.NetworkDiagnosticsManager
import com.ishikawamodz.bedrockhost.network.PlayitStatus
import com.ishikawamodz.bedrockhost.network.PlayitTunnelManager
import com.ishikawamodz.bedrockhost.runtime.ProotRuntimeEngine
import com.ishikawamodz.bedrockhost.runtime.RuntimeInstallState
import com.ishikawamodz.bedrockhost.runtime.RuntimeProvisioner
import com.ishikawamodz.bedrockhost.runtime.SelfCheckResult
import com.ishikawamodz.bedrockhost.service.ServerForegroundService
import com.ishikawamodz.bedrockhost.service.ServerManager
import com.ishikawamodz.bedrockhost.service.ServerRuntimeState
import com.ishikawamodz.bedrockhost.service.WatchdogDecision
import com.ishikawamodz.bedrockhost.telemetry.HardwareTelemetrySnapshot
import com.ishikawamodz.bedrockhost.telemetry.VisibilityGatedTelemetrySource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

fun formatServerSubtitle(
    serverVersion: String?,
    bdsBinaryInstalled: Boolean,
    presetDisplayName: String,
): String {
    val versionPart = when {
        !serverVersion.isNullOrBlank() -> "BDS ${serverVersion.trim()}"
        bdsBinaryInstalled -> "BDS installed"
        else -> "No BDS installed"
    }
    return "$versionPart • $presetDisplayName"
}

enum class DashboardStatusKind(val label: String) {
    STOPPED("Stopped"),
    PREPARING("Preparing"),
    STARTING("Starting"),
    ONLINE("Online"),
    DEGRADED_NO_SECCOMP("Degraded: No Seccomp"),
    STOPPING("Stopping"),
    CRASH_HALTED("Crash Halted"),
    FAILED("Failed"),
}

@Immutable
data class DashboardUiState(
    val selectedServer: ServerInstance? = null,
    val serverSettings: ServerSettings = ServerSettings(),
    val runtimeState: ServerRuntimeState = ServerRuntimeState(),
    val runtimeInstallState: RuntimeInstallState = RuntimeInstallState.NotInstalled,
    val isRuntimeReady: Boolean = false,
    val bdsBinaryInstalled: Boolean = false,
    val diagnostics: RuntimeDiagnostics? = null,
    val selfCheckResult: SelfCheckResult? = null,
    val isSelfChecking: Boolean = false,
    val playitStatus: PlayitStatus = PlayitStatus(),
    val lanIpv4: String? = null,
    val activeNetwork: ActiveNetworkInfo = ActiveNetworkInfo(null, ActiveNetworkTransport.NONE),
    val lanIpDrift: LanIpDriftResult? = null,
    val notificationsEnabled: Boolean = true,
) {
    val activeSelectedServerIsRunningOrStarting: Boolean
        get() = runtimeState.isRunningOrStarting &&
            (runtimeState.activeServer?.id == selectedServer?.id)

    val anotherServerIsRunning: Boolean
        get() {
            val activeId = runtimeState.activeServer?.id
            return runtimeState.isRunningOrStarting &&
                activeId != null &&
                activeId != selectedServer?.id
        }

    val serverSubtitle: String
        get() = formatServerSubtitle(
            serverVersion = selectedServer?.serverVersion,
            bdsBinaryInstalled = bdsBinaryInstalled,
            presetDisplayName = selectedServer?.box64Preset?.displayName ?: "Balanced",
        )

    val statusKind: DashboardStatusKind
        get() {
            val activeId = runtimeState.activeServer?.id
            val activeSameServer = selectedServer == null ||
                activeId == null ||
                activeId == selectedServer.id
            if (!activeSameServer && runtimeState.isRunningOrStarting) {
                return DashboardStatusKind.STOPPED
            }
            val degradedSeccomp = (diagnostics?.isDegradedNoSeccomp == true) || serverSettings.forceNoSeccomp
            return when (runtimeState.serverState) {
                ServerState.Stopped -> DashboardStatusKind.STOPPED
                is ServerState.Preparing -> DashboardStatusKind.PREPARING
                ServerState.Starting -> DashboardStatusKind.STARTING
                is ServerState.Running -> if (degradedSeccomp) {
                    DashboardStatusKind.DEGRADED_NO_SECCOMP
                } else {
                    DashboardStatusKind.ONLINE
                }
                ServerState.Stopping -> DashboardStatusKind.STOPPING
                is ServerState.Failed -> if (runtimeState.pendingRecovery is WatchdogDecision.Halt) {
                    DashboardStatusKind.CRASH_HALTED
                } else {
                    DashboardStatusKind.FAILED
                }
            }
        }

    val activeAddress: String
        get() {
            val server = selectedServer ?: return "—"
            return when (server.networkMode) {
                NetworkMode.LAN_ONLY -> {
                    val host = lanIpv4 ?: "Connect Wi-Fi"
                    "$host:${server.ipv4Port}"
                }
                NetworkMode.PORT_FORWARD -> {
                    val publicIp = serverSettings.publicAddressOverride.trim()
                    if (publicIp.isNotEmpty()) {
                        "$publicIp:${server.ipv4Port}"
                    } else {
                        "${lanIpv4 ?: "0.0.0.0"}:${server.ipv4Port}"
                    }
                }
                NetworkMode.PLAYIT -> {
                    val tunnelAddr = serverSettings.playitPublicAddress.trim()
                    if (tunnelAddr.isNotEmpty()) {
                        tunnelAddr
                    } else {
                        "${lanIpv4 ?: "127.0.0.1"}:${server.ipv4Port}"
                    }
                }
            }
        }

    val activeAddressSubtitle: String
        get() {
            val server = selectedServer ?: return "Server Address"
            return when (server.networkMode) {
                NetworkMode.LAN_ONLY -> when {
                    activeNetwork.isWifiLanCapable -> "LAN IPv4 Address"
                    activeNetwork.isCellular -> "Device IPv4 (Cellular — LAN needs Wi-Fi)"
                    activeNetwork.isCgnatIpv4 -> "Device IPv4 (CGNAT — LAN needs Wi-Fi)"
                    activeNetwork.transport == ActiveNetworkTransport.NONE -> "LAN IPv4 (Connect Wi-Fi)"
                    else -> "Device IPv4 (LAN needs Wi-Fi)"
                }
                NetworkMode.PORT_FORWARD -> when {
                    serverSettings.publicAddressOverride.isNotBlank() -> "Public Address (Port Forward)"
                    activeNetwork.isWifiLanCapable -> "LAN IPv4 • Port Forward ${server.ipv4Port}"
                    activeNetwork.isCellular -> "Cellular IPv4 • Port Forward needs Wi-Fi"
                    activeNetwork.isCgnatIpv4 -> "CGNAT IPv4 • Port Forward needs Wi-Fi"
                    else -> "Device IPv4 • Port Forward ${server.ipv4Port}"
                }
                NetworkMode.PLAYIT -> if (serverSettings.playitPublicAddress.isNotBlank()) {
                    "Playit Public Tunnel Address"
                } else {
                    "Playit Tunnel Address (set in Network tab)"
                }
            }
        }
}

private data class ProbeStateHolder(
    val isRuntimeReady: Boolean = false,
    val bdsBinaryInstalled: Boolean = false,
    val diagnostics: RuntimeDiagnostics? = null,
    val selfCheckResult: SelfCheckResult? = null,
    val isSelfChecking: Boolean = false,
    val lanIpv4: String? = null,
    val activeNetwork: ActiveNetworkInfo = ActiveNetworkInfo(null, ActiveNetworkTransport.NONE),
    val lanIpDrift: LanIpDriftResult? = null,
    val notificationsEnabled: Boolean = true,
)

class DashboardViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
    private val runtimeProvisioner: RuntimeProvisioner,
    private val prootRuntimeEngine: ProotRuntimeEngine,
    private val networkDiagnosticsManager: NetworkDiagnosticsManager,
    private val playitTunnelManager: PlayitTunnelManager,
    telemetrySource: VisibilityGatedTelemetrySource,
) : ViewModel() {

    /**
     * Strictly visibility-gated telemetry StateFlow; NEVER collected outside
     * the visible [HardwareTelemetryCard] composable.
     */
    val telemetryFlow: StateFlow<HardwareTelemetrySnapshot?> =
        telemetrySource.telemetryStateFlow(viewModelScope)

    private val probeState = MutableStateFlow(ProbeStateHolder())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()

    private val baseDataFlow = combine(
        serverRepository.snapshot,
        serverManager.runtimeState,
        runtimeProvisioner.installState,
        playitTunnelManager.status,
    ) { storeSnap, runtimeState, installState, playitStatus ->
        Quad(storeSnap, runtimeState, installState, playitStatus)
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        baseDataFlow,
        probeState,
    ) { (storeSnap, runtimeState, installState, playitStatus), probe ->
        val selected = storeSnap.selectedServer
        val settings = if (selected != null) {
            storeSnap.settingsFor(selected.id)
        } else {
            ServerSettings()
        }
        DashboardUiState(
            selectedServer = selected,
            serverSettings = settings,
            runtimeState = runtimeState,
            runtimeInstallState = installState,
            isRuntimeReady = probe.isRuntimeReady || installState is RuntimeInstallState.Ready,
            bdsBinaryInstalled = probe.bdsBinaryInstalled,
            diagnostics = probe.diagnostics,
            selfCheckResult = probe.selfCheckResult,
            isSelfChecking = probe.isSelfChecking,
            playitStatus = playitStatus,
            lanIpv4 = probe.lanIpv4,
            activeNetwork = probe.activeNetwork,
            lanIpDrift = probe.lanIpDrift,
            notificationsEnabled = probe.notificationsEnabled,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DashboardUiState(),
    )

    fun refreshEnvironment(context: Context) {
        viewModelScope.launch {
            val storeSnap = serverRepository.ensureDefaultServerIfEmpty()
            val selected = storeSnap.selectedServer
            val settings = selected?.let { storeSnap.settingsFor(it.id) } ?: ServerSettings()

            prootRuntimeEngine.enableLink2Symlink = settings.link2SymlinkEnabled
            prootRuntimeEngine.forceNoSeccomp = settings.forceNoSeccomp

            val runtimeReady = runtimeProvisioner.isRuntimeReady()
            val diagnostics = runCatching { prootRuntimeEngine.probeDiagnostics() }.getOrNull()

            val bdsReady = if (selected != null) {
                val serverDir = serverRepository.serverDirectory(selected.id)
                val binaryExists = withContext(Dispatchers.IO) {
                    File(serverDir, "bedrock_server").isFile
                }
                if (binaryExists && selected.serverVersion.isBlank()) {
                    val detected = serverRepository.detectInstalledBdsVersion(selected.id)
                    if (!detected.isNullOrBlank()) {
                        serverRepository.updateServerInstance(selected.id) {
                            it.copy(serverVersion = detected)
                        }
                    }
                }
                binaryExists
            } else {
                false
            }

            val driftResult = withContext(Dispatchers.IO) {
                networkDiagnosticsManager.checkLanIpv4Drift(settings.lastKnownLanIpv4)
            }
            if (selected != null &&
                selected.networkMode == NetworkMode.PORT_FORWARD &&
                settings.lastKnownLanIpv4 == null &&
                driftResult.currentLanIp != null
            ) {
                serverRepository.updateServerSettings(selected.id) {
                    it.copy(lastKnownLanIpv4 = driftResult.currentLanIp)
                }
            }

            val notifEnabled = ServerForegroundService.areNotificationsEnabled(context)
            serverManager.setNotificationsEnabled(notifEnabled)

            val showDrift = if (selected?.networkMode == NetworkMode.PORT_FORWARD && driftResult.hasDrifted) {
                driftResult
            } else {
                null
            }

            probeState.value = probeState.value.copy(
                isRuntimeReady = runtimeReady,
                bdsBinaryInstalled = bdsReady,
                diagnostics = diagnostics,
                lanIpv4 = driftResult.activeNetwork.ipv4,
                activeNetwork = driftResult.activeNetwork,
                lanIpDrift = showDrift,
                notificationsEnabled = notifEnabled,
            )
        }
    }

    fun refreshNotificationStatus(context: Context) {
        val enabled = ServerForegroundService.areNotificationsEnabled(context)
        serverManager.setNotificationsEnabled(enabled)
        probeState.value = probeState.value.copy(notificationsEnabled = enabled)
    }

    fun acknowledgeLanIpDrift() {
        val current = uiState.value
        val server = current.selectedServer ?: return
        val newIp = current.lanIpDrift?.currentLanIp ?: current.lanIpv4 ?: return
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(lastKnownLanIpv4 = newIp)
            }
            probeState.value = probeState.value.copy(lanIpDrift = null)
        }
    }

    fun installRuntimeAndSelfCheck() {
        viewModelScope.launch {
            val installRes = runtimeProvisioner.ensureInstalled()
            if (installRes.isFailure) {
                val msg = installRes.exceptionOrNull()?.message ?: "Runtime installation failed"
                messages.trySend(msg)
                return@launch
            }
            runSelfCheckInternal()
        }
    }

    fun runSelfCheck() {
        viewModelScope.launch {
            runSelfCheckInternal()
        }
    }

    private suspend fun runSelfCheckInternal() {
        probeState.value = probeState.value.copy(isSelfChecking = true)
        val result = runCatching { prootRuntimeEngine.runSelfCheck() }
        val runtimeReady = runtimeProvisioner.isRuntimeReady()
        val diagnostics = result.getOrNull()?.diagnostics
            ?: runCatching { prootRuntimeEngine.probeDiagnostics() }.getOrNull()
        probeState.value = probeState.value.copy(
            isSelfChecking = false,
            isRuntimeReady = runtimeReady,
            selfCheckResult = result.getOrNull(),
            diagnostics = diagnostics,
        )
        result.onSuccess { check ->
            if (!check.succeeded) {
                messages.trySend("Runtime self-check exited with code ${check.exitCode}")
            } else if (check.isDegradedNoSeccomp) {
                messages.trySend("Self-check passed in degraded mode (PROOT_NO_SECCOMP=1)")
            } else {
                messages.trySend("Runtime verified and ready")
            }
        }.onFailure { err ->
            messages.trySend(err.message ?: "Self-check failed")
        }
    }

    fun refreshDiagnostics() {
        viewModelScope.launch {
            val diag = runCatching { prootRuntimeEngine.probeDiagnostics() }.getOrNull()
            probeState.value = probeState.value.copy(diagnostics = diag)
        }
    }

    fun startSelectedServer(context: Context, onNeedsRuntimeSetup: () -> Unit, onNeedsBdsVersion: () -> Unit) {
        val state = uiState.value
        val server = state.selectedServer ?: return
        if (!state.isRuntimeReady) {
            onNeedsRuntimeSetup()
            return
        }
        if (!state.bdsBinaryInstalled) {
            onNeedsBdsVersion()
            return
        }
        if (state.anotherServerIsRunning) {
            messages.trySend("Stop ${state.runtimeState.activeServer?.name ?: "the running server"} first")
            return
        }
        val settings = state.serverSettings
        val serverDir = serverRepository.serverDirectory(server.id).absolutePath
        val intent = ServerForegroundService.createStartIntent(
            context = context,
            instance = server,
            serverDirectoryPath = serverDir,
            dynaCacheEnabled = settings.dynaCacheEnabled,
            dynarecPause = settings.dynarecPause,
            link2SymlinkEnabled = settings.link2SymlinkEnabled,
            forceNoSeccomp = settings.forceNoSeccomp,
        )
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopActiveServer(context: Context) {
        val intent = ServerForegroundService.createStopIntent(context)
        ContextCompat.startForegroundService(context, intent)
    }

    fun restartSelectedServer(context: Context) {
        val state = uiState.value
        val server = state.selectedServer ?: return
        if (!state.isRuntimeReady || !state.bdsBinaryInstalled) return
        val settings = state.serverSettings
        val serverDir = serverRepository.serverDirectory(server.id).absolutePath
        val intent = ServerForegroundService.createRestartIntent(
            context = context,
            instance = server,
            serverDirectoryPath = serverDir,
            dynaCacheEnabled = settings.dynaCacheEnabled,
            dynarecPause = settings.dynarecPause,
            link2SymlinkEnabled = settings.link2SymlinkEnabled,
            forceNoSeccomp = settings.forceNoSeccomp,
        )
        ContextCompat.startForegroundService(context, intent)
    }

    fun retrySigsegvInSafeMode(context: Context) {
        val state = uiState.value
        val server = state.selectedServer ?: return
        serverManager.clearPendingRecovery()
        val settings = state.serverSettings
        val serverDir = serverRepository.serverDirectory(server.id).absolutePath
        val intent = ServerForegroundService.createStartIntent(
            context = context,
            instance = server,
            serverDirectoryPath = serverDir,
            dynaCacheEnabled = false,
            dynarecPause = settings.dynarecPause,
            link2SymlinkEnabled = settings.link2SymlinkEnabled,
            forceNoSeccomp = settings.forceNoSeccomp,
        )
        ContextCompat.startForegroundService(context, intent)
    }

    fun clearWatchdogHalt() {
        serverManager.watchdog.reset()
        serverManager.clearRecoveryOverrides()
        messages.trySend("Crash watchdog reset")
    }

    fun dismissRecoveryBanner() {
        serverManager.clearPendingRecovery()
    }

    private data class Quad<A, B, C, D>(
        val first: A,
        val second: B,
        val third: C,
        val fourth: D,
    )

    class Factory(
        private val serverRepository: ServerRepository,
        private val serverManager: ServerManager,
        private val runtimeProvisioner: RuntimeProvisioner,
        private val prootRuntimeEngine: ProotRuntimeEngine,
        private val networkDiagnosticsManager: NetworkDiagnosticsManager,
        private val playitTunnelManager: PlayitTunnelManager,
        private val telemetrySource: VisibilityGatedTelemetrySource,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DashboardViewModel(
                serverRepository = serverRepository,
                serverManager = serverManager,
                runtimeProvisioner = runtimeProvisioner,
                prootRuntimeEngine = prootRuntimeEngine,
                networkDiagnosticsManager = networkDiagnosticsManager,
                playitTunnelManager = playitTunnelManager,
                telemetrySource = telemetrySource,
            ) as T
        }
    }
}
