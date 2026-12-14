package com.ishikawamodz.bedrockhost.ui.settings

import android.content.Context
import android.os.PowerManager
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.service.ServerForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Immutable
data class OsSurvivalUiState(
    val completedItems: Set<String> = emptySet(),
    val batteryUnrestricted: Boolean = false,
    val notificationsEnabled: Boolean = true,
)

class OsSurvivalViewModel(
    private val serverRepository: ServerRepository,
) : ViewModel() {

    companion object {
        const val ITEM_BATTERY = "battery_unrestricted"
        const val ITEM_RECENTS_LOCK = "lock_recents"
        const val ITEM_PPK = "disable_ppk"
        const val ITEM_SHIZUKU = "shizuku_optional"

        const val ADB_PPK_COMMAND =
            """adb shell "/system/bin/device_config set_sync_disabled_for_tests persistent; /system/bin/device_config put activity_manager max_phantom_processes 2147483647""""
        const val SHIZUKU_PPK_COMMAND =
            """/system/bin/device_config set_sync_disabled_for_tests persistent && /system/bin/device_config put activity_manager max_phantom_processes 2147483647"""
    }

    private val systemChecks = MutableStateFlow(false to true)

    val uiState: StateFlow<OsSurvivalUiState> = combine(
        serverRepository.snapshot,
        systemChecks,
    ) { snap, (batteryOk, notificationsOk) ->
        OsSurvivalUiState(
            completedItems = snap.osChecklistCompleted,
            batteryUnrestricted = batteryOk,
            notificationsEnabled = notificationsOk,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = OsSurvivalUiState(),
    )

    fun refreshSystemStatus(context: Context) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        val notificationsEnabled = ServerForegroundService.areNotificationsEnabled(context)
        systemChecks.value = ignoringBattery to notificationsEnabled
        if (ignoringBattery) {
            viewModelScope.launch {
                serverRepository.toggleChecklistItem(ITEM_BATTERY, true)
            }
        }
    }

    fun toggleChecklistItem(itemId: String, completed: Boolean) {
        viewModelScope.launch {
            serverRepository.toggleChecklistItem(itemId, completed)
        }
    }

    class Factory(
        private val serverRepository: ServerRepository,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return OsSurvivalViewModel(serverRepository) as T
        }
    }
}
