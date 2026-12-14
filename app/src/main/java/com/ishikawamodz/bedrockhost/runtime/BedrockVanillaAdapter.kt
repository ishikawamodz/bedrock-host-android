package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

data class BedrockLaunchOptions(
    val dynaCacheEnabled: Boolean = true,
    val dynarecPause: Boolean = false,
    val presetOverride: Box64Preset? = null,
)

/**
 * [ServerEngineAdapter] for official **Minecraft: Bedrock Dedicated Server (BDS)**
 * delegated cleanly through any [RuntimeEngine] (PRoot+Box64 today, future native/zero-PRoot later).
 */
class BedrockVanillaAdapter(
    private val runtimeEngine: RuntimeEngine,
    private val commandSanitizer: (String) -> Result<String> =
        com.ishikawamodz.bedrockhost.service.StdinCommandSanitizer::sanitize,
    private val configUpdater: suspend (String, ServerConfigPatch) -> Result<Unit> =
        { dir, patch ->
            kotlinx.coroutines.withContext(Dispatchers.IO) {
                com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore.applyConfigPatch(dir, patch)
            }
        },
    private val onConsoleLine: ((String, Boolean) -> Unit)? = null,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ServerEngineAdapter {

    companion object {
        const val DEFAULT_GRACEFUL_STOP_MS = 20_000L
        private val LIVE_LOCKED_WORLD_DB_REGEX = Regex("""^worlds/[^/]+/db(?:/.*)?$""")
    }

    override val serverType: ServerType = ServerType.BEDROCK_VANILLA

    private val lifecycleMutex = Mutex()
    private val _state = MutableStateFlow<ServerState>(ServerState.Stopped)
    override val state: StateFlow<ServerState> = _state.asStateFlow()

    private val _logLines = MutableSharedFlow<ServerLogLine>(extraBufferCapacity = 256)
    override val logLines: SharedFlow<ServerLogLine> = _logLines.asSharedFlow()

    @Volatile
    private var nextLaunchOptions = BedrockLaunchOptions()

    @Volatile
    private var activeHandle: RuntimeProcessHandle? = null

    @Volatile
    private var activeSessionScope: CoroutineScope? = null

    @Volatile
    private var activeStopRequested: Boolean = false

    @Volatile
    private var activeStartedAtMs: Long = 0L

    @Volatile
    private var activeMaxPlayers: Int = 10

    @Volatile
    private var activeOnlinePlayers: Int = 0

    fun configureNextLaunch(options: BedrockLaunchOptions) {
        nextLaunchOptions = options
    }

    override suspend fun start(request: ServerStartRequest): Result<Unit> = lifecycleMutex.withLock {
        if (activeHandle != null || _state.value is ServerState.Running || _state.value is ServerState.Starting) {
            return@withLock Result.failure(IllegalStateException("Server is already running"))
        }

        return@withLock try {
            val serverDir = File(request.serverDirectoryPath).canonicalFile
            val bedrockBinary = File(serverDir, "bedrock_server")
            if (!bedrockBinary.isFile) {
                throw IllegalStateException("Missing bedrock_server in ${serverDir.name}")
            }

            _state.value = ServerState.Preparing("Preparing runtime environment")
            val options = nextLaunchOptions
            val preset = options.presetOverride ?: request.instance.box64Preset
            val spec = RuntimeLaunchSpec(
                command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
                workingDirectory = "/server",
                environment = preset.toEnvMap(
                    dynaCacheEnabled = options.dynaCacheEnabled,
                    dynarecPause = options.dynarecPause,
                ),
                bindMounts = mapOf(serverDir.absolutePath to "/server"),
            )

            activeStopRequested = false
            activeStartedAtMs = nowEpochMs()
            activeOnlinePlayers = 0
            activeMaxPlayers = kotlinx.coroutines.withContext(ioDispatcher) {
                val propsFile = File(serverDir, "server.properties")
                com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore.readFile(propsFile)["max-players"]
                    ?.trim()
                    ?.toIntOrNull()
                    ?.coerceAtLeast(1)
                    ?: 10
            }
            _state.value = ServerState.Starting

            val handle = runtimeEngine.launch(spec)
            activeHandle = handle
            val sessionScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            activeSessionScope = sessionScope
            launchSessionPump(sessionScope, handle)

            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            activeHandle = null
            activeSessionScope?.cancel()
            activeSessionScope = null
            _state.value = ServerState.Failed(reason = t.message ?: "Failed to launch BDS")
            Result.failure(t)
        }
    }

    private fun launchSessionPump(scope: CoroutineScope, handle: RuntimeProcessHandle): Job {
        return scope.launch {
            val collectJob = launch {
                handle.outputLines.collect { line ->
                    val ts = nowEpochMs()
                    val isErr = line.contains("ERROR", ignoreCase = true)
                    onConsoleLine?.invoke(line, isErr)
                    _logLines.tryEmit(ServerLogLine(timestampEpochMs = ts, text = line, isErrorStream = isErr))
                    updateStateFromOutputLine(line, handle.pid)
                }
            }

            try {
                val exitCode = handle.exitCode.await()
                collectJob.join()
                if (activeStopRequested || exitCode == 0) {
                    _state.value = ServerState.Stopped
                } else {
                    _state.value = ServerState.Failed(
                        reason = "Bedrock server exited with code $exitCode",
                        exitCode = exitCode,
                    )
                }
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                _state.value = ServerState.Failed(
                    reason = t.message ?: "Bedrock process terminated unexpectedly",
                )
            } finally {
                if (activeHandle === handle) {
                    activeHandle = null
                }
                if (activeSessionScope === scope) {
                    activeSessionScope = null
                }
                scope.cancel()
            }
        }
    }

    private fun updateStateFromOutputLine(line: String, pid: Long) {
        when {
            line.contains("Server started.", ignoreCase = true) ||
                line.contains("Accepting clients", ignoreCase = true) -> {
                if (_state.value !is ServerState.Stopping) {
                    _state.value = ServerState.Running(
                        pid = pid,
                        startedAtEpochMs = activeStartedAtMs,
                        onlinePlayers = activeOnlinePlayers,
                        maxPlayers = activeMaxPlayers,
                    )
                }
            }

            line.contains("Player connected:", ignoreCase = true) -> {
                activeOnlinePlayers += 1
                val current = _state.value
                if (current is ServerState.Running) {
                    _state.value = current.copy(onlinePlayers = activeOnlinePlayers)
                }
            }

            line.contains("Player disconnected:", ignoreCase = true) -> {
                activeOnlinePlayers = (activeOnlinePlayers - 1).coerceAtLeast(0)
                val current = _state.value
                if (current is ServerState.Running) {
                    _state.value = current.copy(onlinePlayers = activeOnlinePlayers)
                }
            }
        }
    }

    override suspend fun stop(gracefulTimeoutMs: Long): Result<Unit> = lifecycleMutex.withLock {
        val handle = activeHandle ?: run {
            _state.value = ServerState.Stopped
            return@withLock Result.success(Unit)
        }
        return@withLock try {
            activeStopRequested = true
            _state.value = ServerState.Stopping

            val sanitizedStop = commandSanitizer("stop").getOrThrow()
            runCatching { handle.writeStdinLine(sanitizedStop) }.onFailure { err ->
                if (err is CancellationException) throw err
            }

            val gracefulExit = withTimeoutOrNull(gracefulTimeoutMs.coerceAtLeast(1L)) {
                handle.exitCode.await()
            }
            if (gracefulExit == null) {
                handle.destroy()
                val termExit = withTimeoutOrNull(3_000L) {
                    handle.exitCode.await()
                }
                if (termExit == null) {
                    handle.destroyForcibly()
                    withTimeoutOrNull(2_000L) {
                        handle.exitCode.await()
                    }
                }
            }

            activeHandle = null
            activeSessionScope?.cancel()
            activeSessionScope = null
            _state.value = ServerState.Stopped
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            activeHandle = null
            activeSessionScope?.cancel()
            activeSessionScope = null
            _state.value = ServerState.Failed(reason = t.message ?: "Error stopping server")
            Result.failure(t)
        }
    }

    override suspend fun sendCommand(rawCommand: String): Result<Unit> {
        val sanitized = commandSanitizer(rawCommand).getOrElse { return Result.failure(it) }
        val handle = activeHandle
            ?: return Result.failure(IllegalStateException("Cannot send command while server is stopped"))
        return try {
            handle.writeStdinLine(sanitized)
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        }
    }

    override suspend fun updateConfig(
        serverDirectoryPath: String,
        patch: ServerConfigPatch,
    ): Result<Unit> {
        return configUpdater(serverDirectoryPath, patch)
    }

    override fun isLiveLockedPath(relativePath: String): Boolean {
        val state = _state.value
        val active = state is ServerState.Preparing ||
            state is ServerState.Starting ||
            state is ServerState.Running ||
            state is ServerState.Stopping
        if (!active) return false
        val normalized = relativePath.replace('\\', '/').trimStart('/').trimEnd('/')
        return LIVE_LOCKED_WORLD_DB_REGEX.matches(normalized)
    }
}
