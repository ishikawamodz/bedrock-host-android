package com.ishikawamodz.bedrockhost.ui.versions

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.bds.BdsCatalog
import com.ishikawamodz.bedrockhost.bds.BdsReleaseChannel
import com.ishikawamodz.bedrockhost.bds.BdsReleaseInfo
import com.ishikawamodz.bedrockhost.bds.BdsUpgradeResult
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
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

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
}

private data class VersionsLocalState(
    val installedVersion: String? = null,
    val channel: BdsReleaseChannel = BdsReleaseChannel.STABLE,
    val catalog: BdsCatalog? = null,
    val isLoadingCatalog: Boolean = false,
    val catalogError: String? = null,
    val installProgress: BdsInstallProgressUi? = null,
    val lastUpgradeResult: BdsUpgradeResult? = null,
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
        val isRunning = selected != null &&
            runtime.isRunningOrStarting &&
            runtime.activeServer?.id == selected.id
        VersionsUiState(
            selectedServer = selected,
            installedVersion = local.installedVersion ?: selected?.serverVersion?.takeIf { it.isNotBlank() },
            isSelectedServerRunning = isRunning,
            channel = local.channel,
            catalog = local.catalog,
            isLoadingCatalog = local.isLoadingCatalog,
            catalogError = local.catalogError,
            installProgress = local.installProgress,
            lastUpgradeResult = local.lastUpgradeResult,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = VersionsUiState(),
    )

    fun refresh(forceCatalogRefresh: Boolean = false) {
        viewModelScope.launch {
            val selected = uiState.value.selectedServer
            if (selected != null) {
                val detected = serverRepository.detectInstalledBdsVersion(selected.id)
                localState.value = localState.value.copy(installedVersion = detected)
            }
            if (forceCatalogRefresh || localState.value.catalog == null) {
                loadCatalogInternal()
            }
        }
    }

    fun selectChannel(channel: BdsReleaseChannel) {
        localState.value = localState.value.copy(channel = channel)
    }

    private suspend fun loadCatalogInternal() {
        localState.value = localState.value.copy(
            isLoadingCatalog = true,
            catalogError = null,
        )
        bdsVersionManager.fetchCatalog()
            .onSuccess { catalog ->
                localState.value = localState.value.copy(
                    catalog = catalog,
                    isLoadingCatalog = false,
                    catalogError = null,
                )
            }
            .onFailure { err ->
                localState.value = localState.value.copy(
                    isLoadingCatalog = false,
                    catalogError = err.message ?: "Failed to load BDS release catalog",
                )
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
            localState.value = localState.value.copy(
                installProgress = BdsInstallProgressUi(
                    version = release.version,
                    bytesRead = 0L,
                    totalBytes = null,
                ),
                lastUpgradeResult = null,
            )

            val result = bdsVersionManager.installOrUpgrade(
                downloadUrl = release.downloadUrl,
                serverDir = serverDir,
                box64CacheDir = box64CacheDir,
                expectedVersion = release.version,
                onProgress = { read, total ->
                    localState.value = localState.value.copy(
                        installProgress = BdsInstallProgressUi(
                            version = release.version,
                            bytesRead = read,
                            totalBytes = total,
                        ),
                    )
                },
            )

            result.onSuccess { upgradeRes ->
                val resolvedVersion = upgradeRes.installedVersion ?: release.version
                serverRepository.updateServerInstance(server.id) {
                    it.copy(serverVersion = resolvedVersion)
                }
                localState.value = localState.value.copy(
                    installedVersion = resolvedVersion,
                    installProgress = null,
                    lastUpgradeResult = upgradeRes,
                )
                messages.trySend("BDS $resolvedVersion ready in ${server.name}")
            }.onFailure { err ->
                localState.value = localState.value.copy(installProgress = null)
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
