package com.ishikawamodz.bedrockhost.network

import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.ManagedChildProcess
import com.ishikawamodz.bedrockhost.runtime.PosixOps
import com.ishikawamodz.bedrockhost.runtime.ProcessExecutor
import com.ishikawamodz.bedrockhost.runtime.RuntimeEngine
import com.ishikawamodz.bedrockhost.runtime.RuntimeLaunchSpec
import com.ishikawamodz.bedrockhost.runtime.RuntimeProcessHandle
import com.ishikawamodz.bedrockhost.runtime.SystemProcessExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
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
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

@kotlinx.serialization.Serializable
enum class PlayitTunnelMode {
    NETHERNET_WITH_SIGNALING,
    DUAL_TUNNEL_TCP_AND_UDP_RANGE,
}

enum class PlayitLaunchBackend {
    NATIVE,
    PROOT_FALLBACK,
}

data class PlayitTunnelConfig(
    val secretKey: String,
    val mode: PlayitTunnelMode = PlayitTunnelMode.NETHERNET_WITH_SIGNALING,
    val localSignalingTcpPort: Int = 19132,
    val localLanIp: String? = null,
    val assignedUdpRange: PortRange? = null,
) {
    init {
        require(localSignalingTcpPort in 1..65535) {
            "localSignalingTcpPort out of range: $localSignalingTcpPort"
        }
    }
}

data class PlayitStatus(
    val running: Boolean = false,
    val backend: PlayitLaunchBackend? = null,
    val mode: PlayitTunnelMode? = null,
    val lastError: String? = null,
)

/**
 * Optional Playit.gg tunnel manager (`playitd-linux-aarch64` `v2.1.0`).
 *
 * - Runs ONLY when [NetworkMode.PLAYIT] is selected.
 * - Writes `playit.toml` (`0600`), pre-creates `certs/` (`0700`), removes stale `playit.sock`.
 * - Launches statically linked `playitd` natively outside PRoot using `--secret-path`,
 *   `--socket-path`, and `--cert-dir` (verified against `playitd v2.1.0 --help`).
 * - Falls back to launching inside PRoot via [RuntimeEngine] ONLY if native DNS resolution fails.
 */
