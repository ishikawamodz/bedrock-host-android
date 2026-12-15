package com.ishikawamodz.bedrockhost.service

import com.ishikawamodz.bedrockhost.core.model.DiagnosticsSanitizer
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.storage.BackupResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

data class ServerAutomationConfig(
    val serverId: String,
    val serverDir: File,
    val scheduledHotBackupIntervalHours: Int = 0,
    val autoStopIdleMinutes: Int = 0,
) {
    val hasAnyAutomationEnabled: Boolean
        get() = scheduledHotBackupIntervalHours > 0 || autoStopIdleMinutes > 0
}

/**
 * Pure-JVM-testable automation supervisor running strictly while a Bedrock server is in
 * [ServerState.Running] and at least one automation interval is configured (`> 0`).
 *
 * - **Scheduled Hot Backups:** Event-driven player activity gate (`hasPlayerJoinedSinceLastBackup`);
 *   triggers hot backup every `scheduledHotBackupIntervalHours` only when players have joined
 *   since the last successful backup, otherwise logs a skip notice.
 * - **Idle Auto-Stop:** Single cancellable countdown whenever `onlinePlayers.isEmpty()`, cancelled
 *   immediately on player join and restarted when the server becomes empty again.
 */
class ServerAutomationController(
    private val runHotBackup: suspend (serverId: String, serverDir: File) -> Result<BackupResult>,
    private val requestGracefulStop: suspend (serverId: String) -> Unit,
    private val logToConsole: (String) -> Unit = {},
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    companion object {
        val SCHEDULED_BACKUP_HOUR_PRESETS: List<Int> = listOf(0, 1, 3, 6, 12, 24)
        val AUTO_STOP_IDLE_MINUTE_PRESETS: List<Int> = listOf(0, 15, 30, 60)

        private const val MILLIS_PER_MINUTE = 60_000L
        private const val MILLIS_PER_HOUR = 3_600_000L
    }

    private val stateLock = Any()

    private var sessionScope: CoroutineScope? = null
    private var activeConfig: ServerAutomationConfig? = null
    private var backupJob: Job? = null
    private var idleStopJob: Job? = null

    private var isServerRunning: Boolean = false
    private var currentOnlinePlayers: Set<String> = emptySet()
    private var hasPlayerJoinedSinceLastBackup: Boolean = false

    @Volatile
    var lastBackupCompletedEpochMs: Long? = null
        private set

    @Volatile
    var idleSinceEpochMs: Long? = null
        private set

    val isActive: Boolean
        get() = synchronized(stateLock) { sessionScope != null }

    val isScheduledBackupActive: Boolean
        get() = synchronized(stateLock) { backupJob?.isActive == true }

    val isIdleCountdownActive: Boolean
        get() = synchronized(stateLock) { idleStopJob?.isActive == true }

    fun start(
        config: ServerAutomationConfig,
        initialRuntimeState: ServerRuntimeState,
    ) {
        stop()

        if (!config.hasAnyAutomationEnabled) {
            return
        }
        if (initialRuntimeState.serverState !is ServerState.Running) {
            return
        }

        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        synchronized(stateLock) {
            sessionScope = scope
            activeConfig = config
            isServerRunning = true
            currentOnlinePlayers = initialRuntimeState.onlinePlayers
            hasPlayerJoinedSinceLastBackup = initialRuntimeState.onlinePlayers.isNotEmpty()
            idleSinceEpochMs = if (initialRuntimeState.onlinePlayers.isEmpty()) nowEpochMs() else null
        }

        if (config.scheduledHotBackupIntervalHours > 0) {
            startScheduledBackupLoop(scope, config)
        }
        if (config.autoStopIdleMinutes > 0 && initialRuntimeState.onlinePlayers.isEmpty()) {
            startIdleCountdownLockedOrDirect(scope, config)
        }
    }

    fun onRuntimeStateChanged(runtimeState: ServerRuntimeState) {
        val action: Pair<CoroutineScope, ServerAutomationConfig>?
        val shouldStopAll: Boolean
        val cancelIdleJob: Job?

        synchronized(stateLock) {
            val scope = sessionScope ?: return
            val config = activeConfig ?: return

            if (runtimeState.serverState !is ServerState.Running ||
                (runtimeState.activeServer != null && runtimeState.activeServer.id != config.serverId)
            ) {
                shouldStopAll = true
                action = null
                cancelIdleJob = null
            } else {
                shouldStopAll = false
                isServerRunning = true
                currentOnlinePlayers = runtimeState.onlinePlayers
                if (runtimeState.onlinePlayers.isNotEmpty()) {
                    hasPlayerJoinedSinceLastBackup = true
                    idleSinceEpochMs = null
                    cancelIdleJob = idleStopJob
                    idleStopJob = null
                    action = null
                } else {
                    cancelIdleJob = null
                    if (config.autoStopIdleMinutes > 0 && idleStopJob?.isActive != true) {
                        idleSinceEpochMs = nowEpochMs()
                        action = scope to config
                    } else {
                        action = null
                    }
                }
            }
        }

        if (shouldStopAll) {
            stop()
            return
        }

        cancelIdleJob?.cancel()
        if (action != null) {
            startIdleCountdownLockedOrDirect(action.first, action.second)
        }
    }

    fun stop() {
        val scopeToCancel: CoroutineScope?
        synchronized(stateLock) {
            scopeToCancel = sessionScope
            sessionScope = null
            activeConfig = null
            backupJob = null
            idleStopJob = null
            isServerRunning = false
            currentOnlinePlayers = emptySet()
            hasPlayerJoinedSinceLastBackup = false
            idleSinceEpochMs = null
        }
        scopeToCancel?.cancel()
    }

    private fun startScheduledBackupLoop(
        scope: CoroutineScope,
        config: ServerAutomationConfig,
    ) {
        val intervalMs = config.scheduledHotBackupIntervalHours.toLong() * MILLIS_PER_HOUR
        val job = scope.launch {
            while (isActive) {
                delay(intervalMs)
                val (runningNow, shouldRunBackup) = synchronized(stateLock) {
                    isServerRunning to hasPlayerJoinedSinceLastBackup
                }
                if (!runningNow) break

                if (!shouldRunBackup) {
                    logToConsole("[Host] Skipped scheduled hot backup (no player activity)")
                    continue
                }

                try {
                    val result = runHotBackup(config.serverId, config.serverDir)
                    result.onSuccess { backup ->
                        lastBackupCompletedEpochMs = nowEpochMs()
                        synchronized(stateLock) {
                            // Keep armed only if players are still actively online; otherwise wait for next join.
                            hasPlayerJoinedSinceLastBackup = currentOnlinePlayers.isNotEmpty()
                        }
                        logToConsole(
                            "[Host] Scheduled hot backup saved: ${backup.entry.fileName} (${backup.filesBackedUp} files)",
                        )
                    }.onFailure { err ->
                        val sanitized = DiagnosticsSanitizer.sanitize(err.message ?: "unknown error")
                        logToConsole("[Host] Scheduled hot backup failed: $sanitized")
                    }
                } catch (t: CancellationException) {
                    throw t
                } catch (t: Throwable) {
                    val sanitized = DiagnosticsSanitizer.sanitize(t.message ?: "unexpected error")
                    logToConsole("[Host] Scheduled hot backup error: $sanitized")
                }
            }
        }
        synchronized(stateLock) {
            if (sessionScope === scope) {
                backupJob = job
            } else {
                job.cancel()
            }
        }
    }

    private fun startIdleCountdownLockedOrDirect(
        scope: CoroutineScope,
        config: ServerAutomationConfig,
    ) {
        val timeoutMs = config.autoStopIdleMinutes.toLong() * MILLIS_PER_MINUTE
        val job = scope.launch {
            delay(timeoutMs)
            val stillIdleAndRunning = synchronized(stateLock) {
                sessionScope === scope && isServerRunning && currentOnlinePlayers.isEmpty()
            }
            if (!stillIdleAndRunning) return@launch

            logToConsole(
                "[Host] Idle auto-stop triggered after ${config.autoStopIdleMinutes} min with 0 players",
            )
            try {
                requestGracefulStop(config.serverId)
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                val sanitized = DiagnosticsSanitizer.sanitize(t.message ?: "unexpected error")
                logToConsole("[Host] Idle auto-stop failed: $sanitized")
            }
        }
        synchronized(stateLock) {
            if (sessionScope === scope && isServerRunning && currentOnlinePlayers.isEmpty()) {
                idleStopJob?.cancel()
                idleStopJob = job
            } else {
                job.cancel()
            }
        }
    }
}
