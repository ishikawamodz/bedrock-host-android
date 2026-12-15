package com.ishikawamodz.bedrockhost.storage

import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import com.ishikawamodz.bedrockhost.data.InMemoryHostStateStore
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.runtime.JvmPosixOps
import com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch
import com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter
import com.ishikawamodz.bedrockhost.runtime.ServerLogLine
import com.ishikawamodz.bedrockhost.runtime.ServerStartRequest
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipFile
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

class WorldsAndProfileManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `lists worlds, switches active level-name, syncs active rename, and exports root-aligned mcworld`() = runTest {
        val root = tempFolder.newFolder("app-root")
        val serversRoot = File(root, "servers").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = serversRoot,
            nowEpochMs = { 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val server = repo.ensureDefaultServerIfEmpty().selectedServer!!
        val srvDir = repo.serverDirectory(server.id)
        File(srvDir, "server.properties").writeText("level-name=Bedrock level\nserver-port=19132\n")

        val worldA = File(srvDir, "worlds/Bedrock level").apply { mkdirs() }
        File(worldA, "level.dat").writeBytes(byteArrayOf(1, 2, 3, 4))
        File(worldA, "levelname.txt").writeText("§aMain Realm\n")
        File(worldA, "db").apply { mkdirs() }
        File(worldA, "db/CURRENT").writeText("MANIFEST-000001\n")

        val worldB = File(srvDir, "worlds/CreativeLab").apply { mkdirs() }
        File(worldB, "level.dat").writeBytes(byteArrayOf(9, 8, 7))
        File(worldB, "levelname.txt").writeText("Creative Lab\n")

        var running = false
        val guard = ServerPathGuard(
            serversRootDir = serversRoot,
            isServerActive = { id -> running && id == server.id },
        )
        val backupMgr = WorldBackupManager(
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val mgr = WorldsAndProfileManager(
            serverRepository = repo,
            cacheDir = cacheDir,
            pathGuard = guard,
            worldBackupManager = backupMgr,
            isServerActive = { id -> running && id == server.id },
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        val worlds = mgr.listWorlds(server.id).getOrThrow()
        assertEquals(2, worlds.size)
        assertTrue(worlds[0].isActive)
        assertEquals("Bedrock level", worlds[0].folderName)
        assertEquals("Main Realm", worlds[0].displayName)
        assertTrue(worlds[0].sizeBytes > 0L)

        // Set active world to CreativeLab
        mgr.setActiveWorld(server.id, "CreativeLab").getOrThrow()
        val propsAfterSwitch = ServerPropertiesStore.readFile(File(srvDir, "server.properties"))
        assertEquals("CreativeLab", propsAfterSwitch["level-name"])

        // Rename active world -> updates level-name in server.properties
        val renamed = mgr.renameWorld(server.id, "CreativeLab", "BuilderHub").getOrThrow()
        assertEquals("BuilderHub", renamed.folderName)
        assertTrue(renamed.isActive)
        assertEquals(
            "BuilderHub",
            ServerPropertiesStore.readFile(File(srvDir, "server.properties"))["level-name"],
        )

        // Export .mcworld -> level.dat MUST be at ZIP root, NOT worlds/Bedrock level/level.dat
        val mcworld = mgr.prepareWorldExportArchive(server.id, "Bedrock level").getOrThrow()
        try {
            val entries = ZipFile.builder().setFile(mcworld).get().use { zf ->
                zf.entries.toList().map { it.name }
            }
            assertTrue("level.dat must be at ZIP root: $entries", entries.contains("level.dat"))
            assertTrue("db/CURRENT must be at ZIP root: $entries", entries.contains("db/CURRENT"))
            assertFalse("Must NOT nest under worlds/: $entries", entries.any { it.startsWith("worlds/") })
        } finally {
            mcworld.delete()
        }

        // Duplicate & delete world
        val dup = mgr.duplicateWorld(server.id, "BuilderHub", "BuilderHub Backup").getOrThrow()
        assertTrue(File(srvDir, "worlds/BuilderHub Backup/level.dat").isFile)
        mgr.deleteWorld(server.id, dup.folderName).getOrThrow()
        assertFalse(File(srvDir, "worlds/BuilderHub Backup").exists())

        // Mutations blocked while running
        running = true
        assertTrue(mgr.setActiveWorld(server.id, "Bedrock level").isFailure)
        assertTrue(mgr.renameWorld(server.id, "BuilderHub", "X").isFailure)
        assertTrue(mgr.deleteWorld(server.id, "Bedrock level").isFailure)
    }

    @Test
    fun `prepareWorldExportArchive delegates to Hot Backup when running active world and strips worlds prefix`() =
        runTest {
            val root = tempFolder.newFolder("hot-export-root")
            val serversRoot = File(root, "servers").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = serversRoot,
                nowEpochMs = { 2_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val server = repo.ensureDefaultServerIfEmpty().selectedServer!!
            val srvDir = repo.serverDirectory(server.id)
            File(srvDir, "server.properties").writeText("level-name=LiveRealm\n")
            val dbDir = File(srvDir, "worlds/LiveRealm/db").apply { mkdirs() }
            File(srvDir, "worlds/LiveRealm/level.dat").writeBytes(byteArrayOf(7, 7, 7))
            File(dbDir, "000001.ldb").writeBytes("ABCDEFGH".toByteArray())

            val adapterState = MutableStateFlow<ServerState>(ServerState.Stopped)
            val logFlow = MutableSharedFlow<ServerLogLine>(extraBufferCapacity = 32)
            val commands = mutableListOf<String>()
            val adapter = object : ServerEngineAdapter {
                override val serverType = ServerType.BEDROCK_VANILLA
                override val state = adapterState
                override val logLines = logFlow
                override suspend fun start(request: ServerStartRequest): Result<Unit> {
                    adapterState.value = ServerState.Running(pid = 42L, startedAtEpochMs = 1L)
                    return Result.success(Unit)
                }
                override suspend fun stop(gracefulTimeoutMs: Long): Result<Unit> {
                    adapterState.value = ServerState.Stopped
                    return Result.success(Unit)
                }
                override suspend fun sendCommand(rawCommand: String): Result<Unit> {
                    commands += rawCommand
                    if (rawCommand == "save query") {
                        logFlow.tryEmit(ServerLogLine(1L, "Data saved. Files are now ready to be copied."))
                        logFlow.tryEmit(ServerLogLine(2L, "LiveRealm/db/000001.ldb:4"))
                    }
                    return Result.success(Unit)
                }
                override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                    Result.success(Unit)
                override fun isLiveLockedPath(relativePath: String) = false
            }
            val serverManager = ServerManager(adapter = adapter, ioDispatcher = Dispatchers.Unconfined)
            serverManager.startServer(server, srvDir.absolutePath)

            val guard = ServerPathGuard(
                serversRootDir = serversRoot,
                isServerActive = serverManager::isServerActive,
            )
            val backupMgr = WorldBackupManager(
                posixOps = JvmPosixOps(),
                hotSavePollIntervalMs = 50L,
                hotSaveQueryTimeoutMs = 3_000L,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val mgr = WorldsAndProfileManager(
                serverRepository = repo,
                cacheDir = cacheDir,
                pathGuard = guard,
                worldBackupManager = backupMgr,
                isServerActive = serverManager::isServerActive,
                posixOps = JvmPosixOps(),
                ioDispatcher = Dispatchers.Unconfined,
            )

            val mcworld = mgr.prepareWorldExportArchive(server.id, "LiveRealm", serverManager).getOrThrow()
            try {
                assertTrue(commands.contains("save hold"))
                assertTrue(commands.contains("save query"))
                assertTrue(commands.contains("save resume"))
                assertFalse(
                    "Live .mcworld export must NOT pollute <serverDir>/backups/",
                    File(srvDir, "backups").exists(),
                )

                ZipFile.builder().setFile(mcworld).get().use { zf ->
                    val names = zf.entries.toList().map { it.name }
                    assertTrue("level.dat at root: $names", names.contains("level.dat"))
                    assertTrue("db/000001.ldb at root: $names", names.contains("db/000001.ldb"))
                    assertFalse("Must strip worlds/LiveRealm/ prefix: $names", names.any { it.startsWith("worlds/") })
                    val ldbEntry = zf.getEntry("db/000001.ldb")
                    val bytes = zf.getInputStream(ldbEntry).readBytes()
                    assertEquals("ABCD", String(bytes, StandardCharsets.UTF_8))
                }
            } finally {
                mcworld.delete()
                serverManager.shutdown()
            }
        }

    @Test
    fun `duplicates and exports server profile excluding blocked files, and imports profile stripping blocked entries`() =
        runTest {
            val root = tempFolder.newFolder("profile-root")
            val serversRoot = File(root, "servers").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = serversRoot,
                nowEpochMs = { 3_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val server = repo.ensureDefaultServerIfEmpty().selectedServer!!
            val srvDir = repo.serverDirectory(server.id)
            File(srvDir, "server.properties").writeText("server-port=19200\nserver-portv6=19201\nlevel-name=SMP\n")
            File(srvDir, "worlds/SMP").apply { mkdirs() }
            File(srvDir, "worlds/SMP/level.dat").writeText("WORLD_DATA")
            File(srvDir, "keys").apply { mkdirs() }
            File(srvDir, "keys/private.pem").writeText("SECRET_KEY")
            File(srvDir, "bedrock_server").writeText("BINARY")
            File(srvDir, ".bedrockhost-version").writeText("1.26.70.3")

            val outside = tempFolder.newFile("outside.txt").apply { writeText("OUTSIDE") }
            Files.createSymbolicLink(File(srvDir, "link.txt").toPath(), outside.toPath())

            val guard = ServerPathGuard(serversRootDir = serversRoot)
            val mgr = WorldsAndProfileManager(
                serverRepository = repo,
                cacheDir = cacheDir,
                pathGuard = guard,
                worldBackupManager = WorldBackupManager(JvmPosixOps(), ioDispatcher = Dispatchers.Unconfined),
                posixOps = JvmPosixOps(),
                ioDispatcher = Dispatchers.Unconfined,
            )

            assertTrue(mgr.computeServerDiskUsageBytes(server.id) > 0L)

            // Duplicate profile excludes keys, bedrock_server, .bedrockhost-*, symlinks
            val dup = mgr.duplicateServerProfile(server.id, "SMP Clone").getOrThrow()
            val dupDir = repo.serverDirectory(dup.id)
            assertTrue(File(dupDir, "server.properties").isFile)
            assertTrue(File(dupDir, "worlds/SMP/level.dat").isFile)
            assertFalse(File(dupDir, "keys").exists())
            assertFalse(File(dupDir, "bedrock_server").exists())
            assertFalse(File(dupDir, ".bedrockhost-version").exists())
            assertFalse(File(dupDir, "link.txt").exists())

            // Export profile ZIP excludes keys, bedrock_server, .bedrockhost-*, symlinks
            val exportZip = mgr.prepareProfileExportZip(server.id).getOrThrow()
            try {
                val entryNames = ZipFile.builder().setFile(exportZip).get().use { zf ->
                    zf.entries.toList().map { it.name }
                }
                assertTrue(entryNames.contains("server.properties"))
                assertTrue(entryNames.contains("worlds/SMP/level.dat"))
                assertFalse(entryNames.any { it.startsWith("keys") })
                assertFalse(entryNames.any { it == "bedrock_server" })
                assertFalse(entryNames.any { it.contains(".bedrockhost-") })
                assertFalse(entryNames.any { it == "link.txt" })
            } finally {
                exportZip.delete()
            }

            // Craft an incoming profile ZIP containing blocked files and verify import strips them + seeds ports
            val incomingZip = File(cacheDir, "incoming_profile.zip")
            FileOutputStream(incomingZip).use { fos ->
                ZipArchiveOutputStream(fos).use { zos ->
                    val map = mapOf(
                        "server.properties" to "server-port=25565\nserver-portv6=25566\n",
                        "worlds/Imported/level.dat" to "DATA",
                        "keys/secret.pem" to "DO_NOT_IMPORT",
                        "bedrock_server" to "UNTRUSTED_ELF",
                        ".bedrockhost-version" to "9.9.9",
                    )
                    for ((k, v) in map) {
                        val b = v.toByteArray(StandardCharsets.UTF_8)
                        zos.putArchiveEntry(ZipArchiveEntry(k).apply { size = b.size.toLong() })
                        zos.write(b)
                        zos.closeArchiveEntry()
                    }
                    zos.finish()
                }
            }

            val imported = mgr.importServerProfileZip(incomingZip, "Imported Realm").getOrThrow()
            assertEquals("Imported Realm", imported.server.name)
            assertEquals(25565, imported.detectedIpv4Port)
            assertEquals(25566, imported.detectedIpv6Port)
            assertEquals(25565, imported.server.ipv4Port)
            assertEquals(25566, imported.server.ipv6Port)
            assertTrue(imported.strippedBlockedEntries >= 3)

            val importedDir = repo.serverDirectory(imported.server.id)
            assertTrue(File(importedDir, "worlds/Imported/level.dat").isFile)
            assertFalse(File(importedDir, "keys").exists())
            assertFalse(File(importedDir, "bedrock_server").exists())
            assertFalse(File(importedDir, ".bedrockhost-version").exists())
        }
}
