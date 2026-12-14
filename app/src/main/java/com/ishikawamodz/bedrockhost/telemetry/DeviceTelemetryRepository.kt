package com.ishikawamodz.bedrockhost.telemetry

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File

data class BatteryTelemetry(
    val percent: Int,
    val temperatureCelsius: Float,
    val isCharging: Boolean,
)

data class MemoryStorageTelemetry(
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val freeStorageBytes: Long,
    val totalStorageBytes: Long,
)

/**
 * Strictly read-only hardware telemetry repository.
 *
 * Rules (`GEMINI.md`):
 * - NEVER shuts down or throttles the server based on temperature.
 * - Exposes cold [Flow]s only; UI should collect using
 *   `SharingStarted.WhileSubscribed(0)` + `collectAsStateWithLifecycle(Lifecycle.State.RESUMED)`.
 * - NEVER collected in `Application` or `ServerForegroundService`.
 * - For `ACTION_BATTERY_CHANGED` (framework-protected sticky broadcast), uses
 *   `ContextCompat.RECEIVER_EXPORTED` on API 33+ because Android 15+ OEM builds
 *   (e.g., Xiaomi) drop protected battery broadcasts on `RECEIVER_NOT_EXPORTED`.
 */
class DeviceTelemetryRepository(
    private val context: Context,
    private val storageDir: File = context.filesDir,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    companion object {
        fun parseBatteryExtras(
            level: Int,
            scale: Int,
            temperatureTenthsC: Int,
            status: Int,
            plugged: Int,
        ): BatteryTelemetry {
            val pct = if (level >= 0 && scale > 0) {
                ((level * 100f) / scale.toFloat()).toInt().coerceIn(0, 100)
            } else {
                0
            }
            val tempC = (temperatureTenthsC / 10f).coerceAtLeast(0f)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL ||
                plugged > 0
            return BatteryTelemetry(
                percent = pct,
                temperatureCelsius = tempC,
                isCharging = charging,
            )
        }

        internal fun parseBatteryIntent(intent: Intent?): BatteryTelemetry? {
            if (intent == null) return null
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            return parseBatteryExtras(level, scale, temp, status, plugged)
        }
    }

    fun observeBattery(): Flow<BatteryTelemetry> = callbackFlow {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val initial = runCatching {
            ContextCompat.registerReceiver(
                context,
                null,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
        }.getOrNull()
        parseBatteryIntent(initial)?.let { trySend(it) }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_BATTERY_CHANGED) return
                parseBatteryIntent(intent)?.let { trySend(it) }
            }
        }

        // System-protected sticky broadcast: must NOT use RECEIVER_NOT_EXPORTED on Android 15+ OEM builds.
        ContextCompat.registerReceiver(
            context,
            receiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )

        awaitClose {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    fun observeMemoryAndStorage(sampleIntervalMs: Long = 5_000L): Flow<MemoryStorageTelemetry> = flow {
        while (currentCoroutineContext().isActive) {
            emit(readMemoryAndStorageSync())
            delay(sampleIntervalMs.coerceAtLeast(1_000L))
        }
    }.flowOn(ioDispatcher)

    suspend fun snapshotMemoryAndStorage(): MemoryStorageTelemetry = withContext(ioDispatcher) {
        readMemoryAndStorageSync()
    }

    private fun readMemoryAndStorageSync(): MemoryStorageTelemetry {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        return MemoryStorageTelemetry(
            totalRamBytes = memInfo.totalMem.coerceAtLeast(0L),
            availableRamBytes = memInfo.availMem.coerceAtLeast(0L),
            freeStorageBytes = storageDir.usableSpace.coerceAtLeast(0L),
            totalStorageBytes = storageDir.totalSpace.coerceAtLeast(0L),
        )
    }
}