class PlayitTunnelManager(
    private val filesDir: File,
    private val cacheDir: File,
    private val runtimeEngine: RuntimeEngine? = null,
    private val processExecutor: ProcessExecutor = SystemProcessExecutor,
    private val posixOps: PosixOps = AndroidPosixOps,
    private val ensurePlayitBinary: (suspend () -> Result<Unit>)? = null,
    private val startupProbeWindowMs: Long = 750L,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        const val MODE_SECRET_0600 = 384 // 0600
        const val MODE_CERTS_0700 = 448 // 0700
        const val SOCKET_FILE_NAME = "playit.sock"
        const val MAX_PROBE_OUTPUT_CHARS = 8_192
        const val MAX_RECENT_LOGS = 100

        private val SECRET_LINE_REGEX = Regex("""(?m)^\s*secret\s*=\s*"([^"\r\n\\]+)"\s*$""")

        private val DNS_ERROR_PATTERNS = listOf(
            "failed to lookup address information",
            "no address associated with hostname",
            "temporary failure in name resolution",
            "could not resolve",
            "dns error",
            "/etc/resolv.conf",
        )
    }

    private val mutex = Mutex()
    private val exceptionHandler = CoroutineExceptionHandler { _, _ ->
        // Swallow background pipe-close errors during abrupt process stop/exit.
    }
    private val supervisorScope = CoroutineScope(SupervisorJob() + ioDispatcher + exceptionHandler)

    private val _status = MutableStateFlow(PlayitStatus())
    val status: StateFlow<PlayitStatus> = _status.asStateFlow()

    private val _logs = MutableSharedFlow<String>(extraBufferCapacity = 128)
    val logs: SharedFlow<String> = _logs.asSharedFlow()

    private val recentLogsLock = Any()
    private val recentLogRing = ArrayDeque<Pair<Long, String>>(MAX_RECENT_LOGS)
    private val logSeqGenerator = AtomicLong(1L)
    private val _recentLogs = MutableStateFlow<List<Pair<Long, String>>>(emptyList())
    val recentLogs: StateFlow<List<Pair<Long, String>>> = _recentLogs.asStateFlow()

    @Volatile
    private var activeNativeProcess: ManagedChildProcess? = null

    @Volatile
    private var activeProotHandle: RuntimeProcessHandle? = null

    @Volatile
    private var activeOutputJob: Job? = null

    @Volatile
    private var activeWatcherJob: Job? = null

    @Volatile
    private var stopRequested: Boolean = false

    val playitDir: File get() = File(filesDir, "runtime/playit")
    val playitBinary: File get() = File(playitDir, "playitd")
    val secretFile: File get() = File(playitDir, "playit.toml")
    val certDir: File get() = File(playitDir, "certs")
    val socketFile: File get() = File(cacheDir, SOCKET_FILE_NAME)

    fun validateSecretKey(secretKey: String): String {
        val trimmed = secretKey.trim()
        require(trimmed.isNotEmpty()) { "Playit secret key must not be blank" }
        for (c in trimmed) {
            require(c != '\n' && c != '\r' && c != '"' && c != '\\' && !c.isISOControl()) {
                "Playit secret key contains forbidden characters"
            }
        }
        return trimmed
    }

    fun writeSecretFile(secretKey: String): File {
        val clean = validateSecretKey(secretKey)
        playitDir.mkdirs()
        val tempFile = File(playitDir, "${secretFile.name}.tmp.${UUID.randomUUID()}")
        try {
            val tomlContent = "secret = \"$clean\"\n"
            FileOutputStream(tempFile).use { fos ->
                fos.write(tomlContent.toByteArray(StandardCharsets.UTF_8))
                fos.fd.sync()
            }
            posixOps.chmod(tempFile.absolutePath, MODE_SECRET_0600)
            try {
                Files.move(
                    tempFile.toPath(),
                    secretFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(
                    tempFile.toPath(),
                    secretFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            posixOps.chmod(secretFile.absolutePath, MODE_SECRET_0600)
            return secretFile
        } finally {
            tempFile.delete()
        }
    }

    fun hasConfiguredSecret(): Boolean = readConfiguredSecretOrNull() != null

    fun readConfiguredSecretOrNull(): String? {
        if (!secretFile.isFile) return null
        val text = runCatching { secretFile.readText(StandardCharsets.UTF_8) }.getOrNull() ?: return null
        val match = SECRET_LINE_REGEX.find(text) ?: return null
        val candidate = match.groupValues.getOrNull(1) ?: return null
        return runCatching { validateSecretKey(candidate) }.getOrNull()
    }

    fun clearSecretFile(): Boolean {
        return !secretFile.exists() || secretFile.delete()
    }

    fun preparePlayitFiles(secretKey: String) {
        playitDir.mkdirs()
        cacheDir.mkdirs()
        certDir.mkdirs()
        posixOps.chmod(certDir.absolutePath, MODE_CERTS_0700)
        if (socketFile.exists()) {
            socketFile.delete()
        }
        writeSecretFile(secretKey)
    }

    fun buildNativeCommand(): List<String> {
        return listOf(
            playitBinary.absolutePath,
            "--secret-path",
            secretFile.absolutePath,
            "--socket-path",
            socketFile.absolutePath,
            "--cert-dir",
            certDir.absolutePath,
        )
    }

    fun buildProotFallbackSpec(): RuntimeLaunchSpec {
        return RuntimeLaunchSpec(
            command = listOf(
                "/playit/playitd",
                "--secret-path",
                "/playit/playit.toml",
                "--socket-path",
                "/playit_cache/$SOCKET_FILE_NAME",
                "--cert-dir",
                "/playit/certs",
            ),
            workingDirectory = "/playit",
            bindMounts = linkedMapOf(
                playitDir.canonicalPath to "/playit",
                cacheDir.canonicalPath to "/playit_cache",
            ),
        )
    }

    fun buildDualTunnelUdpMapping(config: PlayitTunnelConfig): Result<FixedUdpMapping?> {
        return when (config.mode) {
            PlayitTunnelMode.NETHERNET_WITH_SIGNALING -> Result.success(null)
            PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE -> {
                val lanIp = config.localLanIp?.trim()
                val range = config.assignedUdpRange
                if (lanIp.isNullOrEmpty() || range == null) {
                    Result.failure(
                        IllegalArgumentException(
                            "Dual-tunnel mode requires both localLanIp and assignedUdpRange",
                        ),
                    )
                } else {
                    try {
                        Result.success(
                            FixedUdpMapping(
                                ipLiteral = lanIp,
                                externalRange = range,
                                internalRange = range,
                            ),
                        )
                    } catch (e: IllegalArgumentException) {
                        Result.failure(e)
                    }
                }
            }
        }
    }

    fun isDnsResolutionFailure(output: String): Boolean {
        val lower = output.lowercase()
        return DNS_ERROR_PATTERNS.any { pattern -> lower.contains(pattern) }
    }

    suspend fun start(
        networkMode: NetworkMode,
        config: PlayitTunnelConfig,
    ): Result<PlayitLaunchBackend> = mutex.withLock {
        if (networkMode != NetworkMode.PLAYIT) {
            return@withLock Result.failure(
                IllegalStateException("PlayitTunnelManager only starts when NetworkMode.PLAYIT is selected"),
            )
        }
        stopActiveProcessesLocked()
        stopRequested = false

        return@withLock try {
            buildDualTunnelUdpMapping(config).getOrThrow()

            if (!playitBinary.isFile) {
                val ensure = ensurePlayitBinary
                    ?: throw IllegalStateException("playitd binary missing at ${playitBinary.absolutePath}")
                ensure().getOrThrow()
            }

            withContext(ioDispatcher) {
                preparePlayitFiles(config.secretKey)
            }

            val nativeExitOutput = StringBuilder()
            val capturingProbeOutput = AtomicBoolean(true)
            val nativeExitDeferred = CompletableDeferred<Int>()
            val nativeProcess = withContext(ioDispatcher) {
                processExecutor.start(
                    command = buildNativeCommand(),
                    environment = mapOf("HOME" to playitDir.absolutePath),
                    workingDirectory = playitDir,
                )
            }
            activeNativeProcess = nativeProcess

            fun appendProbeLine(cleanLine: String) {
                if (!capturingProbeOutput.get()) return
                synchronized(nativeExitOutput) {
                    if (capturingProbeOutput.get() && nativeExitOutput.length < MAX_PROBE_OUTPUT_CHARS) {
                        val remaining = MAX_PROBE_OUTPUT_CHARS - nativeExitOutput.length
                        if (cleanLine.length + 1 <= remaining) {
                            nativeExitOutput.appendLine(cleanLine)
                        } else if (remaining > 0) {
                            nativeExitOutput.append(cleanLine.take(remaining))
                        }
                    }
                }
            }

            val outputPumpJob = supervisorScope.launch {
                val stdoutJob = launch {
                    try {
                        BufferedReader(InputStreamReader(nativeProcess.stdoutStream, StandardCharsets.UTF_8)).use { r ->
                            while (true) {
                                val line = r.readLine() ?: break
                                val cleanLine = redactSecret(line, config.secretKey)
                                appendProbeLine(cleanLine)
                                emitPlayitLog(cleanLine)
                            }
                        }
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: IOException) {
                        // pipe closed on stop/exit
                    }
                }
                val stderrJob = launch {
                    try {
                        BufferedReader(InputStreamReader(nativeProcess.stderrStream, StandardCharsets.UTF_8)).use { r ->
                            while (true) {
                                val line = r.readLine() ?: break
                                val cleanLine = redactSecret(line, config.secretKey)
                                appendProbeLine(cleanLine)
                                emitPlayitLog(cleanLine)
                            }
                        }
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: IOException) {
                        // pipe closed on stop/exit
                    }
                }
                val code = try {
                    runInterruptible(ioDispatcher) { nativeProcess.waitForExit() }
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    -1
                }
                stdoutJob.join()
                stderrJob.join()
                nativeExitDeferred.complete(code)
            }
            activeOutputJob = outputPumpJob

            val earlyExitCode = withTimeoutOrNull(startupProbeWindowMs) {
                nativeExitDeferred.await()
            }

            if (earlyExitCode == null) {
                capturingProbeOutput.set(false)
                // Native process stayed healthy past the startup probe window.
                _status.value = PlayitStatus(
                    running = true,
                    backend = PlayitLaunchBackend.NATIVE,
                    mode = config.mode,
                    lastError = null,
                )
                activeWatcherJob = supervisorScope.launch {
                    val exitCode = runCatching { nativeExitDeferred.await() }.getOrElse { -1 }
                    if (!stopRequested && activeNativeProcess === nativeProcess) {
                        activeNativeProcess = null
                        activeOutputJob = null
                        val lastLine = _recentLogs.value.lastOrNull()?.second
                        val msg = redactSecret(
                            buildUnexpectedExitMessage(exitCode, lastLine),
                            config.secretKey,
                        )
                        _status.value = PlayitStatus(
                            running = false,
                            backend = null,
                            mode = config.mode,
                            lastError = msg,
                        )
                    }
                }
                return@withLock Result.success(PlayitLaunchBackend.NATIVE)
            }

            capturingProbeOutput.set(false)
            // Native exited quickly: inspect whether it was DNS failure or a non-DNS error.
            outputPumpJob.join()
            activeNativeProcess = null
            activeOutputJob = null
            val captured = synchronized(nativeExitOutput) { nativeExitOutput.toString().trim() }

            if (!isDnsResolutionFailure(captured)) {
                val errorMsg = redactSecret(
                    "playitd exited with code $earlyExitCode" + if (captured.isNotEmpty()) ": $captured" else "",
                    config.secretKey,
                )
                _status.value = PlayitStatus(
                    running = false,
                    backend = null,
                    mode = config.mode,
                    lastError = errorMsg,
                )
                return@withLock Result.failure(IOException(errorMsg))
            }

            // Native DNS resolution failed: fall back to running playitd inside PRoot.
            val engine = runtimeEngine
                ?: throw IOException("Native playitd DNS lookup failed and no PRoot RuntimeEngine available")
            withContext(ioDispatcher) {
                if (socketFile.exists()) {
                    socketFile.delete()
                }
            }
            val prootHandle = engine.launch(buildProotFallbackSpec())
            activeProotHandle = prootHandle
            activeOutputJob = supervisorScope.launch {
                prootHandle.outputLines.collect { line ->
                    emitPlayitLog(redactSecret(line, config.secretKey))
                }
            }

            _status.value = PlayitStatus(
                running = true,
                backend = PlayitLaunchBackend.PROOT_FALLBACK,
                mode = config.mode,
                lastError = null,
            )
            activeWatcherJob = supervisorScope.launch {
                val exitCode = runCatching { prootHandle.exitCode.await() }.getOrElse { -1 }
                if (!stopRequested && activeProotHandle === prootHandle) {
                    activeProotHandle = null
                    activeOutputJob?.cancel()
                    activeOutputJob = null
                    val lastLine = _recentLogs.value.lastOrNull()?.second
                    val msg = redactSecret(
                        buildUnexpectedExitMessage(exitCode, lastLine),
                        config.secretKey,
                    )
                    _status.value = PlayitStatus(
                        running = false,
                        backend = null,
                        mode = config.mode,
                        lastError = msg,
                    )
                }
            }
            Result.success(PlayitLaunchBackend.PROOT_FALLBACK)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            stopActiveProcessesLocked()
            val errorMsg = redactSecret(t.message ?: "Playit launch failed", config.secretKey)
            _status.value = PlayitStatus(
                running = false,
                backend = null,
                mode = config.mode,
                lastError = errorMsg,
            )
            Result.failure(t)
        }
    }

    suspend fun stop() = mutex.withLock {
        stopActiveProcessesLocked()
        _status.value = PlayitStatus(running = false)
    }

    fun stopInBackground() {
        supervisorScope.launch {
            stop()
        }
    }

    fun shutdown() {
        stopRequested = true
        activeWatcherJob?.cancel()
        activeOutputJob?.cancel()
        supervisorScope.cancel()
    }

    private fun stopActiveProcessesLocked() {
        stopRequested = true
        activeWatcherJob?.cancel()
        activeWatcherJob = null

        activeOutputJob?.cancel()
        activeOutputJob = null

        activeNativeProcess?.let { proc ->
            runCatching { proc.destroy() }
            runCatching { proc.destroyForcibly() }
        }
        activeNativeProcess = null

        activeProotHandle?.let { handle ->
            runCatching { handle.destroy() }
            runCatching { handle.destroyForcibly() }
        }
        activeProotHandle = null

        if (socketFile.exists()) {
            socketFile.delete()
        }
    }

    private fun emitPlayitLog(cleanLine: String) {
        synchronized(recentLogsLock) {
            if (recentLogRing.size >= MAX_RECENT_LOGS) {
                recentLogRing.removeFirst()
            }
            recentLogRing.addLast(logSeqGenerator.getAndIncrement() to cleanLine)
            _recentLogs.value = recentLogRing.toList()
        }
        _logs.tryEmit(cleanLine)
    }

    private fun buildUnexpectedExitMessage(exitCode: Int, lastLine: String?): String {
        val suffix = lastLine?.trim()?.takeIf { it.isNotEmpty() }?.let { ": $it" } ?: ""
        return "playitd exited unexpectedly (code $exitCode)$suffix"
    }

    internal fun redactSecret(text: String, secretKey: String): String {
        val clean = secretKey.trim()
        return if (clean.isNotEmpty() && text.contains(clean)) {
            text.replace(clean, "<REDACTED_SECRET>")
        } else {
            text
        }
    }
}
