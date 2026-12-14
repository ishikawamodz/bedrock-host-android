package com.ishikawamodz.bedrockhost.network

import com.ishikawamodz.bedrockhost.core.model.NetworkMode
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import com.ishikawamodz.bedrockhost.runtime.JvmPosixOps
import com.ishikawamodz.bedrockhost.runtime.ManagedChildProcess
import com.ishikawamodz.bedrockhost.runtime.ProcessExecutor
import com.ishikawamodz.bedrockhost.runtime.RuntimeEngine
import com.ishikawamodz.bedrockhost.runtime.RuntimeExecResult
import com.ishikawamodz.bedrockhost.runtime.RuntimeLaunchSpec
import com.ishikawamodz.bedrockhost.runtime.RuntimeProcessHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PlayitTunnelManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `writeSecretFile, preparePlayitFiles, and buildNativeCommand match playitd v2_1_0 CLI and perms`() {
        val filesDir = tempFolder.newFolder("files")
        val cacheDir = tempFolder.newFolder("cache")
        val posix = JvmPosixOps()
        val manager = PlayitTunnelManager(
            filesDir = filesDir,
            cacheDir = cacheDir,
            posixOps = posix,
            ioDispatcher = Dispatchers.IO,
        )

        manager.playitDir.mkdirs()
        manager.playitBinary.writeText("playitd")
        manager.socketFile.writeText("stale-socket")
        assertTrue(manager.socketFile.exists())

        manager.preparePlayitFiles("secret_abc_123")

        assertFalse("Stale playit.sock must be deleted", manager.socketFile.exists())
        assertTrue(manager.certDir.isDirectory)
        assertTrue(manager.secretFile.isFile)
        assertEquals("secret = \"secret_abc_123\"\n", manager.secretFile.readText())

        assertEquals(
            PlayitTunnelManager.MODE_CERTS_0700,
            posix.chmodCalls.last { it.path == manager.certDir.absolutePath }.mode,
        )
        assertEquals(
            PlayitTunnelManager.MODE_SECRET_0600,
            posix.chmodCalls.last { it.path == manager.secretFile.absolutePath }.mode,
        )

        val cmd = manager.buildNativeCommand()
        assertEquals(
            listOf(
                manager.playitBinary.absolutePath,
                "--secret-path",
                manager.secretFile.absolutePath,
                "--socket-path",
                manager.socketFile.absolutePath,
                "--cert-dir",
                manager.certDir.absolutePath,
            ),
            cmd,
        )
        assertFalse("Never pass --secret inline", cmd.contains("--secret"))

        assertThrows(IllegalArgumentException::class.java) {
            manager.writeSecretFile("bad\"\nsecret")
        }
        assertThrows(IllegalArgumentException::class.java) {
            manager.writeSecretFile("   ")
        }
    }

    @Test
    fun `launches natively outside PRoot, falls back to PRoot only on DNS errors, and rejects non-PLAYIT mode`() =
        runBlocking {
            val filesDir = tempFolder.newFolder("files-run")
            val cacheDir = tempFolder.newFolder("cache-run")
            val posix = JvmPosixOps()

            var nativeBehavior = "stay-alive"
            val nativeCommands = mutableListOf<List<String>>()
            val prootSpecs = mutableListOf<RuntimeLaunchSpec>()
            val stayAliveLatch = CountDownLatch(1)

            val fakeProotEngine = object : RuntimeEngine {
                override val id = "fake-proot"
                override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
                    prootSpecs += spec
                    return object : RuntimeProcessHandle {
                        override val pid = 8001L
                        override val outputLines = emptyFlow<String>()
                        override val exitCode = CompletableDeferred<Int>()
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

            val manager = PlayitTunnelManager(
                filesDir = filesDir,
                cacheDir = cacheDir,
                runtimeEngine = fakeProotEngine,
                processExecutor = ProcessExecutor { cmd, _, _ ->
                    nativeCommands += cmd
                    when (nativeBehavior) {
                        "stay-alive" -> object : ManagedChildProcess {
                            override val pid = 7001L
                            override val stdoutStream: InputStream = ByteArrayInputStream(ByteArray(0))
                            override val stderrStream: InputStream = ByteArrayInputStream(ByteArray(0))
                            override val stdinStream: OutputStream = ByteArrayOutputStream()
                            override fun waitForExit(): Int {
                                stayAliveLatch.await(2, TimeUnit.SECONDS)
                                return 0
                            }
                            override fun destroy() {
                                stayAliveLatch.countDown()
                            }
                            override fun destroyForcibly() {
                                stayAliveLatch.countDown()
                            }
                        }

                        "dns-error" -> object : ManagedChildProcess {
                            override val pid = 7002L
                            override val stdoutStream: InputStream = ByteArrayInputStream(ByteArray(0))
                            override val stderrStream: InputStream = ByteArrayInputStream(
                                "ERROR failed to lookup address information: Try again\n"
                                    .toByteArray(StandardCharsets.UTF_8),
                            )
                            override val stdinStream: OutputStream = ByteArrayOutputStream()
                            override fun waitForExit(): Int = 1
                            override fun destroy() = Unit
                            override fun destroyForcibly() = Unit
                        }

                        else -> object : ManagedChildProcess {
                            override val pid = 7003L
                            override val stdoutStream: InputStream = ByteArrayInputStream(ByteArray(0))
                            override val stderrStream: InputStream = ByteArrayInputStream(
                                "ERROR invalid agent secret super_secret_xyz\n"
                                    .toByteArray(StandardCharsets.UTF_8),
                            )
                            override val stdinStream: OutputStream = ByteArrayOutputStream()
                            override fun waitForExit(): Int = 1
                            override fun destroy() = Unit
                            override fun destroyForcibly() = Unit
                        }
                    }
                },
                posixOps = posix,
                startupProbeWindowMs = 150L,
                ioDispatcher = Dispatchers.IO,
            )

            manager.playitDir.mkdirs()
            manager.playitBinary.writeText("playitd")

            // 1. Rejects non-PLAYIT mode
            val nonPlayit = manager.start(
                NetworkMode.PORT_FORWARD,
                PlayitTunnelConfig(secretKey = "super_secret_xyz"),
            )
            assertTrue(nonPlayit.isFailure)
            assertTrue(nativeCommands.isEmpty())

            // 2. Native launch succeeds without touching PRoot
            nativeBehavior = "stay-alive"
            val nativeRes = manager.start(
                NetworkMode.PLAYIT,
                PlayitTunnelConfig(secretKey = "super_secret_xyz"),
            )
            assertTrue(nativeRes.isSuccess)
            assertEquals(PlayitLaunchBackend.NATIVE, nativeRes.getOrThrow())
            assertTrue(prootSpecs.isEmpty())
            manager.stop()

            // 3. Native DNS error triggers PRoot fallback
            nativeBehavior = "dns-error"
            val fallbackRes = manager.start(
                NetworkMode.PLAYIT,
                PlayitTunnelConfig(secretKey = "super_secret_xyz"),
            )
            assertTrue(fallbackRes.isSuccess)
            assertEquals(PlayitLaunchBackend.PROOT_FALLBACK, fallbackRes.getOrThrow())
            assertEquals(1, prootSpecs.size)
            assertEquals("/playit/playitd", prootSpecs.single().command.first())
            manager.stop()

            // 4. Non-DNS auth error fails directly without PRoot fallback and redacts secret
            nativeBehavior = "auth-error"
            val authFailRes = manager.start(
                NetworkMode.PLAYIT,
                PlayitTunnelConfig(secretKey = "super_secret_xyz"),
            )
            assertTrue(authFailRes.isFailure)
            assertEquals(1, prootSpecs.size) // Still 1: no new PRoot fallback
            val errMsg = authFailRes.exceptionOrNull()?.message ?: ""
            assertFalse(errMsg.contains("super_secret_xyz"))
            assertTrue(errMsg.contains("<REDACTED_SECRET>"))

            // 5. Dual-tunnel 1:1 UDP range mapping validation
            val dualConfig = PlayitTunnelConfig(
                secretKey = "super_secret_xyz",
                mode = PlayitTunnelMode.DUAL_TUNNEL_TCP_AND_UDP_RANGE,
                localLanIp = "192.168.1.45",
                assignedUdpRange = PortRange(30000, 30004),
            )
            val dualMapping = manager.buildDualTunnelUdpMapping(dualConfig).getOrThrow()!!
            assertEquals("192.168.1.45:30000-30004:30000-30004", dualMapping.format())
            manager.shutdown()
        }

    @Test
    fun `unexpected exit after startup transitions status to stopped with redacted error and retains recentLogs`() =
        runBlocking {
            val filesDir = tempFolder.newFolder("files-watch")
            val cacheDir = tempFolder.newFolder("cache-watch")
            val exitLatch = CountDownLatch(1)
            val manager = PlayitTunnelManager(
                filesDir = filesDir,
                cacheDir = cacheDir,
                processExecutor = ProcessExecutor { _, _, _ ->
                    object : ManagedChildProcess {
                        override val pid = 8001L
                        override val stdoutStream = ByteArrayInputStream(
                            "connected tunnel endpoint super_secret_xyz\n".toByteArray(StandardCharsets.UTF_8),
                        )
                        override val stderrStream = ByteArrayInputStream(
                            "fatal tunnel disconnect super_secret_xyz\n".toByteArray(StandardCharsets.UTF_8),
                        )
                        override val stdinStream = ByteArrayOutputStream()
                        override fun waitForExit(): Int {
                            exitLatch.await(2, TimeUnit.SECONDS)
                            return 2
                        }
                        override fun destroy() = Unit
                        override fun destroyForcibly() {
                            exitLatch.countDown()
                        }
                    }
                },
                posixOps = JvmPosixOps(),
                startupProbeWindowMs = 60L,
                ioDispatcher = Dispatchers.IO,
            )
            manager.playitDir.mkdirs()
            manager.playitBinary.writeText("playitd")

            val startRes = manager.start(
                NetworkMode.PLAYIT,
                PlayitTunnelConfig(secretKey = "super_secret_xyz"),
            )
            assertTrue(startRes.isSuccess)
            assertTrue(manager.status.value.running)
            assertTrue(manager.recentLogs.value.isNotEmpty())

            // Simulate unexpected process exit after startup probe window
            exitLatch.countDown()
            val deadline = System.currentTimeMillis() + 2_000L
            while (manager.status.value.running && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
            }

            assertFalse(manager.status.value.running)
            val lastErr = manager.status.value.lastError ?: ""
            assertTrue(lastErr.contains("exited unexpectedly", ignoreCase = true))
            assertFalse(lastErr.contains("super_secret_xyz"))
            assertTrue(manager.recentLogs.value.all { !it.second.contains("super_secret_xyz") })
            manager.shutdown()
        }
}
