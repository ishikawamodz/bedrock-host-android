package com.ishikawamodz.bedrockhost.ui.console

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.bds.AllowlistEntry
import com.ishikawamodz.bedrockhost.bds.PermissionEntry
import com.ishikawamodz.bedrockhost.bds.PlayerConfigStore
import com.ishikawamodz.bedrockhost.bds.PlayerPermissionLevel
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.service.ConsoleLine
import com.ishikawamodz.bedrockhost.service.ServerManager
import com.ishikawamodz.bedrockhost.service.StdinCommandSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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

@Immutable
data class OnlinePlayerInfo(
    val name: String,
    val xuid: String?,
)

@Immutable
data class ConsolePlayersUiState(
    val selectedServer: ServerInstance? = null,
    val isSelectedServerRunning: Boolean = false,
    val canSendCommands: Boolean = false,
    val searchQuery: String = "",
    val scriptingFilterOnly: Boolean = false,
    val autoScrollEnabled: Boolean = true,
    val clearedAfterSequenceId: Long = 0L,
    val commandInput: String = "",
    val commandError: String? = null,
    val scriptingLineCount: Int = 0,
    val onlinePlayers: List<OnlinePlayerInfo> = emptyList(),
    val allowlistEntries: List<AllowlistEntry> = emptyList(),
    val permissionEntries: List<PermissionEntry> = emptyList(),
    val allowListEnabledInProps: Boolean = false,
)

private data class ConsoleLocalState(
    val searchQuery: String = "",
    val scriptingFilterOnly: Boolean = false,
    val autoScrollEnabled: Boolean = true,
    val clearedAfterSequenceId: Long = 0L,
    val commandInput: String = "",
    val commandError: String? = null,
)

private data class PlayersConfigState(
    val loadedForServerId: String? = null,
    val allowlistEntries: List<AllowlistEntry> = emptyList(),
    val permissionEntries: List<PermissionEntry> = emptyList(),
    val allowListEnabledInProps: Boolean = false,
)

class ConsolePlayersViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
) : ViewModel() {

    /**
     * Cold throttled snapshot stream — NEVER collected eagerly by the ViewModel;
     * collected ONLY inside the visible Console tab.
     */
    val consoleSnapshotsFlow: Flow<List<ConsoleLine>> = serverManager.consoleBuffer.observeSnapshots()

    private val localState = MutableStateFlow(ConsoleLocalState())
    private val playersConfig = MutableStateFlow(PlayersConfigState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()
    private var refreshPlayersJob: Job? = null

    val uiState: StateFlow<ConsolePlayersUiState> = combine(
        serverRepository.snapshot,
        serverManager.runtimeState,
        serverManager.consoleBuffer.signals,
        localState,
        playersConfig,
    ) { storeSnap, runtime, signals, local, players ->
        val selected = storeSnap.selectedServer
        val sameServer = selected != null && runtime.activeServer?.id == selected.id
        val sameServerRunning = sameServer && runtime.serverState is ServerState.Running
        val canSend = sameServer && (
            runtime.serverState is ServerState.Running ||
                runtime.serverState is ServerState.Starting
            )
        val samePlayersConfig = selected != null && players.loadedForServerId == selected.id
        val online = if (sameServerRunning) {
            signals.connectedPlayers
                .sortedBy { it.lowercase() }
                .map { name ->
                    OnlinePlayerInfo(
                        name = name,
                        xuid = signals.connectedPlayerXuids[name],
                    )
                }
        } else {
            emptyList()
        }
        ConsolePlayersUiState(
            selectedServer = selected,
            isSelectedServerRunning = sameServerRunning,
            canSendCommands = canSend,
            searchQuery = local.searchQuery,
            scriptingFilterOnly = local.scriptingFilterOnly,
            autoScrollEnabled = local.autoScrollEnabled,
            clearedAfterSequenceId = local.clearedAfterSequenceId,
            commandInput = local.commandInput,
            commandError = local.commandError,
            scriptingLineCount = signals.scriptingLineCount,
            onlinePlayers = online,
            allowlistEntries = if (samePlayersConfig) players.allowlistEntries else emptyList(),
            permissionEntries = if (samePlayersConfig) players.permissionEntries else emptyList(),
            allowListEnabledInProps = if (samePlayersConfig) players.allowListEnabledInProps else false,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ConsolePlayersUiState(),
    )

    fun refreshPlayersForSelectedServer() {
        refreshPlayersJob?.cancel()
        refreshPlayersJob = viewModelScope.launch {
            val server = serverRepository.snapshot.first().selectedServer ?: return@launch
            val loaded = withContext(Dispatchers.IO) {
                val dir = serverRepository.serverDirectory(server.id)
                val allowlist = PlayerConfigStore.readAllowlist(dir)
                val perms = PlayerConfigStore.readPermissions(dir)
                val props = ServerPropertiesStore.readFile(File(dir, "server.properties"))
                val allowListProp = props["allow-list"]?.trim()?.equals("true", ignoreCase = true) == true
                PlayersConfigState(
                    loadedForServerId = server.id,
                    allowlistEntries = allowlist,
                    permissionEntries = perms,
                    allowListEnabledInProps = allowListProp,
                )
            }
            playersConfig.value = loaded
        }
    }

    fun onSearchQueryChange(query: String) {
        localState.update { it.copy(searchQuery = query) }
    }

    fun onToggleScriptingFilter() {
        localState.update { it.copy(scriptingFilterOnly = !it.scriptingFilterOnly) }
    }

    fun onToggleAutoScroll() {
        localState.update { it.copy(autoScrollEnabled = !it.autoScrollEnabled) }
    }

    fun onClearConsoleView(latestSequenceId: Long) {
        localState.update { it.copy(clearedAfterSequenceId = latestSequenceId) }
    }

    fun onCommandInputChange(text: String) {
        localState.update { it.copy(commandInput = text, commandError = null) }
    }

    fun sendCurrentCommand() {
        val raw = localState.value.commandInput
        sendCommand(raw, clearInputOnSuccess = true)
    }

    fun sendQuickCommand(command: String) {
        sendCommand(command, clearInputOnSuccess = false)
    }

    private fun sendCommand(raw: String, clearInputOnSuccess: Boolean) {
        if (!uiState.value.canSendCommands) {
            localState.update {
                it.copy(commandError = "Start the selected server before sending commands")
            }
            return
        }
        viewModelScope.launch {
            serverManager.sendCommand(raw)
                .onSuccess {
                    localState.update { prev ->
                        if (clearInputOnSuccess) {
                            prev.copy(commandInput = "", commandError = null)
                        } else {
                            prev.copy(commandError = null)
                        }
                    }
                }
                .onFailure { err ->
                    localState.update { it.copy(commandError = err.message ?: "Command rejected") }
                }
        }
    }

    fun addAllowlistPlayer(name: String, xuid: String?, ignoresPlayerLimit: Boolean) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val dir = serverRepository.serverDirectory(server.id)
            val result = withContext(Dispatchers.IO) {
                PlayerConfigStore.addAllowlistPlayer(dir, name, xuid, ignoresPlayerLimit)
            }
            result.onSuccess { updated ->
                playersConfig.update { prev ->
                    if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                        prev.copy(loadedForServerId = server.id, allowlistEntries = updated)
                    } else {
                        prev
                    }
                }
                if (uiState.value.canSendCommands) {
                    serverManager.sendCommand("allowlist reload")
                }
                messages.trySend("Added $name to allowlist.json")
            }.onFailure { err ->
                messages.trySend(err.message ?: "Invalid allowlist entry")
            }
        }
    }

    fun removeAllowlistPlayer(name: String) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val dir = serverRepository.serverDirectory(server.id)
            val updated = withContext(Dispatchers.IO) {
                PlayerConfigStore.removeAllowlistPlayer(dir, name)
            }
            playersConfig.update { prev ->
                if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                    prev.copy(loadedForServerId = server.id, allowlistEntries = updated)
                } else {
                    prev
                }
            }
            if (uiState.value.canSendCommands) {
                serverManager.sendCommand("allowlist reload")
            }
        }
    }

    fun toggleIgnoresPlayerLimit(name: String, ignoresLimit: Boolean) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val dir = serverRepository.serverDirectory(server.id)
            val updated = withContext(Dispatchers.IO) {
                PlayerConfigStore.toggleIgnoresPlayerLimit(dir, name, ignoresLimit)
            }
            playersConfig.update { prev ->
                if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                    prev.copy(loadedForServerId = server.id, allowlistEntries = updated)
                } else {
                    prev
                }
            }
            if (uiState.value.canSendCommands) {
                serverManager.sendCommand("allowlist reload")
            }
        }
    }

    fun setAllowListEnabledInProps(enabled: Boolean) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val dir = serverRepository.serverDirectory(server.id)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val propsFile = File(dir, "server.properties")
                    val doc = ServerPropertiesStore.readFile(propsFile)
                        .withProperty("allow-list", enabled.toString())
                    ServerPropertiesStore.writeAtomic(propsFile, doc)
                }
            }
            result.onSuccess {
                playersConfig.update { prev ->
                    if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                        prev.copy(loadedForServerId = server.id, allowListEnabledInProps = enabled)
                    } else {
                        prev
                    }
                }
                messages.trySend("allow-list=${enabled} saved (restart BDS to apply)")
            }.onFailure { err ->
                messages.trySend(err.message ?: "Failed updating server.properties")
            }
        }
    }

    fun upsertPermission(xuid: String, level: PlayerPermissionLevel) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val dir = serverRepository.serverDirectory(server.id)
            val result = withContext(Dispatchers.IO) {
                PlayerConfigStore.upsertPermission(dir, xuid, level)
            }
            result.onSuccess { updated ->
                playersConfig.update { prev ->
                    if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                        prev.copy(loadedForServerId = server.id, permissionEntries = updated)
                    } else {
                        prev
                    }
                }
                if (uiState.value.canSendCommands) {
                    serverManager.sendCommand("permission reload")
                }
                messages.trySend("Set XUID $xuid to ${level.displayName}")
            }.onFailure { err ->
                messages.trySend(err.message ?: "Invalid XUID")
            }
        }
    }

    fun removePermission(xuid: String) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val dir = serverRepository.serverDirectory(server.id)
            val updated = withContext(Dispatchers.IO) {
                PlayerConfigStore.removePermission(dir, xuid)
            }
            playersConfig.update { prev ->
                if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                    prev.copy(loadedForServerId = server.id, permissionEntries = updated)
                } else {
                    prev
                }
            }
            if (uiState.value.canSendCommands) {
                serverManager.sendCommand("permission reload")
            }
        }
    }

    fun kickOnlinePlayer(playerName: String) {
        if (!uiState.value.canSendCommands) return
        val cmd = StdinCommandSanitizer.buildTemplatedCommand("kick", playerName).getOrElse { err ->
            messages.trySend(err.message ?: "Invalid player name")
            return
        }
        viewModelScope.launch {
            serverManager.sendCommand(cmd)
                .onSuccess { messages.trySend("Sent: $cmd") }
                .onFailure { messages.trySend(it.message ?: "Failed to send kick") }
        }
    }

    fun reloadAllowlistAndPermissionsLive() {
        if (!uiState.value.canSendCommands) return
        viewModelScope.launch {
            serverManager.sendCommand("allowlist reload")
            serverManager.sendCommand("permission reload")
            messages.trySend("Reloaded allowlist & permissions")
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val serverManager: ServerManager,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ConsolePlayersViewModel(serverRepository, serverManager) as T
        }
    }
}
