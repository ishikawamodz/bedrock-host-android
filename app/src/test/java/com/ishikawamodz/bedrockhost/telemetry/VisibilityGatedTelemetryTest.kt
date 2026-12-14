package com.ishikawamodz.bedrockhost.telemetry

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class VisibilityGatedTelemetryTest {

    @Test
    fun `telemetry upstream flows do not subscribe until collected and unsubscribe immediately when collector cancels`() =
        runTest {
            val batterySubscribeCount = AtomicInteger(0)
            val batteryActiveCount = AtomicInteger(0)
            val memSubscribeCount = AtomicInteger(0)
            val memActiveCount = AtomicInteger(0)

            val batteryFlow = flow {
                batterySubscribeCount.incrementAndGet()
                batteryActiveCount.incrementAndGet()
                try {
                    emit(BatteryTelemetry(percent = 78, temperatureCelsius = 34.2f, isCharging = true))
                    awaitCancellation()
                } finally {
                    batteryActiveCount.decrementAndGet()
                }
            }

            val memFlow = flow {
                memSubscribeCount.incrementAndGet()
                memActiveCount.incrementAndGet()
                try {
                    emit(
                        MemoryStorageTelemetry(
                            totalRamBytes = 8_000_000_000L,
                            availableRamBytes = 3_500_000_000L,
                            freeStorageBytes = 20_000_000_000L,
                            totalStorageBytes = 128_000_000_000L,
                        ),
                    )
                    awaitCancellation()
                } finally {
                    memActiveCount.decrementAndGet()
                }
            }

            val source = VisibilityGatedTelemetrySource(
                batteryFlow = batteryFlow,
                memoryStorageFlow = memFlow,
                appHeapReader = { 64_000_000L to 512_000_000L },
            )

            val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
            try {
                val shared = source.telemetryStateFlow(scope)
                advanceUntilIdle()

                // Zero unseen polling before any collector attaches
                assertEquals(0, batterySubscribeCount.get())
                assertEquals(0, batteryActiveCount.get())
                assertEquals(0, memSubscribeCount.get())
                assertEquals(0, memActiveCount.get())

                // Simulate Dashboard visible in RESUMED
                val collected = mutableListOf<HardwareTelemetrySnapshot?>()
                val collectorJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                    shared.collect { collected += it }
                }
                advanceUntilIdle()

                assertEquals(1, batterySubscribeCount.get())
                assertEquals(1, batteryActiveCount.get())
                assertEquals(1, memSubscribeCount.get())
                assertEquals(1, memActiveCount.get())
                val latest = collected.lastOrNull()
                assertNotNull(latest)
                assertEquals(78, latest!!.battery?.percent)
                assertEquals(3_500_000_000L, latest.memoryStorage?.availableRamBytes)
                assertEquals(64_000_000L, latest.appHeapUsedBytes)

                // Navigate away / background / enter OLED mode -> stop collecting
                collectorJob.cancel()
                advanceUntilIdle()

                assertEquals(0, batteryActiveCount.get())
                assertEquals(0, memActiveCount.get())

                // Return to visible Dashboard -> re-subscribes cleanly
                val secondJob = launch(UnconfinedTestDispatcher(testScheduler)) {
                    shared.collect { }
                }
                advanceUntilIdle()
                assertEquals(2, batterySubscribeCount.get())
                assertEquals(1, batteryActiveCount.get())
                assertEquals(2, memSubscribeCount.get())
                assertEquals(1, memActiveCount.get())

                secondJob.cancel()
                advanceUntilIdle()
                assertEquals(0, batteryActiveCount.get())
                assertEquals(0, memActiveCount.get())
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `telemetry stays strictly read-only even at elevated battery temperatures`() = runTest {
        val hotBatteryFlow = flow {
            emit(BatteryTelemetry(percent = 12, temperatureCelsius = 58.5f, isCharging = false))
        }
        val memFlow = flow {
            emit(MemoryStorageTelemetry(1_000L, 500L, 2_000L, 4_000L))
        }
        val source = VisibilityGatedTelemetrySource(
            batteryFlow = hotBatteryFlow,
            memoryStorageFlow = memFlow,
            appHeapReader = { 10L to 100L },
        )
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        try {
            val shared = source.telemetryStateFlow(scope)
            val snapshots = mutableListOf<HardwareTelemetrySnapshot?>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                shared.collect { snapshots += it }
            }
            advanceUntilIdle()
            val last = snapshots.filterNotNull().lastOrNull()
            assertNotNull(last)
            assertTrue((last?.battery?.temperatureCelsius ?: 0f) > 55f)
            job.cancel()
        } finally {
            scope.cancel()
        }
    }
}
