package com.ishikawamodz.bedrockhost.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.ishikawamodz.bedrockhost.BedrockHostApplication
import com.ishikawamodz.bedrockhost.R
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.DiagnosticsSanitizer
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.network.PlayitTunnelConfig
import com.ishikawamodz.bedrockhost.network.PlayitTunnelMode
import com.ishikawamodz.bedrockhost.network.PortRange
import com.ishikawamodz.bedrockhost.runtime.AndroidDnsServerProvider
import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.BedrockLaunchOptions
import com.ishikawamodz.bedrockhost.runtime.BedrockVanillaAdapter
import com.ishikawamodz.bedrockhost.runtime.ProotRuntimeEngine
import com.ishikawamodz.bedrockhost.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Foreground host service supervising the active Bedrock Dedicated Server process.
 *
 * Security & lifecycle invariants:
 * - `android:exported="false"`, `START_NOT_STICKY`
 * - Immediately calls `startForeground` on every `onStartCommand` (preventing
 *   `ForegroundServiceDidNotStartInTimeException`), stopping cleanly on null/unknown
 *   intents when no server is running.
 * - API 34+ `FOREGROUND_SERVICE_TYPE_SPECIAL_USE` overload guarded by `SDK_INT`.
 * - Immutable PendingIntents with explicit component targets (`android-intent-security`).
 * - Zero-polling chronometer notification (`setUsesChronometer(true)` + `setWhen`).
 * - Holds WakeLock and low-latency Wi-Fi lock strictly while hosting.
 */
class ServerForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.ishikawamodz.bedrockhost.action.START_SERVER"
        const val ACTION_STOP = "com.ishikawamodz.bedrockhost.action.STOP_SERVER"
        const val ACTION_RESTART = "com.ishikawamodz.bedrockhost.action.RESTART_SERVER"

        const val EXTRA_SERVER_ID = "extra_server_id"
        const val EXTRA_SERVER_NAME = "extra_server_name"
        const val EXTRA_SERVER_DIR = "extra_server_dir"
        const val EXTRA_IPV4_PORT = "extra_ipv4_port"
        const val EXTRA_PRESET = "extra_preset"
        const val EXTRA_NETWORK_MODE = "extra_network_mode"
        const val EXTRA_DYNA_CACHE_ENABLED = "extra_dyna_cache_enabled"
        const val EXTRA_DYNAREC_PAUSE = "extra_dynarec_pause"
        const val EXTRA_LINK2SYMLINK_ENABLED = "extra_link2symlink_enabled"
        const val EXTRA_FORCE_NO_SECCOMP = "extra_force_no_seccomp"

        const val NOTIFICATION_CHANNEL_ID = "bedrock_host_server"
        const val NOTIFICATION_ID = 1001

        fun createStartIntent(
            context: Context,
            instance: ServerInstance,
            serverDirectoryPath: String,
            dynaCacheEnabled: Boolean = true,
            dynarecPause: Boolean = false,
            link2SymlinkEnabled: Boolean = true,
            forceNoSeccomp: Boolean = false,
        ): Intent {
            return createActionIntent(
                context = context,
                actionName = ACTION_START,
                instance = instance,
                serverDirectoryPath = serverDirectoryPath,
                dynaCacheEnabled = dynaCacheEnabled,
                dynarecPause = dynarecPause,
                link2SymlinkEnabled = link2SymlinkEnabled,
                forceNoSeccomp = forceNoSeccomp,
            )
        }

        fun createRestartIntent(
            context: Context,
            instance: ServerInstance,
            serverDirectoryPath: String,
            dynaCacheEnabled: Boolean = true,
            dynarecPause: Boolean = false,
            link2SymlinkEnabled: Boolean = true,
            forceNoSeccomp: Boolean = false,
        ): Intent {
            return createActionIntent(
                context = context,
                actionName = ACTION_RESTART,
                instance = instance,
                serverDirectoryPath = serverDirectoryPath,
                dynaCacheEnabled = dynaCacheEnabled,
                dynarecPause = dynarecPause,
                link2SymlinkEnabled = link2SymlinkEnabled,
                forceNoSeccomp = forceNoSeccomp,
            )
        }

        private fun createActionIntent(
            context: Context,
            actionName: String,
            instance: ServerInstance,
            serverDirectoryPath: String,
            dynaCacheEnabled: Boolean,
            dynarecPause: Boolean,
            link2SymlinkEnabled: Boolean,
            forceNoSeccomp: Boolean,
        ): Intent {
            return Intent(context, ServerForegroundService::class.java).apply {
                action = actionName
                putExtra(EXTRA_SERVER_ID, instance.id)
                putExtra(EXTRA_SERVER_NAME, instance.name)
                putExtra(EXTRA_SERVER_DIR, serverDirectoryPath)
                putExtra(EXTRA_IPV4_PORT, instance.ipv4Port)
                putExtra(EXTRA_PRESET, instance.box64Preset.name)
                putExtra(EXTRA_NETWORK_MODE, instance.networkMode.name)
                putExtra(EXTRA_DYNA_CACHE_ENABLED, dynaCacheEnabled)
                putExtra(EXTRA_DYNAREC_PAUSE, dynarecPause)
                putExtra(EXTRA_LINK2SYMLINK_ENABLED, link2SymlinkEnabled)
                putExtra(EXTRA_FORCE_NO_SECCOMP, forceNoSeccomp)
            }
        }

        fun createStopIntent(context: Context): Intent {
            return Intent(context, ServerForegroundService::class.java).apply {
                action = ACTION_STOP
            }
        }

        fun areNotificationsEnabled(context: Context): Boolean {
            return NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
    }

    private data class StartIntentPayload(
        val instance: ServerInstance,
        val serverDir: String,
        val options: BedrockLaunchOptions,
        val link2SymlinkEnabled: Boolean,
        val forceNoSeccomp: Boolean,
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateObserverJob: Job? = null
    private var startOrRestartJob: Job? = null
    private var stopJob: Job? = null
    private var prioritySecondPassJob: Job? = null
    private var activatedRunKey: Pair<Long, Long>? = null
    private var isTransitioningStartOrRestart: Boolean = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var activeServerManager: ServerManager? = null
    private var startedEpochMs: Long = System.currentTimeMillis()
    private var activeServerTitle: String = ""
    private var activePort: Int = 19132

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
        activeServerManager = getOrCreateServerManager()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = activeServerManager ?: getOrCreateServerManager().also { activeServerManager = it }
        manager.setNotificationsEnabled(areNotificationsEnabled(this))
        val action = intent?.action

        // Always promote immediately to foreground to satisfy Android 8+/14+ FGS timing.
        val label = intent?.getStringExtra(EXTRA_SERVER_NAME)?.takeIf { it.isNotBlank() }
            ?: manager.runtimeState.value.activeServer?.name
            ?: activeServerTitle.ifBlank { getString(R.string.app_name) }
        val port = intent?.getIntExtra(EXTRA_IPV4_PORT, activePort)
            ?: manager.runtimeState.value.activeServer?.ipv4Port
            ?: activePort
        val initialStatusText = when {
            action == ACTION_STOP -> getString(R.string.notification_status_stopping)
            action == ACTION_START && (isTransitioningStartOrRestart || manager.runtimeState.value.isRunningOrStarting) ->
                statusTextForState(manager.runtimeState.value.serverState, port)
            else -> getString(R.string.notification_status_starting)
        }
        val promoted = promoteToForeground(
            buildHostingNotification(
                serverName = label,
                statusText = initialStatusText,
                port = port,
                startedAtMs = startedEpochMs,
            ),
        )

        when (action) {
            ACTION_START -> {
                if (stopJob?.isActive == true) {
                    return START_NOT_STICKY
                }
                if (isTransitioningStartOrRestart || manager.runtimeState.value.isRunningOrStarting) {
                    return START_NOT_STICKY
                }
                if (!promoted) {
                    stopGracefullyAndRelease()
                    return START_NOT_STICKY
                }
                val payload = parseStartPayload(intent, port)
                if (payload == null) {
                    stopGracefullyAndRelease()
                    return START_NOT_STICKY
                }
                launchStartOrRestart(manager, payload, isRestart = false)
            }

            ACTION_RESTART -> {
                if (stopJob?.isActive == true) {
                    return START_NOT_STICKY
                }
                if (!promoted && !isTransitioningStartOrRestart && !manager.runtimeState.value.isRunningOrStarting) {
                    stopGracefullyAndRelease()
                    return START_NOT_STICKY
                }
                val payload = parseStartPayload(intent, port)
                if (payload == null) {
                    if (!isTransitioningStartOrRestart && !manager.runtimeState.value.isRunningOrStarting) {
                        stopGracefullyAndRelease()
                    }
                    return START_NOT_STICKY
                }
                startOrRestartJob?.cancel()
                startOrRestartJob = null
                stateObserverJob?.cancel()
                stateObserverJob = null
                teardownPriorityAndAutomation()
                launchStartOrRestart(manager, payload, isRestart = true)
            }

            ACTION_STOP -> {
                if (stopJob?.isActive == true) {
                    return START_NOT_STICKY
                }
                startOrRestartJob?.cancel()
                startOrRestartJob = null
                stateObserverJob?.cancel()
                stateObserverJob = null
                isTransitioningStartOrRestart = false
                teardownPriorityAndAutomation()
                stopJob = serviceScope.launch {
                    try {
                        manager.stopServer()
                        val playit = (application as? BedrockHostApplication)?.appContainer?.playitTunnelManager
                        if (playit != null && playit.status.value.running) {
                            playit.stop()
                        }
                    } finally {
                        stopJob = null
                        stopGracefullyAndRelease()
                    }
                }
            }

            else -> {
                if (stopJob?.isActive != true &&
                    !isTransitioningStartOrRestart &&
                    !manager.runtimeState.value.isRunningOrStarting
                ) {
                    stopGracefullyAndRelease()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun launchStartOrRestart(
        manager: ServerManager,
        payload: StartIntentPayload,
        isRestart: Boolean,
    ) {
        startedEpochMs = System.currentTimeMillis()
        activeServerTitle = payload.instance.name
        activePort = payload.instance.ipv4Port
        acquireHostingLocks()

        startOrRestartJob = serviceScope.launch {
            isTransitioningStartOrRestart = true
            var startSucceeded = false
            try {
                val appContainer = (application as? BedrockHostApplication)?.appContainer
                val snap = if (appContainer != null) {
                    try {
                        appContainer.serverRepository.snapshot.first()
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        null
                    }
                } else {
                    null
                }
                val resolvedInstance = snap?.servers?.firstOrNull { it.id == payload.instance.id }
                    ?: payload.instance

                activeServerTitle = resolvedInstance.name
                activePort = resolvedInstance.ipv4Port

                if (appContainer != null) {
                    appContainer.prootRuntimeEngine.enableLink2Symlink = payload.link2SymlinkEnabled
                    appContainer.prootRuntimeEngine.forceNoSeccomp = payload.forceNoSeccomp
                    appContainer.adaptiveRuntimeEngine.preferRootChroot = snap?.rootChrootEnabled == true
                    val runtimeReady = try {
                        withContext(Dispatchers.IO) {
                            appContainer.runtimeProvisioner.isRuntimeReady()
                        }
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        false
                    }
                    if (snap != null && snap.lastSelfCheckSucceeded != null && runtimeReady) {
                        appContainer.prootRuntimeEngine.restorePersistedSelfCheck(
                            box64Version = snap.lastBox64Version,
                            output = snap.lastSelfCheckOutput,
                            degradedNoSeccomp = snap.lastSelfCheckDegradedNoSeccomp,
                        )
                    }
                }

                if (isRestart && manager.runtimeState.value.isRunningOrStarting) {
                    manager.stopServer()
                }

                val customTuning = if (payload.options.presetOverride == Box64Preset.SAFE ||
                    manager.runtimeState.value.presetOverride == Box64Preset.SAFE
                ) {
                    null
                } else {
                    snap?.settingsFor(resolvedInstance.id)?.customBox64Tuning
                }
                val launchOptions = payload.options.copy(customTuning = customTuning)

                val result = manager.startServer(
                    instance = resolvedInstance,
                    serverDirectoryPath = payload.serverDir,
                    options = launchOptions,
                )
                startSucceeded = result.isSuccess
                if (startSucceeded && appContainer != null) {
                    val serverSettings = snap?.settingsFor(resolvedInstance.id)
                    if (resolvedInstance.networkMode == NetworkMode.PLAYIT &&
                        serverSettings?.autoStartPlayitOnBoot == true
                    ) {
                        launchAutoStartPlayitTunnel(
                            appContainer = appContainer,
                            manager = manager,
                            instance = resolvedInstance,
                            tunnelMode = serverSettings.playitTunnelMode,
                            assignedUdpRangeRaw = serverSettings.playitAssignedUdpRange,
                        )
                    }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                startSucceeded = false
            } finally {
                isTransitioningStartOrRestart = false
            }

            if (startSucceeded) {
                if (manager.runtimeState.value.isRunningOrStarting) {
                    observeManagerState(manager)
                } else {
                    stopGracefullyAndRelease()
                }
            } else {
                stopGracefullyAndRelease()
            }
        }
    }

    private fun launchAutoStartPlayitTunnel(
        appContainer: com.ishikawamodz.bedrockhost.AppContainer,
        manager: ServerManager,
        instance: ServerInstance,
        tunnelMode: PlayitTunnelMode,
        assignedUdpRangeRaw: String,
    ) {
        val playit = appContainer.playitTunnelManager
        if (playit.status.value.running) return

        serviceScope.launch {
            try {
                val hasSecret = withContext(Dispatchers.IO) { playit.hasConfiguredSecret() }
                if (!hasSecret || playit.status.value.running) return@launch
                val secret = withContext(Dispatchers.IO) { playit.readConfiguredSecretOrNull() }
                if (secret.isNullOrBlank()) return@launch
                val lanIp = withContext(Dispatchers.IO) {
                    runCatching { appContainer.networkDiagnosticsManager.getActiveNetworkInfo().ipv4 }
                        .getOrNull()
                }
                val assignedRange = if (tunnelMode == PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE) {
                    runCatching { PortRange.parse(assignedUdpRangeRaw) }.getOrNull()
                } else {
                    null
                }
                val config = PlayitTunnelConfig(
                    secretKey = secret,
                    mode = tunnelMode,
                    localSignalingTcpPort = instance.ipv4Port,
                    localLanIp = lanIp,
                    assignedUdpRange = assignedRange,
                )
                playit.start(instance.networkMode, config)
                    .onSuccess { backend ->
                        manager.consoleBuffer.append(
                            "[Host] Auto-started Playit.gg tunnel (${backend.name})",
                            isErrorStream = false,
                        )
                    }
                    .onFailure { err ->
                        val sanitized = DiagnosticsSanitizer.sanitize(err.message ?: "unknown error")
                        manager.consoleBuffer.append(
                            "[Host] Playit.gg auto-start failed: $sanitized (BDS server remains running)",
                            isErrorStream = false,
                        )
                    }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                val sanitized = DiagnosticsSanitizer.sanitize(t.message ?: "unexpected error")
                manager.consoleBuffer.append(
                    "[Host] Playit.gg auto-start error: $sanitized (BDS server remains running)",
                    isErrorStream = false,
                )
            }
        }
    }

    private fun statusTextForState(state: ServerState, port: Int): String = when (state) {
        is ServerState.Preparing -> state.step
        ServerState.Starting -> getString(R.string.notification_status_starting)
        is ServerState.Running -> getString(
            R.string.notification_status_running,
            state.onlinePlayers,
            state.maxPlayers,
            port,
        )
        ServerState.Stopping -> getString(R.string.notification_status_stopping)
        ServerState.Stopped,
        is ServerState.Failed,
        -> getString(R.string.notification_status_starting)
    }

    private fun parseStartPayload(intent: Intent, fallbackPort: Int): StartIntentPayload? {
        val serverId = intent.getStringExtra(EXTRA_SERVER_ID)?.takeIf { it.isNotBlank() } ?: return null
        val serverName = intent.getStringExtra(EXTRA_SERVER_NAME)?.takeIf { it.isNotBlank() } ?: return null
        val serverDir = intent.getStringExtra(EXTRA_SERVER_DIR)?.takeIf { it.isNotBlank() } ?: return null
        val presetName = intent.getStringExtra(EXTRA_PRESET)
        val preset = Box64Preset.entries.firstOrNull { it.name == presetName } ?: Box64Preset.BALANCED
        val modeName = intent.getStringExtra(EXTRA_NETWORK_MODE)
        val mode = NetworkMode.entries.firstOrNull { it.name == modeName } ?: NetworkMode.LAN_ONLY
        val dynaCacheEnabled = intent.getBooleanExtra(EXTRA_DYNA_CACHE_ENABLED, true)
        val dynarecPause = intent.getBooleanExtra(EXTRA_DYNAREC_PAUSE, false)
        val link2SymlinkEnabled = intent.getBooleanExtra(EXTRA_LINK2SYMLINK_ENABLED, true)
        val forceNoSeccomp = intent.getBooleanExtra(EXTRA_FORCE_NO_SECCOMP, false)

        val instance = ServerInstance(
            id = serverId,
            name = serverName,
            ipv4Port = fallbackPort.coerceIn(1, 65535),
            networkMode = mode,
            box64Preset = preset,
            createdAtEpochMs = System.currentTimeMillis(),
        )
        return StartIntentPayload(
            instance = instance,
            serverDir = serverDir,
            options = BedrockLaunchOptions(
                dynaCacheEnabled = dynaCacheEnabled,
                dynarecPause = dynarecPause,
            ),
            link2SymlinkEnabled = link2SymlinkEnabled,
            forceNoSeccomp = forceNoSeccomp,
        )
    }

    override fun onDestroy() {
        startOrRestartJob?.cancel()
        startOrRestartJob = null
        stopJob?.cancel()
        stopJob = null
        stateObserverJob?.cancel()
        stateObserverJob = null
        isTransitioningStartOrRestart = false
        teardownPriorityAndAutomation()
        (application as? BedrockHostApplication)?.appContainer?.playitTunnelManager?.let { playit ->
            if (playit.status.value.running) {
                playit.stopInBackground()
            }
        }
        releaseHostingLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun observeManagerState(manager: ServerManager) {
        stateObserverJob?.cancel()
        stateObserverJob = serviceScope.launch {
            var sawActiveState = manager.runtimeState.value.isRunningOrStarting
            manager.runtimeState.collect { runtimeState ->
                val serverName = runtimeState.activeServer?.name ?: activeServerTitle.ifBlank {
                    getString(R.string.app_name)
                }
                val port = runtimeState.activeServer?.ipv4Port ?: activePort
                when (val s = runtimeState.serverState) {
                    is ServerState.Preparing -> {
                        sawActiveState = true
                        updateNotification(
                            serverName = serverName,
                            statusText = s.step,
                            port = port,
                        )
                    }
                    ServerState.Starting -> {
                        sawActiveState = true
                        updateNotification(
                            serverName = serverName,
                            statusText = getString(R.string.notification_status_starting),
                            port = port,
                        )
                    }
                    is ServerState.Running -> {
                        sawActiveState = true
                        startedEpochMs = s.startedAtEpochMs
                        updateNotification(
                            serverName = serverName,
                            statusText = getString(
                                R.string.notification_status_running,
                                s.onlinePlayers,
                                s.maxPlayers,
                                port,
                            ),
                            port = port,
                        )
                        val runKey = s.pid to s.startedAtEpochMs
                        if (activatedRunKey != runKey) {
                            activatedRunKey = runKey
                            activatePriorityAndAutomationForRun(
                                manager = manager,
                                runKey = runKey,
                                rootChildPid = s.pid,
                                runtimeState = runtimeState,
                            )
                        } else {
                            (application as? BedrockHostApplication)
                                ?.appContainer
                                ?.serverAutomationController
                                ?.onRuntimeStateChanged(runtimeState)
                        }
                    }
                    ServerState.Stopping -> {
                        sawActiveState = true
                        updateNotification(
                            serverName = serverName,
                            statusText = getString(R.string.notification_status_stopping),
                            port = port,
                        )
                    }
                    ServerState.Stopped,
                    is ServerState.Failed,
                    -> {
                        if (!isTransitioningStartOrRestart && sawActiveState && stopJob?.isActive != true) {
                            stopGracefullyAndRelease()
                        }
                    }
                }
            }
        }
    }

    private fun activatePriorityAndAutomationForRun(
        manager: ServerManager,
        runKey: Pair<Long, Long>,
        rootChildPid: Long,
        runtimeState: ServerRuntimeState,
    ) {
        prioritySecondPassJob?.cancel()
        prioritySecondPassJob = null
        val appContainer = (application as? BedrockHostApplication)?.appContainer ?: return

        serviceScope.launch {
            val snap = try {
                appContainer.serverRepository.snapshot.first()
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                null
            } ?: return@launch

            if (activatedRunKey != runKey) return@launch

            val focusConfig = FocusPriorityConfig(
                focusPriorityModeEnabled = snap.focusPriorityModeEnabled,
                focusAutoDndEnabled = snap.focusAutoDndEnabled,
                rootPriorityBoostEnabled = snap.rootPriorityBoostEnabled,
                rootPinBigCoresEnabled = snap.rootPinBigCoresEnabled,
                rootTrimBackgroundAppsEnabled = snap.rootTrimBackgroundAppsEnabled,
                rootPerformanceGovernorEnabled = snap.rootPerformanceGovernorEnabled,
            )

            if (focusConfig.focusPriorityModeEnabled) {
                appContainer.hostPriorityController.activate(
                    config = focusConfig,
                    rootChildPid = rootChildPid,
                    consoleBuffer = manager.consoleBuffer,
                    isSecondPass = false,
                )
                if (focusConfig.rootPriorityBoostEnabled && activatedRunKey == runKey) {
                    prioritySecondPassJob = serviceScope.launch {
                        delay(2_500L)
                        if (activatedRunKey == runKey) {
                            appContainer.hostPriorityController.activate(
                                config = focusConfig,
                                rootChildPid = rootChildPid,
                                consoleBuffer = manager.consoleBuffer,
                                isSecondPass = true,
                            )
                        }
                    }
                }
            }

            if (activatedRunKey != runKey) return@launch

            val latestRuntime = manager.runtimeState.value
            val activeServer = latestRuntime.activeServer ?: runtimeState.activeServer
            val activeDir = latestRuntime.activeServerDirectory ?: runtimeState.activeServerDirectory
            if (activeServer != null && !activeDir.isNullOrBlank()) {
                val settings = snap.settingsFor(activeServer.id)
                val autoConfig = ServerAutomationConfig(
                    serverId = activeServer.id,
                    serverDir = File(activeDir),
                    scheduledHotBackupIntervalHours = settings.scheduledHotBackupIntervalHours,
                    autoStopIdleMinutes = settings.autoStopIdleMinutes,
                )
                appContainer.serverAutomationController.start(
                    config = autoConfig,
                    initialRuntimeState = latestRuntime,
                )
            }
        }
    }

    private fun teardownPriorityAndAutomation() {
        activatedRunKey = null
        prioritySecondPassJob?.cancel()
        prioritySecondPassJob = null
        val appContainer = (application as? BedrockHostApplication)?.appContainer ?: return
        appContainer.serverAutomationController.stop()
        appContainer.hostPriorityController.deactivate()
    }

    private fun stopGracefullyAndRelease() {
        teardownPriorityAndAutomation()
        releaseHostingLocks()
        runCatching {
            androidx.core.app.ServiceCompat.stopForeground(
                this,
                androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE,
            )
        }
        stopSelf()
    }

    private fun promoteToForeground(notification: Notification): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }
    }

    private fun updateNotification(serverName: String, statusText: String, port: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        runCatching {
            nm.notify(
                NOTIFICATION_ID,
                buildHostingNotification(serverName, statusText, port, startedEpochMs),
            )
        }
    }

    private fun buildHostingNotification(
        serverName: String,
        statusText: String,
        port: Int,
        startedAtMs: Long,
    ): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val stopIntent = createStopIntent(this)
        val stopPendingIntent = PendingIntent.getForegroundService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_bedrock_host)
            .setContentTitle(serverName)
            .setContentText(statusText)
            .setSubText("UDP/TCP $port")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setUsesChronometer(true)
            .setWhen(startedAtMs)
            .setContentIntent(openPendingIntent)
            .addAction(0, getString(R.string.notification_action_stop), stopPendingIntent)
            .build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val existing = nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_description)
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireHostingLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "bedrockhost:server_wakelock")
                ?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "bedrockhost:server_wifilock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseHostingLocks() {
        wakeLock?.let { lock ->
            if (lock.isHeld) {
                runCatching { lock.release() }
            }
        }
        wakeLock = null

        wifiLock?.let { lock ->
            if (lock.isHeld) {
                runCatching { lock.release() }
            }
        }
        wifiLock = null
    }

    private fun getOrCreateServerManager(): ServerManager {
        (application as? BedrockHostApplication)
            ?.appContainer
            ?.serverManager
            ?.let { return it }
        ServerManagerRegistry.getOrNull()?.let { return it }
        val appContext = applicationContext
        val nativeLibDir = File(appContext.applicationInfo.nativeLibraryDir)
        val engine = ProotRuntimeEngine(
            filesDir = appContext.filesDir,
            cacheDir = appContext.cacheDir,
            nativeLibraryDir = nativeLibDir,
            posixOps = AndroidPosixOps,
            dnsServerProvider = AndroidDnsServerProvider(appContext),
            memoryInfoProvider = ProotRuntimeEngine.defaultMemoryProvider(appContext),
        )
        val adapter = BedrockVanillaAdapter(
            runtimeEngine = engine,
        )
        val manager = ServerManager(
            adapter = adapter,
            watchdog = CrashWatchdog(AndroidHistoricalExitReasonReader(appContext)),
            box64CacheDir = engine.box64CacheDir,
        )
        ServerManagerRegistry.register(manager)
        return manager
    }
}
