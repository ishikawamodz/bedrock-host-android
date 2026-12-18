package com.ishikawamodz.bedrockhost.ui.config

import com.ishikawamodz.bedrockhost.bds.PropertyDiffEntry
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import com.ishikawamodz.bedrockhost.data.InMemoryHostStateStore
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch
import com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter
import com.ishikawamodz.bedrockhost.runtime.ServerLogLine
import com.ishikawamodz.bedrockhost.runtime.ServerStartRequest
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ConfigAndPresetGateTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createFakeManager(cacheDir: File): ServerManager {
        val adapter = object : ServerEngineAdapter {
            override val serverType = ServerType.BEDROCK_VANILLA
            override val state = MutableStateFlow<ServerState>(ServerState.Stopped)
            override val logLines = MutableSharedFlow<ServerLogLine>()
            override suspend fun start(request: ServerStartRequest) = Result.success(Unit)
            override suspend fun stop(gracefulTimeoutMs: Long) = Result.success(Unit)
            override suspend fun sendCommand(rawCommand: String) = Result.success(Unit)
            override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                Result.success(Unit)
            override fun isLiveLockedPath(relativePath: String) = false
        }
        return ServerManager(
            adapter = adapter,
            box64CacheDir = cacheDir,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun `Vanilla-Safe diff preview computes diffs without mutating file until confirmed`() = runTest {
        val serversRoot = tempFolder.newFolder("servers")
        val cacheDir = tempFolder.newFolder("box64_cache")
        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = serversRoot,
            nowEpochMs = { 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val snap = repo.ensureDefaultServerIfEmpty()
        val server = snap.selectedServer!!
        val propsFile = File(repo.serverDirectory(server.id), "server.properties")
        val originalText = """
            # Preserve this comment
            server-name=Test World
            compression-algorithm=zlib
            compression-threshold=1
            max-threads=8
            content-log-file-enabled=true
        """.trimIndent() + "\n"
        propsFile.writeText(originalText)

        val manager = createFakeManager(cacheDir)
        val vm = ConfigViewModel(
            serverRepository = repo,
            serverManager = manager,
            box64CacheDir = cacheDir,
            cpuCoresProvider = { 8 },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
        vm.loadForSelectedServer()
        advanceUntilIdle()

        // Open preview -> exact diffs calculated, file untouched
        vm.openVanillaSafePreview()
        advanceUntilIdle()
        val preview = vm.uiState.value.vanillaSafePreview
        assertTrue(preview.visible)
        assertEquals(8, preview.cpuCores)
        assertEquals(
            listOf(
                PropertyDiffEntry("compression-algorithm", "zlib", "snappy"),
                PropertyDiffEntry("compression-threshold", "1", "256"),
                PropertyDiffEntry("max-threads", "8", "4"),
                PropertyDiffEntry("content-log-file-enabled", "true", "false"),
            ),
            preview.diffs,
        )
        assertEquals(originalText, propsFile.readText())
        assertEquals("zlib", vm.uiState.value.document["compression-algorithm"])

        // Dismiss -> file still untouched
        vm.dismissVanillaSafePreview()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.vanillaSafePreview.visible)
        assertEquals(originalText, propsFile.readText())

        // Re-open & confirm -> atomic write & comments preserved
        vm.openVanillaSafePreview()
        vm.confirmApplyVanillaSafe()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.vanillaSafePreview.visible)

        val savedDoc = ServerPropertiesStore.readFile(propsFile)
        assertEquals("snappy", savedDoc["compression-algorithm"])
        assertEquals("256", savedDoc["compression-threshold"])
        assertEquals("4", savedDoc["max-threads"])
        assertEquals("false", savedDoc["content-log-file-enabled"])
        assertEquals("Test World", savedDoc["server-name"])
        assertTrue(propsFile.readText().contains("# Preserve this comment"))

        // Subsequent preview reports zero diffs under PRoot
        vm.openVanillaSafePreview()
        assertTrue(vm.uiState.value.vanillaSafePreview.diffs.isEmpty())

        // Enabling Root Chroot updates Vanilla-Safe recommendation to max-threads=6 on 8 cores
        vm.setRootChrootEnabled(true)
        advanceUntilIdle()
        vm.openVanillaSafePreview()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.vanillaSafePreview.isRootChroot)
        assertEquals(
            listOf(PropertyDiffEntry("max-threads", "4", "6")),
            vm.uiState.value.vanillaSafePreview.diffs,
        )

        collectJob.cancel()
        manager.shutdown()
    }

    @Test
    fun `Box64Preset switches immediately between Default and Safe and Clear DynaCache empties cache`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-preset")
        val cacheDir = tempFolder.newFolder("box64_cache_preset")
        val staleCacheFile = File(cacheDir, "block_01.bin").apply { writeText("cached") }

        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = serversRoot,
            nowEpochMs = { 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        repo.ensureDefaultServerIfEmpty()
        val manager = createFakeManager(cacheDir)
        val vm = ConfigViewModel(
            serverRepository = repo,
            serverManager = manager,
            box64CacheDir = cacheDir,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
        vm.loadForSelectedServer()
        advanceUntilIdle()

        assertEquals(Box64Preset.BALANCED, vm.uiState.value.selectedServer?.box64Preset)
        assertEquals("Default", vm.uiState.value.selectedServer?.box64Preset?.displayName)

        // Switching to PERFORMANCE commits immediately AND clears DynaCache while stopped
        assertTrue(staleCacheFile.exists())
        vm.requestBox64Preset(Box64Preset.PERFORMANCE)
        advanceUntilIdle()
        assertEquals(Box64Preset.PERFORMANCE, repo.snapshot.first().selectedServer?.box64Preset)
        assertEquals(Box64Preset.PERFORMANCE, vm.uiState.value.selectedServer?.box64Preset)
        assertFalse("Switching presets while stopped must clear stale DynaCache", staleCacheFile.exists())
        assertEquals(0L, vm.uiState.value.dynaCacheSizeBytes)

        // Switching to SAFE commits immediately without dialog gate
        vm.requestBox64Preset(Box64Preset.SAFE)
        advanceUntilIdle()
        assertEquals(Box64Preset.SAFE, repo.snapshot.first().selectedServer?.box64Preset)
        assertEquals(Box64Preset.SAFE, vm.uiState.value.selectedServer?.box64Preset)

        // Switching back to BALANCED ("Default") commits immediately
        vm.requestBox64Preset(Box64Preset.BALANCED)
        advanceUntilIdle()
        assertEquals(Box64Preset.BALANCED, repo.snapshot.first().selectedServer?.box64Preset)
        assertEquals(Box64Preset.BALANCED, vm.uiState.value.selectedServer?.box64Preset)

        // Toggling rootChrootEnabled persists and updates badge to Root Armed
        assertFalse(vm.uiState.value.rootChrootEnabled)
        assertEquals(ExecutionBackendBadge.PROOT, vm.uiState.value.backendBadge)
        vm.setRootChrootEnabled(true)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.rootChrootEnabled)
        assertTrue(repo.snapshot.first().rootChrootEnabled)
        assertEquals(ExecutionBackendBadge.ROOT_ARMED, vm.uiState.value.backendBadge)

        // Manual Clear DynaCache removes new cache files and resets byte counter
        val newCacheFile = File(cacheDir, "block_02.bin").apply { writeText("cached2") }
        assertTrue(newCacheFile.exists())
        vm.clearDynaCache()
        advanceUntilIdle()
        assertFalse(newCacheFile.exists())
        assertEquals(0L, vm.uiState.value.dynaCacheSizeBytes)

        collectJob.cancel()
        manager.shutdown()
    }

    @Test
    fun `custom DynaRec tuning wipes DynaCache on JIT flag change but preserves cache on dynaCacheReadOnly toggle`() =
        runTest {
            val serversRoot = tempFolder.newFolder("servers-custom-tune")
            val cacheDir = tempFolder.newFolder("box64_cache_custom_tune")
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = serversRoot,
                nowEpochMs = { 1_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )
            repo.ensureDefaultServerIfEmpty()
            val manager = createFakeManager(cacheDir)
            val vm = ConfigViewModel(
                serverRepository = repo,
                serverManager = manager,
                box64CacheDir = cacheDir,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
            vm.loadForSelectedServer()
            advanceUntilIdle()

            // Enable custom tuning -> JIT flag changed -> wipes cache
            val cache1 = File(cacheDir, "warm1.bin").apply { writeBytes(ByteArray(128)) }
            vm.updateCustomBox64Tuning { it.copy(enabled = true, strongMem = 1) }
            advanceUntilIdle()
            assertFalse("Enabling custom JIT overrides must wipe DynaCache", cache1.exists())
            assertTrue(vm.uiState.value.serverSettings.customBox64Tuning.enabled)
            assertEquals(1, vm.uiState.value.serverSettings.customBox64Tuning.strongMem)

            // Toggling dynaCacheReadOnly MUST NOT wipe /box64_cache!
            val warmCache = File(cacheDir, "warm_ro.bin").apply { writeBytes(ByteArray(512)) }
            vm.refreshDynaCacheSize()
            advanceUntilIdle()
            assertEquals(512L, vm.uiState.value.dynaCacheSizeBytes)

            vm.updateCustomBox64Tuning { it.copy(dynaCacheReadOnly = true) }
            advanceUntilIdle()
            assertTrue("Toggling dynaCacheReadOnly must NEVER wipe /box64_cache", warmCache.exists())
            assertTrue(vm.uiState.value.serverSettings.customBox64Tuning.dynaCacheReadOnly)
            assertEquals(512L, vm.uiState.value.dynaCacheSizeBytes)

            // Changing alignedAtomics -> JIT flag changed -> wipes cache
            vm.updateCustomBox64Tuning { it.copy(alignedAtomics = true) }
            advanceUntilIdle()
            assertFalse("Changing alignedAtomics must wipe DynaCache", warmCache.exists())
            assertEquals(0L, vm.uiState.value.dynaCacheSizeBytes)

            // Badge resolution covers all 4 backend states
            assertEquals(
                ExecutionBackendBadge.PROOT,
                resolveExecutionBackendBadge(rootChrootEnabled = false, isRootChrootActive = false, lastFallbackReason = null),
            )
            assertEquals(
                ExecutionBackendBadge.PROOT,
                resolveExecutionBackendBadge(rootChrootEnabled = false, isRootChrootActive = false, lastFallbackReason = "denied"),
            )
            assertEquals(
                ExecutionBackendBadge.ROOT_ARMED,
                resolveExecutionBackendBadge(rootChrootEnabled = true, isRootChrootActive = false, lastFallbackReason = null),
            )
            assertEquals(
                ExecutionBackendBadge.ROOT_CHROOT,
                resolveExecutionBackendBadge(rootChrootEnabled = true, isRootChrootActive = true, lastFallbackReason = null),
            )
            assertEquals(
                ExecutionBackendBadge.PROOT_FALLBACK,
                resolveExecutionBackendBadge(rootChrootEnabled = true, isRootChrootActive = false, lastFallbackReason = "Root denied"),
            )

            collectJob.cancel()
            manager.shutdown()
        }

    @Test
    fun `saveProperties refuses to overwrite newly selected server when loadedForServerId does not match`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-cross")
        val cacheDir = tempFolder.newFolder("box64_cache_cross")
        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = serversRoot,
            nowEpochMs = { 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val first = repo.ensureDefaultServerIfEmpty().selectedServer!!
        val second = repo.createServer("Second Server", 19134, 19135).getOrThrow()
        repo.selectServer(first.id)

        val firstProps = File(repo.serverDirectory(first.id), "server.properties").apply {
            writeText("server-name=First Server\n")
        }
        val secondProps = File(repo.serverDirectory(second.id), "server.properties").apply {
            writeText("server-name=Second Server\n")
        }

        val manager = createFakeManager(cacheDir)
        val vm = ConfigViewModel(
            serverRepository = repo,
            serverManager = manager,
            box64CacheDir = cacheDir,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
        vm.loadForSelectedServer()
        advanceUntilIdle()

        // User edits first server in buffer, then selected server changes before loadForSelectedServer() runs
        vm.updatePropertyValue("server-name", "Edited First")
        repo.selectServer(second.id)
        advanceUntilIdle()

        // Attempt save BEFORE loadForSelectedServer() updates buffer to second server -> must refuse!
        vm.saveProperties()
        advanceUntilIdle()

        assertEquals("server-name=Second Server\n", secondProps.readText())
        assertEquals("server-name=First Server\n", firstProps.readText())

        collectJob.cancel()
        manager.shutdown()
    }

    @Test
    fun `stageGameplayPreset stages changes with hint and saveProperties writes atomic backup`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-quick-preset")
        val cacheDir = tempFolder.newFolder("box64_cache_quick_preset")
        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = serversRoot,
            nowEpochMs = { 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val server = repo.ensureDefaultServerIfEmpty().selectedServer!!
        val serverDir = repo.serverDirectory(server.id)
        val propsFile = File(serverDir, "server.properties")
        val backupFile = File(serverDir, "server.properties.bak")
        val initialContent = "server-name=My World\ngamemode=survival\ndifficulty=normal\nallow-cheats=false\n"
        propsFile.writeText(initialContent)

        val manager = createFakeManager(cacheDir)
        val vm = ConfigViewModel(
            serverRepository = repo,
            serverManager = manager,
            box64CacheDir = cacheDir,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
        vm.loadForSelectedServer()
        advanceUntilIdle()

        vm.stageGameplayPreset(com.ishikawamodz.bedrockhost.bds.GameplayQuickPreset.CREATIVE)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.hasUnsavedChanges)
        assertTrue(vm.uiState.value.stagedPresetHint?.contains("tap Save") == true)
        assertEquals("creative", vm.uiState.value.document["gamemode"])
        assertEquals("peaceful", vm.uiState.value.document["difficulty"])
        assertEquals("true", vm.uiState.value.document["allow-cheats"])
        // File on disk is NOT mutated until Save
        assertEquals(initialContent, propsFile.readText())

        vm.saveProperties()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.hasUnsavedChanges)
        assertEquals(null, vm.uiState.value.stagedPresetHint)
        assertTrue(backupFile.isFile)
        assertEquals(initialContent, backupFile.readText())
        val saved = ServerPropertiesStore.readFile(propsFile)
        assertEquals("creative", saved["gamemode"])
        assertEquals("peaceful", saved["difficulty"])
        assertEquals("true", saved["allow-cheats"])

        collectJob.cancel()
        manager.shutdown()
    }

    @Test
    fun `dynaCacheSizeBytes refreshes automatically when server transitions from active to Stopped`() = runTest {
        val serversRoot = tempFolder.newFolder("servers-cache-refresh")
        val cacheDir = tempFolder.newFolder("box64_cache_refresh")
        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = serversRoot,
            nowEpochMs = { 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val server = repo.ensureDefaultServerIfEmpty().selectedServer!!
        val adapterState = MutableStateFlow<ServerState>(ServerState.Stopped)
        val adapter = object : ServerEngineAdapter {
            override val serverType = ServerType.BEDROCK_VANILLA
            override val state = adapterState
            override val logLines = MutableSharedFlow<ServerLogLine>()
            override suspend fun start(request: ServerStartRequest): Result<Unit> {
                adapterState.value = ServerState.Running(pid = 77L, startedAtEpochMs = 1_000L)
                return Result.success(Unit)
            }
            override suspend fun stop(gracefulTimeoutMs: Long): Result<Unit> {
                // Simulate Box64 flushing DynaCache blocks on clean exit
                File(cacheDir, "flushed_block.bin").writeBytes(ByteArray(256))
                adapterState.value = ServerState.Stopped
                return Result.success(Unit)
            }
            override suspend fun sendCommand(rawCommand: String) = Result.success(Unit)
            override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                Result.success(Unit)
            override fun isLiveLockedPath(relativePath: String) = false
        }
        val manager = ServerManager(
            adapter = adapter,
            box64CacheDir = cacheDir,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val vm = ConfigViewModel(
            serverRepository = repo,
            serverManager = manager,
            box64CacheDir = cacheDir,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
        vm.loadForSelectedServer()
        advanceUntilIdle()
        assertEquals(0L, vm.uiState.value.dynaCacheSizeBytes)

        manager.startServer(server, repo.serverDirectory(server.id).absolutePath).getOrThrow()
        advanceUntilIdle()
        manager.stopServer().getOrThrow()
        advanceUntilIdle()

        assertEquals(256L, vm.uiState.value.dynaCacheSizeBytes)

        collectJob.cancel()
        manager.shutdown()
    }
}
