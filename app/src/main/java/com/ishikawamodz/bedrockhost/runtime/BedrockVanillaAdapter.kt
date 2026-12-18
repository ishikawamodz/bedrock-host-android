package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.DiagnosticsSanitizer
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

data class BedrockLaunchOptions(
    val dynaCacheEnabled: Boolean = true,
    val dynarecPause: Boolean = false,
    val presetOverride: Box64Preset? = null,
    val customTuning: com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning? = null,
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
            withContext(Dispatchers.IO) {
                com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore.applyConfigPatch(dir, patch)
            }
        },
    private val onConsoleLine: ((String, Boolean) -> Unit)? = null,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
    private val prepareTimeoutMs: Long = DEFAULT_PREPARE_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ServerEngineAdapter {

    companion object {
        const val DEFAULT_GRACEFUL_STOP_MS = 20_000L
        const val DEFAULT_PREPARE_TIMEOUT_MS = 20_000L
        private const val MAX_FAILURE_DETAIL_LENGTH = 200
        private val LIVE_LOCKED_WORLD_DB_REGEX = Regex("""^worlds/[^/]+/db(?:/.*)?$""")

        private val ERROR_LINE_PATTERNS = listOf(
            "[error]",
            " error]",
            "error:",
            "error while loading",
            "fatal:",
            "crashreporter",
            "sigabrt",
            "proot error:",
            "sigsegv",
            "segmentation fault",
            "bus error",
            "illegal instruction",
            "permission denied",
            "cannot open shared object",
            "exec format error",
            "no such file or directory",
        )

        internal fun isErrorOutputLine(line: String): Boolean {
            val lower = line.lowercase()
            return ERROR_LINE_PATTERNS.any { pattern -> lower.contains(pattern) }
        }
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
    private var activeSessionPumpJob: Job? = null

    @Volatile
    private var activeStopRequested: Boolean = false

    @Volatile
    private var activeStartedAtMs: Long = 0L

    @Volatile
    private var activeMaxPlayers: Int = 10

    private val playerSetLock = Any()
    private val activeOnlinePlayerNames = LinkedHashSet<String>()

    fun configureNextLaunch(options: BedrockLaunchOptions) {
        nextLaunchOptions = options
    }

    override suspend fun start(request: ServerStartRequest): Result<Unit> = lifecycleMutex.withLock {
        val existingState = _state.value
        if (activeHandle != null ||
            existingState is ServerState.Preparing ||
            existingState is ServerState.Starting ||
            existingState is ServerState.Running ||
            existingState is ServerState.Stopping
        ) {
            return@withLock Result.failure(IllegalStateException("Server is already running or starting"))
        }

        var currentPhase = "Checking runtime & BDS binary"
        return@withLock try {
            val handle = withTimeout(prepareTimeoutMs) {
                currentPhase = "Checking runtime & BDS binary"
                _state.value = ServerState.Preparing("Checking runtime & BDS binary...")
                emitHostLog("Checking runtime & BDS binary...")

                val serverDir = File(request.serverDirectoryPath).canonicalFile
                val bedrockBinary = File(serverDir, "bedrock_server")
                if (!bedrockBinary.isFile) {
                    throw IllegalStateException("Missing bedrock_server in ${serverDir.name}")
                }

                currentPhase = "Syncing DNS, hosts, passwd & /proc"
                _state.value = ServerState.Preparing("Syncing DNS, hosts, passwd & /proc...")
                emitHostLog("Syncing DNS, hosts, passwd & /proc...")

                val options = nextLaunchOptions
                val preset = options.presetOverride ?: request.instance.box64Preset
                val spec = RuntimeLaunchSpec(
                    command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
                    workingDirectory = "/server",
                    environment = preset.toEnvMap(
                        dynaCacheEnabled = options.dynaCacheEnabled,
                        dynarecPause = options.dynarecPause,
                        customTuning = options.customTuning,
                    ),
                    bindMounts = mapOf(serverDir.absolutePath to "/server"),
                )

                activeStopRequested = false
                activeStartedAtMs = nowEpochMs()
                synchronized(playerSetLock) {
                    activeOnlinePlayerNames.clear()
                }
                activeMaxPlayers = withContext(ioDispatcher) {
                    val propsFile = File(serverDir, "server.properties")
                    com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore.readFile(propsFile)["max-players"]
                        ?.trim()
                        ?.toIntOrNull()
                        ?.coerceAtLeast(1)
                        ?: 10
                }

                currentPhase = "Launching server runtime"
                _state.value = ServerState.Preparing("Launching server runtime...")
                emitHostLog("Launching server runtime...")

                val launched = runtimeEngine.launch(spec)
                when (runtimeEngine) {
                    is AdaptiveRuntimeEngine -> {
                        runtimeEngine.lastFallbackReason?.let { reason ->
                            emitHostLog(reason)
                        }
                        val backendLabel = if (runtimeEngine.isRootChrootActive) {
                            "Root chroot + Box64"
                        } else {
                            "PRoot + Box64"
                        }
                        emitHostLog("Runtime backend: $backendLabel")
                    }
                    is RootChrootRuntimeEngine -> emitHostLog("Runtime backend: Root chroot + Box64")
                    else -> emitHostLog("Runtime backend: PRoot + Box64")
                }
                launched
            }

            activeHandle = handle
            _state.value = ServerState.Starting
            val sessionScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            activeSessionScope = sessionScope
            activeSessionPumpJob = launchSessionPump(sessionScope, handle)

            Result.success(Unit)
        } catch (t: TimeoutCancellationException) {
            cleanupSessionOnStartAbort()
            val message = "Server startup timed out during: $currentPhase"
            emitHostLog(message, isError = true)
            _state.value = ServerState.Failed(reason = message)
            Result.failure(IllegalStateException(message, t))
        } catch (t: CancellationException) {
            cleanupSessionOnStartAbort()
            _state.value = ServerState.Stopped
            throw t
        } catch (t: Throwable) {
            cleanupSessionOnStartAbort()
            val message = t.message ?: "Failed to launch BDS"
            emitHostLog(message, isError = true)
            _state.value = ServerState.Failed(reason = message)
            Result.failure(t)
        }
    }

    private fun cleanupSessionOnStartAbort() {
        activeHandle = null
        activeSessionPumpJob?.cancel()
        activeSessionPumpJob = null
        activeSessionScope?.cancel()
        activeSessionScope = null
        synchronized(playerSetLock) {
            activeOnlinePlayerNames.clear()
        }
    }

    private fun emitHostLog(message: String, isError: Boolean = false) {
        val text = "[Host] $message"
        val ts = nowEpochMs()
        onConsoleLine?.invoke(text, isError)
        _logLines.tryEmit(ServerLogLine(timestampEpochMs = ts, text = text, isErrorStream = isError))
    }

    private fun launchSessionPump(scope: CoroutineScope, handle: RuntimeProcessHandle): Job {
        return scope.launch {
            var lastErrorLine: String? = null
            var lastNonEmptyLine: String? = null

            val collectJob = launch {
                handle.outputLines.collect { line ->
                    val ts = nowEpochMs()
                    val isErr = isErrorOutputLine(line)
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty()) {
                        lastNonEmptyLine = trimmed
                        if (isErr) {
                            lastErrorLine = trimmed
                        }
                    }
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
                    val rawDetail = lastErrorLine ?: lastNonEmptyLine
                    val sanitizedDetail = rawDetail
                        ?.let { DiagnosticsSanitizer.sanitize(it).trim() }
                        ?.takeIf { it.isNotEmpty() }
                        ?.take(MAX_FAILURE_DETAIL_LENGTH)
                    val reason = if (sanitizedDetail != null) {
                        "Bedrock server exited with code $exitCode — $sanitizedDetail"
                    } else {
                        "Bedrock server exited with code $exitCode"
                    }
                    _state.value = ServerState.Failed(
                        reason = reason,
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
                    activeSessionPumpJob = null
                }
                synchronized(playerSetLock) {
                    activeOnlinePlayerNames.clear()
                }
                scope.cancel()
            }
        }
    }

    private fun updateStateFromOutputLine(line: String, pid: Long) {
        if (line.contains("[Scripting]", ignoreCase = false)) {
            return
        }
        when {
            line.contains("Server started.", ignoreCase = true) ||
                line.contains("Accepting clients", ignoreCase = true) -> {
                if (_state.value !is ServerState.Stopping) {
                    val count = synchronized(playerSetLock) { activeOnlinePlayerNames.size }
                    _state.value = ServerState.Running(
                        pid = pid,
                        startedAtEpochMs = activeStartedAtMs,
                        onlinePlayers = count,
                        maxPlayers = activeMaxPlayers,
                    )
                }
            }

            line.contains("Player connected:", ignoreCase = true) -> {
                val playerName = extractPlayerName(line, "Player connected:") ?: return
                val count = synchronized(playerSetLock) {
                    activeOnlinePlayerNames.add(playerName)
                    activeOnlinePlayerNames.size
                }
                val current = _state.value
                if (current is ServerState.Running) {
                    _state.value = current.copy(onlinePlayers = count)
                }
            }

            line.contains("Player disconnected:", ignoreCase = true) -> {
                val playerName = extractPlayerName(line, "Player disconnected:") ?: return
                val count = synchronized(playerSetLock) {
                    activeOnlinePlayerNames.remove(playerName)
                    activeOnlinePlayerNames.size
                }
                val current = _state.value
                if (current is ServerState.Running) {
                    _state.value = current.copy(onlinePlayers = count)
                }
            }
        }
    }

    private fun extractPlayerName(line: String, marker: String): String? {
        val idx = line.indexOf(marker, ignoreCase = true)
        if (idx < 0) return null
        val after = line.substring(idx + marker.length).trimStart()
        val commaIdx = after.indexOf(", xuid:", ignoreCase = true)
        val rawName = if (commaIdx >= 0) after.substring(0, commaIdx) else after
        return rawName.trim().takeIf { it.isNotEmpty() }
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

            withTimeoutOrNull(1_500L) {
                activeSessionPumpJob?.join()
            }

            cleanupSessionOnStartAbort()
            _state.value = ServerState.Stopped
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            cleanupSessionOnStartAbort()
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
