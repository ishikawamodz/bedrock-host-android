package com.ishikawamodz.bedrockhost.service

import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.runtime.BedrockLaunchOptions
import com.ishikawamodz.bedrockhost.runtime.BedrockVanillaAdapter
import com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch
import com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter
import com.ishikawamodz.bedrockhost.runtime.ServerStartRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException

data class ServerRuntimeState(
    val activeServer: ServerInstance? = null,
    val activeServerDirectory: String? = null,
    val serverState: ServerState = ServerState.Stopped,
    val signalingReady: Boolean = false,
    val acceptingClients: Boolean = false,
    val onlinePlayers: Set<String> = emptySet(),
    val pendingRecovery: WatchdogDecision? = null,
    val dynaCacheDisabledForRecovery: Boolean = false,
    val presetOverride: Box64Preset? = null,
    val notificationsEnabled: Boolean = true,
) {
    val isRunningOrStarting: Boolean
        get() = serverState is ServerState.Preparing ||
            serverState is ServerState.Starting ||
            serverState is ServerState.Running ||
            serverState is ServerState.Stopping
}

sealed interface ServerEvent {
    data class Started(val serverId: String, val pid: Long) : ServerEvent
    data class Stopped(val serverId: String) : ServerEvent
    data class SignalingReady(val serverId: String) : ServerEvent
    data class WatchdogTriggered(val serverId: String, val decision: WatchdogDecision) : ServerEvent
    data class CommandRejected(val reason: String) : ServerEvent
}

/**
 * Coordinates the active [ServerEngineAdapter], [StdinCommandSanitizer], [ConsoleRingBuffer],
 * [CrashWatchdog], and Box64 cache cleanup on `SIGSEGV` recovery.
 */
