package com.ishikawamodz.bedrockhost.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ishikawamodz.bedrockhost.bds.BdsVersionManager
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerType
import com.ishikawamodz.bedrockhost.network.PlayitTunnelMode
import com.ishikawamodz.bedrockhost.service.StdinCommandSanitizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.UUID

@Serializable
data class ConsoleMacro(
    val id: String,
    val label: String,
    val command: String,
)

val DEFAULT_CONSOLE_MACROS: List<ConsoleMacro> = listOf(
    ConsoleMacro(id = "macro-day", label = "Day", command = "time set day"),
    ConsoleMacro(id = "macro-clear-weather", label = "Clear Weather", command = "weather clear"),
    ConsoleMacro(id = "macro-list", label = "List", command = "list"),
    ConsoleMacro(id = "macro-reload", label = "Reload", command = "reload"),
    ConsoleMacro(id = "macro-save-query", label = "Save Query", command = "save query"),
)

object ConsoleMacroValidator {
    const val MAX_LABEL_LENGTH = 32
    const val MAX_MACROS = 32

    fun validate(label: String, command: String, id: String = UUID.randomUUID().toString()): Result<ConsoleMacro> {
        for (i in label.indices) {
            val c = label[i]
            if (c == '\n' || c == '\r' || c.isISOControl() || c == '\u2028' || c == '\u2029') {
                return Result.failure(
                    IllegalArgumentException("Macro label contains forbidden control character at index $i"),
                )
            }
        }
        val cleanLabel = label.trim()
        if (cleanLabel.isEmpty()) {
            return Result.failure(IllegalArgumentException("Macro label must not be blank"))
        }
        if (cleanLabel.length > MAX_LABEL_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Macro label must be 1–$MAX_LABEL_LENGTH characters"),
            )
        }
        val sanitizedCommand = StdinCommandSanitizer.sanitize(command).getOrElse {
            return Result.failure(it)
        }
        val cleanId = id.trim().ifEmpty { UUID.randomUUID().toString() }
        return Result.success(
            ConsoleMacro(
                id = cleanId,
                label = cleanLabel,
                command = sanitizedCommand,
            ),
        )
    }

    fun validateAll(macros: List<ConsoleMacro>): Result<List<ConsoleMacro>> {
        if (macros.size > MAX_MACROS) {
            return Result.failure(IllegalArgumentException("Maximum $MAX_MACROS macros allowed"))
        }
        val seenIds = hashSetOf<String>()
        val validated = ArrayList<ConsoleMacro>(macros.size)
        for (macro in macros) {
            val clean = validate(macro.label, macro.command, macro.id).getOrElse {
                return Result.failure(it)
            }
            val uniqueId = if (seenIds.add(clean.id)) clean.id else UUID.randomUUID().toString().also {
                seenIds.add(it)
            }
            validated += clean.copy(id = uniqueId)
        }
        return Result.success(validated)
    }
}

@Serializable
data class ServerSettings(
    val dynaCacheEnabled: Boolean = true,
    val dynarecPause: Boolean = false,
    val link2SymlinkEnabled: Boolean = true,
    val forceNoSeccomp: Boolean = false,
    val fixedUdpMappingEnabled: Boolean = false,
    val fixedUdpIpLiteral: String = "",
    val fixedUdpExternalRange: String = "",
    val fixedUdpInternalRange: String = "",
    val playitTunnelMode: PlayitTunnelMode = PlayitTunnelMode.NETHERNET_WITH_SIGNALING,
    val playitPublicAddress: String = "",
    val playitAssignedUdpRange: String = "",
    val autoStartPlayitOnBoot: Boolean = false,
    val publicAddressOverride: String = "",
    val lastKnownLanIpv4: String? = null,
    val scheduledHotBackupIntervalHours: Int = 0,
    val autoStopIdleMinutes: Int = 0,
    val customBox64Tuning: com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning =
        com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(),
)

@Serializable
data class HostStoreSnapshot(
    val servers: List<ServerInstance> = emptyList(),
    val selectedServerId: String? = null,
    val settingsByServerId: Map<String, ServerSettings> = emptyMap(),
    val sustainedPerformancePreferred: Boolean = false,
    val osChecklistCompleted: Set<String> = emptySet(),
    val lastBox64Version: String? = null,
    val lastSelfCheckOutput: String? = null,
    val lastSelfCheckSucceeded: Boolean? = null,
    val lastSelfCheckDegradedNoSeccomp: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val leanHostModeEnabled: Boolean = false,
    val autoOledOnServerStart: Boolean = false,
    val consoleMacros: List<ConsoleMacro> = DEFAULT_CONSOLE_MACROS,
    val focusPriorityModeEnabled: Boolean = false,
    val focusAutoDndEnabled: Boolean = false,
    val rootPriorityBoostEnabled: Boolean = false,
    val rootPinBigCoresEnabled: Boolean = true,
    val rootTrimBackgroundAppsEnabled: Boolean = false,
    val rootChrootEnabled: Boolean = false,
    val rootPerformanceGovernorEnabled: Boolean = false,
) {
    val selectedServer: ServerInstance?
        get() = servers.firstOrNull { it.id == selectedServerId } ?: servers.firstOrNull()

    fun settingsFor(serverId: String): ServerSettings {
        return settingsByServerId[serverId] ?: ServerSettings()
    }
}

