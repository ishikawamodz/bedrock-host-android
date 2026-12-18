package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

class Box64AndProotEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordedInvocation(
        val command: List<String>,
        val env: Map<String, String>,
        val cwd: File,
    )

    private fun fakeProcess(
        pid: Long = 5555L,
        stdout: String = "",
        stderr: String = "",
        exitCode: Int = 0,
        stdinSink: OutputStream = ByteArrayOutputStream(),
    ): ManagedChildProcess = object : ManagedChildProcess {
        override val pid: Long = pid
        override val stdoutStream: InputStream =
            ByteArrayInputStream(stdout.toByteArray(StandardCharsets.UTF_8))
        override val stderrStream: InputStream =
            ByteArrayInputStream(stderr.toByteArray(StandardCharsets.UTF_8))
        override val stdinStream: OutputStream = stdinSink
        override fun waitForExit(): Int = exitCode
        override fun destroy() = Unit
        override fun destroyForcibly() = Unit
    }

    @Test
    fun `Box64Preset sets exact upstream env vars and never sets BOX64_DYNACACHE_COMPRESS`() {
        assertEquals(
            listOf(Box64Preset.BALANCED, Box64Preset.PERFORMANCE, Box64Preset.SAFE),
            Box64Preset.entries,
        )
        assertEquals("Default", Box64Preset.BALANCED.displayName)
        assertEquals("Performance", Box64Preset.PERFORMANCE.displayName)
        assertEquals("Safe", Box64Preset.SAFE.displayName)

        val balanced = Box64Preset.BALANCED.toEnvMap()
        assertEquals(
            mapOf(
                "BOX64_DYNAREC" to "1",
                "BOX64_DYNAREC_BIGBLOCK" to "0",
                "BOX64_DYNAREC_FORWARD" to "128",
                "BOX64_DYNAREC_CALLRET" to "0",
                "BOX64_DYNAREC_STRONGMEM" to "2",
                "BOX64_DYNAREC_SAFEFLAGS" to "2",
                "BOX64_DYNAREC_WEAKBARRIER" to "1",
                "BOX64_DYNAREC_NATIVEFLAGS" to "1",
                "BOX64_DYNAREC_FASTROUND" to "1",
                "BOX64_DYNAREC_FASTNAN" to "1",
                "BOX64_DYNACACHE" to "1",
                "BOX64_DYNACACHE_LIMIT" to "256",
                "BOX64_DYNACACHE_FOLDER" to "/box64_cache",
                "BOX64_NOBANNER" to "1",
                "BOX64_LOG" to "0",
            ),
            balanced,
        )
        assertFalse(balanced.containsKey("BOX64_DYNACACHE_COMPRESS"))
        assertFalse(balanced.containsKey("BOX64_DYNAREC_PAUSE"))

        val performance = Box64Preset.PERFORMANCE.toEnvMap()
        assertEquals(
            mapOf(
                "BOX64_DYNAREC" to "1",
                "BOX64_DYNAREC_BIGBLOCK" to "0",
                "BOX64_DYNAREC_CALLRET" to "0",
                "BOX64_DYNAREC_FORWARD" to "256",
                "BOX64_DYNAREC_STRONGMEM" to "1",
                "BOX64_DYNAREC_SAFEFLAGS" to "1",
                "BOX64_DYNAREC_WEAKBARRIER" to "1",
                "BOX64_DYNAREC_NATIVEFLAGS" to "1",
                "BOX64_DYNAREC_FASTROUND" to "1",
                "BOX64_DYNAREC_FASTNAN" to "1",
                "BOX64_DYNACACHE" to "1",
                "BOX64_DYNACACHE_LIMIT" to "256",
                "BOX64_DYNACACHE_FOLDER" to "/box64_cache",
                "BOX64_NOBANNER" to "1",
                "BOX64_LOG" to "0",
            ),
            performance,
        )
        assertFalse("Must never set BOX64_DYNAREC_WAIT", performance.containsKey("BOX64_DYNAREC_WAIT"))
        assertFalse("Must never set BOX64_DYNAREC_WAIT", balanced.containsKey("BOX64_DYNAREC_WAIT"))

        val perfNoCachePaused = Box64Preset.PERFORMANCE.toEnvMap(
            dynaCacheEnabled = false,
            dynarecPause = true,
        )
        assertEquals("0", perfNoCachePaused["BOX64_DYNACACHE"])
        assertFalse(perfNoCachePaused.containsKey("BOX64_DYNACACHE_LIMIT"))
        assertFalse(perfNoCachePaused.containsKey("BOX64_DYNACACHE_FOLDER"))
        assertEquals("1", perfNoCachePaused["BOX64_DYNAREC_PAUSE"])

        val balancedPaused = Box64Preset.BALANCED.toEnvMap(dynarecPause = true)
        assertEquals("1", balancedPaused["BOX64_DYNAREC_PAUSE"])

        val safe = Box64Preset.SAFE.toEnvMap()
        assertEquals(
            mapOf(
                "BOX64_DYNAREC" to "1",
                "BOX64_DYNAREC_BIGBLOCK" to "0",
                "BOX64_DYNAREC_FORWARD" to "128",
                "BOX64_DYNAREC_CALLRET" to "0",
                "BOX64_DYNAREC_STRONGMEM" to "2",
                "BOX64_DYNAREC_SAFEFLAGS" to "2",
                "BOX64_DYNAREC_WEAKBARRIER" to "0",
                "BOX64_DYNAREC_NATIVEFLAGS" to "0",
                "BOX64_DYNAREC_FASTROUND" to "0",
                "BOX64_DYNAREC_FASTNAN" to "0",
                "BOX64_DYNACACHE" to "0",
                "BOX64_NOBANNER" to "1",
                "BOX64_LOG" to "0",
            ),
            safe,
        )

        val noCache = Box64Preset.BALANCED.toEnvMap(dynaCacheEnabled = false)
        assertEquals("0", noCache["BOX64_DYNACACHE"])
        assertFalse(noCache.containsKey("BOX64_DYNACACHE_LIMIT"))
        assertFalse(noCache.containsKey("BOX64_DYNACACHE_FOLDER"))
    }

    @Test
    fun `Box64CustomTuning validates allowlists, applies read-only DynaCache and aligned atomics, and SAFE always ignores it`() {
        // Reject out-of-allowlist values
        assertThrows(IllegalArgumentException::class.java) {
            com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(strongMem = 4)
        }
        assertThrows(IllegalArgumentException::class.java) {
            com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(bigBlock = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(callRet = 3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(safeFlags = -1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(forward = 64)
        }

        val custom = com.ishikawamodz.bedrockhost.core.model.Box64CustomTuning(
            enabled = true,
            strongMem = 1,
            bigBlock = 1,
            callRet = 2,
            safeFlags = 0,
            forward = 512,
            alignedAtomics = true,
            dynaCacheReadOnly = true,
        )

        // Disabled tuning does not override preset
        val disabledEnv = Box64Preset.BALANCED.toEnvMap(customTuning = custom.copy(enabled = false))
        assertEquals(Box64Preset.BALANCED.toEnvMap(), disabledEnv)

        // Enabled tuning applies overrides + ALIGNED_ATOMICS=1 + DYNACACHE=2
        val tunedEnv = Box64Preset.BALANCED.toEnvMap(dynaCacheEnabled = true, customTuning = custom)
        assertEquals("1", tunedEnv["BOX64_DYNAREC_STRONGMEM"])
        assertEquals("1", tunedEnv["BOX64_DYNAREC_BIGBLOCK"])
        assertEquals("2", tunedEnv["BOX64_DYNAREC_CALLRET"])
        assertEquals("0", tunedEnv["BOX64_DYNAREC_SAFEFLAGS"])
        assertEquals("512", tunedEnv["BOX64_DYNAREC_FORWARD"])
        assertEquals("1", tunedEnv["BOX64_DYNAREC_ALIGNED_ATOMICS"])
        assertEquals("2", tunedEnv["BOX64_DYNACACHE"])
        assertEquals("/box64_cache", tunedEnv["BOX64_DYNACACHE_FOLDER"])
        assertFalse(tunedEnv.containsKey("BOX64_DYNAREC_WAIT"))

        // dynaCacheEnabled=false overrides dynaCacheReadOnly to 0
        val tunedNoCache = Box64Preset.PERFORMANCE.toEnvMap(dynaCacheEnabled = false, customTuning = custom)
        assertEquals("0", tunedNoCache["BOX64_DYNACACHE"])
        assertFalse(tunedNoCache.containsKey("BOX64_DYNACACHE_FOLDER"))

        // Recovery Safety Invariant: SAFE ALWAYS ignores customTuning
        val safeWithCustom = Box64Preset.SAFE.toEnvMap(dynaCacheEnabled = true, customTuning = custom)
        assertEquals(Box64Preset.SAFE.toEnvMap(dynaCacheEnabled = true), safeWithCustom)
        assertFalse(safeWithCustom.containsKey("BOX64_DYNAREC_ALIGNED_ATOMICS"))
        assertEquals("0", safeWithCustom["BOX64_DYNACACHE"])
        assertEquals("2", safeWithCustom["BOX64_DYNAREC_STRONGMEM"])
        assertEquals("0", safeWithCustom["BOX64_DYNAREC_BIGBLOCK"])
        assertEquals("0", safeWithCustom["BOX64_DYNAREC_CALLRET"])
        assertEquals("2", safeWithCustom["BOX64_DYNAREC_SAFEFLAGS"])
        assertEquals("128", safeWithCustom["BOX64_DYNAREC_FORWARD"])

        // affectsDynaCache returns false when only dynaCacheReadOnly changes
        assertFalse(custom.affectsDynaCache(custom.copy(dynaCacheReadOnly = false)))
        assertTrue(custom.affectsDynaCache(custom.copy(alignedAtomics = false)))
        assertTrue(custom.affectsDynaCache(custom.copy(callRet = 0)))
    }

    @Test
    fun `ProotRuntimeEngine sanitizes guest environment and builds expected PRoot command`() {
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        val nativeLibDir = tempFolder.newFolder("nativeLibs")
        File(nativeLibDir, "libproot.so").writeText("proot")
        File(nativeLibDir, "libproot_loader.so").writeText("loader")

        val posix = JvmPosixOps(pageSize = 16_384, uid = 10442)
        val engine = ProotRuntimeEngine(
            filesDir = filesDir,
            cacheDir = cacheDir,
            nativeLibraryDir = nativeLibDir,
            posixOps = posix,
            dnsServerProvider = DnsServerProvider { listOf("192.168.1.1", "2001:4860:4860::8888") },
            cpuCoreCountProvider = { 8 },
            ioDispatcher = Dispatchers.Unconfined,
        )

        engine.prepareRootfsHygiene()
        assertTrue(File(engine.rootfsDir, "server").isDirectory)
        assertTrue(File(engine.rootfsDir, "box64_cache").isDirectory)
        assertTrue(File(engine.rootfsDir, "tmp").isDirectory)
        assertTrue(File(engine.rootfsDir, "dev/pts").isDirectory)
        assertTrue(File(engine.rootfsDir, "sys").isDirectory)
        assertEquals(
            511, // 0777
            posix.chmodCalls.last { it.path == File(engine.rootfsDir, "tmp").absolutePath }.mode,
        )
        assertEquals(
            "nameserver 192.168.1.1\nnameserver 2001:4860:4860::8888\n",
            File(engine.rootfsDir, "etc/resolv.conf").readText(),
        )
        assertTrue(File(engine.rootfsDir, "etc/hosts").readText().contains("127.0.0.1 localhost"))
        assertTrue(
            File(engine.rootfsDir, "etc/passwd").readText()
                .contains("aid_10442:x:10442:10442::/server:/bin/sh"),
        )
        assertTrue(
            File(engine.rootfsDir, "etc/group").readText()
                .contains("aid_inet:x:3003:aid_10442"),
        )
        assertEquals(
            420,
            posix.chmodCalls.last { it.path == File(engine.rootfsDir, "etc/group").absolutePath }.mode,
        )
        val statText = engine.fakeProcStatFile.readText()
        assertTrue(statText.contains("cpu0 "))
        assertTrue(statText.contains("cpu7 "))
        assertFalse(statText.contains("cpu8 "))
        assertTrue(engine.fakeProcLoadavgFile.isFile)
        assertTrue(engine.fakeProcUptimeFile.isFile)

        // Synthetic /sys/devices/system/cpu/* for lscpu (8 cores -> "0-7\n", mode 0644)
        assertEquals("0-7\n", engine.fakeSysCpuPossibleFile.readText())
        assertEquals("0-7\n", engine.fakeSysCpuOnlineFile.readText())
        assertEquals("0-7\n", engine.fakeSysCpuPresentFile.readText())
        assertEquals(
            420,
            posix.chmodCalls.last { it.path == engine.fakeSysCpuOnlineFile.absolutePath }.mode,
        )
        assertTrue(File(engine.rootfsDir, "sys/devices/system/cpu/possible").isFile)
        assertTrue(File(engine.rootfsDir, "sys/devices/system/cpu/online").isFile)
        assertTrue(File(engine.rootfsDir, "sys/devices/system/cpu/present").isFile)

        val spec = RuntimeLaunchSpec(
            command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
            workingDirectory = "/server",
            environment = mapOf(
                "LD_PRELOAD" to "/system/lib64/evil.so",
                "LD_LIBRARY_PATH" to "/system/lib64",
                "ANDROID_ROOT" to "/system",
                "BOX64_DYNACACHE_COMPRESS" to "1",
                "PROOT_NO_SECCOMP" to "1",
            ) + Box64Preset.BALANCED.toEnvMap(),
            bindMounts = mapOf("/data/user/0/app/files/servers/s1" to "/server"),
        )

        val cmd = engine.buildProotCommand(spec)
        assertEquals(engine.prootBinary.absolutePath, cmd[0])
        assertTrue(cmd.contains("--kill-on-exit"))
        assertTrue(cmd.contains("--link2symlink"))
        assertFalse("Must NEVER pass --root-id", cmd.contains("--root-id"))
        assertTrue(cmd.contains("/usr/local/bin/box64"))
        assertTrue(cmd.contains("/server/bedrock_server"))
        assertTrue(cmd.contains("${engine.fakeProcStatFile.absolutePath}:/proc/stat"))
        assertTrue(cmd.contains("${engine.fakeProcLoadavgFile.absolutePath}:/proc/loadavg"))
        assertTrue(cmd.contains("${engine.fakeProcUptimeFile.absolutePath}:/proc/uptime"))
        assertTrue(cmd.contains("${engine.fakeSysCpuPossibleFile.absolutePath}:/sys/devices/system/cpu/possible"))
        assertTrue(cmd.contains("${engine.fakeSysCpuOnlineFile.absolutePath}:/sys/devices/system/cpu/online"))
        assertTrue(cmd.contains("${engine.fakeSysCpuPresentFile.absolutePath}:/sys/devices/system/cpu/present"))
        assertTrue(cmd.contains("${engine.box64CacheDir.absolutePath}:/box64_cache"))
        assertTrue(cmd.contains("/dev/urandom:/dev/urandom"))
        assertTrue(cmd.contains("/dev/null:/dev/null"))

        val noLink2SymCmd = engine.buildProotCommand(spec, enableLink2Symlink = false)
        assertFalse(noLink2SymCmd.contains("--link2symlink"))

        // Single-core synthetic CPU topology writes "0\n"
        val singleCoreEngine = ProotRuntimeEngine(
            filesDir = tempFolder.newFolder("files-1core"),
            cacheDir = tempFolder.newFolder("cache-1core"),
            nativeLibraryDir = nativeLibDir,
            posixOps = posix,
            cpuCoreCountProvider = { 1 },
            ioDispatcher = Dispatchers.Unconfined,
        )
        singleCoreEngine.prepareRootfsHygiene()
        assertEquals("0\n", singleCoreEngine.fakeSysCpuPossibleFile.readText())
        assertEquals("0\n", singleCoreEngine.fakeSysCpuOnlineFile.readText())
        assertEquals("0\n", singleCoreEngine.fakeSysCpuPresentFile.readText())

        val env = engine.buildSanitizedEnvironment(spec.environment, useNoSeccomp = false)
        assertFalse(env.containsKey("LD_PRELOAD"))
        assertFalse(env.containsKey("LD_LIBRARY_PATH"))
        assertFalse(env.containsKey("ANDROID_ROOT"))
        assertFalse(env.containsKey("BOX64_DYNACACHE_COMPRESS"))
        assertFalse(env.containsKey("PROOT_NO_SECCOMP"))
        assertEquals(engine.prootTmpDir.absolutePath, env["PROOT_TMP_DIR"])
        assertEquals(engine.prootLoaderBinary.absolutePath, env["PROOT_LOADER"])
        assertEquals("/server", env["HOME"])
        assertEquals("/tmp", env["TMPDIR"])
        assertEquals("/box64_cache", env["XDG_CACHE_HOME"])
        assertEquals("/usr/local/bin:/usr/bin:/bin", env["PATH"])
        assertEquals("/server:/usr/lib/box64-x86_64-linux-gnu", env["BOX64_LD_LIBRARY_PATH"])
        assertEquals("/etc/ssl/certs/ca-certificates.crt", env["CURL_CA_BUNDLE"])
        assertEquals("/etc/ssl/certs/ca-certificates.crt", env["SSL_CERT_FILE"])

        assertThrows(IllegalArgumentException::class.java) {
            engine.buildProotCommand(
                RuntimeLaunchSpec(
                    command = listOf("/system/bin/sh", "-c", "id"),
                    workingDirectory = "/server",
                ),
            )
        }
    }

    @Test
    fun `runSelfCheck keeps seccomp on by default and falls back to PROOT_NO_SECCOMP only when uniquely needed`() =
        runTest {
            val filesDir = tempFolder.newFolder("files-sc")
            val cacheDir = tempFolder.newFolder("cache-sc")
            val nativeLibDir = tempFolder.newFolder("native-sc")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")

            val invocations = mutableListOf<RecordedInvocation>()
            var failSeccompOn = false
            var failSeccompOff = false

            val engine = ProotRuntimeEngine(
                filesDir = filesDir,
                cacheDir = cacheDir,
                nativeLibraryDir = nativeLibDir,
                posixOps = JvmPosixOps(pageSize = 16_384, uid = 10100),
                processExecutor = ProcessExecutor { cmd, env, cwd ->
                    invocations += RecordedInvocation(cmd, env, cwd)
                    val noSeccomp = env["PROOT_NO_SECCOMP"] == "1"
                    if (!noSeccomp && failSeccompOn) {
                        fakeProcess(stderr = "proot error: seccomp sigsys", exitCode = 1)
                    } else if (noSeccomp && failSeccompOff) {
                        fakeProcess(stderr = "proot error: exec failed", exitCode = 127)
                    } else {
                        fakeProcess(stdout = "Box64 arm64 v0.4.4 2f130fa with Dynarec\n", exitCode = 0)
                    }
                },
                ioDispatcher = Dispatchers.Unconfined,
            )

            // Case 1: seccomp-ON succeeds -> stays enabled, 1 invocation only
            val passOn = engine.runSelfCheck()
            assertTrue(passOn.succeeded)
            assertFalse(passOn.isDegradedNoSeccomp)
            assertTrue(passOn.diagnostics.seccompEnabled)
            assertEquals(1, invocations.size)
            assertFalse(invocations.single().env.containsKey("PROOT_NO_SECCOMP"))
            assertTrue(invocations.single().command.contains("/usr/local/bin/box64"))

            // Case 2: seccomp-ON fails AND seccomp-OFF succeeds -> degraded mode active
            invocations.clear()
            failSeccompOn = true
            failSeccompOff = false
            val passFallback = engine.runSelfCheck()
            assertTrue(passFallback.succeeded)
            assertTrue(passFallback.isDegradedNoSeccomp)
            assertFalse(passFallback.diagnostics.seccompEnabled)
            assertEquals(2, invocations.size)
            assertEquals("1", invocations[1].env["PROOT_NO_SECCOMP"])
            assertEquals("1", engine.buildSanitizedEnvironment()["PROOT_NO_SECCOMP"])

            // Case 3: BOTH fail -> degraded stays false
            invocations.clear()
            failSeccompOn = true
            failSeccompOff = true
            val bothFail = engine.runSelfCheck()
            assertFalse(bothFail.succeeded)
            assertFalse(bothFail.isDegradedNoSeccomp)
            assertEquals(2, invocations.size)
        }

    @Test
    fun `RuntimeDiagnostics flags non-4KB pages and sanitizes secrets and IPs in report`() {
        val diag = RuntimeDiagnostics(
            deviceAbi = "arm64-v8a",
            pageSizeBytes = 16_384,
            prootPresent = true,
            prootLoaderPresent = true,
            rootfsInstalled = true,
            box64Version = "Box64 arm64 v0.4.4",
            playitInstalled = true,
            cpuCoreCount = 8,
            seccompEnabled = false,
            isDegradedNoSeccomp = true,
            dynaCacheEnabled = true,
            dynaCacheSizeBytes = 12_345_678L,
            selfCheckOutput = "Box64 arm64 v0.4.4",
        )
        assertNotNull(diag.nonStandardPageSizeNote)
        assertNull(diag.copy(pageSizeBytes = 4096).nonStandardPageSizeNote)

        val sensitiveContext = """
            BDS version 1.26.70.3 starting on 127.0.0.1:19132
            LAN address 192.168.1.45:19132 and 10.0.2.15
            Public IP: 203.0.113.42 and IPv6 [2001:db8::42]:19132
            secret = "super_secret_playit_token_abc123"
            --secret another_inline_secret_xyz
        """.trimIndent()

        val report = diag.buildSanitizedDiagnosticsReport(sensitiveContext)
        assertFalse(report.contains("super_secret_playit_token_abc123"))
        assertFalse(report.contains("another_inline_secret_xyz"))
        assertFalse(report.contains("192.168.1.45"))
        assertFalse(report.contains("10.0.2.15"))
        assertFalse(report.contains("203.0.113.42"))
        assertFalse(report.contains("2001:db8::42"))
        assertTrue(report.contains("<REDACTED_SECRET>"))
        assertTrue(report.contains("<REDACTED_LAN_IP>"))
        assertTrue(report.contains("<REDACTED_PUBLIC_IP>"))
        assertTrue(report.contains("<REDACTED_IP>"))
        assertTrue("Must keep 127.0.0.1 loopback", report.contains("127.0.0.1"))
        assertTrue("Must keep BDS version", report.contains("1.26.70.3"))
        assertTrue("Must include 16 KB page note", report.contains("16384-byte"))
    }

    @Test
    fun `BedrockVanillaAdapter tracks Running state, player counts, live locks, and graceful stop`() =
        runTest {
            val serverDir = tempFolder.newFolder("srv")
            File(serverDir, "bedrock_server").writeText("x86_64-elf")
            val stdinCaptor = ByteArrayOutputStream()
            var capturedSpec: RuntimeLaunchSpec? = null

            val fakeEngine = object : RuntimeEngine {
                override val id: String = "fake"
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    capturedSpec = spec
                    val exit = kotlinx.coroutines.CompletableDeferred<Int>()
                    return object : RuntimeProcessHandle {
                        override val pid: Long = 9001L
                        override val outputLines = kotlinx.coroutines.flow.flow {
                            emit("[INFO] Starting Server")
                            emit("[INFO] Server started.")
                            emit("[INFO] Player connected: Steve, xuid: 123456")
                            emit("[INFO] Player disconnected: Steve, xuid: 123456")
                        }
                        override val exitCode = exit
                        override suspend fun writeStdinLine(line: String) {
                            stdinCaptor.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
                            if (line == "stop") {
                                exit.complete(0)
                            }
                        }
                        override fun destroy() {
                            exit.complete(143)
                        }
                        override fun destroyForcibly() {
                            exit.complete(137)
                        }
                    }
                }
                override suspend fun executeOneshot(spec: RuntimeLaunchSpec) =
                    RuntimeExecResult(0, "", "")
                override suspend fun probeDiagnostics() = RuntimeDiagnostics("arm64-v8a", 4096, true, true, true)
            }

            val adapter = BedrockVanillaAdapter(
                runtimeEngine = fakeEngine,
                commandSanitizer = { cmd -> Result.success(cmd.trim()) },
                configUpdater = { _, _ -> Result.success(Unit) },
                ioDispatcher = Dispatchers.Unconfined,
            )

            val instance = ServerInstance(
                id = "srv-1",
                name = "Test",
                box64Preset = Box64Preset.BALANCED,
                networkMode = NetworkMode.PORT_FORWARD,
                createdAtEpochMs = 1L,
            )

            assertFalse(adapter.isLiveLockedPath("worlds/Bedrock level/db/CURRENT"))
            val startResult = adapter.start(ServerStartRequest(instance, serverDir.absolutePath))
            assertTrue(startResult.isSuccess)
            assertEquals(listOf("/usr/local/bin/box64", "/server/bedrock_server"), capturedSpec?.command)
            assertTrue(adapter.state.value is ServerState.Running)
            assertTrue(adapter.isLiveLockedPath("worlds/Bedrock level/db/CURRENT"))
            assertFalse(adapter.isLiveLockedPath("server.properties"))

            val stopResult = adapter.stop(gracefulTimeoutMs = 5_000L)
            assertTrue(stopResult.isSuccess)
            assertEquals("stop\n", stdinCaptor.toString(StandardCharsets.UTF_8.name()))
            assertEquals(ServerState.Stopped, adapter.state.value)
            assertFalse(adapter.isLiveLockedPath("worlds/Bedrock level/db/CURRENT"))
        }

    @Test
    fun `ProotRuntimeEngine launch resolves exitCode eagerly without collecting outputLines, creates dev-shm, binds proc and dev-zero, verifies sha256, and skips symlinks`() =
        runTest {
            val filesDir = tempFolder.newFolder("proot-m36-files")
            val cacheDir = tempFolder.newFolder("proot-m36-cache")
            val nativeLibDir = tempFolder.newFolder("proot-m36-libs")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")

            val serverDir = File(filesDir, "servers/s1").apply { mkdirs() }
            val stdinCaptor = ByteArrayOutputStream()
            var recordedInvocation: RecordedInvocation? = null

            val engine = ProotRuntimeEngine(
                filesDir = filesDir,
                cacheDir = cacheDir,
                nativeLibraryDir = nativeLibDir,
                posixOps = JvmPosixOps(),
                processExecutor = ProcessExecutor { cmd, env, cwd ->
                    recordedInvocation = RecordedInvocation(cmd, env, cwd)
                    fakeProcess(
                        pid = 1234L,
                        stdout = "booted\n",
                        exitCode = 7,
                        stdinSink = stdinCaptor,
                    )
                },
                ioDispatcher = Dispatchers.Unconfined,
            )

            // Rootfs sha256 marker must match pinned digest cleanly
            engine.rootfsDir.mkdirs()
            File(engine.rootfsDir, "usr/local/bin").mkdirs()
            File(engine.rootfsDir, "usr/local/bin/box64").writeText("box64-stub")
            val marker = File(engine.rootfsDir, RuntimeProvisioner.ROOTFS_MARKER_FILE_NAME)
            marker.writeText("0".repeat(64))
            assertFalse(engine.probeDiagnostics().rootfsInstalled)

            marker.writeText(ArtifactManifest.UBUNTU_ROOTFS_ARM64.sha256)
            assertTrue(engine.probeDiagnostics().rootfsInstalled)

            // Persisted self-check restoration hydrates Box64 version & seccomp fallback
            engine.restorePersistedSelfCheck(
                box64Version = "Box64 with Dynarec v0.4.4",
                output = "Box64 v0.4.4 OK",
                degradedNoSeccomp = true,
            )
            val hydrated = engine.probeDiagnostics()
            assertEquals("Box64 with Dynarec v0.4.4", hydrated.box64Version)
            assertTrue(hydrated.isDegradedNoSeccomp)

            // Symlink inside box64_cache must never be followed during computeDirectorySize
            val outsideFile = tempFolder.newFile("outside-big.bin").apply {
                writeBytes(ByteArray(4096) { 1 })
            }
            val box64Cache = engine.box64CacheDir.apply { mkdirs() }
            File(box64Cache, "real.bin").writeBytes(ByteArray(128))
            java.nio.file.Files.createSymbolicLink(
                File(box64Cache, "symlink-loop.bin").toPath(),
                outsideFile.toPath(),
            )
            assertEquals(128L, engine.probeDiagnostics().dynaCacheSizeBytes)

            // Launch WITHOUT collecting handle.outputLines — exitCode must STILL resolve eagerly!
            val handle = engine.launch(
                RuntimeLaunchSpec(
                    workingDirectory = "/server",
                    command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
                    bindMounts = mapOf(serverDir.absolutePath to "/server"),
                ),
            )
            assertEquals(7, handle.exitCode.await())

            // Verify dev/shm hygiene and /proc + /dev/zero binds before synthetic /proc overlays
            assertTrue(File(engine.rootfsDir, "dev/shm").isDirectory)
            val cmd = recordedInvocation!!.command
            val procBindIndex = cmd.indexOf("/proc:/proc")
            val devZeroIndex = cmd.indexOf("/dev/zero:/dev/zero")
            val statOverlayIndex = cmd.indexOfFirst { it.endsWith(":/proc/stat") }
            assertTrue("Missing -b /proc:/proc", procBindIndex > 0 && cmd[procBindIndex - 1] == "-b")
            assertTrue("Missing -b /dev/zero:/dev/zero", devZeroIndex > 0 && cmd[devZeroIndex - 1] == "-b")
            assertTrue("/proc:/proc must precede /proc/stat overlay", procBindIndex < statOverlayIndex)
        }

    @Test
    fun `ProotRuntimeEngine self-check falls back to PROOT_NO_SECCOMP=1 when seccomp-ON hangs`() =
        runTest {
            val filesDir = tempFolder.newFolder("proot-timeout-files")
            val cacheDir = tempFolder.newFolder("proot-timeout-cache")
            val nativeLibDir = tempFolder.newFolder("proot-timeout-libs")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")

            var attempt = 0
            val recordedEnvs = mutableListOf<Map<String, String>>()
            val engine = ProotRuntimeEngine(
                filesDir = filesDir,
                cacheDir = cacheDir,
                nativeLibraryDir = nativeLibDir,
                posixOps = JvmPosixOps(),
                oneshotTimeoutMs = 80L,
                processExecutor = ProcessExecutor { _, env, _ ->
                    attempt++
                    recordedEnvs += env
                    if (attempt == 1) {
                        val released = java.util.concurrent.CountDownLatch(1)
                        object : ManagedChildProcess {
                            override val pid = 901L
                            override val stdoutStream = ByteArrayInputStream(ByteArray(0))
                            override val stderrStream = ByteArrayInputStream(ByteArray(0))
                            override val stdinStream = ByteArrayOutputStream()
                            override fun waitForExit(): Int {
                                released.await(2, java.util.concurrent.TimeUnit.SECONDS)
                                return 137
                            }
                            override fun destroy() = Unit
                            override fun destroyForcibly() {
                                released.countDown()
                            }
                        }
                    } else {
                        fakeProcess(
                            pid = 902L,
                            stdout = "Box64 with Dynarec v0.4.4 built on Mar 2026\n",
                            exitCode = 0,
                        )
                    }
                },
                ioDispatcher = Dispatchers.IO,
            )
            engine.rootfsDir.mkdirs()

            val result = engine.runSelfCheck()
            assertTrue(result.succeeded)
            assertTrue(result.isDegradedNoSeccomp)
            assertEquals(2, attempt)
            assertFalse(recordedEnvs[0].containsKey("PROOT_NO_SECCOMP"))
            assertEquals("1", recordedEnvs[1]["PROOT_NO_SECCOMP"])
        }

    @Test
    fun `ProotRuntimeEngine launch absorbs abrupt IOException on stdout and stderr during process stop`() =
        runTest {
            val filesDir = tempFolder.newFolder("proot-ioe-files")
            val cacheDir = tempFolder.newFolder("proot-ioe-cache")
            val nativeLibDir = tempFolder.newFolder("proot-ioe-libs")
            File(nativeLibDir, "libproot.so").writeText("proot")
            File(nativeLibDir, "libproot_loader.so").writeText("loader")
            val serverDir = File(filesDir, "servers/s1").apply { mkdirs() }

            val engine = ProotRuntimeEngine(
                filesDir = filesDir,
                cacheDir = cacheDir,
                nativeLibraryDir = nativeLibDir,
                posixOps = JvmPosixOps(),
                processExecutor = ProcessExecutor { _, _, _ ->
                    object : ManagedChildProcess {
                        override val pid: Long = 8080L
                        override val stdoutStream: InputStream = object : InputStream() {
                            private var sent = false
                            override fun read(): Int = throw java.io.IOException("Stream closed")
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (!sent) {
                                    sent = true
                                    val data = "[INFO] Server stopping...\n".toByteArray(StandardCharsets.UTF_8)
                                    System.arraycopy(data, 0, b, off, data.size)
                                    return data.size
                                }
                                throw java.io.IOException("Pipe broken on stop")
                            }
                        }
                        override val stderrStream: InputStream = object : InputStream() {
                            override fun read(): Int = throw java.io.IOException("Stderr closed")
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                throw java.io.IOException("Stderr closed")
                            }
                        }
                        override val stdinStream: OutputStream = ByteArrayOutputStream()
                        override fun waitForExit(): Int = 0
                        override fun destroy() = Unit
                        override fun destroyForcibly() = Unit
                    }
                },
                ioDispatcher = Dispatchers.Unconfined,
            )

            val handle = engine.launch(
                RuntimeLaunchSpec(
                    workingDirectory = "/server",
                    command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
                    bindMounts = mapOf(serverDir.absolutePath to "/server"),
                ),
            )
            assertEquals(0, handle.exitCode.await())
        }
}
