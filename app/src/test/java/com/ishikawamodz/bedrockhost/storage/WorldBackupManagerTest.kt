package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import com.ishikawamodz.bedrockhost.runtime.ArchiveSecurityException
import com.ishikawamodz.bedrockhost.runtime.JvmPosixOps
import com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch
import com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter
import com.ishikawamodz.bedrockhost.runtime.ServerLogLine
import com.ishikawamodz.bedrockhost.runtime.ServerStartRequest
import com.ishikawamodz.bedrockhost.service.ConsoleRingBuffer
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class WorldBackupManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createWorldTree(serverDir: File): File {
        val worldDir = File(serverDir, "worlds/Bedrock level").apply { mkdirs() }
        val dbDir = File(worldDir, "db").apply { mkdirs() }
        File(worldDir, "level.dat").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(worldDir, "levelname.txt").writeText("Bedrock level\n")
        File(worldDir, "world_behavior_packs.json").writeText("[]\n")
        File(dbDir, "CURRENT").writeText("MANIFEST-000001\n")
        File(dbDir, "000003.log").writeBytes("0123456789EXTRA_APPENDED_AFTER_HOLD".toByteArray())
        return worldDir
    }

    private fun readZipEntryBytes(zipFile: File, entryName: String): ByteArray? {
        ZipFile.builder().setFile(zipFile).get().use { zf ->
            val entry = zf.getEntry(entryName) ?: return null
            return zf.getInputStream(entry).use { it.readBytes() }
        }
    }

    @Test
    fun `cold backup skips symlinks, prunes beyond 5 backups, and preserves pre-upgrade backups`() = runTest {
        val serverDir = tempFolder.newFolder("srv-cold")
        val worldDir = createWorldTree(serverDir)
        val outsideSecret = tempFolder.newFile("outside.txt").apply { writeText("do-not-zip") }
        Files.createSymbolicLink(File(worldDir, "leak.txt").toPath(), outsideSecret.toPath())

        // Pre-existing pre-upgrade backup must NEVER be pruned
        val backupsDir = File(serverDir, "backups").apply { mkdirs() }
        val preUpgrade = File(backupsDir, "pre-upgrade-20260101-000000.zip").apply {
            writeBytes(byteArrayOf(80, 75, 5, 6))
            setLastModified(1_000L)
        }

        var clockMs = 1_700_000_000_000L
        val manager = WorldBackupManager(
            posixOps = JvmPosixOps(),
            nowEpochMs = {
                clockMs += 10_000L
                clockMs
            },
            maxBackups = 5,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val createdNames = mutableListOf<String>()
        repeat(7) {
            val res = manager.createColdBackup(serverDir)
            assertTrue(res.isSuccess)
            val result = res.getOrThrow()
            assertFalse(result.isHotBackup)
            createdNames += result.entry.fileName
        }

        val backups = manager.listBackups(serverDir)
        val managed = backups.filter { !it.isPreUpgrade }
        assertEquals(5, managed.size)
        // Newest 5 kept, oldest 2 pruned
        assertEquals(createdNames.takeLast(5).reversed(), managed.map { it.fileName })
        assertTrue("pre-upgrade-*.zip must never be pruned", preUpgrade.exists())

        // Verify symlink was NOT zipped
        val latestZip = managed.first().file
        assertEquals(null, readZipEntryBytes(latestZip, "worlds/Bedrock level/leak.txt"))
        assertEquals(
            "Bedrock level\n",
            readZipEntryBytes(latestZip, "worlds/Bedrock level/levelname.txt")?.toString(StandardCharsets.UTF_8),
        )
    }

    @Test
    fun `hot backup runs save hold, polls save query, truncates copied files to exact manifest length, includes metadata, and sends save resume`() =
        runTest {
            val serverDir = tempFolder.newFolder("srv-hot")
            createWorldTree(serverDir)

            val sentCommands = mutableListOf<String>()
            val consoleBuffer = ConsoleRingBuffer()
            var queryAttempts = 0

            val fakeAdapter = object : ServerEngineAdapter {
                override val serverType = ServerType.BEDROCK_VANILLA
                override val state = MutableStateFlow<ServerState>(ServerState.Running(123L, 1L))
                override val logLines = MutableSharedFlow<ServerLogLine>()
                override suspend fun start(request: ServerStartRequest) = Result.success(Unit)
                override suspend fun stop(gracefulTimeoutMs: Long) = Result.success(Unit)
                override suspend fun sendCommand(rawCommand: String): Result<Unit> {
                    sentCommands += rawCommand
                    if (rawCommand == "save query") {
                        queryAttempts += 1
                        if (queryAttempts == 1) {
                            consoleBuffer.append("A previous save has not been completed.")
                        } else {
                            consoleBuffer.append("Data saved. Files are now ready to be copied.")
                            consoleBuffer.append(
                                "Bedrock level/db/000003.log:10, Bedrock level/db/CURRENT:16, Bedrock level/level.dat:4",
                            )
                        }
                    }
                    return Result.success(Unit)
                }

                override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                    Result.success(Unit)
                override fun isLiveLockedPath(relativePath: String) = false
            }

            val serverManager = ServerManager(
                adapter = fakeAdapter,
                consoleBuffer = consoleBuffer,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val backupManager = WorldBackupManager(
                posixOps = JvmPosixOps(),
                hotSaveQueryTimeoutMs = 5_000L,
                hotSavePollIntervalMs = 10L,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val res = backupManager.createHotBackup(serverDir, serverManager)
            assertTrue("Hot backup failed: ${res.exceptionOrNull()}", res.isSuccess)
            val result = res.getOrThrow()
            assertTrue(result.isHotBackup)

            // Verify exact command sequence: save hold -> save query... -> save resume
            assertEquals("save hold", sentCommands.first())
            assertTrue(sentCommands.count { it == "save query" } >= 2)
            assertEquals("save resume", sentCommands.last())

            // Verify 000003.log was truncated strictly to 10 bytes (excluding trailing data appended after hold)
            val logBytes = readZipEntryBytes(result.entry.file, "worlds/Bedrock level/db/000003.log")
            assertArrayEquals("0123456789".toByteArray(), logBytes)

            // Verify non-db metadata was also included
            val levelName = readZipEntryBytes(result.entry.file, "worlds/Bedrock level/levelname.txt")
                ?.toString(StandardCharsets.UTF_8)
            assertEquals("Bedrock level\n", levelName)
            val bpJson = readZipEntryBytes(result.entry.file, "worlds/Bedrock level/world_behavior_packs.json")
                ?.toString(StandardCharsets.UTF_8)
            assertEquals("[]\n", bpJson)

            serverManager.shutdown()
        }

    @Test
    fun `hot backup always sends save resume on timeout and on coroutine cancellation`() = runTest {
        val serverDir = tempFolder.newFolder("srv-hot-fail")
        createWorldTree(serverDir)

        // Case 1: timeout
        val timeoutCommands = mutableListOf<String>()
        val timeoutAdapter = object : ServerEngineAdapter {
            override val serverType = ServerType.BEDROCK_VANILLA
            override val state = MutableStateFlow<ServerState>(ServerState.Running(123L, 1L))
            override val logLines = MutableSharedFlow<ServerLogLine>()
            override suspend fun start(request: ServerStartRequest) = Result.success(Unit)
            override suspend fun stop(gracefulTimeoutMs: Long) = Result.success(Unit)
            override suspend fun sendCommand(rawCommand: String): Result<Unit> {
                timeoutCommands += rawCommand
                return Result.success(Unit)
            }
            override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                Result.success(Unit)
            override fun isLiveLockedPath(relativePath: String) = false
        }
        val timeoutManager = ServerManager(adapter = timeoutAdapter, ioDispatcher = Dispatchers.Unconfined)
        val backupManager = WorldBackupManager(
            posixOps = JvmPosixOps(),
            hotSaveQueryTimeoutMs = 60L,
            hotSavePollIntervalMs = 15L,
            ioDispatcher = Dispatchers.IO,
        )
        val timeoutRes = backupManager.createHotBackup(serverDir, timeoutManager)
        assertTrue(timeoutRes.isFailure)
        assertEquals("save hold", timeoutCommands.first())
        assertEquals("save resume", timeoutCommands.last())
        timeoutManager.shutdown()

        // Case 2: cancellation mid-backup MUST still invoke save resume via NonCancellable
        val cancelCommands = mutableListOf<String>()
        val querySent = CompletableDeferred<Unit>()
        val cancelAdapter = object : ServerEngineAdapter {
            override val serverType = ServerType.BEDROCK_VANILLA
            override val state = MutableStateFlow<ServerState>(ServerState.Running(124L, 1L))
            override val logLines = MutableSharedFlow<ServerLogLine>()
            override suspend fun start(request: ServerStartRequest) = Result.success(Unit)
            override suspend fun stop(gracefulTimeoutMs: Long) = Result.success(Unit)
            override suspend fun sendCommand(rawCommand: String): Result<Unit> {
                cancelCommands += rawCommand
                if (rawCommand == "save query") {
                    querySent.complete(Unit)
                }
                return Result.success(Unit)
            }
            override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                Result.success(Unit)
            override fun isLiveLockedPath(relativePath: String) = false
        }
        val cancelManager = ServerManager(adapter = cancelAdapter, ioDispatcher = Dispatchers.Unconfined)
        val longBackupManager = WorldBackupManager(
            posixOps = JvmPosixOps(),
            hotSaveQueryTimeoutMs = 10_000L,
            hotSavePollIntervalMs = 500L,
            ioDispatcher = Dispatchers.IO,
        )
        val job = launch(Dispatchers.IO) {
            longBackupManager.createHotBackup(serverDir, cancelManager)
        }
        querySent.await()
        job.cancel()
        job.join()
        assertTrue(cancelCommands.contains("save hold"))
        assertEquals("save resume", cancelCommands.last())
        cancelManager.shutdown()
    }

    @Test
    fun `restore rejects running server, rejects Zip Slip, and atomically restores worlds when stopped`() = runTest {
        val serverDir = tempFolder.newFolder("srv-restore")
        createWorldTree(serverDir)
        val backupManager = WorldBackupManager(
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        val backupRes = backupManager.createColdBackup(serverDir)
        assertTrue(backupRes.isSuccess)
        val backupName = backupRes.getOrThrow().entry.fileName

        // Mutate current world to verify restore reverts it
        File(serverDir, "worlds/Bedrock level/levelname.txt").writeText("CORRUPTED\n")

        // 1. Running server must be rejected
        val runningRestore = backupManager.restoreBackup(serverDir, backupName, isServerRunning = true)
        assertTrue(runningRestore.isFailure)
        assertEquals("CORRUPTED\n", File(serverDir, "worlds/Bedrock level/levelname.txt").readText())

        // 2. Malicious Zip Slip backup must be rejected without touching existing worlds/
        val evilZip = File(serverDir, "backups/evil.zip")
        ZipArchiveOutputStream(FileOutputStream(evilZip)).use { zos ->
            val e = ZipArchiveEntry("../escaped.txt")
            val data = "pwn".toByteArray()
            e.size = data.size.toLong()
            zos.putArchiveEntry(e)
            zos.write(data)
            zos.closeArchiveEntry()
        }
        val evilRes = backupManager.restoreBackup(serverDir, "evil.zip", isServerRunning = false)
        assertTrue(evilRes.isFailure)
        assertTrue(evilRes.exceptionOrNull() is ArchiveSecurityException)
        assertFalse(File(serverDir, "escaped.txt").exists())
        assertEquals("CORRUPTED\n", File(serverDir, "worlds/Bedrock level/levelname.txt").readText())

        // 3. Valid restore while stopped replaces worlds/ cleanly
        val okRestore = backupManager.restoreBackup(serverDir, backupName, isServerRunning = false)
        assertTrue(okRestore.isSuccess)
        assertEquals("Bedrock level\n", File(serverDir, "worlds/Bedrock level/levelname.txt").readText())
    }

    @Test
    fun `hotBackupMutex serializes concurrent hot backups and createHotWorldSnapshotToFile writes root-aligned zip with zero backups pollution`() =
        runTest {
            val serverDir = tempFolder.newFolder("srv-hot-mutex")
            createWorldTree(serverDir)
            // Add a second world to confirm createHotWorldSnapshotToFile writes ONLY the target world
            val otherWorld = File(serverDir, "worlds/OtherWorld").apply { mkdirs() }
            File(otherWorld, "level.dat").writeBytes(byteArrayOf(9, 9, 9))

            val commandLog = java.util.Collections.synchronizedList(mutableListOf<String>())
            val activeHoldCount = java.util.concurrent.atomic.AtomicInteger(0)
            val maxConcurrentHolds = java.util.concurrent.atomic.AtomicInteger(0)
            val consoleBuffer = ConsoleRingBuffer()

            val fakeAdapter = object : ServerEngineAdapter {
                override val serverType = ServerType.BEDROCK_VANILLA
                override val state = MutableStateFlow<ServerState>(ServerState.Running(200L, 1L))
                override val logLines = MutableSharedFlow<ServerLogLine>()
                override suspend fun start(request: ServerStartRequest) = Result.success(Unit)
                override suspend fun stop(gracefulTimeoutMs: Long) = Result.success(Unit)
                override suspend fun sendCommand(rawCommand: String): Result<Unit> {
                    commandLog += rawCommand
                    when (rawCommand) {
                        "save hold" -> {
                            val current = activeHoldCount.incrementAndGet()
                            maxConcurrentHolds.accumulateAndGet(current, ::maxOf)
                            kotlinx.coroutines.delay(40L)
                        }
                        "save query" -> {
                            consoleBuffer.append("Data saved. Files are now ready to be copied.")
                            consoleBuffer.append(
                                "Bedrock level/db/000003.log:10, Bedrock level/db/CURRENT:16, Bedrock level/level.dat:4, OtherWorld/level.dat:3",
                            )
                        }
                        "save resume" -> {
                            activeHoldCount.decrementAndGet()
                        }
                    }
                    return Result.success(Unit)
                }

                override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                    Result.success(Unit)
                override fun isLiveLockedPath(relativePath: String) = false
            }

            val serverManager = ServerManager(
                adapter = fakeAdapter,
                consoleBuffer = consoleBuffer,
                ioDispatcher = Dispatchers.IO,
            )
            val backupManager = WorldBackupManager(
                posixOps = JvmPosixOps(),
                hotSaveQueryTimeoutMs = 5_000L,
                hotSavePollIntervalMs = 15L,
                ioDispatcher = Dispatchers.IO,
            )

            // 1. Zero-pollution live snapshot writes root-aligned entries and NEVER touches <serverDir>/backups/
            val outputSnapshot = File(tempFolder.root, "live_export.mcworld")
            val snapRes = backupManager.createHotWorldSnapshotToFile(
                serverDir = serverDir,
                serverManager = serverManager,
                targetWorldFolderName = "Bedrock level",
                outputZipFile = outputSnapshot,
            )
            assertTrue("Snapshot failed: ${snapRes.exceptionOrNull()}", snapRes.isSuccess)
            assertTrue(snapRes.getOrThrow() >= 4)
            assertFalse(
                "createHotWorldSnapshotToFile must NOT create or pollute <serverDir>/backups/",
                File(serverDir, "backups").exists(),
            )
            assertArrayEquals(byteArrayOf(1, 2, 3, 4), readZipEntryBytes(outputSnapshot, "level.dat"))
            assertArrayEquals("0123456789".toByteArray(), readZipEntryBytes(outputSnapshot, "db/000003.log"))
            assertEquals(
                "Bedrock level\n",
                readZipEntryBytes(outputSnapshot, "levelname.txt")?.toString(StandardCharsets.UTF_8),
            )
            assertEquals(null, readZipEntryBytes(outputSnapshot, "worlds/Bedrock level/level.dat"))
            assertEquals(null, readZipEntryBytes(outputSnapshot, "OtherWorld/level.dat"))

            // 2. Concurrent hot backup + snapshot must strictly serialize via hotBackupMutex (never overlap hold/resume)
            commandLog.clear()
            maxConcurrentHolds.set(0)
            val secondSnapshot = File(tempFolder.root, "live_export_2.mcworld")
            val jobA = launch(Dispatchers.IO) {
                backupManager.createHotBackup(serverDir, serverManager).getOrThrow()
            }
            val jobB = launch(Dispatchers.IO) {
                backupManager.createHotWorldSnapshotToFile(
                    serverDir = serverDir,
                    serverManager = serverManager,
                    targetWorldFolderName = "Bedrock level",
                    outputZipFile = secondSnapshot,
                ).getOrThrow()
            }
            jobA.join()
            jobB.join()

            assertEquals("save hold/resume must never overlap concurrently", 1, maxConcurrentHolds.get())
            // Verify hold -> ... -> resume -> hold -> ... -> resume ordering
            var depth = 0
            for (cmd in commandLog) {
                if (cmd == "save hold") {
                    assertEquals("Nested save hold detected: $commandLog", 0, depth)
                    depth += 1
                } else if (cmd == "save resume") {
                    assertEquals("Unmatched save resume detected: $commandLog", 1, depth)
                    depth -= 1
                }
            }
            assertEquals(0, depth)

            serverManager.shutdown()
        }
}
