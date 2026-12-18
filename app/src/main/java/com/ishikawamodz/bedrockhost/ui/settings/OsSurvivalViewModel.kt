package com.ishikawamodz.bedrockhost.ui.settings

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.data.ServerSettings
import com.ishikawamodz.bedrockhost.runtime.ArtifactManifest
import com.ishikawamodz.bedrockhost.runtime.RuntimeProvisioner
import com.ishikawamodz.bedrockhost.service.HostPriorityController
import com.ishikawamodz.bedrockhost.service.ServerAutomationController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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

@Immutable
data class OsSurvivalUiState(
    val completedItems: Set<String> = emptySet(),
    val status: OsSurvivalStatus = OsSurvivalStatus(),
    val selectedServerName: String? = null,
    val leanHostModeEnabled: Boolean = false,
    val autoOledOnServerStart: Boolean = false,
    val sustainedPerformancePreferred: Boolean = false,
    val focusPriorityModeEnabled: Boolean = false,
    val focusAutoDndEnabled: Boolean = false,
    val rootPriorityBoostEnabled: Boolean = false,
    val rootPinBigCoresEnabled: Boolean = true,
    val rootTrimBackgroundAppsEnabled: Boolean = false,
    val rootPerformanceGovernorEnabled: Boolean = false,
    val isTestingRoot: Boolean = false,
    val rootProbeResult: Boolean? = null,
    val scheduledHotBackupIntervalHours: Int = 0,
    val autoStopIdleMinutes: Int = 0,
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

private data class RootProbeUiState(
    val isTestingRoot: Boolean = false,
    val rootProbeResult: Boolean? = null,
)

class OsSurvivalViewModel(
    private val serverRepository: ServerRepository,
    private val rootfsDir: File? = null,
    private val runtimeProvisioner: RuntimeProvisioner? = null,
    private val hostPriorityController: HostPriorityController? = null,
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
    private val rootProbeState = MutableStateFlow(RootProbeUiState())
    private val messages = Channel<String>(Channel.BUFFERED)
    val messageEvents: Flow<String> = messages.receiveAsFlow()

    val uiState: StateFlow<OsSurvivalUiState> = combine(
        serverRepository.snapshot,
        systemChecks,
        runtimeFootprint,
        rootProbeState,
    ) { snap, status, footprint, rootProbe ->
        val selected = snap.selectedServer
        val settings = selected?.let { snap.settingsFor(it.id) } ?: ServerSettings()
        val box64Summary = snap.lastBox64Version?.trim()?.takeIf { it.isNotEmpty() }
            ?: "Box64 ${ArtifactManifest.BOX64_VERSION}"
        OsSurvivalUiState(
            completedItems = snap.osChecklistCompleted,
            status = status,
            selectedServerName = selected?.name,
            leanHostModeEnabled = snap.leanHostModeEnabled,
            autoOledOnServerStart = snap.autoOledOnServerStart,
            sustainedPerformancePreferred = snap.sustainedPerformancePreferred,
            focusPriorityModeEnabled = snap.focusPriorityModeEnabled,
            focusAutoDndEnabled = snap.focusAutoDndEnabled,
            rootPriorityBoostEnabled = snap.rootPriorityBoostEnabled,
            rootPinBigCoresEnabled = snap.rootPinBigCoresEnabled,
            rootTrimBackgroundAppsEnabled = snap.rootTrimBackgroundAppsEnabled,
            rootPerformanceGovernorEnabled = snap.rootPerformanceGovernorEnabled,
            isTestingRoot = rootProbe.isTestingRoot,
            rootProbeResult = rootProbe.rootProbeResult,
            scheduledHotBackupIntervalHours = settings.scheduledHotBackupIntervalHours,
            autoStopIdleMinutes = settings.autoStopIdleMinutes,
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

    fun setFocusPriorityModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setFocusPriorityModeEnabled(enabled)
        }
    }

    fun setFocusAutoDndEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setFocusAutoDndEnabled(enabled)
        }
    }

    fun setRootPriorityBoostEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setRootPriorityBoostEnabled(enabled)
        }
    }

    fun setRootPinBigCoresEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setRootPinBigCoresEnabled(enabled)
        }
    }

    fun setRootTrimBackgroundAppsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setRootTrimBackgroundAppsEnabled(enabled)
        }
    }

    fun setRootPerformanceGovernorEnabled(enabled: Boolean) {
        viewModelScope.launch {
            serverRepository.setRootPerformanceGovernorEnabled(enabled)
        }
    }

    fun testRootAccess() {
        val controller = hostPriorityController ?: run {
            messages.trySend("Root probe unavailable")
            return
        }
        if (rootProbeState.value.isTestingRoot) return
        rootProbeState.update { it.copy(isTestingRoot = true) }
        viewModelScope.launch {
            val granted = runCatching { controller.probeRootAccess() }.getOrDefault(false)
            rootProbeState.value = RootProbeUiState(
                isTestingRoot = false,
                rootProbeResult = granted,
            )
            messages.trySend(
                if (granted) {
                    "Root (su) verified: uid=0"
                } else {
                    "Root access denied or su binary not found"
                },
            )
        }
    }

    fun setScheduledHotBackupIntervalHours(hours: Int) {
        if (hours !in ServerAutomationController.SCHEDULED_BACKUP_HOUR_PRESETS) return
        viewModelScope.launch {
            val server = serverRepository.snapshot.first().selectedServer ?: return@launch
            serverRepository.updateServerSettings(server.id) {
                it.copy(scheduledHotBackupIntervalHours = hours)
            }
        }
    }

    fun setAutoStopIdleMinutes(minutes: Int) {
        if (minutes !in ServerAutomationController.AUTO_STOP_IDLE_MINUTE_PRESETS) return
        viewModelScope.launch {
            val server = serverRepository.snapshot.first().selectedServer ?: return@launch
            serverRepository.updateServerSettings(server.id) {
                it.copy(autoStopIdleMinutes = minutes)
            }
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
        private val rootfsDir: File? = null,
        private val runtimeProvisioner: RuntimeProvisioner? = null,
        private val hostPriorityController: HostPriorityController? = null,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return OsSurvivalViewModel(
                serverRepository = serverRepository,
                rootfsDir = rootfsDir,
                runtimeProvisioner = runtimeProvisioner,
                hostPriorityController = hostPriorityController,
            ) as T
        }
    }
}
