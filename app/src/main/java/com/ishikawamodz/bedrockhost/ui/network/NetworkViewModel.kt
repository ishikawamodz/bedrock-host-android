package com.ishikawamodz.bedrockhost.ui.network

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.data.ServerSettings
import com.ishikawamodz.bedrockhost.network.ActiveNetworkInfo
import com.ishikawamodz.bedrockhost.network.ActiveNetworkTransport
import com.ishikawamodz.bedrockhost.network.FixedUdpMapping
import com.ishikawamodz.bedrockhost.network.JoinEndpointHealth
import com.ishikawamodz.bedrockhost.network.NetherNetConfigValidator
import com.ishikawamodz.bedrockhost.network.NetworkDiagnosticsManager
import com.ishikawamodz.bedrockhost.network.PlayitStatus
import com.ishikawamodz.bedrockhost.network.PlayitTunnelConfig
import com.ishikawamodz.bedrockhost.network.PlayitTunnelManager
import com.ishikawamodz.bedrockhost.network.PlayitTunnelMode
import com.ishikawamodz.bedrockhost.network.PortRange
import com.ishikawamodz.bedrockhost.network.PublicReachabilityReport
import com.ishikawamodz.bedrockhost.network.UdpPortsValidationResult
import com.ishikawamodz.bedrockhost.runtime.RuntimeArtifactId
import com.ishikawamodz.bedrockhost.runtime.RuntimeProvisioner
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

@Immutable
data class NetworkUiState(
    val selectedServer: ServerInstance? = null,
    val serverSettings: ServerSettings = ServerSettings(),
    val lanIpv4: String? = null,
    val activeNetwork: ActiveNetworkInfo = ActiveNetworkInfo(null, ActiveNetworkTransport.NONE),
    val acceptingClientsObserved: Boolean = false,
    val joinEndpointHealth: JoinEndpointHealth? = null,
    val publicReachabilityReport: PublicReachabilityReport? = null,
    val isCheckingReachability: Boolean = false,
    val fixedUdpIpDraft: String = "",
    val fixedUdpExtDraft: String = "",
    val fixedUdpIntDraft: String = "",
    val fixedUdpValidationError: String? = null,
    val publicAddressDraft: String = "",
    val playitBinaryInstalled: Boolean = false,
    val isDownloadingPlayit: Boolean = false,
    val playitSecretConfigured: Boolean = false,
    val playitSecretDraft: String = "",
    val playitPublicAddressDraft: String = "",
    val playitUdpRangeDraft: String = "",
    val playitDualValidationError: String? = null,
    val playitStatus: PlayitStatus = PlayitStatus(),
)

private data class NetworkLocalState(
    val lanIpv4: String? = null,
    val activeNetwork: ActiveNetworkInfo = ActiveNetworkInfo(null, ActiveNetworkTransport.NONE),
    val joinEndpointHealth: JoinEndpointHealth? = null,
    val publicReachabilityReport: PublicReachabilityReport? = null,
    val isCheckingReachability: Boolean = false,
    val fixedUdpIpDraft: String = "",
    val fixedUdpExtDraft: String = "",
    val fixedUdpIntDraft: String = "",
    val fixedUdpValidationError: String? = null,
    val publicAddressDraft: String = "",
    val playitBinaryInstalled: Boolean = false,
    val isDownloadingPlayit: Boolean = false,
    val playitSecretConfigured: Boolean = false,
    val playitSecretDraft: String = "",
    val playitPublicAddressDraft: String = "",
    val playitUdpRangeDraft: String = "",
    val playitDualValidationError: String? = null,
    val hydratedForServerId: String? = null,
)

class NetworkViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
    private val runtimeProvisioner: RuntimeProvisioner,
    private val networkDiagnosticsManager: NetworkDiagnosticsManager,
    private val playitTunnelManager: PlayitTunnelManager,
) : ViewModel() {

    val playitLogsFlow: Flow<String> = playitTunnelManager.logs
    val playitRecentLogsFlow: StateFlow<List<Pair<Long, String>>> = playitTunnelManager.recentLogs

    private val localState = MutableStateFlow(NetworkLocalState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()

    val uiState: StateFlow<NetworkUiState> = combine(
        serverRepository.snapshot,
        serverManager.runtimeState,
        playitTunnelManager.status,
        localState,
    ) { storeSnap, runtime, playitStatus, local ->
        val selected = storeSnap.selectedServer
        val settings = selected?.let { storeSnap.settingsFor(it.id) } ?: ServerSettings()
        val acceptingClients = selected != null &&
            runtime.activeServer?.id == selected.id &&
            runtime.acceptingClients

        NetworkUiState(
            selectedServer = selected,
            serverSettings = settings,
            lanIpv4 = local.lanIpv4,
            activeNetwork = local.activeNetwork,
            acceptingClientsObserved = acceptingClients,
            joinEndpointHealth = local.joinEndpointHealth,
            publicReachabilityReport = local.publicReachabilityReport,
            isCheckingReachability = local.isCheckingReachability,
            fixedUdpIpDraft = local.fixedUdpIpDraft,
            fixedUdpExtDraft = local.fixedUdpExtDraft,
            fixedUdpIntDraft = local.fixedUdpIntDraft,
            fixedUdpValidationError = local.fixedUdpValidationError,
            publicAddressDraft = local.publicAddressDraft,
            playitBinaryInstalled = local.playitBinaryInstalled,
            isDownloadingPlayit = local.isDownloadingPlayit,
            playitSecretConfigured = local.playitSecretConfigured,
            playitSecretDraft = local.playitSecretDraft,
            playitPublicAddressDraft = local.playitPublicAddressDraft,
            playitUdpRangeDraft = local.playitUdpRangeDraft,
            playitDualValidationError = local.playitDualValidationError,
            playitStatus = playitStatus,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = NetworkUiState(),
    )

    fun refreshForSelectedServer() {
        val currentUi = uiState.value
        val selected = currentUi.selectedServer ?: return
        val settings = currentUi.serverSettings
        viewModelScope.launch {
            val activeNet = withContext(Dispatchers.IO) {
                networkDiagnosticsManager.getActiveNetworkInfo()
            }
            val lanIp = activeNet.ipv4
            val playitReady = withContext(Dispatchers.IO) {
                playitTunnelManager.playitBinary.isFile
            }
            val secretConfigured = withContext(Dispatchers.IO) {
                playitTunnelManager.hasConfiguredSecret()
            }
            val joinHealth = networkDiagnosticsManager.probeLocalJoinEndpoint(
                port = selected.ipv4Port,
                acceptingClientsObserved = currentUi.acceptingClientsObserved,
            )

            localState.update { prev ->
                val rehydrate = prev.hydratedForServerId != selected.id
                prev.copy(
                    lanIpv4 = lanIp,
                    activeNetwork = activeNet,
                    joinEndpointHealth = joinHealth,
                    playitBinaryInstalled = playitReady,
                    playitSecretConfigured = secretConfigured,
                    fixedUdpIpDraft = if (rehydrate) {
                        settings.fixedUdpIpLiteral.ifBlank {
                            if (activeNet.isWifiLanCapable) lanIp.orEmpty() else ""
                        }
                    } else {
                        prev.fixedUdpIpDraft
                    },
                    fixedUdpExtDraft = if (rehydrate) {
                        settings.fixedUdpExternalRange.ifBlank { "${selected.ipv4Port}-${selected.ipv4Port}" }
                    } else {
                        prev.fixedUdpExtDraft
                    },
                    fixedUdpIntDraft = if (rehydrate) {
                        settings.fixedUdpInternalRange.ifBlank { "${selected.ipv4Port}-${selected.ipv4Port}" }
                    } else {
                        prev.fixedUdpIntDraft
                    },
                    publicAddressDraft = if (rehydrate) settings.publicAddressOverride else prev.publicAddressDraft,
                    playitPublicAddressDraft = if (rehydrate) settings.playitPublicAddress else prev.playitPublicAddressDraft,
                    playitUdpRangeDraft = if (rehydrate) settings.playitAssignedUdpRange else prev.playitUdpRangeDraft,
                    hydratedForServerId = selected.id,
                )
            }
        }
    }

    fun selectNetworkMode(mode: NetworkMode) {
        val state = uiState.value
        val server = state.selectedServer ?: return
        viewModelScope.launch {
            if (mode != NetworkMode.PLAYIT && playitTunnelManager.status.value.running) {
                playitTunnelManager.stop()
            }
            serverRepository.updateServerInstance(server.id) {
                it.copy(networkMode = mode)
            }
            val propsFile = File(serverRepository.serverDirectory(server.id), "server.properties")
            val fixedMapping = if (mode == NetworkMode.PORT_FORWARD && state.serverSettings.fixedUdpMappingEnabled) {
                buildMappingOrNull(
                    state.serverSettings.fixedUdpIpLiteral,
                    state.serverSettings.fixedUdpExternalRange,
                    state.serverSettings.fixedUdpInternalRange,
                )
            } else {
                null
            }
            val writeRes = withContext(Dispatchers.IO) {
                runCatching {
                    val doc = ServerPropertiesStore.readFile(propsFile)
                    val updated = NetherNetConfigValidator.applyNetworkMode(
                        document = doc,
                        mode = mode,
                        serverPort = server.ipv4Port,
                        fixedUdpMapping = fixedMapping,
                    ).getOrThrow()
                    ServerPropertiesStore.writeAtomic(propsFile, updated)
                }
            }
            writeRes.onSuccess {
                messages.trySend("Network mode set to ${modeLabel(mode)}")
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to update server.properties for network mode")
            }
        }
    }

    fun setFixedUdpMappingEnabled(enabled: Boolean) {
        val state = uiState.value
        val server = state.selectedServer ?: return
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(fixedUdpMappingEnabled = enabled)
            }
            if (!enabled) {
                val writeRes = withContext(Dispatchers.IO) {
                    runCatching {
                        val propsFile = File(serverRepository.serverDirectory(server.id), "server.properties")
                        val doc = ServerPropertiesStore.readFile(propsFile)
                        val updated = NetherNetConfigValidator.applyNetworkMode(
                            document = doc,
                            mode = server.networkMode,
                            serverPort = server.ipv4Port,
                            fixedUdpMapping = null,
                        ).getOrThrow()
                        ServerPropertiesStore.writeAtomic(propsFile, updated)
                    }
                }
                writeRes.onSuccess {
                    localState.update { it.copy(fixedUdpValidationError = null) }
                    messages.trySend("Cleared fixed server-udp-ports mapping")
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Failed to update server.properties")
                }
            }
        }
    }

    fun updateFixedUdpDraft(ipLiteral: String, extRange: String, intRange: String) {
        val formatted = formatMappingCandidate(ipLiteral, extRange, intRange)
        val validation = if (ipLiteral.isNotBlank() || extRange.isNotBlank() || intRange.isNotBlank()) {
            when (val res = NetherNetConfigValidator.validateServerUdpPorts(formatted)) {
                is UdpPortsValidationResult.Valid -> null
                is UdpPortsValidationResult.Invalid -> res.reason
            }
        } else {
            null
        }
        localState.update {
            it.copy(
                fixedUdpIpDraft = ipLiteral,
                fixedUdpExtDraft = extRange,
                fixedUdpIntDraft = intRange,
                fixedUdpValidationError = validation,
            )
        }
    }

    fun applyFixedUdpMapping() {
        val state = uiState.value
        val server = state.selectedServer ?: return
        val candidate = formatMappingCandidate(
            state.fixedUdpIpDraft,
            state.fixedUdpExtDraft,
            state.fixedUdpIntDraft,
        )
        when (val validation = NetherNetConfigValidator.validateServerUdpPorts(candidate)) {
            is UdpPortsValidationResult.Invalid -> {
                localState.update { it.copy(fixedUdpValidationError = validation.reason) }
            }
            is UdpPortsValidationResult.Valid -> {
                val mapping = validation.mapping
                viewModelScope.launch {
                    val writeRes = withContext(Dispatchers.IO) {
                        runCatching {
                            val propsFile = File(serverRepository.serverDirectory(server.id), "server.properties")
                            val doc = ServerPropertiesStore.readFile(propsFile)
                            val updated = NetherNetConfigValidator.applyNetworkMode(
                                document = doc,
                                mode = NetworkMode.PORT_FORWARD,
                                serverPort = server.ipv4Port,
                                fixedUdpMapping = mapping,
                            ).getOrThrow()
                            ServerPropertiesStore.writeAtomic(propsFile, updated)
                        }
                    }
                    writeRes.onSuccess {
                        serverRepository.updateServerSettings(server.id) {
                            it.copy(
                                fixedUdpMappingEnabled = true,
                                fixedUdpIpLiteral = mapping.normalizedIpLiteral,
                                fixedUdpExternalRange = mapping.externalRange.format(),
                                fixedUdpInternalRange = mapping.internalRange.format(),
                            )
                        }
                        localState.update { it.copy(fixedUdpValidationError = null) }
                        messages.trySend("Applied server-udp-ports=${mapping.format()}")
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        messages.trySend(err.message ?: "Failed to save server-udp-ports")
                    }
                }
            }
        }
    }

    fun updatePublicAddressDraft(value: String) {
        localState.update { it.copy(publicAddressDraft = value) }
    }

    fun savePublicAddressOverride(overrideValue: String = localState.value.publicAddressDraft) {
        val server = uiState.value.selectedServer ?: return
        val clean = overrideValue.trim()
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(publicAddressOverride = clean)
            }
            localState.update { it.copy(publicAddressDraft = clean) }
            messages.trySend(
                if (clean.isEmpty()) "Cleared public address override" else "Saved public address for Copy Pill",
            )
        }
    }

    fun probeLocalJoinEndpoint() {
        val state = uiState.value
        val port = state.selectedServer?.ipv4Port ?: 19132
        viewModelScope.launch {
            val health = networkDiagnosticsManager.probeLocalJoinEndpoint(
                port = port,
                acceptingClientsObserved = state.acceptingClientsObserved,
            )
            localState.update { it.copy(joinEndpointHealth = health) }
        }
    }

    fun checkPublicIpAndReachability() {
        val state = uiState.value
        val port = state.selectedServer?.ipv4Port ?: 19132
        if (state.isCheckingReachability) return
        viewModelScope.launch {
            localState.update { it.copy(isCheckingReachability = true) }
            val report = networkDiagnosticsManager.checkPublicIpAndReachability(
                serverPort = port,
                acceptingClientsObserved = state.acceptingClientsObserved,
            )
            localState.update {
                it.copy(
                    isCheckingReachability = false,
                    lanIpv4 = report.lanIp ?: it.lanIpv4,
                    activeNetwork = report.activeNetwork,
                    joinEndpointHealth = report.localJoinHealth,
                    publicReachabilityReport = report,
                )
            }
        }
    }

    fun downloadPlayitBinary() {
        if (localState.value.isDownloadingPlayit) return
        viewModelScope.launch {
            localState.update { it.copy(isDownloadingPlayit = true) }
            val result = runtimeProvisioner.ensureOptionalComponent(RuntimeArtifactId.PLAYIT_DAEMON_ARM64)
            val installed = withContext(Dispatchers.IO) { playitTunnelManager.playitBinary.isFile }
            localState.update {
                it.copy(
                    isDownloadingPlayit = false,
                    playitBinaryInstalled = installed,
                )
            }
            result.onSuccess {
                messages.trySend("playitd installed and SHA-256 verified")
            }.onFailure { err ->
                messages.trySend(err.message ?: "Failed to download playitd")
            }
        }
    }

    fun updatePlayitSecretDraft(secret: String) {
        localState.update { it.copy(playitSecretDraft = secret) }
    }

    fun savePlayitSecret() {
        val raw = localState.value.playitSecretDraft
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    playitTunnelManager.writeSecretFile(raw)
                }
            }
            result.onSuccess {
                localState.update {
                    it.copy(
                        playitSecretConfigured = true,
                        playitSecretDraft = "",
                    )
                }
                messages.trySend("Playit secret written to playit.toml (0600)")
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Invalid Playit secret")
            }
        }
    }

    fun clearPlayitSecret() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                playitTunnelManager.clearSecretFile()
            }
            localState.update { it.copy(playitSecretConfigured = false) }
            messages.trySend("Removed playit.toml secret")
        }
    }

    fun selectPlayitTunnelMode(mode: PlayitTunnelMode) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(playitTunnelMode = mode)
            }
        }
    }

    fun setAutoStartPlayitOnBoot(enabled: Boolean) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(autoStartPlayitOnBoot = enabled)
            }
            messages.trySend(
                if (enabled) {
                    "Playit.gg tunnel will auto-start when ${server.name} boots"
                } else {
                    "Disabled Playit.gg auto-start on server boot"
                },
            )
        }
    }

    fun updatePlayitPublicAddressDraft(address: String) {
        localState.update { it.copy(playitPublicAddressDraft = address) }
    }

    fun savePlayitPublicAddress() {
        val server = uiState.value.selectedServer ?: return
        val clean = localState.value.playitPublicAddressDraft.trim()
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(playitPublicAddress = clean)
            }
            localState.update { it.copy(playitPublicAddressDraft = clean) }
            messages.trySend("Saved Playit tunnel address")
        }
    }

    fun updatePlayitUdpRangeDraft(rangeText: String) {
        localState.update {
            it.copy(
                playitUdpRangeDraft = rangeText,
                playitDualValidationError = null,
            )
        }
    }

    fun applyDualTunnelUdpMapping() {
        val state = uiState.value
        val server = state.selectedServer ?: return
        val lanIp = state.lanIpv4
        if (lanIp.isNullOrBlank()) {
            localState.update {
                it.copy(playitDualValidationError = "Active local IPv4 required for dual-tunnel server-udp-ports")
            }
            return
        }
        val parsedRange = try {
            PortRange.parse(state.playitUdpRangeDraft)
        } catch (e: IllegalArgumentException) {
            localState.update {
                it.copy(playitDualValidationError = e.message ?: "Invalid UDP port range")
            }
            return
        }

        val config = PlayitTunnelConfig(
            secretKey = "placeholder-validated-separately",
            mode = PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE,
            localSignalingTcpPort = server.ipv4Port,
            localLanIp = lanIp,
            assignedUdpRange = parsedRange,
        )
        val mappingResult = playitTunnelManager.buildDualTunnelUdpMapping(config)
        mappingResult.onFailure { err ->
            localState.update {
                it.copy(playitDualValidationError = err.message ?: "Invalid dual-tunnel configuration")
            }
        }.onSuccess { mapping ->
            viewModelScope.launch {
                val writeRes = withContext(Dispatchers.IO) {
                    runCatching {
                        val propsFile = File(serverRepository.serverDirectory(server.id), "server.properties")
                        val doc = ServerPropertiesStore.readFile(propsFile)
                        val updated = NetherNetConfigValidator.applyNetworkMode(
                            document = doc,
                            mode = NetworkMode.PLAYIT,
                            serverPort = server.ipv4Port,
                            fixedUdpMapping = mapping,
                        ).getOrThrow()
                        ServerPropertiesStore.writeAtomic(propsFile, updated)
                    }
                }
                writeRes.onSuccess {
                    serverRepository.updateServerSettings(server.id) {
                        it.copy(playitAssignedUdpRange = parsedRange.format())
                    }
                    localState.update { it.copy(playitDualValidationError = null) }
                    messages.trySend("Applied 2-tunnel UDP range ${parsedRange.format()} on $lanIp")
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    messages.trySend(err.message ?: "Failed to save dual-tunnel UDP mapping")
                }
            }
        }
    }

    fun startPlayitTunnel() {
        val state = uiState.value
        val server = state.selectedServer ?: return
        if (server.networkMode != NetworkMode.PLAYIT) {
            messages.trySend("Switch Network Mode to Playit.gg first")
            return
        }
        viewModelScope.launch {
            val secret = withContext(Dispatchers.IO) {
                playitTunnelManager.readConfiguredSecretOrNull()
            }
            if (secret.isNullOrBlank()) {
                messages.trySend("Save your Playit secret key first")
                return@launch
            }
            val mode = state.serverSettings.playitTunnelMode
            val rangeSource = state.playitUdpRangeDraft.ifBlank {
                state.serverSettings.playitAssignedUdpRange
            }
            val assignedRange = if (mode == PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE) {
                runCatching { PortRange.parse(rangeSource) }.getOrNull()
            } else {
                null
            }
            val config = PlayitTunnelConfig(
                secretKey = secret,
                mode = mode,
                localSignalingTcpPort = server.ipv4Port,
                localLanIp = state.lanIpv4,
                assignedUdpRange = assignedRange,
            )
            playitTunnelManager.start(server.networkMode, config)
                .onSuccess { backend ->
                    messages.trySend("Playit running (${backend.name})")
                }
                .onFailure { err ->
                    messages.trySend(err.message ?: "Playit failed to start")
                }
        }
    }

    fun stopPlayitTunnel() {
        viewModelScope.launch {
            playitTunnelManager.stop()
            messages.trySend("Playit tunnel stopped")
        }
    }

    private fun buildMappingOrNull(
        ip: String,
        ext: String,
        internal: String,
    ): FixedUdpMapping? {
        if (ip.isBlank() || ext.isBlank() || internal.isBlank()) return null
        val res = NetherNetConfigValidator.validateServerUdpPorts(formatMappingCandidate(ip, ext, internal))
        return (res as? UdpPortsValidationResult.Valid)?.mapping
    }

    private fun formatMappingCandidate(ip: String, ext: String, internal: String): String {
        val cleanIp = ip.trim()
        val hostPart = if (NetherNetConfigValidator.isNumericIpv6(cleanIp) && !cleanIp.startsWith("[")) {
            "[${cleanIp.removePrefix("[").removeSuffix("]")}]"
        } else {
            cleanIp
        }
        return "$hostPart:${ext.trim()}:${internal.trim()}"
    }

    private fun modeLabel(mode: NetworkMode): String = when (mode) {
        NetworkMode.LAN_ONLY -> "LAN Only"
        NetworkMode.PORT_FORWARD -> "Port Forward"
        NetworkMode.PLAYIT -> "Playit.gg"
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val serverManager: ServerManager,
        private val runtimeProvisioner: RuntimeProvisioner,
        private val networkDiagnosticsManager: NetworkDiagnosticsManager,
        private val playitTunnelManager: PlayitTunnelManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return NetworkViewModel(
                serverRepository = serverRepository,
                serverManager = serverManager,
                runtimeProvisioner = runtimeProvisioner,
                networkDiagnosticsManager = networkDiagnosticsManager,
                playitTunnelManager = playitTunnelManager,
            ) as T
        }
    }
}
