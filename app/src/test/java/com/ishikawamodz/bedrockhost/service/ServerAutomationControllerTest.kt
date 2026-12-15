package com.ishikawamodz.bedrockhost.service

import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.storage.BackupEntry
import com.ishikawamodz.bedrockhost.storage.BackupResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ServerAutomationControllerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleServer(): ServerInstance = ServerInstance(
        id = "srv-auto",
        name = "Automation SMP",
        createdAtEpochMs = 1_000L,
    )

    private fun runningState(
        server: ServerInstance,
        players: Set<String> = emptySet(),
    ): ServerRuntimeState = ServerRuntimeState(
        activeServer = server,
        serverState = ServerState.Running(
            pid = 100L,
            startedAtEpochMs = 1_000L,
            onlinePlayers = players.size,
            maxPlayers = 10,
        ),
        onlinePlayers = players,
    )

    @Test
    fun `does not start any timers when both automation intervals are zero`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = sampleServer()
        val serverDir = tempFolder.newFolder("srv-off")
        var backupCalls = 0
        var stopCalls = 0

        val controller = ServerAutomationController(
            runHotBackup = { _, _ ->
                backupCalls += 1
                error("should not run")
            },
            requestGracefulStop = { stopCalls += 1 },
            dispatcher = dispatcher,
        )

        controller.start(
            config = ServerAutomationConfig(
                serverId = server.id,
                serverDir = serverDir,
                scheduledHotBackupIntervalHours = 0,
                autoStopIdleMinutes = 0,
            ),
            initialRuntimeState = runningState(server),
        )
        assertFalse(controller.isActive)
        assertFalse(controller.isScheduledBackupActive)
        assertFalse(controller.isIdleCountdownActive)

        advanceTimeBy(24L * 3_600_000L)
        runCurrent()
        assertEquals(0, backupCalls)
        assertEquals(0, stopCalls)
    }

    @Test
    fun `scheduled hot backup runs only after player activity and skips when empty`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = sampleServer()
        val serverDir = tempFolder.newFolder("srv-sched")
        val logs = mutableListOf<String>()
        var backupCalls = 0
        var nowMs = 10_000L

        val controller = ServerAutomationController(
            runHotBackup = { _, dir ->
                backupCalls += 1
                val fakeFile = File(dir, "backups/backup-$backupCalls.zip")
                Result.success(
                    BackupResult(
                        entry = BackupEntry(
                            fileName = fakeFile.name,
                            file = fakeFile,
                            sizeBytes = 128L,
                            lastModifiedEpochMs = nowMs,
                            isPreUpgrade = false,
                        ),
                        isHotBackup = true,
                        filesBackedUp = 3,
                        prunedCount = 0,
                    ),
                )
            },
            requestGracefulStop = {},
            logToConsole = { logs += it },
            nowEpochMs = { nowMs },
            dispatcher = dispatcher,
        )

        controller.start(
            config = ServerAutomationConfig(
                serverId = server.id,
                serverDir = serverDir,
                scheduledHotBackupIntervalHours = 1,
                autoStopIdleMinutes = 0,
            ),
            initialRuntimeState = runningState(server, emptySet()),
        )
        assertTrue(controller.isScheduledBackupActive)
        assertFalse(controller.isIdleCountdownActive)

        // Hour 1: no players ever joined -> skipped
        advanceTimeBy(3_600_000L)
        runCurrent()
        assertEquals(0, backupCalls)
        assertTrue(logs.any { it.contains("Skipped scheduled hot backup (no player activity)") })

        // Player joins then leaves -> activity flag is set
        controller.onRuntimeStateChanged(runningState(server, setOf("Steve")))
        controller.onRuntimeStateChanged(runningState(server, emptySet()))

        // Hour 2: backup runs and resets flag since 0 players online
        nowMs = 20_000L
        advanceTimeBy(3_600_000L)
        runCurrent()
        assertEquals(1, backupCalls)
        assertEquals(20_000L, controller.lastBackupCompletedEpochMs)
        assertTrue(logs.any { it.contains("Scheduled hot backup saved: backup-1.zip") })

        // Hour 3: still 0 players -> skipped again
        val skipCountBefore = logs.count { it.contains("Skipped scheduled hot backup") }
        advanceTimeBy(3_600_000L)
        runCurrent()
        assertEquals(1, backupCalls)
        assertEquals(skipCountBefore + 1, logs.count { it.contains("Skipped scheduled hot backup") })

        controller.stop()
        assertFalse(controller.isActive)
    }

    @Test
    fun `idle auto-stop cancels on player join, restarts when empty, and triggers graceful stop on timeout`() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val server = sampleServer()
            val serverDir = tempFolder.newFolder("srv-idle")
            val logs = mutableListOf<String>()
            val stoppedServerIds = mutableListOf<String>()

            val controller = ServerAutomationController(
                runHotBackup = { _, _ -> error("not scheduled") },
                requestGracefulStop = { id -> stoppedServerIds += id },
                logToConsole = { logs += it },
                dispatcher = dispatcher,
            )

            controller.start(
                config = ServerAutomationConfig(
                    serverId = server.id,
                    serverDir = serverDir,
                    scheduledHotBackupIntervalHours = 0,
                    autoStopIdleMinutes = 15,
                ),
                initialRuntimeState = runningState(server, emptySet()),
            )
            assertTrue(controller.isIdleCountdownActive)

            // Advance 10 min (below 15 min) then player joins -> cancels countdown!
            advanceTimeBy(10L * 60_000L)
            runCurrent()
            assertTrue(stoppedServerIds.isEmpty())

            controller.onRuntimeStateChanged(runningState(server, setOf("Alex")))
            assertFalse(controller.isIdleCountdownActive)

            // Even after 30 min with Alex online, server must NOT stop
            advanceTimeBy(30L * 60_000L)
            runCurrent()
            assertTrue(stoppedServerIds.isEmpty())

            // Alex leaves -> fresh 15-minute idle countdown starts
            controller.onRuntimeStateChanged(runningState(server, emptySet()))
            assertTrue(controller.isIdleCountdownActive)

            advanceTimeBy(14L * 60_000L)
            runCurrent()
            assertTrue(stoppedServerIds.isEmpty())

            // Final minute elapses -> triggers graceful stop
            advanceTimeBy(1L * 60_000L)
            runCurrent()
            assertEquals(listOf(server.id), stoppedServerIds)
            assertTrue(logs.any { it.contains("Idle auto-stop triggered after 15 min with 0 players") })

            controller.stop()
        }
}
