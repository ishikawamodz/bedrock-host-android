package com.ishikawamodz.bedrockhost.ui.versions

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.bds.BdsCatalog
import com.ishikawamodz.bedrockhost.bds.BdsReleaseChannel
import com.ishikawamodz.bedrockhost.bds.BdsReleaseInfo
import com.ishikawamodz.bedrockhost.bds.BdsUpgradeResult
import com.ishikawamodz.bedrockhost.bds.BdsVersion
import com.ishikawamodz.bedrockhost.bds.BdsVersionManager
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.service.ServerManager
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
import java.io.File

enum class BdsUpdateStatus {
    NOT_INSTALLED,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    UNKNOWN_INSTALLED,
}

fun evaluateBdsUpdateStatus(
    installedVersion: String?,
    officialLatestVersion: String?,
): BdsUpdateStatus {
    val cleanInstalled = installedVersion?.trim()?.takeIf { it.isNotEmpty() }
        ?: return BdsUpdateStatus.NOT_INSTALLED
    val parsedInstalled = BdsVersion.parseOrNull(cleanInstalled)
        ?: return BdsUpdateStatus.UNKNOWN_INSTALLED
    val cleanLatest = officialLatestVersion?.trim()?.takeIf { it.isNotEmpty() }
        ?: return BdsUpdateStatus.UP_TO_DATE
    val parsedLatest = BdsVersion.parseOrNull(cleanLatest)
        ?: return BdsUpdateStatus.UP_TO_DATE
    return if (parsedLatest > parsedInstalled) {
        BdsUpdateStatus.UPDATE_AVAILABLE
    } else {
        BdsUpdateStatus.UP_TO_DATE
    }
}

