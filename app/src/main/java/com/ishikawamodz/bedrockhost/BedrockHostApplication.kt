package com.ishikawamodz.bedrockhost

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import com.ishikawamodz.bedrockhost.bds.BdsVersionManager
import com.ishikawamodz.bedrockhost.bds.OkHttpBdsHttpClient
import com.ishikawamodz.bedrockhost.data.DataStoreHostStateStore
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.network.AndroidLocalNetworkProvider
import com.ishikawamodz.bedrockhost.network.NetworkDiagnosticsManager
import com.ishikawamodz.bedrockhost.network.PlayitTunnelManager
import com.ishikawamodz.bedrockhost.runtime.AndroidDnsServerProvider
import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.BedrockVanillaAdapter
import com.ishikawamodz.bedrockhost.runtime.OkHttpArtifactDownloader
import com.ishikawamodz.bedrockhost.runtime.ProotRuntimeEngine
import com.ishikawamodz.bedrockhost.runtime.RuntimeArtifactId
import com.ishikawamodz.bedrockhost.runtime.RuntimeProvisioner
import com.ishikawamodz.bedrockhost.service.AndroidHistoricalExitReasonReader
import com.ishikawamodz.bedrockhost.service.CrashWatchdog
import com.ishikawamodz.bedrockhost.service.ServerManager
import com.ishikawamodz.bedrockhost.service.ServerManagerRegistry
import com.ishikawamodz.bedrockhost.telemetry.DeviceTelemetryRepository
import com.ishikawamodz.bedrockhost.telemetry.VisibilityGatedTelemetrySource
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

private val Context.hostPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "bedrock_host_prefs",
)