class ServerManager(
    private val adapter: ServerEngineAdapter,
    val consoleBuffer: ConsoleRingBuffer = ConsoleRingBuffer(),
    val watchdog: CrashWatchdog = CrashWatchdog(),
    private val box64CacheDir: File? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lifecycleMutex = Mutex()
    private val supervisorScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val _runtimeState = MutableStateFlow(ServerRuntimeState())
    val runtimeState: StateFlow<ServerRuntimeState> = _runtimeState.asStateFlow()

    private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 32)
    val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

    @Volatile
    private var observerJobs: List<Job> = emptyList()

    @Volatile
    private var activeStartJob: Job? = null

    @Volatile
    private var stopRequestedForCurrentRun: Boolean = false

    @Volatile
    private var handledExitForRun: Boolean = false

    suspend fun startServer(
        instance: ServerInstance,
        serverDirectoryPath: String,
        options: BedrockLaunchOptions = BedrockLaunchOptions(),
    ): Result<Unit> = lifecycleMutex.withLock {
        if (_runtimeState.value.isRunningOrStarting) {
            return@withLock Result.failure(IllegalStateException("Another server is already active"))
        }

        val currentSnapshot = _runtimeState.value
        val sameServerAsPrior = currentSnapshot.activeServer?.id == instance.id
        val isRecoveryDynaCacheDisabled = sameServerAsPrior && currentSnapshot.dynaCacheDisabledForRecovery
        val effectivePresetOverride = if (sameServerAsPrior) {
            currentSnapshot.presetOverride ?: options.presetOverride
        } else {
            options.presetOverride
        }
        val effectiveOptions = BedrockLaunchOptions(
            dynaCacheEnabled = if (isRecoveryDynaCacheDisabled) {
                false
            } else {
                options.dynaCacheEnabled
            },
            dynarecPause = options.dynarecPause,
            presetOverride = effectivePresetOverride,
            customTuning = if (effectivePresetOverride == Box64Preset.SAFE) {
                null
            } else {
                options.customTuning
            },
        )

        if (adapter is BedrockVanillaAdapter) {
            adapter.configureNextLaunch(effectiveOptions)
        }

        consoleBuffer.reset()
        stopRequestedForCurrentRun = false
        handledExitForRun = false
        _runtimeState.value = ServerRuntimeState(
            activeServer = instance,
            activeServerDirectory = serverDirectoryPath,
            serverState = ServerState.Preparing("Initializing server engine"),
            dynaCacheDisabledForRecovery = isRecoveryDynaCacheDisabled,
            presetOverride = effectivePresetOverride,
            notificationsEnabled = currentSnapshot.notificationsEnabled,
        )

        return@withLock try {
            coroutineScope {
                val startJob = coroutineContext[Job]
                activeStartJob = startJob
                try {
                    startSessionObservers(instance.id)
                    val result = adapter.start(ServerStartRequest(instance, serverDirectoryPath))
                    if (result.isFailure) {
                        stopSessionObservers()
                        val reason = result.exceptionOrNull()?.message ?: "Server failed to start"
                        _runtimeState.update {
                            it.copy(serverState = ServerState.Failed(reason = reason))
                        }
                    }
                    result
                } finally {
                    if (activeStartJob === startJob) {
                        activeStartJob = null
                    }
                }
            }
        } catch (t: CancellationException) {
            stopSessionObservers()
            _runtimeState.update {
                it.copy(
                    serverState = ServerState.Stopped,
                    signalingReady = false,
                    acceptingClients = false,
                    onlinePlayers = emptySet(),
                )
            }
            throw t
        }
    }

    suspend fun stopServer(
        gracefulTimeoutMs: Long = BedrockVanillaAdapter.DEFAULT_GRACEFUL_STOP_MS,
    ): Result<Unit> {
        stopRequestedForCurrentRun = true
        activeStartJob?.cancel()
        return lifecycleMutex.withLock {
            val activeId = _runtimeState.value.activeServer?.id
            stopRequestedForCurrentRun = true
            val result = adapter.stop(gracefulTimeoutMs)
            stopSessionObservers()
            if (result.isSuccess) {
                watchdog.reset()
                _runtimeState.update {
                    it.copy(
                        serverState = ServerState.Stopped,
                        signalingReady = false,
                        acceptingClients = false,
                        onlinePlayers = emptySet(),
                        pendingRecovery = null,
                        dynaCacheDisabledForRecovery = false,
                        presetOverride = null,
                    )
                }
                if (activeId != null) {
                    _events.tryEmit(ServerEvent.Stopped(activeId))
                }
            }
            result
        }
    }

    suspend fun sendCommand(rawCommand: String): Result<Unit> {
        val clean = StdinCommandSanitizer.sanitize(rawCommand).getOrElse { error ->
            _events.tryEmit(ServerEvent.CommandRejected(error.message ?: "Invalid command"))
            return Result.failure(error)
        }
        return adapter.sendCommand(clean)
    }

    suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch): Result<Unit> {
        return adapter.updateConfig(serverDirectoryPath, patch)
    }

    fun isServerActive(serverId: String): Boolean {
        val snapshot = _runtimeState.value
        return snapshot.isRunningOrStarting && snapshot.activeServer?.id == serverId
    }

    fun isLiveLockedPath(serverId: String, relativePath: String): Boolean {
        val active = _runtimeState.value.activeServer ?: return false
        if (active.id != serverId) return false
        return adapter.isLiveLockedPath(relativePath)
    }

    fun wipeBox64Cache(): Boolean {
        val dir = box64CacheDir ?: return false
        if (!dir.exists()) return true
        var allCleared = true
        dir.listFiles()?.forEach { child ->
            if (Files.isSymbolicLink(child.toPath())) {
                if (!child.delete()) allCleared = false
            } else if (!child.deleteRecursively()) {
                allCleared = false
            }
        }
        return allCleared
    }

    fun clearPendingRecovery() {
        _runtimeState.update { it.copy(pendingRecovery = null) }
    }

    fun clearRecoveryOverrides() {
        _runtimeState.update {
            it.copy(
                pendingRecovery = null,
                dynaCacheDisabledForRecovery = false,
                presetOverride = null,
            )
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        _runtimeState.update { it.copy(notificationsEnabled = enabled) }
    }

    fun shutdown() {
        activeStartJob?.cancel()
        stopSessionObservers()
        supervisorScope.cancel()
    }

    private fun startSessionObservers(serverId: String) {
        stopSessionObservers()
        var signalingEmitted = false
        var sawActiveState = false
        var startedEmitted = false

        val stateJob = supervisorScope.launch(start = CoroutineStart.UNDISPATCHED) {
            adapter.state.collect { engineState ->
                when (engineState) {
                    is ServerState.Preparing,
                    ServerState.Starting,
                    ServerState.Stopping,
                    -> {
                        sawActiveState = true
                        _runtimeState.update { it.copy(serverState = engineState) }
                    }
                    is ServerState.Running -> {
                        sawActiveState = true
                        _runtimeState.update {
                            it.copy(
                                serverState = engineState,
                                pendingRecovery = null,
                                dynaCacheDisabledForRecovery = false,
                                presetOverride = null,
                            )
                        }
                        if (!startedEmitted) {
                            startedEmitted = true
                            _events.tryEmit(ServerEvent.Started(serverId, engineState.pid))
                        }
                    }
                    is ServerState.Failed -> {
                        if (!sawActiveState) {
                            return@collect
                        }
                        _runtimeState.update { it.copy(serverState = engineState) }
                        handleAbnormalExit(
                            serverId = serverId,
                            exitCode = engineState.exitCode ?: 1,
                            crashReporterDetected = engineState.reason.contains(
                                "CrashReporter",
                                ignoreCase = true,
                            ),
                        )
                    }
                    ServerState.Stopped -> {
                        if (!sawActiveState) {
                            return@collect
                        }
                        _runtimeState.update {
                            it.copy(
                                serverState = ServerState.Stopped,
                                signalingReady = false,
                                acceptingClients = false,
                                onlinePlayers = emptySet(),
                                pendingRecovery = null,
                                dynaCacheDisabledForRecovery = false,
                                presetOverride = null,
                            )
                        }
                        if (!handledExitForRun && !stopRequestedForCurrentRun) {
                            handledExitForRun = true
                            watchdog.onProcessExited(0, userRequestedStop = false)
                            _events.tryEmit(ServerEvent.Stopped(serverId))
                        }
                    }
                }
            }
        }

        val logsJob = supervisorScope.launch(start = CoroutineStart.UNDISPATCHED) {
            adapter.logLines.collect { logLine ->
                consoleBuffer.append(
                    text = logLine.text,
                    isErrorStream = logLine.isErrorStream,
                    timestampEpochMs = logLine.timestampEpochMs,
                )
            }
        }

        val signalsJob = supervisorScope.launch(start = CoroutineStart.UNDISPATCHED) {
            consoleBuffer.signals.collect { signals ->
                _runtimeState.update {
                    it.copy(
                        signalingReady = signals.signalingSignedIn,
                        acceptingClients = signals.acceptingClients,
                        onlinePlayers = signals.connectedPlayers,
                    )
                }
                if (signals.signalingSignedIn && !signalingEmitted) {
                    signalingEmitted = true
                    _events.tryEmit(ServerEvent.SignalingReady(serverId))
                }
            }
        }

        observerJobs = listOf(stateJob, logsJob, signalsJob)
    }

    private fun handleAbnormalExit(
        serverId: String,
        exitCode: Int,
        crashReporterDetected: Boolean = false,
    ) {
        if (handledExitForRun) return
        handledExitForRun = true
        val decision = try {
            watchdog.onProcessExited(
                exitCode = exitCode,
                userRequestedStop = stopRequestedForCurrentRun,
                crashReporterDetected = crashReporterDetected,
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            null
        } ?: return

        if (decision is WatchdogDecision.RecoverSigsegv) {
            if (decision.wipeBox64Cache) {
                wipeBox64Cache()
            }
            _runtimeState.update {
                it.copy(
                    pendingRecovery = decision,
                    dynaCacheDisabledForRecovery = decision.disableDynaCacheNextLaunch,
                    presetOverride = decision.retryPreset,
                )
            }
        } else {
            _runtimeState.update { it.copy(pendingRecovery = decision) }
        }
        _events.tryEmit(ServerEvent.WatchdogTriggered(serverId, decision))
    }

    private fun stopSessionObservers() {
        observerJobs.forEach { it.cancel() }
        observerJobs = emptyList()
    }
}

object ServerManagerRegistry {
    @Volatile
    private var instance: ServerManager? = null

    fun register(manager: ServerManager) {
        instance = manager
    }

    fun getOrNull(): ServerManager? = instance
}
