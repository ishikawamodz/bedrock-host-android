package com.ishikawamodz.bedrockhost.ui.settings

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.runtime.ArtifactManifest
import com.ishikawamodz.bedrockhost.runtime.RuntimeProvisioner
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

@Immutable
data class OsSurvivalUiState(
    val completedItems: Set<String> = emptySet(),
    val status: OsSurvivalStatus = OsSurvivalStatus(),
    val leanHostModeEnabled: Boolean = false,
    val autoOledOnServerStart: Boolean = false,
    val sustainedPerformancePreferred: Boolean = false,
    val rootfsFootprintBytes: Long = 0L,
    val isRuntimeReady: Boolean = false,
    val box64VersionSummary: String = "Box64 ${ArtifactManifest.BOX64_VERSION}",
) {
    val batteryUnrestricted: Boolean get() = status.batteryUnrestricted
    val notificationsEnabled: Boolean get() = status.notificationsEnabled
}

private data class RuntimeFootprintState(
    val rootfsBytes: Long = 0L,
    val isRuntimeReady: Boolean = false,
)

class OsSurvivalViewModel(
    private val serverRepository: ServerRepository,
    private val rootfsDir: File? = null,
    private val runtimeProvisioner: RuntimeProvisioner? = null,
    private val systemChecker: (Context) -> OsSurvivalStatus = OsSurvivalChecker::check,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    companion object {
        const val ITEM_BATTERY = "battery_unrestricted"
        const val ITEM_RECENTS_LOCK = "lock_recents"
        const val ITEM_PPK = "disable_ppk"
        const val ITEM_SHIZUKU = "shizuku_optional"

        const val ADB_PPK_COMMAND =
            """adb shell "/system/bin/device_config set_sync_disabled_for_tests persistent; /system/bin/device_config put activity_manager max_phantom_processes 2147483647; settings put global settings_enable_monitor_phantom_procs false""""
        const val SHIZUKU_PPK_COMMAND =
            """/system/bin/device_config set_sync_disabled_for_tests persistent && /system/bin/device_config put activity_manager max_phantom_processes 2147483647 && settings put global settings_enable_monitor_phantom_procs false"""

        fun computeDirectorySize(dir: File?): Long {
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
    }

    private val systemChecks = MutableStateFlow(OsSurvivalStatus())
    private val runtimeFootprint = MutableStateFlow(RuntimeFootprintState())

    val uiState: StateFlow<OsSurvivalUiState> = combine(
        serverRepository.snapshot,
        systemChecks,
        runtimeFootprint,
    ) { snap, status, footprint ->
        val box64Summary = snap.lastBox64Version?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Box64 ${ArtifactManifest.BOX64_VERSION}"
        OsSurvivalUiState(
            completedItems = snap.osChecklistCompleted,
            status = status,
            leanHostModeEnabled = snap.leanHostModeEnabled,
            autoOledOnServerStart = snap.autoOledOnServerStart,
            sustainedPerformancePreferred = snap.sustainedPerformancePreferred,
            rootfsFootprintBytes = footprint.rootfsBytes,
            isRuntimeReady = footprint.isRuntimeReady,
            box64VersionSummary = box64Summary,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = OsSurvivalUiState(),
    )

    fun refreshSystemStatus(context: Context) {
        val status = systemChecker(context)
        systemChecks.value = status
        refreshRuntimeFootprint()
    }

    fun refreshRuntimeFootprint() {
        viewModelScope.launch {
            val (sizeBytes, ready) = withContext(ioDispatcher) {
                val bytes = computeDirectorySize(rootfsDir)
                val runtimeReady = runCatching { runtimeProvisioner?.isRuntimeReady() == true }
                    .getOrDefault(false)
                bytes to runtimeReady
            }
            runtimeFootprint.value = RuntimeFootprintState(
                rootfsBytes = sizeBytes,
                isRuntimeReady = ready,
            )
        }
    }

    fun toggleChecklistItem(itemId: String, completed: Boolean) {
        viewModelScope.launch {
            serverRepository.toggleChecklistItem(itemId, completed)
        }
    }

    fun setLeanHostModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setLeanHostModeEnabled(enabled)
        }
    }

    fun setAutoOledOnServerStart(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setAutoOledOnServerStart(enabled)
        }
    }

    fun setSustainedPerformancePreferred(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setSustainedPerformancePreferred(enabled)
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val rootfsDir: File? = null,
        private val runtimeProvisioner: RuntimeProvisioner? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return OsSurvivalViewModel(
                serverRepository = serverRepository,
                rootfsDir = rootfsDir,
                runtimeProvisioner = runtimeProvisioner,
            ) as T
        }
    }
}
