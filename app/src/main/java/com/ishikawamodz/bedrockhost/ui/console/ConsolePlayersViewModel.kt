package com.ishikawamodz.bedrockhost.ui.console

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.bds.AllowlistEntry
import com.ishikawamodz.bedrockhost.bds.PermissionEntry
import com.ishikawamodz.bedrockhost.bds.PlayerConfigStore
import com.ishikawamodz.bedrockhost.bds.PlayerPermissionLevel
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.DiagnosticsSanitizer
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.data.ConsoleMacro
import com.ishikawamodz.bedrockhost.data.ConsoleMacroValidator
import com.ishikawamodz.bedrockhost.data.DEFAULT_CONSOLE_MACROS
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.service.ConsoleLine
import com.ishikawamodz.bedrockhost.service.ConsoleRingBuffer
import com.ishikawamodz.bedrockhost.service.ServerManager
import com.ishikawamodz.bedrockhost.service.StdinCommandSanitizer
import com.ishikawamodz.bedrockhost.storage.FileArchiveManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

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
    val consoleMacros: List<ConsoleMacro> = DEFAULT_CONSOLE_MACROS,
    val isLeanThrottleActive: Boolean = false,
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
    private val cacheDir: File? = null,
    private val fileArchiveManager: FileArchiveManager? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
) : ViewModel() {

    companion object {
        const val NORMAL_CONSOLE_THROTTLE_MS: Long = ConsoleRingBuffer.DEFAULT_THROTTLE_MS
        const val LEAN_HOST_CONSOLE_THROTTLE_MS: Long = 500L

        fun resolveConsoleThrottleMs(
            leanHostModeEnabled: Boolean,
            isSelectedServerActive: Boolean,
        ): Long = if (leanHostModeEnabled && isSelectedServerActive) {
            LEAN_HOST_CONSOLE_THROTTLE_MS
        } else {
            NORMAL_CONSOLE_THROTTLE_MS
        }

        fun buildSanitizedConsoleLogExport(
            lines: List<ConsoleLine>,
            serverName: String? = null,
        ): String {
            val raw = buildString {
                appendLine("# Bedrock Host Console Log (Sanitized)")
                if (!serverName.isNullOrBlank()) {
                    appendLine("# Server: ${serverName.trim()}")
                }
                appendLine("# Lines: ${lines.size}")
                appendLine()
                for (line in lines) {
                    appendLine(line.text)
                }
            }
            return DiagnosticsSanitizer.sanitize(raw)
        }

        fun suggestedLogFileName(epochMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(epochMs))
            return "console-$stamp.txt"
        }
    }

    /**
     * Cold visibility-gated throttle selector (`150L` ms normal, `500L` ms under Lean Host Mode
     * while the selected server is Preparing/Starting/Running).
     */
    val activeConsoleThrottleMsFlow: Flow<Long> = combine(
        serverRepository.snapshot,
        serverManager.runtimeState,
    ) { storeSnap, runtime ->
        val selected = storeSnap.selectedServer
        val selectedActive = selected != null &&
            runtime.activeServer?.id == selected.id &&
            (runtime.serverState is ServerState.Preparing ||
                runtime.serverState is ServerState.Starting ||
                runtime.serverState is ServerState.Running)
        resolveConsoleThrottleMs(
            leanHostModeEnabled = storeSnap.leanHostModeEnabled || storeSnap.focusPriorityModeEnabled,
            isSelectedServerActive = selectedActive,
        )
    }.distinctUntilChanged()

    /**
     * Cold throttled snapshot stream — NEVER collected eagerly by the ViewModel;
     * switches dynamically between 150ms and 500ms (Lean Host Mode) via cold `flatMapLatest`
     * without `stateIn`, preserving strict visibility-gating inside the visible Console tab.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val consoleSnapshotsFlow: Flow<List<ConsoleLine>> = activeConsoleThrottleMsFlow
        .flatMapLatest { throttleMs ->
            serverManager.consoleBuffer.observeSnapshots(throttleMs)
        }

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
        val sameServerActiveHosting = sameServer && (
            runtime.serverState is ServerState.Preparing ||
                runtime.serverState is ServerState.Starting ||
                runtime.serverState is ServerState.Running
            )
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
            consoleMacros = storeSnap.consoleMacros,
            isLeanThrottleActive = (storeSnap.leanHostModeEnabled || storeSnap.focusPriorityModeEnabled) &&
                sameServerActiveHosting,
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
            val loaded = withContext(ioDispatcher) {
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
        val sanitized = StdinCommandSanitizer.sanitize(command).getOrElse { err ->
            localState.update { it.copy(commandError = err.message ?: "Command rejected") }
            return
        }
        sendCommand(sanitized, clearInputOnSuccess = false)
    }

    fun upsertMacro(
        existingId: String?,
        label: String,
        command: String,
    ): Result<ConsoleMacro> {
        val validated = ConsoleMacroValidator.validate(
            label = label,
            command = command,
            id = existingId ?: UUID.randomUUID().toString(),
        ).getOrElse { return Result.failure(it) }

        viewModelScope.launch {
            val currentMacros = serverRepository.snapshot.first().consoleMacros
            val updatedList = if (existingId != null && currentMacros.any { it.id == existingId }) {
                currentMacros.map { if (it.id == existingId) validated else it }
            } else {
                currentMacros + validated
            }
            serverRepository.saveConsoleMacros(updatedList)
                .onSuccess {
                    messages.trySend("Saved macro '${validated.label}'")
                }
                .onFailure { err ->
                    messages.trySend(err.message ?: "Could not save macro")
                }
        }
        return Result.success(validated)
    }

    fun deleteMacro(id: String) {
        viewModelScope.launch {
            val currentMacros = serverRepository.snapshot.first().consoleMacros
            val remaining = currentMacros.filterNot { it.id == id }
            serverRepository.saveConsoleMacros(remaining)
                .onSuccess { messages.trySend("Removed macro") }
                .onFailure { err -> messages.trySend(err.message ?: "Could not remove macro") }
        }
    }

    fun resetMacrosToDefaults() {
        viewModelScope.launch {
            serverRepository.resetConsoleMacros()
            messages.trySend("Reset console macros to defaults")
        }
    }

    fun buildCurrentSanitizedLogExport(): String {
        val snapshot = serverManager.consoleBuffer.snapshot()
        return buildSanitizedConsoleLogExport(
            lines = snapshot,
            serverName = uiState.value.selectedServer?.name,
        )
    }

    suspend fun prepareSanitizedLogForShare(): Result<File> = withContext(ioDispatcher) {
        val rootCache = cacheDir
            ?: return@withContext Result.failure(IllegalStateException("Cache directory unavailable"))
        try {
            val sanitizedText = buildCurrentSanitizedLogExport()
            val shareRoot = File(rootCache, FileArchiveManager.SHARE_EXPORTS_DIR_NAME).apply { mkdirs() }
            pruneExpiredShareBuckets(shareRoot)
            val bucket = File(shareRoot, UUID.randomUUID().toString()).apply { mkdirs() }
            val target = File(bucket, suggestedLogFileName(nowEpochMs()))
            FileOutputStream(target).use { fos ->
                fos.write(sanitizedText.toByteArray(StandardCharsets.UTF_8))
                fos.fd.sync()
            }
            Result.success(target)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    fun saveSanitizedLogToSafUri(context: Context, targetUri: Uri) {
        val archiveMgr = fileArchiveManager
        val rootCache = cacheDir
        if (archiveMgr == null || rootCache == null) {
            messages.trySend("Storage exporter unavailable")
            return
        }
        viewModelScope.launch {
            var tempFile: File? = null
            try {
                val sanitizedText = buildCurrentSanitizedLogExport()
                val stageDir = File(rootCache, "log_exports").apply { mkdirs() }
                val staged = File(stageDir, "${UUID.randomUUID()}-console.txt")
                tempFile = staged
                withContext(ioDispatcher) {
                    FileOutputStream(staged).use { fos ->
                        fos.write(sanitizedText.toByteArray(StandardCharsets.UTF_8))
                        fos.fd.sync()
                    }
                }
                archiveMgr.writeSourceToSafUri(context, staged, targetUri).getOrThrow()
                messages.trySend("Saved sanitized console log to device")
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                messages.trySend(t.message ?: "Failed to save console log")
            } finally {
                tempFile?.delete()
            }
        }
    }

    private fun pruneExpiredShareBuckets(shareRoot: File) {
        val cutoff = nowEpochMs() - FileArchiveManager.SHARE_EXPIRY_MS
        shareRoot.listFiles()?.forEach { child ->
            if (child.lastModified() < cutoff) {
                child.deleteRecursively()
            }
        }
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
            val result = withContext(ioDispatcher) {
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
            val updated = withContext(ioDispatcher) {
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
            val updated = withContext(ioDispatcher) {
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
            val result = withContext(ioDispatcher) {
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
            val result = withContext(ioDispatcher) {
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
            val updated = withContext(ioDispatcher) {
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
        private val cacheDir: File? = null,
        private val fileArchiveManager: FileArchiveManager? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ConsolePlayersViewModel(
                serverRepository = serverRepository,
                serverManager = serverManager,
                cacheDir = cacheDir,
                fileArchiveManager = fileArchiveManager,
            ) as T
        }
    }
}
