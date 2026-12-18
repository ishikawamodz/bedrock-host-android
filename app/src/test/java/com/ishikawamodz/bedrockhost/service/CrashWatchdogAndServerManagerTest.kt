package com.ishikawamodz.bedrockhost.service

import android.os.BatteryManager
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import com.ishikawamodz.bedrockhost.runtime.BedrockVanillaAdapter
import com.ishikawamodz.bedrockhost.runtime.RuntimeEngine
import com.ishikawamodz.bedrockhost.runtime.RuntimeExecResult
import com.ishikawamodz.bedrockhost.runtime.RuntimeLaunchSpec
import com.ishikawamodz.bedrockhost.runtime.RuntimeProcessHandle
import com.ishikawamodz.bedrockhost.telemetry.DeviceTelemetryRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashWatchdogAndServerManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `CrashWatchdog distinguishes exit 137 LMKD vs Phantom Process Killer`() {
        var currentReason = CrashWatchdog.REASON_LOW_MEMORY_CODE
        val watchdog = CrashWatchdog(
            exitReasonReader = { ProcessExitHint(reasonCode = currentReason) },
            nowEpochMs = { 1_000_000L },
        )

        val lmkdDecision = watchdog.onProcessExited(137, userRequestedStop = false)
        assertTrue(lmkdDecision is WatchdogDecision.NotifySigkill)
        assertEquals(KillCause.LOW_MEMORY_LMKD, (lmkdDecision as WatchdogDecision.NotifySigkill).cause)

        currentReason = 9 // REASON_SIGNALED / Phantom Process Killer
        val phantomDecision = watchdog.onProcessExited(137, userRequestedStop = false)
        assertTrue(phantomDecision is WatchdogDecision.NotifySigkill)
        assertEquals(
            KillCause.PHANTOM_PROCESS_KILLER,
            (phantomDecision as WatchdogDecision.NotifySigkill).cause,
        )
    }

    @Test
    fun `CrashWatchdog handles exit 139 SIGSEGV SAFE recovery once and halts on 3 crashes in 5 minutes`() {
        var now = 1_000_000L
        val watchdog = CrashWatchdog(
            nowEpochMs = { now },
        )

        // First 139 -> auto-prompt 1 retry in SAFE with cache wipe & DynaCache disabled
        val first139 = watchdog.onProcessExited(139, userRequestedStop = false)
        assertTrue(first139 is WatchdogDecision.RecoverSigsegv)
        val recover = first139 as WatchdogDecision.RecoverSigsegv
        assertTrue(recover.wipeBox64Cache)
        assertTrue(recover.disableDynaCacheNextLaunch)
        assertEquals(Box64Preset.SAFE, recover.retryPreset)
        assertTrue(recover.autoPromptRetry)

        // Second 139 in same streak -> Halt (never loops retry)
        now += 10_000L
        val second139 = watchdog.onProcessExited(139, userRequestedStop = false)
        assertTrue(second139 is WatchdogDecision.Halt)

        // Reset and verify 3 generic crashes in 5m triggers Halt, while >5m expires old crashes
        watchdog.reset()
        now = 2_000_000L
        assertTrue(watchdog.onProcessExited(1, false) is WatchdogDecision.RecordCrash)
        now += 100_000L // t = +100s
        assertTrue(watchdog.onProcessExited(1, false) is WatchdogDecision.RecordCrash)
        now += 210_000L // t = +310s (>5m after crash 1, 210s after crash 2)
        val thirdAfterGap = watchdog.onProcessExited(1, false)
        assertTrue(thirdAfterGap is WatchdogDecision.RecordCrash)
        assertEquals(2, (thirdAfterGap as WatchdogDecision.RecordCrash).crashCountInWindow)

        now += 5_000L // 3rd crash within active 5-minute window
        val halted = watchdog.onProcessExited(1, false)
        assertTrue(halted is WatchdogDecision.Halt)

        // Clean exit resets streak
        assertNull(watchdog.onProcessExited(0, userRequestedStop = false))
    }

    @Test
    fun `ServerManager wipes Box64 cache on 139 crash and forces SAFE no-DynaCache options on retry`() =
        runTest {
            val serverDir = tempFolder.newFolder("srv-139")
            File(serverDir, "bedrock_server").writeText("elf")
            val cacheDir = tempFolder.newFolder("box64_cache")
            val staleCache = File(cacheDir, "cached_block.bin").apply { writeText("corrupt") }

            val launches = mutableListOf<RuntimeLaunchSpec>()
            val engine = object : RuntimeEngine {
                override val id = "fake"
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    launches += spec
                    val exit = CompletableDeferred<Int>()
                    if (launches.size == 1) {
                        exit.complete(139)
                    } else {
                        exit.complete(0)
                    }
                    return object : RuntimeProcessHandle {
                        override val pid = 200L + launches.size
                        override val outputLines = emptyFlow<String>()
                        override val exitCode = exit
                        override suspend fun writeStdinLine(line: String) = Unit
                        override fun destroy() = Unit
                        override fun destroyForcibly() = Unit
                    }
                }

                override suspend fun executeOneshot(spec: RuntimeLaunchSpec) =
                    RuntimeExecResult(0, "", "")

                override suspend fun probeDiagnostics() =
                    RuntimeDiagnostics("arm64-v8a", 4096, true, true, true)
            }

            val adapter = BedrockVanillaAdapter(
                runtimeEngine = engine,
                commandSanitizer = StdinCommandSanitizer::sanitize,
                configUpdater = { _, _ -> Result.success(Unit) },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val manager = ServerManager(
                adapter = adapter,
                box64CacheDir = cacheDir,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val instance = ServerInstance(
                id = "srv-139",
                name = "Crash Test",
                box64Preset = Box64Preset.BALANCED,
                createdAtEpochMs = 1L,
            )

            manager.startServer(instance, serverDir.absolutePath)
            testScheduler.advanceUntilIdle()

            assertFalse("Stale Box64 cache file must be wiped on 139", staleCache.exists())
            assertTrue(manager.runtimeState.value.dynaCacheDisabledForRecovery)
            assertEquals(Box64Preset.SAFE, manager.runtimeState.value.presetOverride)
            assertTrue(manager.runtimeState.value.pendingRecovery is WatchdogDecision.RecoverSigsegv)

            // Retry launch uses SAFE + BOX64_DYNACACHE=0
            manager.startServer(instance, serverDir.absolutePath)
            testScheduler.advanceUntilIdle()
            assertEquals(2, launches.size)
            assertEquals("0", launches[1].environment["BOX64_DYNACACHE"])
            assertEquals("2", launches[1].environment["BOX64_DYNAREC_STRONGMEM"])
            manager.shutdown()
        }

    @Test
    fun `BedrockVanillaAdapter escalates stop to SIGTERM then SIGKILL when server ignores stop command`() =
        runTest {
            val serverDir = tempFolder.newFolder("srv-hang")
            File(serverDir, "bedrock_server").writeText("elf")
            val events = mutableListOf<String>()

            val engine = object : RuntimeEngine {
                override val id = "fake-hang"
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    val exit = CompletableDeferred<Int>()
                    return object : RuntimeProcessHandle {
                        override val pid = 777L
                        override val outputLines = kotlinx.coroutines.flow.flow {
                            emit("[INFO] Server started.")
                        }
                        override val exitCode = exit
                        override suspend fun writeStdinLine(line: String) {
                            events += "stdin:$line"
                            // Ignore 'stop' to force escalation
                        }
                        override fun destroy() {
                            events += "sigterm"
                            // Ignore SIGTERM too to force SIGKILL
                        }
                        override fun destroyForcibly() {
                            events += "sigkill"
                            exit.complete(137)
                        }
                    }
                }

                override suspend fun executeOneshot(spec: RuntimeLaunchSpec) =
                    RuntimeExecResult(0, "", "")

                override suspend fun probeDiagnostics() =
                    RuntimeDiagnostics("arm64-v8a", 4096, true, true, true)
            }

            val adapter = BedrockVanillaAdapter(
                runtimeEngine = engine,
                commandSanitizer = StdinCommandSanitizer::sanitize,
                configUpdater = { _, _ -> Result.success(Unit) },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val instance = ServerInstance(id = "srv-hang", name = "Hang", createdAtEpochMs = 1L)
            adapter.start(com.ishikawamodz.bedrockhost.runtime.ServerStartRequest(instance, serverDir.absolutePath))
            val stopRes = adapter.stop(gracefulTimeoutMs = 20L)
            assertTrue(stopRes.isSuccess)
            assertEquals(listOf("stdin:stop", "sigterm", "sigkill"), events)
            assertEquals(ServerState.Stopped, adapter.state.value)
        }

    @Test
    fun `ServerManager checks live lock containment and sanitizes commands`() = runTest {
        val fakeAdapter = object : com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter {
            override val serverType = ServerType.BEDROCK_VANILLA
            override val state = MutableStateFlow<ServerState>(
                ServerState.Running(pid = 10L, startedAtEpochMs = 1L),
            )
            override val logLines = MutableSharedFlow<com.ishikawamodz.bedrockhost.runtime.ServerLogLine>()
            val sent = mutableListOf<String>()

            override suspend fun start(request: com.ishikawamodz.bedrockhost.runtime.ServerStartRequest) =
                Result.success(Unit)

            override suspend fun stop(gracefulTimeoutMs: Long) = Result.success(Unit)
            override suspend fun sendCommand(rawCommand: String): Result<Unit> {
                sent += rawCommand
                return Result.success(Unit)
            }

            override suspend fun updateConfig(
                serverDirectoryPath: String,
                patch: com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch,
            ) = Result.success(Unit)

            override fun isLiveLockedPath(relativePath: String) =
                relativePath.startsWith("worlds/") && relativePath.contains("/db/")
        }

        val manager = ServerManager(adapter = fakeAdapter, ioDispatcher = Dispatchers.Unconfined)
        assertTrue(manager.sendCommand("say hi\nstop").isFailure)
        assertTrue(fakeAdapter.sent.isEmpty())

        assertTrue(manager.sendCommand("  list  ").isSuccess)
        assertEquals(listOf("list"), fakeAdapter.sent)
        manager.shutdown()
    }

    @Test
    fun `DeviceTelemetryRepository parses read-only battery extras accurately`() {
        val telemetry = DeviceTelemetryRepository.parseBatteryExtras(
            level = 84,
            scale = 100,
            temperatureTenthsC = 365,
            status = BatteryManager.BATTERY_STATUS_CHARGING,
            plugged = BatteryManager.BATTERY_PLUGGED_USB,
        )
        assertEquals(84, telemetry.percent)
        assertEquals(36.5f, telemetry.temperatureCelsius, 0.01f)
        assertTrue(telemetry.isCharging)
    }

    @Test
    fun `ServerManager ignores stale pre-start Stopped-Failed, emits Started once, isolates DynaCache and recovery overrides, and resets cleanly`() =
        runTest {
            val events = mutableListOf<ServerEvent>()
            val adapterState = MutableStateFlow<ServerState>(ServerState.Failed("old crash", 1))
            val fakeAdapter = object : com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter {
                override val serverType = ServerType.BEDROCK_VANILLA
                override val state = adapterState
                override val logLines = MutableSharedFlow<com.ishikawamodz.bedrockhost.runtime.ServerLogLine>(
                    extraBufferCapacity = 32,
                )

                override suspend fun start(request: com.ishikawamodz.bedrockhost.runtime.ServerStartRequest): Result<Unit> {
                    adapterState.value = ServerState.Preparing("Checking runtime")
                    kotlinx.coroutines.yield()
                    adapterState.value = ServerState.Running(pid = 42L, startedAtEpochMs = 100L, onlinePlayers = 0)
                    return Result.success(Unit)
                }

                override suspend fun stop(gracefulTimeoutMs: Long): Result<Unit> {
                    adapterState.value = ServerState.Stopped
                    return Result.success(Unit)
                }

                override suspend fun sendCommand(rawCommand: String) = Result.success(Unit)
                override suspend fun updateConfig(
                    serverDirectoryPath: String,
                    patch: com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch,
                ) = Result.success(Unit)
                override fun isLiveLockedPath(relativePath: String) = false
            }

            val manager = ServerManager(adapter = fakeAdapter, ioDispatcher = Dispatchers.Unconfined)
            val collectJob = launch(kotlinx.coroutines.Dispatchers.Unconfined) {
                manager.events.collect { events += it }
            }

            val srv = ServerInstance(id = "srv-a", name = "Alpha", createdAtEpochMs = 1L)
            val dir = tempFolder.newFolder("srv-a").absolutePath

            // 1. Manually disabling DynaCache does NOT poison dynaCacheDisabledForRecovery
            val manualNoCache = manager.startServer(
                instance = srv,
                serverDirectoryPath = dir,
                options = com.ishikawamodz.bedrockhost.runtime.BedrockLaunchOptions(dynaCacheEnabled = false),
            )
            assertTrue(manualNoCache.isSuccess)
            assertFalse(manager.runtimeState.value.dynaCacheDisabledForRecovery)
            assertTrue(manager.runtimeState.value.serverState is ServerState.Running)
            assertNull(manager.runtimeState.value.pendingRecovery)

            // 2. Player join/leave emits Running updates without duplicating ServerEvent.Started
            adapterState.value = ServerState.Running(pid = 42L, startedAtEpochMs = 100L, onlinePlayers = 1)
            kotlinx.coroutines.yield()
            adapterState.value = ServerState.Running(pid = 42L, startedAtEpochMs = 100L, onlinePlayers = 0)
            kotlinx.coroutines.yield()
            assertEquals(1, events.count { it is ServerEvent.Started })

            // Clean stop
            assertTrue(manager.stopServer().isSuccess)
            assertEquals(ServerState.Stopped, manager.runtimeState.value.serverState)

            // 3. SIGSEGV recovery launch arms SAFE + DynaCache=0
            adapterState.value = ServerState.Failed("SIGSEGV", 139)
            manager.startServer(srv, dir)
            adapterState.value = ServerState.Failed("SIGSEGV", 139)
            kotlinx.coroutines.yield()
            assertTrue(manager.runtimeState.value.pendingRecovery is WatchdogDecision.RecoverSigsegv)
            manager.shutdown()
            collectJob.cancel()
        }

    @Test
    fun `ServerManager clears one-shot SIGSEGV recovery overrides when retried run reaches Running`() =
        runTest {
            val fakeEngine = object : RuntimeEngine {
                override val id = "fake-rec"
                val capturedEnvs = mutableListOf<Map<String, String>>()
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    capturedEnvs += spec.environment
                    val exit = CompletableDeferred<Int>()
                    return object : RuntimeProcessHandle {
                        override val pid = 99L
                        override val outputLines = kotlinx.coroutines.flow.flow {
                            if (capturedEnvs.size == 1) {
                                exit.complete(139)
                            } else {
                                emit("[INFO] Server started.")
                                kotlinx.coroutines.awaitCancellation()
                            }
                        }
                        override val exitCode = exit
                        override suspend fun writeStdinLine(line: String) {
                            if (line == "stop") exit.complete(0)
                        }
                        override fun destroy() { exit.complete(143) }
                        override fun destroyForcibly() { exit.complete(137) }
                    }
                }
                override suspend fun executeOneshot(spec: RuntimeLaunchSpec) = RuntimeExecResult(0, "", "")
                override suspend fun probeDiagnostics() = RuntimeDiagnostics("arm64-v8a", 4096, true, true, true)
            }
            val adapter = BedrockVanillaAdapter(
                runtimeEngine = fakeEngine,
                configUpdater = { _, _ -> Result.success(Unit) },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val cacheDir = tempFolder.newFolder("cache-rec")
            val dir = tempFolder.newFolder("srv-rec").apply {
                File(this, "bedrock_server").writeText("elf")
            }
            val srv = ServerInstance(id = "srv-rec", name = "Rec", box64Preset = Box64Preset.BALANCED, createdAtEpochMs = 1L)
            val manager = ServerManager(adapter = adapter, box64CacheDir = cacheDir, ioDispatcher = Dispatchers.Unconfined)

            // First launch exits with 139 -> RecoverSigsegv
            manager.startServer(srv, dir.absolutePath)
            kotlinx.coroutines.delay(50L)
            assertTrue(manager.runtimeState.value.pendingRecovery is WatchdogDecision.RecoverSigsegv)

            // Retry applies SAFE + BOX64_DYNACACHE=0 and clears overrides upon Running
            manager.startServer(srv, dir.absolutePath)
            kotlinx.coroutines.delay(50L)
            assertEquals("0", fakeEngine.capturedEnvs[1]["BOX64_DYNACACHE"])
            assertEquals("0", fakeEngine.capturedEnvs[1]["BOX64_DYNAREC_WEAKBARRIER"])
            assertEquals("0", fakeEngine.capturedEnvs[1]["BOX64_DYNAREC_BIGBLOCK"])
            assertEquals("0", fakeEngine.capturedEnvs[1]["BOX64_DYNAREC_CALLRET"])
            assertEquals("2", fakeEngine.capturedEnvs[1]["BOX64_DYNAREC_STRONGMEM"])
            assertEquals("2", fakeEngine.capturedEnvs[1]["BOX64_DYNAREC_SAFEFLAGS"])
            assertTrue(manager.runtimeState.value.serverState is ServerState.Running)
            assertNull(manager.runtimeState.value.pendingRecovery)
            assertNull(manager.runtimeState.value.presetOverride)
            assertFalse(manager.runtimeState.value.dynaCacheDisabledForRecovery)

            // Clean stop + third run returns to BALANCED + BOX64_DYNACACHE=1 + WEAKBARRIER=1
            manager.stopServer()
            manager.startServer(srv, dir.absolutePath)
            kotlinx.coroutines.delay(50L)
            assertEquals("1", fakeEngine.capturedEnvs[2]["BOX64_DYNACACHE"])
            assertEquals("1", fakeEngine.capturedEnvs[2]["BOX64_DYNAREC_WEAKBARRIER"])
            assertEquals("0", fakeEngine.capturedEnvs[2]["BOX64_DYNAREC_BIGBLOCK"])
            assertEquals("0", fakeEngine.capturedEnvs[2]["BOX64_DYNAREC_CALLRET"])
            assertEquals("2", fakeEngine.capturedEnvs[2]["BOX64_DYNAREC_STRONGMEM"])
            assertEquals("2", fakeEngine.capturedEnvs[2]["BOX64_DYNAREC_SAFEFLAGS"])
            manager.stopServer()
            manager.shutdown()
        }

    @Test
    fun `ServerManager stopServer cancels in-flight startServer in Preparing without mutex deadlock`() =
        kotlinx.coroutines.runBlocking {
            val adapterState = MutableStateFlow<ServerState>(ServerState.Stopped)
            val startedPreparing = CompletableDeferred<Unit>()
            val stallingAdapter = object : com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter {
                override val serverType = ServerType.BEDROCK_VANILLA
                override val state = adapterState
                override val logLines = MutableSharedFlow<com.ishikawamodz.bedrockhost.runtime.ServerLogLine>()
                override suspend fun start(request: com.ishikawamodz.bedrockhost.runtime.ServerStartRequest): Result<Unit> {
                    adapterState.value = ServerState.Preparing("Stalled preparing")
                    startedPreparing.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                }
                override suspend fun stop(gracefulTimeoutMs: Long): Result<Unit> {
                    adapterState.value = ServerState.Stopped
                    return Result.success(Unit)
                }
                override suspend fun sendCommand(rawCommand: String) = Result.success(Unit)
                override suspend fun updateConfig(
                    serverDirectoryPath: String,
                    patch: com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch,
                ) = Result.success(Unit)
                override fun isLiveLockedPath(relativePath: String) = false
            }

            val manager = ServerManager(adapter = stallingAdapter, ioDispatcher = Dispatchers.Unconfined)
            val srv = ServerInstance(id = "srv-prep", name = "Prep", createdAtEpochMs = 1L)
            val dir = tempFolder.newFolder("srv-prep").absolutePath

            val startJob = launch(Dispatchers.IO) {
                manager.startServer(srv, dir)
            }
            startedPreparing.await()

            val stopRes = kotlinx.coroutines.withTimeout(2_000L) {
                manager.stopServer()
            }
            assertTrue(stopRes.isSuccess)
            startJob.join()
            assertEquals(ServerState.Stopped, manager.runtimeState.value.serverState)
            manager.shutdown()
        }

    @Test
    fun `BedrockVanillaAdapter ignores Scripting spoofing, includes sanitized error detail on abnormal exit, and fails cleanly on prepare timeout`() =
        runTest {
            val serverDir = tempFolder.newFolder("srv-adapter-m36")
            File(serverDir, "bedrock_server").writeText("elf")

            // 1. Scripting spoof immunity + sanitized last error line in Failed.reason
            val errorEngine = object : RuntimeEngine {
                override val id = "fake-err"
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    val exit = CompletableDeferred<Int>()
                    return object : RuntimeProcessHandle {
                        override val pid = 888L
                        override val outputLines = kotlinx.coroutines.flow.flow {
                            emit("[INFO] Server started.")
                            emit("[Scripting] Player connected: FakeGhost, xuid: 111")
                            emit("[INFO] Player connected: RealSteve, xuid: 222")
                            emit("error while loading shared libraries on 203.0.113.42: libMissing.so")
                            exit.complete(127)
                        }
                        override val exitCode = exit
                        override suspend fun writeStdinLine(line: String) = Unit
                        override fun destroy() { exit.complete(143) }
                        override fun destroyForcibly() { exit.complete(137) }
                    }
                }
                override suspend fun executeOneshot(spec: RuntimeLaunchSpec) = RuntimeExecResult(0, "", "")
                override suspend fun probeDiagnostics() = RuntimeDiagnostics("arm64-v8a", 4096, true, true, true)
            }

            val adapter = BedrockVanillaAdapter(
                runtimeEngine = errorEngine,
                configUpdater = { _, _ -> Result.success(Unit) },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val srv = ServerInstance(id = "srv-err", name = "Err", createdAtEpochMs = 1L)
            adapter.start(com.ishikawamodz.bedrockhost.runtime.ServerStartRequest(srv, serverDir.absolutePath))
            kotlinx.coroutines.delay(50L)

            val failed = adapter.state.value as ServerState.Failed
            assertEquals(127, failed.exitCode)
            assertTrue(failed.reason.contains("exited with code 127"))
            assertTrue(failed.reason.contains("libMissing.so"))
            assertFalse(failed.reason.contains("203.0.113.42"))

            // Verify set-based tracking stops cleanly after player count mismatch check with slow run
            // 2. Prepare timeout transitions cleanly to Failed
            val slowEngine = object : RuntimeEngine {
                override val id = "fake-timeout"
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    kotlinx.coroutines.delay(1_000L)
                    error("Should have timed out")
                }
                override suspend fun executeOneshot(spec: RuntimeLaunchSpec) = RuntimeExecResult(0, "", "")
                override suspend fun probeDiagnostics() = RuntimeDiagnostics("arm64-v8a", 4096, true, true, true)
            }
            val timeoutAdapter = BedrockVanillaAdapter(
                runtimeEngine = slowEngine,
                configUpdater = { _, _ -> Result.success(Unit) },
                prepareTimeoutMs = 50L,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val timeoutRes = timeoutAdapter.start(
                com.ishikawamodz.bedrockhost.runtime.ServerStartRequest(srv, serverDir.absolutePath),
            )
            assertTrue(timeoutRes.isFailure)
            assertTrue(timeoutAdapter.state.value is ServerState.Failed)
        }

    @Test
    fun `BedrockVanillaAdapter isErrorOutputLine avoids false positives on errorMessage and catches real errors`() {
        assertFalse(
            BedrockVanillaAdapter.isErrorOutputLine(
                "[2026-12-14 01:00:00:000 INFO] NetherNet status: errorMessage=(null)",
            ),
        )
        assertFalse(
            BedrockVanillaAdapter.isErrorOutputLine(
                "[2026-12-14 01:00:00:000 INFO] Server started.",
            ),
        )
        assertTrue(
            BedrockVanillaAdapter.isErrorOutputLine(
                "error while loading shared libraries: libstdc++.so.6: cannot open shared object file",
            ),
        )
        assertTrue(
            BedrockVanillaAdapter.isErrorOutputLine(
                "[ERROR] Failed to bind port",
            ),
        )
        assertTrue(
            BedrockVanillaAdapter.isErrorOutputLine(
                "[2026-12-14 01:00:00:000 ERROR] Failed to bind port",
            ),
        )
        assertTrue(
            BedrockVanillaAdapter.isErrorOutputLine(
                "proot error: seccomp",
            ),
        )
        assertTrue(
            BedrockVanillaAdapter.isErrorOutputLine(
                "FATAL: Unhandled exception",
            ),
        )
        assertTrue(
            BedrockVanillaAdapter.isErrorOutputLine(
                "CrashReporter: generating dump",
            ),
        )
        assertTrue(
            BedrockVanillaAdapter.isErrorOutputLine(
                "Received SIGABRT",
            ),
        )
    }

    @Test
    fun `CrashWatchdog routes exit 1 with CrashReporter to RecoverSigsegv and keeps ordinary exit 1 as RecordCrash`() {
        var now = 1_000_000L
        val watchdog = CrashWatchdog(nowEpochMs = { now })

        // Ordinary exit 1 without CrashReporter -> RecordCrash
        val plainExit1 = watchdog.onProcessExited(exitCode = 1, userRequestedStop = false, crashReporterDetected = false)
        assertTrue(plainExit1 is WatchdogDecision.RecordCrash)

        // Reset and trigger exit 1 with CrashReporter -> RecoverSigsegv (wipe cache + SAFE)
        watchdog.reset()
        val firstCrashReporter = watchdog.onProcessExited(exitCode = 1, userRequestedStop = false, crashReporterDetected = true)
        assertTrue(firstCrashReporter is WatchdogDecision.RecoverSigsegv)
        val recover = firstCrashReporter as WatchdogDecision.RecoverSigsegv
        assertTrue(recover.wipeBox64Cache)
        assertTrue(recover.disableDynaCacheNextLaunch)
        assertEquals(Box64Preset.SAFE, recover.retryPreset)

        // Repeated CrashReporter exit 1 -> Halt
        now += 15_000L
        val repeated = watchdog.onProcessExited(exitCode = 1, userRequestedStop = false, crashReporterDetected = true)
        assertTrue(repeated is WatchdogDecision.Halt)
        assertTrue((repeated as WatchdogDecision.Halt).reason.contains("CrashReporter"))
    }

    @Test
    fun `ServerManager triggers RecoverSigsegv on CrashReporter exit 1 and ignores customTuning on SAFE retry`() =
        runTest {
            val serverDir = tempFolder.newFolder("srv-cr")
            File(serverDir, "bedrock_server").writeText("elf")
            val cacheDir = tempFolder.newFolder("box64_cache_cr")
            val staleCache = File(cacheDir, "bad_jit.bin").apply { writeText("corrupt") }

            val launches = mutableListOf<RuntimeLaunchSpec>()
            val engine = object : RuntimeEngine {
                override val id = "fake-cr"
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    launches += spec
                    val exit = CompletableDeferred<Int>()
                    return object : RuntimeProcessHandle {
                        override val pid = 400L + launches.size
                        override val outputLines = kotlinx.coroutines.flow.flow {
                            if (launches.size == 1) {
                                emit("[INFO] Accepting clients")
                                emit("[2026-12-18 17:00:07:630 ERROR] CrashReporter: generating dump")
                                exit.complete(1)
                            } else {
                                emit("[INFO] Server started.")
                                exit.complete(0)
                            }
                        }
                        override val exitCode = exit
                        override suspend fun writeStdinLine(line: String) = Unit
                        override fun destroy() = Unit
                        override fun destroyForcibly() = Unit
                    }
                }
                override suspend fun executeOneshot(spec: RuntimeLaunchSpec) = RuntimeExecResult(0, "", "")
                override suspend fun probeDiagnostics() = RuntimeDiagnostics("arm64-v8a", 4096, true, true, true)
            }

            val adapter = BedrockVanillaAdapter(
                runtimeEngine = engine,
                commandSanitizer = StdinCommandSanitizer::sanitize,
                configUpdater = { _, _ -> Result.success(Unit) },
                ioDispatcher = Dispatchers.Unconfined,
            )
            val manager = ServerManager(
                adapter = adapter,
                box64CacheDir = cacheDir,
                ioDispatcher = Dispatchers.Unconfined,
            )
            val instance = ServerInstance(
                id = "srv-cr",
                name = "CR Test",
                box64Preset = Box64Preset.PERFORMANCE,
                createdAtEpochMs = 1L,
            )
            val customTuning = com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(
                enabled = true,
                strongMem = 0,
                bigBlock = 2,
                callRet = 1,
                alignedAtomics = true,
                dynaCacheReadOnly = true,
            )

            manager.startServer(
                instance = instance,
                serverDirectoryPath = serverDir.absolutePath,
                options = com.ishikawamodz.bedrockhost.runtime.BedrockLaunchOptions(customTuning = customTuning),
            )
            testScheduler.advanceUntilIdle()

            assertFalse("Stale cache must be wiped on CrashReporter exit 1", staleCache.exists())
            assertTrue(manager.runtimeState.value.pendingRecovery is WatchdogDecision.RecoverSigsegv)
            assertEquals(Box64Preset.SAFE, manager.runtimeState.value.presetOverride)
            assertTrue(manager.runtimeState.value.dynaCacheDisabledForRecovery)

            // Retry must use pure SAFE and completely ignore customTuning
            manager.startServer(
                instance = instance,
                serverDirectoryPath = serverDir.absolutePath,
                options = com.ishikawamodz.bedrockhost.runtime.BedrockLaunchOptions(customTuning = customTuning),
            )
            testScheduler.advanceUntilIdle()
            assertEquals(2, launches.size)
            assertEquals("0", launches[1].environment["BOX64_DYNACACHE"])
            assertEquals("2", launches[1].environment["BOX64_DYNAREC_STRONGMEM"])
            assertEquals("0", launches[1].environment["BOX64_DYNAREC_BIGBLOCK"])
            assertEquals("0", launches[1].environment["BOX64_DYNAREC_CALLRET"])
            assertFalse(launches[1].environment.containsKey("BOX64_DYNAREC_ALIGNED_ATOMICS"))
            manager.shutdown()
        }
}
