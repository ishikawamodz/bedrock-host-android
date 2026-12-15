package com.ishikawamodz.bedrockhost.ui.files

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
import com.ishikawamodz.bedrockhost.storage.ContentPackImporter
import com.ishikawamodz.bedrockhost.storage.WorldBackupManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class FilesViewModelTest {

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

    @Test
    fun `FilesViewModel lists non-blocked files, edits text file atomically, and triggers reload when running`() =
        runTest {
            val serversRoot = tempFolder.newFolder("servers-ui")
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = serversRoot,
                nowEpochMs = { 1_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val server = repo.ensureDefaultServerIfEmpty().selectedServer!!
            val serverDir = repo.serverDirectory(server.id)
            File(serverDir, "bedrock_server").writeText("bin")
            File(serverDir, "keys").mkdirs()
            File(serverDir, "notes.json").writeText("{\"v\":1}")

            val sentCommands = mutableListOf<String>()
            val adapterState = MutableStateFlow<ServerState>(ServerState.Stopped)
            val adapter = object : ServerEngineAdapter {
                override val serverType = ServerType.BEDROCK_VANILLA
                override val state = adapterState
                override val logLines = MutableSharedFlow<ServerLogLine>()
                override suspend fun start(request: ServerStartRequest): Result<Unit> {
                    adapterState.value = ServerState.Running(pid = 7L, startedAtEpochMs = 1L)
                    return Result.success(Unit)
                }
                override suspend fun stop(gracefulTimeoutMs: Long): Result<Unit> {
                    adapterState.value = ServerState.Stopped
                    return Result.success(Unit)
                }
                override suspend fun sendCommand(rawCommand: String): Result<Unit> {
                    sentCommands += rawCommand
                    return Result.success(Unit)
                }
                override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                    Result.success(Unit)
                override fun isLiveLockedPath(relativePath: String) =
                    adapterState.value is ServerState.Running &&
                        Regex("^worlds/[^/]+/db(?:/.*)?$").matches(relativePath)
            }
            val serverManager = ServerManager(adapter = adapter, ioDispatcher = Dispatchers.Unconfined)
            serverManager.startServer(server, serverDir.absolutePath)

            val vm = FilesViewModel(
                serverRepository = repo,
                serverManager = serverManager,
                serversRootDir = serversRoot,
                contentPackImporter = ContentPackImporter(
                    posixOps = JvmPosixOps(),
                    isServerActive = serverManager::isServerActive,
                    isLiveLockedPath = serverManager::isLiveLockedPath,
                    ioDispatcher = Dispatchers.Unconfined,
                ),
                worldBackupManager = WorldBackupManager(
                    posixOps = JvmPosixOps(),
                    ioDispatcher = Dispatchers.Unconfined,
                ),
                ioDispatcher = Dispatchers.Unconfined,
            )

            val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
            vm.loadForSelectedServer()
            advanceUntilIdle()

            // Blocked internal files are hidden
            val names = vm.uiState.value.entries.map { it.name }
            assertTrue(names.contains("notes.json"))
            assertFalse(names.contains("bedrock_server"))
            assertFalse(names.contains("keys"))

            // Open notes.json, edit, and Save & /reload
            val notesEntry = vm.uiState.value.entries.first { it.name == "notes.json" }
            assertTrue(notesEntry.isEditableText)
            vm.openFileForEdit(notesEntry)
            advanceUntilIdle()
            assertNotNull(vm.uiState.value.editor)
            assertEquals("{\"v\":1}", vm.uiState.value.editor?.content)

            vm.updateEditorContent("{\"v\":2}")
            vm.saveEditor(triggerReload = true)
            advanceUntilIdle()

            assertEquals("{\"v\":2}", File(serverDir, "notes.json").readText())
            assertEquals(listOf("reload"), sentCommands)

            // Create folder & rename
            vm.createFolder("scripts_custom")
            advanceUntilIdle()
            assertTrue(File(serverDir, "scripts_custom").isDirectory)

            val folderEntry = vm.uiState.value.entries.first { it.name == "scripts_custom" }
            vm.renameEntry(folderEntry.documentId, "scripts_renamed")
            advanceUntilIdle()
            assertTrue(File(serverDir, "scripts_renamed").isDirectory)
            assertFalse(File(serverDir, "scripts_custom").exists())

            collectJob.cancel()
            serverManager.shutdown()
        }

    @Test
    fun `search, Name-Newest-Largest sorting, editable detection, binary guard, upload conflict queue, and cancel-safe device export`() =
        runTest {
            val serversRoot = tempFolder.newFolder("servers-ui-m45a")
            val cacheDir = tempFolder.newFolder("cache-ui-m45a")
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = serversRoot,
                nowEpochMs = { 5_000L },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val server = repo.ensureDefaultServerIfEmpty().selectedServer!!
            val serverDir = repo.serverDirectory(server.id)

            val alpha = File(serverDir, "alpha.md").apply {
                writeText("a".repeat(20))
                setLastModified(1_000L)
            }
            val beta = File(serverDir, "beta.cfg").apply {
                writeText("b".repeat(500))
                setLastModified(3_000L)
            }
            val gamma = File(serverDir, "gamma.toml").apply {
                writeText("c".repeat(100))
                setLastModified(2_000L)
            }
            val binaryRenamed = File(serverDir, "binary_as.txt").apply {
                writeBytes(byteArrayOf(0x01, 0x00, 0x02))
                setLastModified(500L)
            }
            File(serverDir, "sub_folder").mkdirs()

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
            val serverManager = ServerManager(adapter = adapter, ioDispatcher = Dispatchers.Unconfined)

            val vm = FilesViewModel(
                serverRepository = repo,
                serverManager = serverManager,
                serversRootDir = serversRoot,
                contentPackImporter = ContentPackImporter(
                    posixOps = JvmPosixOps(),
                    ioDispatcher = Dispatchers.Unconfined,
                ),
                worldBackupManager = WorldBackupManager(
                    posixOps = JvmPosixOps(),
                    ioDispatcher = Dispatchers.Unconfined,
                ),
                ioDispatcher = Dispatchers.Unconfined,
                cacheDir = cacheDir,
            )

            val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
            vm.loadForSelectedServer()
            advanceUntilIdle()

            // Editable extension detection (M4.5A expanded list + size cap)
            assertTrue(FilesViewModel.isEditableTextFile("readme.md", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("settings.cfg", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("pack.mcmeta", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("data.csv", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("server.log", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("config.ini", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("cargo.toml", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("players.wlist", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("index.html", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("page.htm", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("layout.xml", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("start.sh", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("start.bat", 100L))
            assertTrue(FilesViewModel.isEditableTextFile("server.env", 100L))
            assertFalse(FilesViewModel.isEditableTextFile("huge.json", FilesViewModel.MAX_EDITABLE_TEXT_BYTES + 1L))
            assertFalse(FilesViewModel.isEditableTextFile("level.dat", 100L))

            // Sorting: Name (folders first, then alphabetical)
            vm.selectSortMode(FileSortMode.NAME)
            advanceUntilIdle()
            val nameOrder = vm.uiState.value.entries.map { it.name }
            assertEquals("sub_folder", nameOrder.first())
            val filesByName = nameOrder.drop(1)
            assertEquals(listOf("alpha.md", "beta.cfg", "binary_as.txt", "gamma.toml"), filesByName)

            // Sorting: Newest
            vm.selectSortMode(FileSortMode.NEWEST)
            advanceUntilIdle()
            assertEquals(
                listOf("beta.cfg", "gamma.toml", "alpha.md", "binary_as.txt"),
                vm.uiState.value.entries.drop(1).map { it.name },
            )

            // Sorting: Largest
            vm.selectSortMode(FileSortMode.LARGEST)
            advanceUntilIdle()
            assertEquals(
                listOf("beta.cfg", "gamma.toml", "alpha.md", "binary_as.txt"),
                vm.uiState.value.entries.drop(1).map { it.name },
            )

            // Search filter
            vm.updateSearchQuery("GAM")
            advanceUntilIdle()
            assertEquals(listOf("gamma.toml"), vm.uiState.value.entries.map { it.name })
            vm.updateSearchQuery("")
            advanceUntilIdle()

            // Binary file renamed to .txt must NOT open in editor
            val binEntry = vm.uiState.value.entries.first { it.name == binaryRenamed.name }
            vm.openFileForEdit(binEntry)
            advanceUntilIdle()
            assertEquals(null, vm.uiState.value.editor)

            // Sequential multi-file upload conflict queue
            vm.enqueueUploads(
                listOf(
                    QueuedUploadItem("alpha.md") { "ALPHA_NEW".byteInputStream() },
                    QueuedUploadItem("brand_new.txt") { "FRESH".byteInputStream() },
                    QueuedUploadItem("beta.cfg") { "BETA_NEW".byteInputStream() },
                ),
            )
            advanceUntilIdle()

            // First item conflicts with existing alpha.md -> pauses cleanly with dialog state
            assertEquals("alpha.md", vm.uiState.value.uploadConflict?.fileName)
            assertEquals(3, vm.uiState.value.uploadConflict?.remainingCount)

            // Choose KEEP_BOTH for alpha.md -> proceeds through brand_new.txt and pauses on beta.cfg
            vm.resolveUploadConflict(UploadConflictResolution.KEEP_BOTH)
            advanceUntilIdle()
            assertTrue(File(serverDir, "alpha (1).md").isFile)
            assertEquals("ALPHA_NEW", File(serverDir, "alpha (1).md").readText())
            assertEquals("FRESH", File(serverDir, "brand_new.txt").readText())
            assertEquals("beta.cfg", vm.uiState.value.uploadConflict?.fileName)

            // Choose REPLACE for beta.cfg -> finishes queue
            vm.resolveUploadConflict(UploadConflictResolution.REPLACE)
            advanceUntilIdle()
            assertEquals(null, vm.uiState.value.uploadConflict)
            assertEquals("BETA_NEW", beta.readText())
            assertEquals("a".repeat(20), alpha.readText())
            assertEquals("c".repeat(100), gamma.readText())

            // Cancel-safe pending device export: canceling creates zero temp files in export_staging
            val folderEntry = vm.uiState.value.entries.first { it.name == "sub_folder" }
            val req = vm.beginEntryDeviceExport(folderEntry)
            assertNotNull(req)
            assertEquals("sub_folder.zip", req?.suggestedFileName)
            assertNotNull(vm.uiState.value.pendingDeviceExport)

            vm.cancelPendingDeviceExport()
            advanceUntilIdle()
            assertEquals(null, vm.uiState.value.pendingDeviceExport)
            val exportStaging = File(cacheDir, "export_staging")
            assertTrue(!exportStaging.exists() || exportStaging.listFiles().isNullOrEmpty())

            collectJob.cancel()
            serverManager.shutdown()
        }
}