@Immutable
data class BdsInstallProgressUi(
    val version: String,
    val bytesRead: Long,
    val totalBytes: Long?,
) {
    val fraction: Float?
        get() = if (totalBytes != null && totalBytes > 0L) {
            (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
        } else {
            null
        }
}

@Immutable
data class VersionsUiState(
    val selectedServer: ServerInstance? = null,
    val installedVersion: String? = null,
    val isSelectedServerRunning: Boolean = false,
    val channel: BdsReleaseChannel = BdsReleaseChannel.STABLE,
    val catalog: BdsCatalog? = null,
    val isLoadingCatalog: Boolean = false,
    val catalogError: String? = null,
    val installProgress: BdsInstallProgressUi? = null,
    val lastUpgradeResult: BdsUpgradeResult? = null,
    val selectedPickerVersion: String? = null,
) {
    val officialLatest: BdsReleaseInfo?
        get() = when (channel) {
            BdsReleaseChannel.STABLE -> catalog?.latestStable
            BdsReleaseChannel.PREVIEW -> catalog?.latestPreview
        }

    val versionsForChannel: List<BdsReleaseInfo>
        get() = when (channel) {
            BdsReleaseChannel.STABLE -> catalog?.stableVersions.orEmpty()
            BdsReleaseChannel.PREVIEW -> catalog?.previewVersions.orEmpty()
        }

    val selectedPickerRelease: BdsReleaseInfo?
        get() {
            val versions = versionsForChannel
            val explicit = selectedPickerVersion?.let { target ->
                versions.firstOrNull { it.version == target }
                    ?: officialLatest?.takeIf { it.version == target }
            }
            return explicit ?: officialLatest ?: versions.firstOrNull()
        }

    val updateStatus: BdsUpdateStatus
        get() = evaluateBdsUpdateStatus(
            installedVersion = installedVersion,
            officialLatestVersion = officialLatest?.version,
        )

    val isUpdateAvailable: Boolean
        get() = updateStatus == BdsUpdateStatus.UPDATE_AVAILABLE
}

private data class VersionsLocalState(
    val loadedForServerId: String? = null,
    val installedVersion: String? = null,
    val channel: BdsReleaseChannel = BdsReleaseChannel.STABLE,
    val catalog: BdsCatalog? = null,
    val isLoadingCatalog: Boolean = false,
    val catalogError: String? = null,
    val installProgress: BdsInstallProgressUi? = null,
    val lastUpgradeResult: BdsUpgradeResult? = null,
    val selectedPickerVersion: String? = null,
)

class VersionsViewModel(
    private val serverRepository: ServerRepository,
    private val serverManager: ServerManager,
    private val bdsVersionManager: BdsVersionManager,
    private val box64CacheDir: File,
) : ViewModel() {

    private val localState = MutableStateFlow(VersionsLocalState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()

    val uiState: StateFlow<VersionsUiState> = combine(
        serverRepository.snapshot,
        serverManager.runtimeState,
        localState,
    ) { storeSnap, runtime, local ->
        val selected = storeSnap.selectedServer
        val sameServer = selected != null && selected.id == local.loadedForServerId
        val isRunning = selected != null &&
            runtime.isRunningOrStarting &&
            runtime.activeServer?.id == selected.id
        val resolvedInstalled = if (sameServer) {
            local.installedVersion
        } else {
            selected?.serverVersion?.takeIf { it.isNotBlank() }
        }
        VersionsUiState(
            selectedServer = selected,
            installedVersion = resolvedInstalled,
            isSelectedServerRunning = isRunning,
            channel = local.channel,
            catalog = local.catalog,
            isLoadingCatalog = local.isLoadingCatalog,
            catalogError = local.catalogError,
            installProgress = local.installProgress,
            lastUpgradeResult = if (sameServer) local.lastUpgradeResult else null,
            selectedPickerVersion = if (sameServer) local.selectedPickerVersion else null,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = VersionsUiState(),
    )

    fun refresh(forceCatalogRefresh: Boolean = false) {
        viewModelScope.launch {
            val selected = serverRepository.snapshot.first().selectedServer
            if (selected != null) {
                val detected = serverRepository.detectInstalledBdsVersion(selected.id)
                localState.update { prev ->
                    val switched = prev.loadedForServerId != selected.id
                    prev.copy(
                        loadedForServerId = selected.id,
                        installedVersion = detected,
                        lastUpgradeResult = if (switched) null else prev.lastUpgradeResult,
                        selectedPickerVersion = if (switched) null else prev.selectedPickerVersion,
                    )
                }
            } else {
                localState.update {
                    it.copy(
                        loadedForServerId = null,
                        installedVersion = null,
                        lastUpgradeResult = null,
                        selectedPickerVersion = null,
                    )
                }
            }
            if (forceCatalogRefresh || localState.value.catalog == null) {
                loadCatalogInternal()
            }
        }
    }

    fun selectChannel(channel: BdsReleaseChannel) {
        localState.update {
            if (it.channel == channel) it else it.copy(channel = channel, selectedPickerVersion = null)
        }
    }

    fun selectPickerVersion(version: String) {
        localState.update { it.copy(selectedPickerVersion = version) }
    }

    fun dismissLastUpgradeResult() {
        localState.update { it.copy(lastUpgradeResult = null) }
    }

    private suspend fun loadCatalogInternal() {
        localState.update {
            it.copy(
                isLoadingCatalog = true,
                catalogError = null,
            )
        }
        bdsVersionManager.fetchCatalog()
            .onSuccess { catalog ->
                localState.update {
                    it.copy(
                        catalog = catalog,
                        isLoadingCatalog = false,
                        catalogError = null,
                    )
                }
            }
            .onFailure { err ->
                localState.update {
                    it.copy(
                        isLoadingCatalog = false,
                        catalogError = err.message ?: "Failed to load BDS release catalog",
                    )
                }
            }
    }

    fun installOrUpgrade(release: BdsReleaseInfo) {
        val state = uiState.value
        val server = state.selectedServer ?: return
        if (state.isSelectedServerRunning) {
            messages.trySend("Stop ${server.name} before installing or upgrading BDS")
            return
        }
        if (state.installProgress != null) return

        viewModelScope.launch {
            val serverDir = serverRepository.serverDirectory(server.id)
            localState.update {
                it.copy(
                    loadedForServerId = server.id,
                    installProgress = BdsInstallProgressUi(
                        version = release.version,
                        bytesRead = 0L,
                        totalBytes = null,
                    ),
                    lastUpgradeResult = null,
                )
            }

            val freshOverrides = mapOf(
                "server-name" to server.name,
                "server-port" to server.ipv4Port.toString(),
                "server-portv6" to server.ipv6Port.toString(),
            )
            val result = bdsVersionManager.installOrUpgrade(
                downloadUrl = release.downloadUrl,
                serverDir = serverDir,
                box64CacheDir = box64CacheDir,
                expectedVersion = release.version,
                freshInstallOverrides = freshOverrides,
                onProgress = { read, total ->
                    localState.update {
                        it.copy(
                            installProgress = BdsInstallProgressUi(
                                version = release.version,
                                bytesRead = read,
                                totalBytes = total,
                            ),
                        )
                    }
                },
            )

            result.onSuccess { upgradeRes ->
                val resolvedVersion = upgradeRes.installedVersion ?: release.version
                serverRepository.updateServerInstance(server.id) {
                    it.copy(serverVersion = resolvedVersion)
                }
                localState.update { prev ->
                    prev.copy(
                        loadedForServerId = if (prev.loadedForServerId == null) server.id else prev.loadedForServerId,
                        installedVersion = if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                            resolvedVersion
                        } else {
                            prev.installedVersion
                        },
                        installProgress = null,
                        lastUpgradeResult = if (prev.loadedForServerId == null || prev.loadedForServerId == server.id) {
                            upgradeRes
                        } else {
                            prev.lastUpgradeResult
                        },
                    )
                }
                messages.trySend("BDS $resolvedVersion ready in ${server.name}")
            }.onFailure { err ->
                localState.update { it.copy(installProgress = null) }
                messages.trySend(err.message ?: "BDS install failed")
            }
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val serverManager: ServerManager,
        private val bdsVersionManager: BdsVersionManager,
        private val box64CacheDir: File,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return VersionsViewModel(
                serverRepository = serverRepository,
                serverManager = serverManager,
                bdsVersionManager = bdsVersionManager,
                box64CacheDir = box64CacheDir,
            ) as T
        }
    }
}
