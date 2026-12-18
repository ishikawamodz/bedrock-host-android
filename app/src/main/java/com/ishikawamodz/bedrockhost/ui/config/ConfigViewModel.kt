package com.ishikawamodz.bedrockhost.ui.config

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.bds.GameplayQuickPreset
import com.ishikawamodz.bedrockhost.bds.PropertyDiffEntry
import com.ishikawamodz.bedrockhost.bds.PropertyLine
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesDocument
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.data.ServerSettings
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.CoroutineDispatcher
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
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.coroutines.cancellation.CancellationException

enum class ConfigSubSection(val label: String) {
    PROPERTIES("Properties"),
    FILES("Files"),
    ENGINE_BOX64("Engine"),
}

enum class ConfigEditorMode(val label: String) {
    VISUAL("Visual"),
    RAW("Raw"),
}

enum class ExecutionBackendBadge(val label: String) {
    PROOT("PRoot"),
    ROOT_ARMED("Root Armed"),
    ROOT_CHROOT("Root Chroot"),
    PROOT_FALLBACK("PRoot Fallback"),
}

fun resolveExecutionBackendBadge(
    rootChrootEnabled: Boolean,
    isRootChrootActive: Boolean,
    lastFallbackReason: String?,
): ExecutionBackendBadge = when {
    rootChrootEnabled && !lastFallbackReason.isNullOrBlank() -> ExecutionBackendBadge.PROOT_FALLBACK
    rootChrootEnabled && isRootChrootActive -> ExecutionBackendBadge.ROOT_CHROOT
    rootChrootEnabled -> ExecutionBackendBadge.ROOT_ARMED
    else -> ExecutionBackendBadge.PROOT
}

@Immutable
data class VanillaSafeDiffPreviewState(
    val visible: Boolean = false,
    val diffs: List<PropertyDiffEntry> = emptyList(),
    val cpuCores: Int = 1,
    val isRootChroot: Boolean = false,
)

@Immutable
data class ConfigUiState(
    val selectedServer: ServerInstance? = null,
    val serverSettings: ServerSettings = ServerSettings(),
    val isSelectedServerRunning: Boolean = false,
    val loadedForServerId: String? = null,
    val subSection: ConfigSubSection = ConfigSubSection.PROPERTIES,
    val editorMode: ConfigEditorMode = ConfigEditorMode.VISUAL,
    val document: ServerPropertiesDocument = ServerPropertiesDocument(),
    val rawText: String = "",
    val hasUnsavedChanges: Boolean = false,
    val stagedPresetHint: String? = null,
    val rawValidationError: String? = null,
    val vanillaSafePreview: VanillaSafeDiffPreviewState = VanillaSafeDiffPreviewState(),
    val dynaCacheSizeBytes: Long = 0L,
    val rootChrootEnabled: Boolean = false,
    val activeBackendLabel: String = ExecutionBackendBadge.PROOT.label,
    val backendBadge: ExecutionBackendBadge = ExecutionBackendBadge.PROOT,
    val isRootChrootActive: Boolean = false,
    val lastBackendFallbackReason: String? = null,
)

private data class ConfigLocalState(
    val loadedForServerId: String? = null,
    val subSection: ConfigSubSection = ConfigSubSection.PROPERTIES,
    val editorMode: ConfigEditorMode = ConfigEditorMode.VISUAL,
    val document: ServerPropertiesDocument = ServerPropertiesDocument(),
    val rawText: String = "",
    val hasUnsavedChanges: Boolean = false,
    val stagedPresetHint: String? = null,
    val rawValidationError: String? = null,
    val vanillaSafePreview: VanillaSafeDiffPreviewState = VanillaSafeDiffPreviewState(),
    val dynaCacheSizeBytes: Long = 0L,
)

class ConfigViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
    private val box64CacheDir: File? = null,
    private val onEngineFlagsChanged: (link2SymlinkEnabled: Boolean, forceNoSeccomp: Boolean) -> Unit = { _, _ -> },
    private val cpuCoresProvider: () -> Int = { Runtime.getRuntime().availableProcessors().coerceAtLeast(1) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val adaptiveRuntimeEngine: com.ishikawamodz.bedrockhost.runtime.AdaptiveRuntimeEngine? = null,
) : ViewModel() {

    private val localState = MutableStateFlow(ConfigLocalState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()
    private var loadJob: Job? = null

    init {
        viewModelScope.launch {
            var wasActive = serverManager.runtimeState.value.isRunningOrStarting
            serverManager.runtimeState.collect { runtime ->
                val isActive = runtime.isRunningOrStarting
                if (wasActive && runtime.serverState is ServerState.Stopped) {
                    refreshDynaCacheSize()
                }
                wasActive = isActive
            }
        }
    }

    val uiState: StateFlow<ConfigUiState> = combine(
        serverRepository.snapshot,
        serverManager.runtimeState,
        localState,
    ) { storeSnap, runtime, local ->
        val selected = storeSnap.selectedServer
        val settings = selected?.let { storeSnap.settingsFor(it.id) } ?: ServerSettings()
        val isRunning = selected != null &&
            runtime.isRunningOrStarting &&
            runtime.activeServer?.id == selected.id
        val isLoadedForSelected = selected != null && local.loadedForServerId == selected.id
        val rootChrootActive = if (runtime.isRunningOrStarting) {
            adaptiveRuntimeEngine?.isRootChrootActive == true
        } else {
            false
        }
        val effectiveFallbackReason = if (storeSnap.rootChrootEnabled) {
            adaptiveRuntimeEngine?.lastFallbackReason
        } else {
            null
        }
        val badge = resolveExecutionBackendBadge(
            rootChrootEnabled = storeSnap.rootChrootEnabled,
            isRootChrootActive = rootChrootActive,
            lastFallbackReason = effectiveFallbackReason,
        )
        ConfigUiState(
            selectedServer = selected,
            serverSettings = settings,
            isSelectedServerRunning = isRunning,
            loadedForServerId = local.loadedForServerId,
            subSection = local.subSection,
            editorMode = local.editorMode,
            document = if (isLoadedForSelected) local.document else ServerPropertiesDocument(),
            rawText = if (isLoadedForSelected) local.rawText else "",
            hasUnsavedChanges = if (isLoadedForSelected) local.hasUnsavedChanges else false,
            stagedPresetHint = if (isLoadedForSelected) local.stagedPresetHint else null,
            rawValidationError = if (isLoadedForSelected) local.rawValidationError else null,
            vanillaSafePreview = if (isLoadedForSelected) local.vanillaSafePreview else VanillaSafeDiffPreviewState(),
            dynaCacheSizeBytes = local.dynaCacheSizeBytes,
            rootChrootEnabled = storeSnap.rootChrootEnabled,
            activeBackendLabel = badge.label,
            backendBadge = badge,
            isRootChrootActive = rootChrootActive,
            lastBackendFallbackReason = effectiveFallbackReason,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ConfigUiState(),
    )

    fun loadForSelectedServer() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val server = serverRepository.snapshot.first().selectedServer ?: return@launch
            val (doc, cacheBytes) = withContext(ioDispatcher) {
                val propsFile = File(serverRepository.serverDirectory(server.id), "server.properties")
                val parsed = ServerPropertiesStore.readFile(propsFile)
                val size = computeDirSize(box64CacheDir)
                parsed to size
            }
            localState.update {
                it.copy(
                    loadedForServerId = server.id,
                    document = doc,
                    rawText = doc.serialize(),
                    hasUnsavedChanges = false,
                    stagedPresetHint = null,
                    rawValidationError = null,
                    vanillaSafePreview = VanillaSafeDiffPreviewState(),
                    dynaCacheSizeBytes = cacheBytes,
                )
            }
        }
    }

    fun selectSubSection(section: ConfigSubSection) {
        localState.update { it.copy(subSection = section) }
        if (section == ConfigSubSection.ENGINE_BOX64) {
            refreshDynaCacheSize()
        }
    }

    fun selectEditorMode(mode: ConfigEditorMode) {
        val current = localState.value
        if (current.editorMode == mode) return
        if (mode == ConfigEditorMode.RAW) {
            localState.update {
                it.copy(
                    editorMode = ConfigEditorMode.RAW,
                    rawText = it.document.serialize(),
                    rawValidationError = null,
                )
            }
        } else {
            val parsed = ServerPropertiesStore.parse(current.rawText)
            localState.update {
                it.copy(
                    editorMode = ConfigEditorMode.VISUAL,
                    document = parsed,
                    rawValidationError = null,
                )
            }
        }
    }

    fun updatePropertyValue(key: String, value: String) {
        if (value.contains('\n') || value.contains('\r')) return
        val selectedId = uiState.value.selectedServer?.id ?: return
        if (localState.value.loadedForServerId != selectedId) return
        val updatedDoc = localState.value.document.withProperty(key, value)
        localState.update {
            it.copy(
                document = updatedDoc,
                rawText = updatedDoc.serialize(),
                hasUnsavedChanges = true,
                rawValidationError = null,
            )
        }
    }

    fun addOrUpdateCustomProperty(key: String, value: String): Result<Unit> {
        val cleanKey = key.trim()
        val selectedId = uiState.value.selectedServer?.id
            ?: return Result.failure(IllegalStateException("No server selected"))
        if (localState.value.loadedForServerId != selectedId) {
            return Result.failure(IllegalStateException("Server config still loading"))
        }
        return runCatching {
            val updatedDoc = localState.value.document.withProperty(cleanKey, value)
            localState.update {
                it.copy(
                    document = updatedDoc,
                    rawText = updatedDoc.serialize(),
                    hasUnsavedChanges = true,
                )
            }
        }
    }

    fun updateRawText(raw: String) {
        val selectedId = uiState.value.selectedServer?.id ?: return
        if (localState.value.loadedForServerId != selectedId) return
        localState.update {
            it.copy(
                rawText = raw,
                hasUnsavedChanges = true,
                rawValidationError = null,
            )
        }
    }

    fun stageGameplayPreset(preset: GameplayQuickPreset) {
        val current = localState.value
        val selectedId = uiState.value.selectedServer?.id ?: return
        if (current.loadedForServerId != selectedId) return
        val baseDoc = if (current.editorMode == ConfigEditorMode.RAW) {
            ServerPropertiesStore.parse(current.rawText)
        } else {
            current.document
        }
        val updatedDoc = baseDoc.withProperties(ServerPropertiesStore.gameplayPresetOverrides(preset))
        localState.update {
            it.copy(
                document = updatedDoc,
                rawText = updatedDoc.serialize(),
                hasUnsavedChanges = true,
                stagedPresetHint = "${preset.displayName} preset staged — tap Save, then restart BDS",
                rawValidationError = null,
            )
        }
    }

    fun saveProperties() {
        val state = uiState.value
        val server = state.selectedServer ?: return
        if (localState.value.loadedForServerId != server.id) {
            messages.trySend("Reloading ${server.name} config; please retry")
            return
        }
        val docToSave = try {
            if (state.editorMode == ConfigEditorMode.RAW) {
                ServerPropertiesStore.parse(state.rawText)
            } else {
                state.document
            }
        } catch (t: Throwable) {
            localState.update {
                it.copy(rawValidationError = t.message ?: "Malformed properties text")
            }
            return
        }

        viewModelScope.launch {
            val writeResult = withContext(ioDispatcher) {
                runCatching {
                    val propsFile = File(serverRepository.serverDirectory(server.id), "server.properties")
                    val hadExisting = propsFile.isFile
                    ServerPropertiesStore.writeAtomicWithBackup(propsFile, docToSave)
                    hadExisting
                }
            }
            writeResult.onSuccess { backupCreated ->
                syncPortsToInstance(server.id, docToSave)
                localState.update { prev ->
                    if (prev.loadedForServerId == server.id) {
                        prev.copy(
                            document = docToSave,
                            rawText = docToSave.serialize(),
                            hasUnsavedChanges = false,
                            stagedPresetHint = null,
                            rawValidationError = null,
                        )
                    } else {
                        prev
                    }
                }
                messages.trySend(
                    if (backupCreated) {
                        "Saved server.properties • Safety copy kept as server.properties.bak"
                    } else {
                        "Saved server.properties"
                    },
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                messages.trySend(err.message ?: "Failed to save server.properties")
            }
        }
    }

    fun openVanillaSafePreview() {
        val current = localState.value
        val state = uiState.value
        val selectedId = state.selectedServer?.id
        if (selectedId != null && current.loadedForServerId != selectedId) return
        val baseDoc = if (current.editorMode == ConfigEditorMode.RAW) {
            ServerPropertiesStore.parse(current.rawText)
        } else {
            current.document
        }
        val cores = cpuCoresProvider().coerceAtLeast(1)
        val isRootChroot = state.rootChrootEnabled
        val diffs = ServerPropertiesStore.previewVanillaSafeOptimizations(
            document = baseDoc,
            cpuCores = cores,
            isRootChroot = isRootChroot,
        )
        localState.update {
            it.copy(
                vanillaSafePreview = VanillaSafeDiffPreviewState(
                    visible = true,
                    diffs = diffs,
                    cpuCores = cores,
                    isRootChroot = isRootChroot,
                ),
            )
        }
    }

    fun dismissVanillaSafePreview() {
        localState.update {
            it.copy(vanillaSafePreview = VanillaSafeDiffPreviewState(visible = false))
        }
    }

    fun confirmApplyVanillaSafe() {
        val state = uiState.value
        val server = state.selectedServer ?: return
        if (localState.value.loadedForServerId != server.id) {
            messages.trySend("Reloading ${server.name} config; please retry")
            return
        }
        val baseDoc = if (state.editorMode == ConfigEditorMode.RAW) {
            ServerPropertiesStore.parse(state.rawText)
        } else {
            state.document
        }
        val cores = state.vanillaSafePreview.cpuCores.coerceAtLeast(1)
        val isRootChroot = state.vanillaSafePreview.isRootChroot
        val (updatedDoc, appliedDiffs) = ServerPropertiesStore.applyVanillaSafeOptimizations(
            document = baseDoc,
            cpuCores = cores,
            isRootChroot = isRootChroot,
        )

        viewModelScope.launch {
            val writeResult = withContext(ioDispatcher) {
                runCatching {
                    val propsFile = File(serverRepository.serverDirectory(server.id), "server.properties")
                    ServerPropertiesStore.writeAtomicWithBackup(propsFile, updatedDoc)
                }
            }
            writeResult.onSuccess {
                syncPortsToInstance(server.id, updatedDoc)
                localState.update { prev ->
                    if (prev.loadedForServerId == server.id) {
                        prev.copy(
                            document = updatedDoc,
                            rawText = updatedDoc.serialize(),
                            hasUnsavedChanges = false,
                            stagedPresetHint = null,
                            vanillaSafePreview = VanillaSafeDiffPreviewState(visible = false),
                        )
                    } else {
                        prev.copy(vanillaSafePreview = VanillaSafeDiffPreviewState(visible = false))
                    }
                }
                messages.trySend(
                    if (appliedDiffs.isEmpty()) {
                        "server.properties already matches Vanilla-Safe settings"
                    } else {
                        "Applied Vanilla-Safe optimizations (${appliedDiffs.size} updated)"
                    },
                )
            }.onFailure { err ->
                if (err is CancellationException) throw err
                localState.update {
                    it.copy(vanillaSafePreview = VanillaSafeDiffPreviewState(visible = false))
                }
                messages.trySend(err.message ?: "Failed to save server.properties")
            }
        }
    }

    fun requestBox64Preset(preset: Box64Preset) {
        val server = uiState.value.selectedServer ?: return
        if (server.box64Preset == preset) return
        commitBox64Preset(server.id, preset)
    }

    private fun commitBox64Preset(serverId: String, preset: Box64Preset) {
        viewModelScope.launch {
            serverManager.clearRecoveryOverrides()
            serverRepository.updateServerInstance(serverId) {
                it.copy(box64Preset = preset)
            }
            val canWipe = !serverManager.runtimeState.value.isRunningOrStarting
            if (canWipe) {
                withContext(ioDispatcher) {
                    serverManager.wipeBox64Cache()
                }
                val size = withContext(ioDispatcher) { computeDirSize(box64CacheDir) }
                localState.update { it.copy(dynaCacheSizeBytes = size) }
                messages.trySend("Box64 preset set to ${preset.displayName} (DynaCache cleared)")
            } else {
                messages.trySend("Box64 preset set to ${preset.displayName} (applies on restart)")
            }
        }
    }

    fun updateCustomBox64Tuning(transform: (Box64CustomTuning) -> Box64CustomTuning) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            val previous = serverRepository.snapshot.first().settingsFor(server.id).customBox64Tuning
            val updated = runCatching { transform(previous) }.getOrElse { err ->
                messages.trySend(err.message ?: "Invalid DynaRec tuning value")
                return@launch
            }
            if (updated == previous) return@launch
            serverRepository.updateServerSettings(server.id) {
                it.copy(customBox64Tuning = updated)
            }
            val jitChanged = previous.affectsDynaCache(updated)
            val canWipe = !serverManager.runtimeState.value.isRunningOrStarting
            if (jitChanged && canWipe) {
                withContext(ioDispatcher) {
                    serverManager.wipeBox64Cache()
                }
                val size = withContext(ioDispatcher) { computeDirSize(box64CacheDir) }
                localState.update { it.copy(dynaCacheSizeBytes = size) }
                messages.trySend("DynaRec tuning updated (DynaCache cleared)")
            }
        }
    }

    fun resetCustomBox64Tuning() {
        updateCustomBox64Tuning { Box64CustomTuning() }
    }

    fun setRootChrootEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setRootChrootEnabled(enabled)
            adaptiveRuntimeEngine?.preferRootChroot = enabled
        }
    }

    fun setDynaCacheEnabled(enabled: Boolean) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(dynaCacheEnabled = enabled)
            }
        }
    }

    fun setDynarecPause(enabled: Boolean) {
        val server = uiState.value.selectedServer ?: return
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(dynarecPause = enabled)
            }
        }
    }

    fun setLink2SymlinkEnabled(enabled: Boolean) {
        val server = uiState.value.selectedServer ?: return
        val forceNoSeccomp = uiState.value.serverSettings.forceNoSeccomp
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(link2SymlinkEnabled = enabled)
            }
            onEngineFlagsChanged(enabled, forceNoSeccomp)
        }
    }

    fun setForceNoSeccomp(enabled: Boolean) {
        val server = uiState.value.selectedServer ?: return
        val link2Symlink = uiState.value.serverSettings.link2SymlinkEnabled
        viewModelScope.launch {
            serverRepository.updateServerSettings(server.id) {
                it.copy(forceNoSeccomp = enabled)
            }
            onEngineFlagsChanged(link2Symlink, enabled)
        }
    }

    fun clearDynaCache() {
        viewModelScope.launch {
            val cleared = withContext(ioDispatcher) {
                serverManager.wipeBox64Cache()
            }
            val size = withContext(ioDispatcher) { computeDirSize(box64CacheDir) }
            localState.update { it.copy(dynaCacheSizeBytes = size) }
            messages.trySend(
                if (cleared) "Box64 DynaCache cleared" else "Could not fully clear Box64 DynaCache",
            )
        }
    }

    fun refreshDynaCacheSize() {
        viewModelScope.launch {
            val size = withContext(ioDispatcher) { computeDirSize(box64CacheDir) }
            localState.update { it.copy(dynaCacheSizeBytes = size) }
        }
    }

    private suspend fun syncPortsToInstance(serverId: String, doc: ServerPropertiesDocument) {
        val v4 = doc["server-port"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
        val v6 = doc["server-portv6"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
        if (v4 != null || v6 != null) {
            serverRepository.updateServerInstance(serverId) { instance ->
                instance.copy(
                    ipv4Port = v4 ?: instance.ipv4Port,
                    ipv6Port = v6 ?: instance.ipv6Port,
                )
            }
        }
    }

    private fun computeDirSize(dir: File?): Long {
        if (dir == null || !dir.exists() || Files.isSymbolicLink(dir.toPath())) return 0L
        var total = 0L
        dir.walkTopDown()
            .onEnter { !Files.isSymbolicLink(it.toPath()) }
            .forEach { file ->
                if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    total += file.length().coerceAtLeast(0L)
                }
            }
        return total
    }

    fun orderedEditableEntries(doc: ServerPropertiesDocument): List<PropertyLine.Entry> {
        return doc.lines.filterIsInstance<PropertyLine.Entry>()
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val serverManager: ServerManager,
        private val box64CacheDir: File?,
        private val onEngineFlagsChanged: (Boolean, Boolean) -> Unit,
        private val adaptiveRuntimeEngine: com.ishikawamodz.bedrockhost.runtime.AdaptiveRuntimeEngine? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ConfigViewModel(
                serverRepository = serverRepository,
                serverManager = serverManager,
                box64CacheDir = box64CacheDir,
                onEngineFlagsChanged = onEngineFlagsChanged,
                adaptiveRuntimeEngine = adaptiveRuntimeEngine,
            ) as T
        }
    }
}