/**
 * Lazy single-process dependency container for the Bedrock Host Android app.
 *
 * Keeps `Application.onCreate()` free of background coroutines or eager hardware polling.
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }

    val prootRuntimeEngine: ProotRuntimeEngine by lazy {
        ProotRuntimeEngine(
            filesDir = appContext.filesDir,
            cacheDir = appContext.cacheDir,
            nativeLibraryDir = File(appContext.applicationInfo.nativeLibraryDir),
            posixOps = AndroidPosixOps,
            dnsServerProvider = AndroidDnsServerProvider(appContext),
            memoryInfoProvider = ProotRuntimeEngine.defaultMemoryProvider(appContext),
        )
    }

    val rootChrootRuntimeEngine: com.ishikawamodz.bedrockhost.runtime.RootChrootRuntimeEngine by lazy {
        com.ishikawamodz.bedrockhost.runtime.RootChrootRuntimeEngine(
            filesDir = appContext.filesDir,
            cacheDir = appContext.cacheDir,
            prootEngine = prootRuntimeEngine,
            posixOps = AndroidPosixOps,
        )
    }

    val adaptiveRuntimeEngine: com.ishikawamodz.bedrockhost.runtime.AdaptiveRuntimeEngine by lazy {
        com.ishikawamodz.bedrockhost.runtime.AdaptiveRuntimeEngine(
            prootEngine = prootRuntimeEngine,
            rootChrootEngine = rootChrootRuntimeEngine,
        )
    }

    val runtimeProvisioner: RuntimeProvisioner by lazy {
        RuntimeProvisioner(
            filesDir = appContext.filesDir,
            nativeLibraryDir = File(appContext.applicationInfo.nativeLibraryDir),
            downloader = OkHttpArtifactDownloader(okHttpClient),
            posixOps = AndroidPosixOps,
            diagnosticsProbe = { adaptiveRuntimeEngine.probeDiagnostics() },
        )
    }

    val bedrockVanillaAdapter: BedrockVanillaAdapter by lazy {
        BedrockVanillaAdapter(
            runtimeEngine = adaptiveRuntimeEngine,
        )
    }

    val serverManager: ServerManager by lazy {
        ServerManager(
            adapter = bedrockVanillaAdapter,
            watchdog = CrashWatchdog(AndroidHistoricalExitReasonReader(appContext)),
            box64CacheDir = prootRuntimeEngine.box64CacheDir,
        ).also { ServerManagerRegistry.register(it) }
    }

    val deviceTelemetryRepository: DeviceTelemetryRepository by lazy {
        DeviceTelemetryRepository(appContext)
    }

    val visibilityGatedTelemetrySource: VisibilityGatedTelemetrySource by lazy {
        VisibilityGatedTelemetrySource(deviceTelemetryRepository)
    }

    val bdsVersionManager: BdsVersionManager by lazy {
        BdsVersionManager(
            httpClient = OkHttpBdsHttpClient(okHttpClient),
            posixOps = AndroidPosixOps,
        )
    }

    val networkDiagnosticsManager: NetworkDiagnosticsManager by lazy {
        NetworkDiagnosticsManager(
            localNetworkProvider = AndroidLocalNetworkProvider(appContext),
            baseHttpClient = okHttpClient,
        )
    }

    val playitTunnelManager: PlayitTunnelManager by lazy {
        PlayitTunnelManager(
            filesDir = appContext.filesDir,
            cacheDir = appContext.cacheDir,
            runtimeEngine = prootRuntimeEngine,
            posixOps = AndroidPosixOps,
            ensurePlayitBinary = {
                runtimeProvisioner.ensureOptionalComponent(RuntimeArtifactId.PLAYIT_DAEMON_ARM64)
            },
        )
    }

    val serversRootDir: File by lazy {
        File(appContext.filesDir, "servers")
    }

    val serverRepository: ServerRepository by lazy {
        ServerRepository(
            store = DataStoreHostStateStore(appContext.hostPreferencesDataStore),
            serversRootDir = serversRootDir,
        )
    }

    val contentPackImporter: com.ishikawamodz.bedrockhost.storage.ContentPackImporter by lazy {
        com.ishikawamodz.bedrockhost.storage.ContentPackImporter(
            posixOps = AndroidPosixOps,
            isServerActive = { serverId -> serverManager.isServerActive(serverId) },
            isLiveLockedPath = { serverId, relativePath ->
                serverManager.isLiveLockedPath(serverId, relativePath)
            },
        )
    }

    val worldBackupManager: com.ishikawamodz.bedrockhost.storage.WorldBackupManager by lazy {
        com.ishikawamodz.bedrockhost.storage.WorldBackupManager(
            posixOps = AndroidPosixOps,
            prepareFilesForHotBackupRead = { worldsDir ->
                if (adaptiveRuntimeEngine.isRootChrootActive) {
                    rootChrootRuntimeEngine.relabelPathsForLiveRead(listOf(worldsDir))
                }
            },
        )
    }

    val serverPathGuard: com.ishikawamodz.bedrockhost.storage.ServerPathGuard by lazy {
        com.ishikawamodz.bedrockhost.storage.ServerPathGuard(
            serversRootDir = serversRootDir,
            isServerActive = { serverId -> serverManager.isServerActive(serverId) },
            isLiveLockedPath = { serverId, relativePath ->
                serverManager.isLiveLockedPath(serverId, relativePath)
            },
        )
    }

    val fileArchiveManager: com.ishikawamodz.bedrockhost.storage.FileArchiveManager by lazy {
        com.ishikawamodz.bedrockhost.storage.FileArchiveManager(
            serversRootDir = serversRootDir,
            cacheDir = appContext.cacheDir,
            pathGuard = serverPathGuard,
            posixOps = AndroidPosixOps,
        )
    }

    val bedrockPackManager: com.ishikawamodz.bedrockhost.storage.BedrockPackManager by lazy {
        com.ishikawamodz.bedrockhost.storage.BedrockPackManager(
            pathGuard = serverPathGuard,
        )
    }

    val worldsAndProfileManager: com.ishikawamodz.bedrockhost.storage.WorldsAndProfileManager by lazy {
        com.ishikawamodz.bedrockhost.storage.WorldsAndProfileManager(
            serverRepository = serverRepository,
            cacheDir = appContext.cacheDir,
            pathGuard = serverPathGuard,
            worldBackupManager = worldBackupManager,
            isServerActive = { serverId -> serverManager.isServerActive(serverId) },
            posixOps = AndroidPosixOps,
        )
    }

    val hostPriorityController: com.ishikawamodz.bedrockhost.service.HostPriorityController by lazy {
        com.ishikawamodz.bedrockhost.service.HostPriorityController(
            dndPolicyController = com.ishikawamodz.bedrockhost.service.AndroidDndPolicyController(appContext),
            governorRestoreFile = File(appContext.cacheDir, "governor_restore.txt"),
        )
    }

    val serverAutomationController: com.ishikawamodz.bedrockhost.service.ServerAutomationController by lazy {
        com.ishikawamodz.bedrockhost.service.ServerAutomationController(
            runHotBackup = { _, serverDir ->
                worldBackupManager.createHotBackup(serverDir, serverManager)
            },
            requestGracefulStop = {
                serverManager.stopServer()
            },
            logToConsole = { line ->
                serverManager.consoleBuffer.append(line, isErrorStream = false)
            },
        )
    }
}

class BedrockHostApplication : Application() {
    val appContainer: AppContainer by lazy { AppContainer(this) }
}
