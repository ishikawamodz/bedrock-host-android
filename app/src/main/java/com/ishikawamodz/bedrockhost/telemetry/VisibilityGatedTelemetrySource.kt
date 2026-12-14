package com.ishikawamodz.bedrockhost.telemetry

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

@Immutable
data class HardwareTelemetrySnapshot(
    val battery: BatteryTelemetry? = null,
    val memoryStorage: MemoryStorageTelemetry? = null,
    val appHeapUsedBytes: Long = 0L,
    val appHeapMaxBytes: Long = 0L,
)

/**
 * Visibility-gated telemetry Flow coordinator.
 *
 * Strictly shares cold hardware telemetry Flows using [SharingStarted.WhileSubscribed]
 * with zero stop timeout and zero replay expiration so BroadcastReceivers and polling loops
 * unregister immediately when the UI telemetry card leaves `RESUMED` or leaves composition.
 */
class VisibilityGatedTelemetrySource(
    private val batteryFlow: Flow<BatteryTelemetry>,
    private val memoryStorageFlow: Flow<MemoryStorageTelemetry>,
    private val appHeapReader: () -> Pair<Long, Long> = defaultAppHeapReader,
) {
    constructor(repository: DeviceTelemetryRepository) : this(
        batteryFlow = repository.observeBattery(),
        memoryStorageFlow = repository.observeMemoryAndStorage(),
    )

    fun telemetryStateFlow(scope: CoroutineScope): StateFlow<HardwareTelemetrySnapshot?> {
        val batteryOpt = batteryFlow
            .map<BatteryTelemetry, BatteryTelemetry?> { it }
            .onStart { emit(null) }
        val memOpt = memoryStorageFlow
            .map<MemoryStorageTelemetry, MemoryStorageTelemetry?> { it }
            .onStart { emit(null) }

        return combine(batteryOpt, memOpt) { battery, memory ->
            val (usedHeap, maxHeap) = appHeapReader()
            HardwareTelemetrySnapshot(
                battery = battery,
                memoryStorage = memory,
                appHeapUsedBytes = usedHeap.coerceAtLeast(0L),
                appHeapMaxBytes = maxHeap.coerceAtLeast(0L),
            )
        }.stateIn(
            scope = scope,
            started = SharingStarted.WhileSubscribed(
                stopTimeoutMillis = 0L,
                replayExpirationMillis = 0L,
            ),
            initialValue = null,
        )
    }

    companion object {
        val defaultAppHeapReader: () -> Pair<Long, Long> = {
            val rt = Runtime.getRuntime()
            val used = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
            val max = rt.maxMemory().coerceAtLeast(used)
            used to max
        }
    }
}
