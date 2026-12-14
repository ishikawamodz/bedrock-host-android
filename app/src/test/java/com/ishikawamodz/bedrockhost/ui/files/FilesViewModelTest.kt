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
}
