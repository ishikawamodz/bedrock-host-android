package com.ishikawamodz.bedrockhost.ui.navigation

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.ishikawamodz.bedrockhost.AppContainer
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.service.ServerManager
import com.ishikawamodz.bedrockhost.ui.components.BedrockIcons
import com.ishikawamodz.bedrockhost.ui.components.copyToClipboard
import com.ishikawamodz.bedrockhost.ui.config.ConfigScreen
import com.ishikawamodz.bedrockhost.ui.config.ConfigViewModel
import com.ishikawamodz.bedrockhost.ui.console.ConsoleAndPlayersScreen
import com.ishikawamodz.bedrockhost.ui.console.ConsolePlayersViewModel
import com.ishikawamodz.bedrockhost.ui.dashboard.DashboardScreen
import com.ishikawamodz.bedrockhost.ui.dashboard.DashboardViewModel
import com.ishikawamodz.bedrockhost.ui.dashboard.RuntimeDiagnosticsSheet
import com.ishikawamodz.bedrockhost.ui.dashboard.RuntimeDiagnosticsUiState
import com.ishikawamodz.bedrockhost.ui.dashboard.RuntimeSetupScreen
import com.ishikawamodz.bedrockhost.ui.dashboard.RuntimeSetupUiState
import com.ishikawamodz.bedrockhost.ui.files.FilesScreen
import com.ishikawamodz.bedrockhost.ui.files.FilesViewModel
import com.ishikawamodz.bedrockhost.ui.network.NetworkScreen
import com.ishikawamodz.bedrockhost.ui.network.NetworkViewModel
import com.ishikawamodz.bedrockhost.ui.oled.OledDeskHostScreen
import com.ishikawamodz.bedrockhost.ui.settings.OsSurvivalScreen
import com.ishikawamodz.bedrockhost.ui.settings.OsSurvivalViewModel
import com.ishikawamodz.bedrockhost.ui.versions.VersionsScreen
import com.ishikawamodz.bedrockhost.ui.versions.VersionsViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class HostTab(val label: String) {
    DASHBOARD("Home"),
    CONSOLE("Console"),
    VERSIONS("Versions"),
    CONFIG("Config"),
    NETWORK("Network"),
}

enum class ConsoleSubTab(val label: String) {
    CONSOLE("Console"),
    PLAYERS("Players"),
}

enum class NetworkSubTab(val label: String) {
    NETWORKING("Networking"),
    OS_SURVIVAL("OS Survival"),
}

@Immutable
data class HostShellUiState(
    val currentTab: HostTab = HostTab.DASHBOARD,
    val consoleSubTab: ConsoleSubTab = ConsoleSubTab.CONSOLE,
    val networkSubTab: NetworkSubTab = NetworkSubTab.NETWORKING,
    val isOledMode: Boolean = false,
    val showDiagnosticsSheet: Boolean = false,
    val showRuntimeSetupFlow: Boolean = false,
    val showServerSwitcher: Boolean = false,
    val servers: List<ServerInstance> = emptyList(),
    val selectedServer: ServerInstance? = null,
    val runningServerId: String? = null,
    val sustainedPerformancePreferred: Boolean = false,
)

private data class NavFlags(
    val currentTab: HostTab = HostTab.DASHBOARD,
    val consoleSubTab: ConsoleSubTab = ConsoleSubTab.CONSOLE,
    val networkSubTab: NetworkSubTab = NetworkSubTab.NETWORKING,
    val isOledMode: Boolean = false,
    val showDiagnosticsSheet: Boolean = false,
    val showRuntimeSetupFlow: Boolean = false,
    val showServerSwitcher: Boolean = false,
)

class HostViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
) : ViewModel() {

    private val navFlags = MutableStateFlow(NavFlags())
    private val snackbarChannel = Channel<String>(Channel.BUFFERED)
    val snackbarMessages: Flow<String> = snackbarChannel.receiveAsFlow()

    val uiState: StateFlow<HostShellUiState> = combine(
        navFlags,
        serverRepository.snapshot,
        serverManager.runtimeState,
    ) { flags, snap, runtime ->
        val runningId = if (runtime.isRunningOrStarting) runtime.activeServer?.id else null
        HostShellUiState(
            currentTab = flags.currentTab,
            consoleSubTab = flags.consoleSubTab,
            networkSubTab = flags.networkSubTab,
            isOledMode = flags.isOledMode,
            showDiagnosticsSheet = flags.showDiagnosticsSheet,
            showRuntimeSetupFlow = flags.showRuntimeSetupFlow,
            showServerSwitcher = flags.showServerSwitcher,
            servers = snap.servers,
            selectedServer = snap.selectedServer,
            runningServerId = runningId,
            sustainedPerformancePreferred = snap.sustainedPerformancePreferred,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HostShellUiState(),
    )

    fun selectTab(tab: HostTab) {
        navFlags.value = navFlags.value.copy(
            currentTab = tab,
            showRuntimeSetupFlow = false,
        )
    }

    fun selectConsoleSubTab(subTab: ConsoleSubTab) {
        navFlags.value = navFlags.value.copy(consoleSubTab = subTab)
    }

    fun selectNetworkSubTab(subTab: NetworkSubTab) {
        navFlags.value = navFlags.value.copy(networkSubTab = subTab)
    }

    fun openOsSurvivalGuide() {
        navFlags.value = navFlags.value.copy(
            currentTab = HostTab.NETWORK,
            networkSubTab = NetworkSubTab.OS_SURVIVAL,
            showRuntimeSetupFlow = false,
        )
    }

    fun setOledMode(enabled: Boolean) {
        navFlags.value = navFlags.value.copy(isOledMode = enabled)
    }

    fun setDiagnosticsSheetVisible(visible: Boolean) {
        navFlags.value = navFlags.value.copy(showDiagnosticsSheet = visible)
    }

    fun setRuntimeSetupVisible(visible: Boolean) {
        navFlags.value = navFlags.value.copy(showRuntimeSetupFlow = visible)
    }

    fun setServerSwitcherVisible(visible: Boolean) {
        navFlags.value = navFlags.value.copy(showServerSwitcher = visible)
    }

    fun showSnackbar(message: String) {
        if (message.isNotBlank()) {
            snackbarChannel.trySend(message)
        }
    }

    fun selectServer(serverId: String) {
        viewModelScope.launch {
            serverRepository.selectServer(serverId)
                .onSuccess {
                    navFlags.value = navFlags.value.copy(showServerSwitcher = false)
                }
                .onFailure { showSnackbar(it.message ?: "Could not switch server") }
        }
    }

    fun createServer(name: String, ipv4Port: Int, ipv6Port: Int) {
        viewModelScope.launch {
            serverRepository.createServer(
                name = name,
                ipv4Port = ipv4Port,
                ipv6Port = ipv6Port,
            ).onSuccess { created ->
                navFlags.value = navFlags.value.copy(showServerSwitcher = false)
                showSnackbar("Created ${created.name}")
            }.onFailure {
                showSnackbar(it.message ?: "Failed to create server")
            }
        }
    }

    fun renameServer(serverId: String, newName: String) {
        viewModelScope.launch {
            serverRepository.renameServer(serverId, newName)
                .onSuccess { renamed -> showSnackbar("Renamed to ${renamed.name}") }
                .onFailure { showSnackbar(it.message ?: "Rename failed") }
        }
    }

    fun deleteServer(serverId: String) {
        viewModelScope.launch {
            val runningId = if (serverManager.runtimeState.value.isRunningOrStarting) {
                serverManager.runtimeState.value.activeServer?.id
            } else {
                null
            }
            serverRepository.deleteServer(serverId, activeRunningServerId = runningId)
                .onSuccess {
                    serverRepository.ensureDefaultServerIfEmpty()
                    showSnackbar("Server deleted")
                }
                .onFailure { showSnackbar(it.message ?: "Cannot delete server") }
        }
    }

    fun setSustainedPerformancePreferred(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setSustainedPerformancePreferred(enabled)
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val serverManager: ServerManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return HostViewModel(serverRepository, serverManager) as T
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostShellContent(
    state: HostShellUiState,
    snackbarHostState: SnackbarHostState,
    onSelectTab: (HostTab) -> Unit,
    onOpenServerSwitcher: () -> Unit,
    onOpenOledMode: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    oledContent: @Composable () -> Unit,
    tabContent: @Composable (PaddingValues) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (state.isOledMode) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = androidx.compose.ui.graphics.Color.Black,
        ) {
            oledContent()
        }
        return
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(hostState = snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = BedrockColors.SnackbarSurface,
                    contentColor = BedrockColors.TextPrimary,
                    actionColor = BedrockColors.CobaltAccent,
                )
            }
        },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BedrockColors.GraphiteSurface,
                    titleContentColor = BedrockColors.TextPrimary,
                ),
                title = {
                    TextButton(onClick = onOpenServerSwitcher) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = state.selectedServer?.name ?: "Bedrock Host",
                                style = MaterialTheme.typography.titleMedium,
                                color = BedrockColors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Icon(
                                imageVector = BedrockIcons.ChevronDown,
                                contentDescription = "Switch Server",
                                tint = BedrockColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onOpenOledMode) {
                        Icon(
                            imageVector = BedrockIcons.OledMoon,
                            contentDescription = "OLED Desk Host Mode",
                            tint = BedrockColors.TextSecondary,
                        )
                    }
                    IconButton(onClick = onOpenDiagnostics) {
                        Icon(
                            imageVector = BedrockIcons.Diagnostics,
                            contentDescription = "Runtime Diagnostics",
                            tint = BedrockColors.TextSecondary,
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                },
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = BedrockColors.GraphiteSurface,
                contentColor = BedrockColors.TextPrimary,
            ) {
                HostTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = state.currentTab == tab,
                        onClick = { onSelectTab(tab) },
                        icon = {
                            Icon(
                                imageVector = iconForTab(tab),
                                contentDescription = tab.label,
                            )
                        },
                        label = {
                            Text(
                                text = tab.label,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = BedrockColors.CobaltAccent,
                            selectedTextColor = BedrockColors.CobaltAccent,
                            indicatorColor = BedrockColors.CobaltMuted.copy(alpha = 0.55f),
                            unselectedIconColor = BedrockColors.TextSecondary,
                            unselectedTextColor = BedrockColors.TextSecondary,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        tabContent(innerPadding)
    }
}

private fun iconForTab(tab: HostTab): ImageVector = when (tab) {
    HostTab.DASHBOARD -> BedrockIcons.Dashboard
    HostTab.CONSOLE -> BedrockIcons.Terminal
    HostTab.VERSIONS -> BedrockIcons.Versions
    HostTab.CONFIG -> BedrockIcons.Tune
    HostTab.NETWORK -> BedrockIcons.Network
}

@Composable
fun HostRootScreen(
    appContainer: AppContainer,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current

    val hostViewModel: HostViewModel = viewModel(
        factory = HostViewModel.Factory(
            serverRepository = appContainer.serverRepository,
            serverManager = appContainer.serverManager,
        ),
    )
    val dashboardViewModel: DashboardViewModel = viewModel(
        factory = DashboardViewModel.Factory(
            serverRepository = appContainer.serverRepository,
            serverManager = appContainer.serverManager,
            runtimeProvisioner = appContainer.runtimeProvisioner,
            prootRuntimeEngine = appContainer.prootRuntimeEngine,
            networkDiagnosticsManager = appContainer.networkDiagnosticsManager,
            playitTunnelManager = appContainer.playitTunnelManager,
            telemetrySource = appContainer.visibilityGatedTelemetrySource,
        ),
    )
    val consolePlayersViewModel: ConsolePlayersViewModel = viewModel(
        factory = ConsolePlayersViewModel.Factory(
            serverRepository = appContainer.serverRepository,
            serverManager = appContainer.serverManager,
        ),
    )
    val versionsViewModel: VersionsViewModel = viewModel(
        factory = VersionsViewModel.Factory(
            serverRepository = appContainer.serverRepository,
            serverManager = appContainer.serverManager,
            bdsVersionManager = appContainer.bdsVersionManager,
            box64CacheDir = appContainer.prootRuntimeEngine.box64CacheDir,
        ),
    )
    val configViewModel: ConfigViewModel = viewModel(
        factory = ConfigViewModel.Factory(
            serverRepository = appContainer.serverRepository,
            serverManager = appContainer.serverManager,
            box64CacheDir = appContainer.prootRuntimeEngine.box64CacheDir,
            onEngineFlagsChanged = { link2Symlink, forceNoSeccomp ->
                appContainer.prootRuntimeEngine.enableLink2Symlink = link2Symlink
                appContainer.prootRuntimeEngine.forceNoSeccomp = forceNoSeccomp
            },
        ),
    )
    val filesViewModel: FilesViewModel = viewModel(
        factory = FilesViewModel.Factory(
            serverRepository = appContainer.serverRepository,
            serverManager = appContainer.serverManager,
            serversRootDir = appContainer.serversRootDir,
            contentPackImporter = appContainer.contentPackImporter,
            worldBackupManager = appContainer.worldBackupManager,
        ),
    )
    val networkViewModel: NetworkViewModel = viewModel(
        factory = NetworkViewModel.Factory(
            serverRepository = appContainer.serverRepository,
            serverManager = appContainer.serverManager,
            runtimeProvisioner = appContainer.runtimeProvisioner,
            networkDiagnosticsManager = appContainer.networkDiagnosticsManager,
            playitTunnelManager = appContainer.playitTunnelManager,
        ),
    )
    val osSurvivalViewModel: OsSurvivalViewModel = viewModel(
        factory = OsSurvivalViewModel.Factory(
            serverRepository = appContainer.serverRepository,
        ),
    )

    val hostState by hostViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val dashboardConsoleSnapshotsFlow = remember(appContainer.serverManager) {
        appContainer.serverManager.consoleBuffer.observeSnapshots()
    }

    BackHandler(enabled = hostState.showRuntimeSetupFlow) {
        hostViewModel.setRuntimeSetupVisible(false)
    }

    LaunchedEffect(Unit) {
        appContainer.serverRepository.ensureDefaultServerIfEmpty()
    }

    LaunchedEffect(snackbarHostState) {
        hostViewModel.snackbarMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    HostShellContent(
        state = hostState,
        snackbarHostState = snackbarHostState,
        onSelectTab = hostViewModel::selectTab,
        onOpenServerSwitcher = { hostViewModel.setServerSwitcherVisible(true) },
        onOpenOledMode = { hostViewModel.setOledMode(true) },
        onOpenDiagnostics = {
            dashboardViewModel.refreshDiagnostics()
            hostViewModel.setDiagnosticsSheetVisible(true)
        },
        oledContent = {
            val runtimeState by appContainer.serverManager.runtimeState.collectAsStateWithLifecycle()
            OledDeskHostScreen(
                serverName = runtimeState.activeServer?.name ?: hostState.selectedServer?.name ?: "Bedrock Host",
                serverState = runtimeState.serverState,
                sustainedPerformancePreferred = hostState.sustainedPerformancePreferred,
                onToggleSustainedPerformance = hostViewModel::setSustainedPerformancePreferred,
                onExit = { hostViewModel.setOledMode(false) },
            )
        },
        tabContent = { innerPadding ->
            if (hostState.showRuntimeSetupFlow) {
                val dashboardState by dashboardViewModel.uiState.collectAsStateWithLifecycle()
                RuntimeSetupScreen(
                    state = RuntimeSetupUiState(
                        installState = dashboardState.runtimeInstallState,
                        isRuntimeReady = dashboardState.isRuntimeReady,
                        diagnostics = dashboardState.diagnostics,
                        selfCheckResult = dashboardState.selfCheckResult,
                        isSelfChecking = dashboardState.isSelfChecking,
                        persistedSelfCheckSucceeded = dashboardState.persistedSelfCheckSucceeded,
                        persistedSelfCheckDegradedNoSeccomp = dashboardState.persistedSelfCheckDegradedNoSeccomp,
                        persistedSelfCheckOutput = dashboardState.persistedSelfCheckOutput,
                    ),
                    contentPadding = innerPadding,
                    onInstallAndVerify = dashboardViewModel::installRuntimeAndSelfCheck,
                    onRunSelfCheckOnly = dashboardViewModel::runSelfCheck,
                    onDone = {
                        dashboardViewModel.refreshEnvironment(context)
                        hostViewModel.setRuntimeSetupVisible(false)
                    },
                )
            } else {
                when (hostState.currentTab) {
                    HostTab.DASHBOARD -> DashboardScreen(
                        viewModel = dashboardViewModel,
                        consoleSnapshotsFlow = dashboardConsoleSnapshotsFlow,
                        contentPadding = innerPadding,
                        onShowRuntimeSetup = { hostViewModel.setRuntimeSetupVisible(true) },
                        onNavigateToConsole = { hostViewModel.selectTab(HostTab.CONSOLE) },
                        onNavigateToVersions = { hostViewModel.selectTab(HostTab.VERSIONS) },
                        onNavigateToConfig = { hostViewModel.selectTab(HostTab.CONFIG) },
                        onNavigateToNetwork = { hostViewModel.selectTab(HostTab.NETWORK) },
                        onNavigateToOsSurvival = hostViewModel::openOsSurvivalGuide,
                        onShowMessage = hostViewModel::showSnackbar,
                    )

                    HostTab.CONSOLE -> ConsoleAndPlayersScreen(
                        viewModel = consolePlayersViewModel,
                        subTab = hostState.consoleSubTab,
                        onSelectSubTab = hostViewModel::selectConsoleSubTab,
                        contentPadding = innerPadding,
                        onShowMessage = hostViewModel::showSnackbar,
                    )

                    HostTab.VERSIONS -> VersionsScreen(
                        viewModel = versionsViewModel,
                        contentPadding = innerPadding,
                        onShowMessage = hostViewModel::showSnackbar,
                    )

                    HostTab.CONFIG -> ConfigScreen(
                        viewModel = configViewModel,
                        contentPadding = innerPadding,
                        onShowMessage = hostViewModel::showSnackbar,
                        filesContent = {
                            FilesScreen(
                                viewModel = filesViewModel,
                                onShowMessage = hostViewModel::showSnackbar,
                            )
                        },
                    )

                    HostTab.NETWORK -> NetworkHubScreen(
                        subTab = hostState.networkSubTab,
                        onSelectSubTab = hostViewModel::selectNetworkSubTab,
                        contentPadding = innerPadding,
                        networkViewModel = networkViewModel,
                        osSurvivalViewModel = osSurvivalViewModel,
                        onShowMessage = hostViewModel::showSnackbar,
                    )
                }
            }
        },
        modifier = modifier,
    )

    if (hostState.showServerSwitcher) {
        ServerSwitcherSheet(
            servers = hostState.servers,
            selectedServerId = hostState.selectedServer?.id,
            runningServerId = hostState.runningServerId,
            onSelectServer = hostViewModel::selectServer,
            onCreateServer = hostViewModel::createServer,
            onRenameServer = hostViewModel::renameServer,
            onDeleteServer = hostViewModel::deleteServer,
            onDismiss = { hostViewModel.setServerSwitcherVisible(false) },
        )
    }

    if (hostState.showDiagnosticsSheet) {
        val dashboardState by dashboardViewModel.uiState.collectAsStateWithLifecycle()
        RuntimeDiagnosticsSheet(
            state = RuntimeDiagnosticsUiState(
                diagnostics = dashboardState.diagnostics,
                activePreset = hostState.selectedServer?.box64Preset ?: Box64Preset.BALANCED,
                dynaCacheEnabled = dashboardState.serverSettings.dynaCacheEnabled,
                isSelfChecking = dashboardState.isSelfChecking,
            ),
            onDismiss = { hostViewModel.setDiagnosticsSheetVisible(false) },
            onRunSelfCheck = dashboardViewModel::runSelfCheck,
            onCopyDiagnostics = { report ->
                if (copyToClipboard(context, "Bedrock Host Diagnostics", report)) {
                    hostViewModel.showSnackbar("Copied sanitized diagnostics")
                }
            },
        )
    }
}

@Composable
private fun NetworkHubScreen(
    subTab: NetworkSubTab,
    onSelectSubTab: (NetworkSubTab) -> Unit,
    contentPadding: PaddingValues,
    networkViewModel: NetworkViewModel,
    osSurvivalViewModel: OsSurvivalViewModel,
    onShowMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding)
            .consumeWindowInsets(contentPadding),
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            NetworkSubTab.entries.forEachIndexed { index, tab ->
                SegmentedButton(
                    selected = subTab == tab,
                    onClick = { onSelectSubTab(tab) },
                    shape = SegmentedButtonDefaults.itemShape(
                        index = index,
                        count = NetworkSubTab.entries.size,
                    ),
                ) {
                    Text(
                        text = tab.label,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        when (subTab) {
            NetworkSubTab.NETWORKING -> NetworkScreen(
                viewModel = networkViewModel,
                onShowMessage = onShowMessage,
            )

            NetworkSubTab.OS_SURVIVAL -> OsSurvivalScreen(
                viewModel = osSurvivalViewModel,
                onShowMessage = onShowMessage,
            )
        }
    }
}
