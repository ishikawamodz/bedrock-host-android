package com.ishikawamodz.bedrockhost.ui.console

import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import com.ishikawamodz.bedrockhost.data.DEFAULT_CONSOLE_MACROS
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
class ConsolePlayersViewModelTest {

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

    private fun createFakeServerManager(
        adapterState: MutableStateFlow<ServerState> = MutableStateFlow(ServerState.Stopped),
    ): ServerManager {
        val adapter = object : ServerEngineAdapter {
            override val serverType = ServerType.BEDROCK_VANILLA
            override val state = adapterState
            override val logLines = MutableSharedFlow<ServerLogLine>()
            override suspend fun start(request: ServerStartRequest): Result<Unit> {
                adapterState.value = ServerState.Running(
                    pid = 42L,
                    startedAtEpochMs = 1_000L,
                    onlinePlayers = 0,
                    maxPlayers = 10,
                )
                return Result.success(Unit)
            }
            override suspend fun stop(gracefulTimeoutMs: Long): Result<Unit> {
                adapterState.value = ServerState.Stopped
                return Result.success(Unit)
            }
            override suspend fun sendCommand(rawCommand: String) = Result.success(Unit)
            override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                Result.success(Unit)
            override fun isLiveLockedPath(relativePath: String) = false
        }
        return ServerManager(
            adapter = adapter,
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun `macro validation rejects newlines, carriage returns, and control chars via StdinCommandSanitizer`() =
        runTest {
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = tempFolder.newFolder("servers-macros"),
                ioDispatcher = Dispatchers.Unconfined,
            )
            repo.ensureDefaultServerIfEmpty()
            val manager = createFakeServerManager()
            val vm = ConsolePlayersViewModel(
                serverRepository = repo,
                serverManager = manager,
                ioDispatcher = Dispatchers.Unconfined,
            )

            assertTrue(vm.upsertMacro(null, "Inject", "say hello\nstop").isFailure)
            assertTrue(vm.upsertMacro(null, "CR", "say hello\rstop").isFailure)
            assertTrue(vm.upsertMacro(null, "Nul", "say \u0000bad").isFailure)
            assertTrue(vm.upsertMacro(null, "Ansi", "say \u001b[2J").isFailure)
            assertTrue(vm.upsertMacro(null, "LineSep", "say a\u2028b").isFailure)
            assertTrue(vm.upsertMacro(null, "   ", "list").isFailure)

            val added = vm.upsertMacro(null, "Night", "time set night").getOrThrow()
            advanceUntilIdle()
            assertTrue(repo.snapshot.first().consoleMacros.any { it.id == added.id && it.command == "time set night" })

            vm.deleteMacro(added.id)
            advanceUntilIdle()
            assertFalse(repo.snapshot.first().consoleMacros.any { it.id == added.id })

            vm.resetMacrosToDefaults()
            advanceUntilIdle()
            assertEquals(DEFAULT_CONSOLE_MACROS, repo.snapshot.first().consoleMacros)

            manager.shutdown()
        }

    @Test
    fun `exported console log redacts public IPs, LAN IPs, and Playit secrets via DiagnosticsSanitizer`() =
        runTest {
            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = tempFolder.newFolder("servers-logshare"),
                ioDispatcher = Dispatchers.Unconfined,
            )
            repo.ensureDefaultServerIfEmpty()
            val cacheDir = tempFolder.newFolder("cache-logshare")
            val manager = createFakeServerManager()
            val vm = ConsolePlayersViewModel(
                serverRepository = repo,
                serverManager = manager,
                cacheDir = cacheDir,
                ioDispatcher = Dispatchers.Unconfined,
                nowEpochMs = { 1_700_000_000_000L },
            )

            manager.consoleBuffer.append("[INFO] Server started on 192.168.1.45:19132")
            manager.consoleBuffer.append("[INFO] External client 203.0.113.77 connected")
            manager.consoleBuffer.append("""[Host] playit --secret super-secret-key-999 secret = "top_secret_toml"""")

            val exportedText = vm.buildCurrentSanitizedLogExport()
            assertFalse(exportedText.contains("192.168.1.45"))
            assertFalse(exportedText.contains("203.0.113.77"))
            assertFalse(exportedText.contains("super-secret-key-999"))
            assertFalse(exportedText.contains("top_secret_toml"))
            assertTrue(exportedText.contains("<REDACTED_LAN_IP>"))
            assertTrue(exportedText.contains("<REDACTED_PUBLIC_IP>"))
            assertTrue(exportedText.contains("<REDACTED_SECRET>"))

            val staged = vm.prepareSanitizedLogForShare().getOrThrow()
            assertTrue(staged.isFile)
            assertTrue(staged.parentFile?.parentFile?.name == "share_exports")
            assertTrue(staged.name.startsWith("console-") && staged.name.endsWith(".txt"))
            val fileText = staged.readText()
            assertFalse(fileText.contains("203.0.113.77"))
            assertFalse(fileText.contains("super-secret-key-999"))

            manager.shutdown()
        }

    @Test
    fun `Lean Host Mode switches active console throttle from 150ms to 500ms only while selected server is active`() =
        runTest {
            assertEquals(150L, ConsolePlayersViewModel.resolveConsoleThrottleMs(false, false))
            assertEquals(150L, ConsolePlayersViewModel.resolveConsoleThrottleMs(false, true))
            assertEquals(150L, ConsolePlayersViewModel.resolveConsoleThrottleMs(true, false))
            assertEquals(500L, ConsolePlayersViewModel.resolveConsoleThrottleMs(true, true))

            val repo = ServerRepository(
                store = InMemoryHostStateStore(),
                serversRootDir = tempFolder.newFolder("servers-throttle"),
                ioDispatcher = Dispatchers.Unconfined,
            )
            val snap = repo.ensureDefaultServerIfEmpty()
            val server = snap.selectedServer!!
            val manager = createFakeServerManager()
            val vm = ConsolePlayersViewModel(
                serverRepository = repo,
                serverManager = manager,
                ioDispatcher = Dispatchers.Unconfined,
            )

            val observedThrottles = mutableListOf<Long>()
            val throttleJob = launch(testDispatcher) {
                vm.activeConsoleThrottleMsFlow.collect { observedThrottles += it }
            }
            advanceUntilIdle()
            assertEquals(listOf(150L), observedThrottles)

            // Enable Lean Host Mode while stopped -> stays 150ms
            repo.setLeanHostModeEnabled(true)
            advanceUntilIdle()
            assertEquals(listOf(150L), observedThrottles)

            // Start selected server -> switches to 500ms
            manager.startServer(server, repo.serverDirectory(server.id).absolutePath).getOrThrow()
            advanceUntilIdle()
            assertEquals(listOf(150L, 500L), observedThrottles)

            // Disable Lean Host Mode while running -> switches back to 150ms
            repo.setLeanHostModeEnabled(false)
            advanceUntilIdle()
            assertEquals(listOf(150L, 500L, 150L), observedThrottles)

            throttleJob.cancel()
            manager.shutdown()
        }
}
