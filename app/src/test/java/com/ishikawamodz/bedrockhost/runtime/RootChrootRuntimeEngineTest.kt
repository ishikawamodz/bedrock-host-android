package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.service.RootCommandExecutor
import com.ishikawamodz.bedrockhost.service.RootCommandResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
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
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RootChrootRuntimeEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createEngines(
        uid: Int = 10442,
        prootExecutor: ProcessExecutor = ProcessExecutor { _, _, _ -> error("unexpected proot start") },
        chrootExecutor: ProcessExecutor = ProcessExecutor { _, _, _ -> error("unexpected chroot start") },
        rootCommandExecutor: RootCommandExecutor = RootCommandExecutor { _, _ ->
            RootCommandResult(0, "uid=0(root)\n", "")
        },
        pidPollTimeoutMs: Long = 200L,
        pidPollIntervalMs: Long = 5L,
    ): Triple<ProotRuntimeEngine, RootChrootRuntimeEngine, File> {
        val filesDir = tempFolder.newFolder("files-${System.nanoTime()}")
        val cacheDir = tempFolder.newFolder("cache-${System.nanoTime()}")
        val nativeDir = tempFolder.newFolder("native-${System.nanoTime()}")
        File(nativeDir, "libproot.so").writeText("proot")
        File(nativeDir, "libproot_loader.so").writeText("loader")
        val posix = JvmPosixOps(uid = uid)
        val proot = ProotRuntimeEngine(
            filesDir = filesDir,
            cacheDir = cacheDir,
            nativeLibraryDir = nativeDir,
            posixOps = posix,
            processExecutor = prootExecutor,
            ioDispatcher = Dispatchers.Unconfined,
        )
        val rootChroot = RootChrootRuntimeEngine(
            filesDir = filesDir,
            cacheDir = cacheDir,
            prootEngine = proot,
            posixOps = posix,
            processExecutor = chrootExecutor,
            rootCommandExecutor = rootCommandExecutor,
            pidPollTimeoutMs = pidPollTimeoutMs,
            pidPollIntervalMs = pidPollIntervalMs,
            ioDispatcher = Dispatchers.Unconfined,
        )
        return Triple(proot, rootChroot, filesDir)
    }

    @Test
    fun `buildChrootLaunchScript emits fail-closed mount isolation, minimal tmpfs dev, PID file, userspec, CWD, clean env, and POSIX quoting`() {
        val (_, engine, filesDir) = createEngines(uid = 10442)
        val serverDir = File(filesDir, "servers/my 'smp' world").apply { mkdirs() }
        val pidFile = File(engine.chrootRunDir.apply { mkdirs() }, "test.pid").apply { writeText("") }

        val spec = RuntimeLaunchSpec(
            command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
            workingDirectory = "/server",
            environment = mapOf(
                "LD_LIBRARY_PATH" to "/system/lib64",
                "LD_PRELOAD" to "/evil.so",
                "PROOT_NO_SECCOMP" to "1",
                "PROOT_TMP_DIR" to "/tmp/bad",
                "ANDROID_ROOT" to "/system",
                "ANDROID_DATA" to "/data",
            ) + Box64Preset.PERFORMANCE.toEnvMap(),
            bindMounts = mapOf(serverDir.absolutePath to "/server"),
        )

        val inner = engine.buildInnerChrootScript(spec = spec, appUid = 10442, pidFile = pidFile)
        val script = engine.buildChrootLaunchScript(spec = spec, appUid = 10442, pidFile = pidFile)

        // Outer unshare -m with /system/bin/toybox fallback
        assertTrue(script.contains("command -v unshare"))
        assertTrue(script.contains("exec unshare -m /system/bin/sh -eu -c "))
        assertTrue(script.contains("/system/bin/toybox unshare -m /system/bin/sh -eu -c "))

        // Validate POSIX shell syntax of BOTH outer and inner scripts if /bin/sh is available
        if (File("/bin/sh").canExecute()) {
            assertEquals(0, ProcessBuilder("/bin/sh", "-n", "-c", script).start().waitFor())
            assertEquals(0, ProcessBuilder("/bin/sh", "-n", "-c", inner).start().waitFor())
        }

        // Fail-closed mount propagation isolation (never || true on isolation)
        assertTrue(inner.contains("mount --make-rslave / 2>/dev/null"))
        assertTrue(inner.contains("mount -o rslave / / 2>/dev/null"))
        assertTrue(inner.contains("mount -o rslave rootfs / 2>/dev/null"))
        assertTrue(inner.contains("mount -o rprivate / / 2>/dev/null"))
        assertTrue(inner.contains("mount -o rprivate rootfs / 2>/dev/null"))
        assertTrue(inner.contains("Failed to isolate mount namespace"))

        // Isolated private tmpfs /dev (NEVER bind full host /dev), minimal devices, devpts, dev/shm
        assertTrue(inner.contains("mount -t tmpfs -o rw,nosuid,noexec,mode=0755 tmpfs \"\$ROOTFS/dev\""))
        assertTrue(inner.contains("for DEV_NODE in null zero urandom random; do"))
        assertTrue(inner.contains("ln -sf /proc/self/fd \"\$ROOTFS/dev/fd\""))
        assertTrue(inner.contains("mount -t devpts"))
        assertTrue(inner.contains("mount -t tmpfs -o rw,nosuid,nodev,mode=1777 tmpfs \"\$ROOTFS/dev/shm\""))
        assertFalse("Must never bind full host /dev", inner.contains("mount --bind /dev \"\$ROOTFS/dev\""))

        // Pre-created PID file overwritten in-place right before exec
        assertTrue(inner.contains("printf '%s\\n' \"\$\$\" > \"\$PID_FILE\""))

        // Privilege drop, clean env -i, explicit cd "$1" && shift && exec "$@"
        assertTrue(inner.contains("--userspec=\"10442:10442\" --groups=\"10442,3003\""))
        assertTrue(inner.contains("/usr/bin/env -i"))
        assertTrue(inner.contains("cd \"\$1\" && shift && exec \"\$@\""))
        assertTrue(inner.contains("'/server'"))
        assertTrue(inner.contains("'/usr/local/bin/box64'"))
        assertTrue(inner.contains("'/server/bedrock_server'"))

        // Sanitized guest env: zero LD_LIBRARY_PATH, LD_PRELOAD, PROOT_*, ANDROID_*
        val guestEnv = engine.buildSanitizedGuestEnvironment(spec.environment)
        assertFalse(guestEnv.containsKey("LD_LIBRARY_PATH"))
        assertFalse(guestEnv.containsKey("LD_PRELOAD"))
        assertFalse(guestEnv.containsKey("PROOT_NO_SECCOMP"))
        assertFalse(guestEnv.contains("PROOT_TMP_DIR"))
        assertFalse(guestEnv.containsKey("ANDROID_ROOT"))
        assertFalse(guestEnv.containsKey("ANDROID_DATA"))
        assertEquals("/server:/usr/lib/box64-x86_64-linux-gnu", guestEnv["BOX64_LD_LIBRARY_PATH"])
        assertEquals("2", guestEnv["BOX64_DYNAREC_BIGBLOCK"])
        assertEquals("1", guestEnv["BOX64_DYNAREC_CALLRET"])
        assertFalse(inner.contains("'LD_LIBRARY_PATH="))
        assertFalse(inner.contains("'LD_PRELOAD="))
        assertFalse(inner.contains("'PROOT_NO_SECCOMP="))
        assertFalse(inner.contains("'ANDROID_ROOT="))
        assertTrue(inner.contains("'BOX64_LD_LIBRARY_PATH=/server:/usr/lib/box64-x86_64-linux-gnu'"))

        // POSIX single-quote escaping preserves spaces and single quotes safely
        assertEquals("'foo'\"'\"'bar'", RootChrootRuntimeEngine.quotePosixArg("foo'bar"))
        assertThrows(IllegalArgumentException::class.java) {
            RootChrootRuntimeEngine.quotePosixArg("bad\u0000arg")
        }

        // Security rejections: host escape, invalid uid, traversal workingDirectory
        val outsideDir = tempFolder.newFolder("outside-escape")
        assertThrows(IllegalArgumentException::class.java) {
            engine.buildChrootLaunchScript(
                spec = spec.copy(bindMounts = mapOf(outsideDir.absolutePath to "/server")),
                appUid = 10442,
                pidFile = pidFile,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.buildChrootLaunchScript(spec = spec, appUid = 0, pidFile = pidFile)
        }
        assertThrows(IllegalArgumentException::class.java) {
            engine.buildChrootLaunchScript(
                spec = spec.copy(workingDirectory = "/server/../etc"),
                appUid = 10442,
                pidFile = pidFile,
            )
        }
    }

    @Test
    fun `launch resolves real PID, verifies cmdline on root kill, relabels before exitCode completes, and survives abrupt IOException`() =
        runTest {
            val rootScripts = java.util.Collections.synchronizedList(mutableListOf<String>())
            val releaseExit = CountDownLatch(1)
            var pidFilePathObserved: File? = null

            val filesDir = tempFolder.newFolder("files-launch")
            val cacheDir = tempFolder.newFolder("cache-launch")
            val nativeDir = tempFolder.newFolder("native-pid")
            File(nativeDir, "libproot.so").writeText("proot")
            File(nativeDir, "libproot_loader.so").writeText("loader")
            val serverDir = File(filesDir, "servers/s1").apply { mkdirs() }

            val chrootWithPidWrite = RootChrootRuntimeEngine(
                filesDir = filesDir,
                cacheDir = cacheDir,
                prootEngine = ProotRuntimeEngine(
                    filesDir = filesDir,
                    cacheDir = cacheDir,
                    nativeLibraryDir = nativeDir,
                    posixOps = JvmPosixOps(uid = 10442),
                    ioDispatcher = Dispatchers.Unconfined,
                ),
                posixOps = JvmPosixOps(uid = 10442),
                processExecutor = ProcessExecutor { cmd, _, _ ->
                    assertEquals("su", cmd[0])
                    assertEquals("-c", cmd[1])
                    val pidFiles = File(cacheDir, "chroot_run").listFiles().orEmpty()
                    pidFilePathObserved = pidFiles.singleOrNull()
                    pidFilePathObserved?.writeText("77889\n", StandardCharsets.UTF_8)
                    object : ManagedChildProcess {
                        override val pid: Long = 2001L
                        override val stdoutStream: InputStream = object : InputStream() {
                            private var sent = false
                            override fun read(): Int = throw IOException("pipe closed")
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                if (!sent) {
                                    sent = true
                                    val data = "[INFO] Server started.\n".toByteArray(StandardCharsets.UTF_8)
                                    System.arraycopy(data, 0, b, off, data.size)
                                    return data.size
                                }
                                throw IOException("abrupt stop pipe close")
                            }
                        }
                        override val stderrStream: InputStream = object : InputStream() {
                            override fun read(): Int = throw IOException("stderr closed")
                            override fun read(b: ByteArray, off: Int, len: Int): Int {
                                throw IOException("stderr closed")
                            }
                        }
                        override val stdinStream: OutputStream = ByteArrayOutputStream()
                        override fun waitForExit(): Int {
                            releaseExit.await(5, TimeUnit.SECONDS)
                            return 0
                        }
                        override fun destroy() = Unit
                        override fun destroyForcibly() {
                            releaseExit.countDown()
                        }
                    }
                },
                rootCommandExecutor = RootCommandExecutor { script, _ ->
                    rootScripts += script
                    RootCommandResult(0, "", "")
                },
                pidPollTimeoutMs = 200L,
                pidPollIntervalMs = 5L,
                ioDispatcher = Dispatchers.IO,
            )

            val handle = chrootWithPidWrite.launch(
                RuntimeLaunchSpec(
                    command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
                    workingDirectory = "/server",
                    bindMounts = mapOf(serverDir.absolutePath to "/server"),
                ),
            )

            // Real PID from pre-created PID file is exposed
            assertEquals(77889L, handle.pid)
            assertNotNull(pidFilePathObserved)

            // destroy() dispatches cmdline-checked kill -TERM
            handle.destroy()
            // destroyForcibly() dispatches cmdline-checked kill -KILL and unblocks waitForExit()
            handle.destroyForcibly()

            val exitCode = handle.exitCode.await()
            assertEquals(0, exitCode)

            // Relabel MUST have already completed BEFORE exitCode resolved!
            val capturedRelabelBeforeComplete = synchronized(rootScripts) { rootScripts.toList() }.any {
                it.contains("chown -R 10442:10442") &&
                    it.contains("chcon -R --reference=") &&
                    it.contains("restorecon -R")
            }
            assertTrue("SELinux relabel must execute before exitCode completes", capturedRelabelBeforeComplete)

            // Output stream drained cleanly despite abrupt IOException
            val lines = handle.outputLines.toList()
            assertTrue(lines.any { it.contains("Server started.") })

            // Verify cmdline-checked kill scripts were dispatched
            val killTerm = RootChrootRuntimeEngine.buildSafeRootKillScript(77889L, force = false)
            assertTrue(killTerm.contains("/proc/77889/cmdline"))
            assertTrue(killTerm.contains("*box64*|*bedrock_server*"))
            assertTrue(killTerm.contains("kill -TERM 77889"))
            val killForce = RootChrootRuntimeEngine.buildSafeRootKillScript(77889L, force = true)
            assertTrue(killForce.contains("kill -KILL 77889"))
            assertThrows(IllegalArgumentException::class.java) {
                RootChrootRuntimeEngine.buildSafeRootKillScript(1L, force = false)
            }

            // Wait briefly for finally block to delete the PID file
            var deleted = false
            for (i in 0..40) {
                if (pidFilePathObserved?.exists() == false) {
                    deleted = true
                    break
                }
                Thread.sleep(10)
            }
            assertTrue("PID file must be deleted in finally", deleted)
        }

    @Test
    fun `AdaptiveRuntimeEngine launches RootChroot when root succeeds and falls back to PRoot when root denied`() =
        runTest {
            var prootLaunchCount = 0
            var chrootLaunchCount = 0
            var rootProbeCount = 0
            var allowRoot = true

            val fakeManaged: () -> ManagedChildProcess = {
                object : ManagedChildProcess {
                    override val pid: Long = 3333L
                    override val stdoutStream = ByteArrayInputStream(ByteArray(0))
                    override val stderrStream = ByteArrayInputStream(ByteArray(0))
                    override val stdinStream = ByteArrayOutputStream()
                    override fun waitForExit(): Int = 0
                    override fun destroy() = Unit
                    override fun destroyForcibly() = Unit
                }
            }

            val (proot, rootChroot, filesDir) = createEngines(
                prootExecutor = ProcessExecutor { _, _, _ ->
                    prootLaunchCount++
                    fakeManaged()
                },
                chrootExecutor = ProcessExecutor { _, _, _ ->
                    chrootLaunchCount++
                    fakeManaged()
                },
                rootCommandExecutor = RootCommandExecutor { script, _ ->
                    if (script == "id") {
                        rootProbeCount++
                        if (allowRoot) RootCommandResult(0, "uid=0(root)\n", "")
                        else RootCommandResult(1, "", "Permission denied")
                    } else {
                        RootCommandResult(0, "", "")
                    }
                },
                pidPollTimeoutMs = 10L,
                pidPollIntervalMs = 2L,
            )

            val serverDir = File(filesDir, "servers/s1").apply { mkdirs() }
            val spec = RuntimeLaunchSpec(
                command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
                workingDirectory = "/server",
                bindMounts = mapOf(serverDir.absolutePath to "/server"),
            )

            val adaptive = AdaptiveRuntimeEngine(proot, rootChroot)

            // 1. Default off -> PRoot directly, zero su probes
            adaptive.preferRootChroot = false
            val h1 = adaptive.launch(spec)
            assertEquals(0, h1.exitCode.await())
            assertEquals(0, rootProbeCount)
            assertEquals(1, prootLaunchCount)
            assertEquals(0, chrootLaunchCount)
            assertEquals(ProotRuntimeEngine.ENGINE_ID, adaptive.lastLaunchBackendId)
            assertFalse(adaptive.isRootChrootActive)
            assertNull(adaptive.lastFallbackReason)

            // 2. Opt-in enabled + root available -> RootChroot launches
            adaptive.preferRootChroot = true
            allowRoot = true
            val h2 = adaptive.launch(spec)
            assertEquals(0, h2.exitCode.await())
            assertEquals(1, rootProbeCount)
            assertEquals(1, chrootLaunchCount)
            assertEquals(RootChrootRuntimeEngine.ENGINE_ID, adaptive.lastLaunchBackendId)
            assertTrue(adaptive.isRootChrootActive)
            assertNull(adaptive.lastFallbackReason)

            // 3. Opt-in enabled + temp root cleared/denied -> automatic fallback to PRoot
            allowRoot = false
            val h3 = adaptive.launch(spec)
            assertEquals(0, h3.exitCode.await())
            assertEquals(2, rootProbeCount)
            assertEquals(2, prootLaunchCount)
            assertEquals(1, chrootLaunchCount)
            assertEquals(ProotRuntimeEngine.ENGINE_ID, adaptive.lastLaunchBackendId)
            assertFalse(adaptive.isRootChrootActive)
            assertNotNull(adaptive.lastFallbackReason)
        }
}