interface HostStateStore {
    val data: Flow<HostStoreSnapshot>
    suspend fun update(transform: (HostStoreSnapshot) -> HostStoreSnapshot): HostStoreSnapshot
}

class InMemoryHostStateStore(
    initial: HostStoreSnapshot = HostStoreSnapshot(),
) : HostStateStore {
    private val mutex = Mutex()
    private val state = MutableStateFlow(initial)
    override val data: Flow<HostStoreSnapshot> = state

    override suspend fun update(
        transform: (HostStoreSnapshot) -> HostStoreSnapshot,
    ): HostStoreSnapshot = mutex.withLock {
        val next = transform(state.value)
        state.value = next
        next
    }
}

class DataStoreHostStateStore(
    private val dataStore: DataStore<Preferences>,
) : HostStateStore {

    internal companion object {
        private val KEY_SNAPSHOT_JSON = stringPreferencesKey("host_store_json_v1")
        internal val JSON = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            coerceInputValues = true
        }
    }

    override val data: Flow<HostStoreSnapshot> = dataStore.data
        .catch { err ->
            if (err is IOException) {
                emit(emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs ->
            val raw = prefs[KEY_SNAPSHOT_JSON] ?: return@map HostStoreSnapshot()
            runCatching { JSON.decodeFromString<HostStoreSnapshot>(raw) }
                .getOrDefault(HostStoreSnapshot())
        }

    override suspend fun update(
        transform: (HostStoreSnapshot) -> HostStoreSnapshot,
    ): HostStoreSnapshot {
        var updatedSnapshot = HostStoreSnapshot()
        dataStore.edit { prefs ->
            val current = prefs[KEY_SNAPSHOT_JSON]?.let { raw ->
                runCatching { JSON.decodeFromString<HostStoreSnapshot>(raw) }.getOrNull()
            } ?: HostStoreSnapshot()
            updatedSnapshot = transform(current)
            prefs[KEY_SNAPSHOT_JSON] = JSON.encodeToString(updatedSnapshot)
        }
        return updatedSnapshot
    }
}

/**
 * Multi-server instance & settings repository with strict directory containment under `filesDir/servers/`.
 */
class ServerRepository(
    private val store: HostStateStore,
    private val serversRootDir: File,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        private val SERVER_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")
        const val DEFAULT_SERVER_ID = "default-smp"
        const val DEFAULT_SERVER_NAME = "Bedrock SMP"
        const val MAX_SERVER_NAME_LENGTH = 48
    }

    private val mutex = Mutex()
    val snapshot: Flow<HostStoreSnapshot> = store.data

    fun serverDirectory(serverId: String): File {
        require(SERVER_ID_REGEX.matches(serverId)) { "Invalid serverId: '$serverId'" }
        val root = serversRootDir.canonicalFile
        val resolved = File(root, serverId).canonicalFile
        require(resolved.toPath().startsWith(root.toPath()) && resolved != root) {
            "Server directory escapes servers root: $serverId"
        }
        return resolved
    }

    suspend fun ensureDefaultServerIfEmpty(): HostStoreSnapshot = mutex.withLock {
        val current = store.data.first()
        if (current.servers.isNotEmpty()) {
            val selected = current.selectedServer
            if (selected != null) {
                withContext(ioDispatcher) {
                    serversRootDir.mkdirs()
                    serverDirectory(selected.id).mkdirs()
                }
            }
            if (current.selectedServerId != selected?.id && selected != null) {
                return@withLock store.update { it.copy(selectedServerId = selected.id) }
            }
            return@withLock current
        }

        val defaultInstance = ServerInstance(
            id = DEFAULT_SERVER_ID,
            name = DEFAULT_SERVER_NAME,
            type = ServerType.BEDROCK_VANILLA,
            createdAtEpochMs = nowEpochMs(),
        )
        withContext(ioDispatcher) {
            serversRootDir.mkdirs()
            serverDirectory(defaultInstance.id).mkdirs()
        }
        val detectedVersion = detectInstalledBdsVersion(defaultInstance.id)
        val initialInstance = if (detectedVersion != null) {
            defaultInstance.copy(serverVersion = detectedVersion)
        } else {
            defaultInstance
        }
        return@withLock store.update { snap ->
            if (snap.servers.isNotEmpty()) {
                snap
            } else {
                snap.copy(
                    servers = listOf(initialInstance),
                    selectedServerId = initialInstance.id,
                    settingsByServerId = snap.settingsByServerId + (initialInstance.id to ServerSettings()),
                )
            }
        }
    }

    suspend fun createServer(
        name: String,
        ipv4Port: Int = 19132,
        ipv6Port: Int = 19133,
        networkMode: NetworkMode = NetworkMode.LAN_ONLY,
        box64Preset: Box64Preset = Box64Preset.BALANCED,
    ): Result<ServerInstance> = mutex.withLock {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || cleanName.length > MAX_SERVER_NAME_LENGTH) {
            return@withLock Result.failure(
                IllegalArgumentException("Server name must be 1–$MAX_SERVER_NAME_LENGTH characters"),
            )
        }
        if (ipv4Port !in 1..65535 || ipv6Port !in 1..65535) {
            return@withLock Result.failure(IllegalArgumentException("Server ports must be between 1 and 65535"))
        }

        val id = buildUniqueServerId(cleanName)
        return@withLock try {
            val dir = withContext(ioDispatcher) {
                serversRootDir.mkdirs()
                serverDirectory(id).apply { mkdirs() }
            }
            check(dir.isDirectory) { "Failed to create server directory" }
            val created = ServerInstance(
                id = id,
                name = cleanName,
                type = ServerType.BEDROCK_VANILLA,
                ipv4Port = ipv4Port,
                ipv6Port = ipv6Port,
                networkMode = networkMode,
                box64Preset = box64Preset,
                createdAtEpochMs = nowEpochMs(),
            )
            store.update { snap ->
                snap.copy(
                    servers = snap.servers + created,
                    selectedServerId = created.id,
                    settingsByServerId = snap.settingsByServerId + (created.id to ServerSettings()),
                )
            }
            Result.success(created)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun selectServer(serverId: String): Result<Unit> = mutex.withLock {
        val snap = store.data.first()
        if (snap.servers.none { it.id == serverId }) {
            return@withLock Result.failure(IllegalArgumentException("Unknown server id: $serverId"))
        }
        withContext(ioDispatcher) {
            serverDirectory(serverId).mkdirs()
        }
        store.update { it.copy(selectedServerId = serverId) }
        Result.success(Unit)
    }

    suspend fun renameServer(serverId: String, newName: String): Result<ServerInstance> = mutex.withLock {
        val cleanName = newName.trim()
        if (cleanName.isEmpty() || cleanName.length > MAX_SERVER_NAME_LENGTH) {
            return@withLock Result.failure(
                IllegalArgumentException("Server name must be 1–$MAX_SERVER_NAME_LENGTH characters"),
            )
        }
        var updatedInstance: ServerInstance? = null
        store.update { snap ->
            val updatedList = snap.servers.map { item ->
                if (item.id == serverId) {
                    item.copy(name = cleanName).also { updatedInstance = it }
                } else {
                    item
                }
            }
            snap.copy(servers = updatedList)
        }
        val result = updatedInstance
            ?: return@withLock Result.failure(IllegalArgumentException("Unknown server id: $serverId"))
        Result.success(result)
    }

    suspend fun deleteServer(
        serverId: String,
        activeRunningServerId: String?,
    ): Result<Unit> = mutex.withLock {
        if (activeRunningServerId == serverId) {
            return@withLock Result.failure(
                IllegalStateException("Stop the server before deleting it"),
            )
        }
        val current = store.data.first()
        if (current.servers.none { it.id == serverId }) {
            return@withLock Result.failure(IllegalArgumentException("Unknown server id: $serverId"))
        }

        val dir = serverDirectory(serverId)
        withContext(ioDispatcher) {
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        }

        store.update { snap ->
            val remaining = snap.servers.filterNot { it.id == serverId }
            val nextSelected = if (snap.selectedServerId == serverId) {
                remaining.firstOrNull()?.id
            } else {
                snap.selectedServerId
            }
            snap.copy(
                servers = remaining,
                selectedServerId = nextSelected,
                settingsByServerId = snap.settingsByServerId - serverId,
            )
        }
        Result.success(Unit)
    }

    suspend fun updateServerInstance(
        serverId: String,
        transform: (ServerInstance) -> ServerInstance,
    ): Result<ServerInstance> = mutex.withLock {
        var updatedInstance: ServerInstance? = null
        store.update { snap ->
            val nextServers = snap.servers.map { item ->
                if (item.id == serverId) {
                    transform(item).also { updatedInstance = it }
                } else {
                    item
                }
            }
            snap.copy(servers = nextServers)
        }
        val result = updatedInstance
            ?: return@withLock Result.failure(IllegalArgumentException("Unknown server id: $serverId"))
        Result.success(result)
    }

    suspend fun updateServerSettings(
        serverId: String,
        transform: (ServerSettings) -> ServerSettings,
    ): Result<ServerSettings> = mutex.withLock {
        var updated: ServerSettings? = null
        store.update { snap ->
            val currentSettings = snap.settingsFor(serverId)
            val nextSettings = transform(currentSettings).also { updated = it }
            snap.copy(settingsByServerId = snap.settingsByServerId + (serverId to nextSettings))
        }
        Result.success(updated ?: ServerSettings())
    }

    suspend fun setSustainedPerformancePreferred(enabled: Boolean) {
        store.update { it.copy(sustainedPerformancePreferred = enabled) }
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        store.update { it.copy(onboardingCompleted = completed) }
    }

    suspend fun setLeanHostModeEnabled(enabled: Boolean) {
        store.update { it.copy(leanHostModeEnabled = enabled) }
    }

    suspend fun setAutoOledOnServerStart(enabled: Boolean) {
        store.update { it.copy(autoOledOnServerStart = enabled) }
    }

    suspend fun setFocusPriorityModeEnabled(enabled: Boolean) {
        store.update { it.copy(focusPriorityModeEnabled = enabled) }
    }

    suspend fun setFocusAutoDndEnabled(enabled: Boolean) {
        store.update { it.copy(focusAutoDndEnabled = enabled) }
    }

    suspend fun setRootPriorityBoostEnabled(enabled: Boolean) {
        store.update { it.copy(rootPriorityBoostEnabled = enabled) }
    }

    suspend fun setRootPinBigCoresEnabled(enabled: Boolean) {
        store.update { it.copy(rootPinBigCoresEnabled = enabled) }
    }

    suspend fun setRootTrimBackgroundAppsEnabled(enabled: Boolean) {
        store.update { it.copy(rootTrimBackgroundAppsEnabled = enabled) }
    }

    suspend fun setRootChrootEnabled(enabled: Boolean) {
        store.update { it.copy(rootChrootEnabled = enabled) }
    }

    suspend fun setRootPerformanceGovernorEnabled(enabled: Boolean) {
        store.update { it.copy(rootPerformanceGovernorEnabled = enabled) }
    }

    suspend fun saveConsoleMacros(macros: List<ConsoleMacro>): Result<List<ConsoleMacro>> {
        val validated = ConsoleMacroValidator.validateAll(macros).getOrElse {
            return Result.failure(it)
        }
        store.update { it.copy(consoleMacros = validated) }
        return Result.success(validated)
    }

    suspend fun resetConsoleMacros(): List<ConsoleMacro> {
        store.update { it.copy(consoleMacros = DEFAULT_CONSOLE_MACROS) }
        return DEFAULT_CONSOLE_MACROS
    }

    suspend fun toggleChecklistItem(itemId: String, completed: Boolean) {
        store.update { snap ->
            val next = if (completed) {
                snap.osChecklistCompleted + itemId
            } else {
                snap.osChecklistCompleted - itemId
            }
            snap.copy(osChecklistCompleted = next)
        }
    }

    suspend fun saveSelfCheckResult(
        box64Version: String?,
        output: String?,
        succeeded: Boolean,
        degradedNoSeccomp: Boolean,
    ) {
        store.update { snap ->
            snap.copy(
                lastBox64Version = box64Version,
                lastSelfCheckOutput = output,
                lastSelfCheckSucceeded = succeeded,
                lastSelfCheckDegradedNoSeccomp = degradedNoSeccomp,
            )
        }
    }

    suspend fun clearSelfCheckResult() {
        store.update { snap ->
            snap.copy(
                lastBox64Version = null,
                lastSelfCheckOutput = null,
                lastSelfCheckSucceeded = null,
                lastSelfCheckDegradedNoSeccomp = false,
            )
        }
    }

    suspend fun detectInstalledBdsVersion(serverId: String): String? = withContext(ioDispatcher) {
        val dir = serverDirectory(serverId)
        val binary = File(dir, "bedrock_server")
        if (!binary.isFile) return@withContext null
        val marker = File(dir, BdsVersionManager.VERSION_MARKER_FILE)
        val fromMarker = if (marker.isFile) {
            runCatching { marker.readText(StandardCharsets.UTF_8).trim() }.getOrNull()
        } else {
            null
        }
        fromMarker?.takeIf { it.isNotEmpty() } ?: "installed"
    }

    private fun buildUniqueServerId(name: String): String {
        val slug = name.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(24)
            .ifEmpty { "srv" }
        val suffix = UUID.randomUUID().toString().take(8)
        return "$slug-$suffix"
    }
}
