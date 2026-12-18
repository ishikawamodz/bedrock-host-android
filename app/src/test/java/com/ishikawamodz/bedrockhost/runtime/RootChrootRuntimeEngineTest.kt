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

        // Isolated private tmpfs /dev (NEVER bind full host /dev), mknod + bind fallback, devpts, dev/shm
        assertTrue(inner.contains("mount -t tmpfs -o rw,nosuid,noexec,mode=0755 tmpfs \"\$ROOTFS/dev\""))
        assertTrue(inner.contains("mknod -m 0666 \"\$ROOTFS/dev/null\" c 1 3 2>/dev/null || { : > \"\$ROOTFS/dev/null\" && mount --bind /dev/null \"\$ROOTFS/dev/null\"; }"))
        assertTrue(inner.contains("mknod -m 0666 \"\$ROOTFS/dev/zero\" c 1 5 2>/dev/null || { : > \"\$ROOTFS/dev/zero\" && mount --bind /dev/zero \"\$ROOTFS/dev/zero\"; }"))
        assertTrue(inner.contains("mknod -m 0666 \"\$ROOTFS/dev/random\" c 1 8 2>/dev/null || { : > \"\$ROOTFS/dev/random\" && mount --bind /dev/random \"\$ROOTFS/dev/random\"; }"))
        assertTrue(inner.contains("mknod -m 0666 \"\$ROOTFS/dev/urandom\" c 1 9 2>/dev/null || { : > \"\$ROOTFS/dev/urandom\" && mount --bind /dev/urandom \"\$ROOTFS/dev/urandom\"; }"))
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

        // Sanitized guest env: zero LD_LIBRARY_PATH, LD_PRELOAD, PROOT_*, ANDROID_*; XDG_CACHE_HOME set
        val guestEnv = engine.buildSanitizedGuestEnvironment(spec.environment)
        assertFalse(guestEnv.containsKey("LD_LIBRARY_PATH"))
        assertFalse(guestEnv.containsKey("LD_PRELOAD"))
        assertFalse(guestEnv.containsKey("PROOT_NO_SECCOMP"))
        assertFalse(guestEnv.contains("PROOT_TMP_DIR"))
        assertFalse(guestEnv.containsKey("ANDROID_ROOT"))
        assertFalse(guestEnv.containsKey("ANDROID_DATA"))
        assertEquals("/box64_cache", guestEnv["XDG_CACHE_HOME"])
        assertEquals("/server:/usr/lib/box64-x86_64-linux-gnu", guestEnv["BOX64_LD_LIBRARY_PATH"])
        assertEquals("0", guestEnv["BOX64_DYNAREC_BIGBLOCK"])
        assertEquals("0", guestEnv["BOX64_DYNAREC_CALLRET"])
        assertEquals("256", guestEnv["BOX64_DYNAREC_FORWARD"])
        assertEquals("1", guestEnv["BOX64_DYNAREC_STRONGMEM"])
        assertFalse(inner.contains("'LD_LIBRARY_PATH="))
        assertFalse(inner.contains("'LD_PRELOAD="))
        assertFalse(inner.contains("'PROOT_NO_SECCOMP="))
        assertFalse(inner.contains("'ANDROID_ROOT="))
        assertTrue(inner.contains("'XDG_CACHE_HOME=/box64_cache'"))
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

            // Calling destroy() / destroyForcibly() AFTER exitDeferred completes must NOT dispatch new root kills
            val scriptsBeforePostExitDestroy = synchronized(rootScripts) { rootScripts.size }
            handle.destroy()
            handle.destroyForcibly()
            Thread.sleep(40)
            assertEquals(
                "Post-exit destroy must not issue root kills",
                scriptsBeforePostExitDestroy,
                synchronized(rootScripts) { rootScripts.size },
            )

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
    fun `launch captures delayed real PID asynchronously and executeOneshot dispatches root kill on timeout`() =
        runTest {
            val rootScripts = java.util.Collections.synchronizedList(mutableListOf<String>())
            val releaseExit = CountDownLatch(1)
            val filesDir = tempFolder.newFolder("files-delayed")
            val cacheDir = tempFolder.newFolder("cache-delayed")
            val nativeDir = tempFolder.newFolder("native-delayed")
            File(nativeDir, "libproot.so").writeText("proot")
            File(nativeDir, "libproot_loader.so").writeText("loader")
            val serverDir = File(filesDir, "servers/s1").apply { mkdirs() }
            var observedPidFile: File? = null

            val engine = RootChrootRuntimeEngine(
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
                processExecutor = ProcessExecutor { _, _, _ ->
                    observedPidFile = File(cacheDir, "chroot_run").listFiles().orEmpty().singleOrNull()
                    object : ManagedChildProcess {
                        override val pid: Long = 3001L
                        override val stdoutStream: InputStream = ByteArrayInputStream(ByteArray(0))
                        override val stderrStream: InputStream = ByteArrayInputStream(ByteArray(0))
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
                pidPollTimeoutMs = 20L,
                pidPollIntervalMs = 5L,
                asyncPidPollTimeoutMs = 2_000L,
                oneshotTimeoutMs = 60L,
                ioDispatcher = Dispatchers.IO,
            )

            // 1. Delayed PID write after initial poll window -> dynamically updates handle.pid
            val handle = engine.launch(
                RuntimeLaunchSpec(
                    command = listOf("/usr/local/bin/box64", "/server/bedrock_server"),
                    workingDirectory = "/server",
                    bindMounts = mapOf(serverDir.absolutePath to "/server"),
                ),
            )
            assertEquals(3001L, handle.pid)
            assertNotNull(observedPidFile)
            observedPidFile!!.writeText("88991\n", StandardCharsets.UTF_8)

            var updated = false
            for (i in 0..80) {
                if (handle.pid == 88991L) {
                    updated = true
                    break
                }
                Thread.sleep(10)
            }
            assertTrue("Async PID poller must update handle.pid dynamically", updated)
            handle.destroyForcibly()
            assertEquals(0, handle.exitCode.await())

            // 2. executeOneshot timeout reads PID file and dispatches safe root kill -KILL
            val oneshotRelease = CountDownLatch(1)
            val oneshotRootKills = java.util.Collections.synchronizedList(mutableListOf<String>())
            val oneshotEngine = RootChrootRuntimeEngine(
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
                processExecutor = ProcessExecutor { _, _, _ ->
                    val pf = File(cacheDir, "chroot_run").listFiles().orEmpty().lastOrNull()
                    pf?.writeText("66442\n", StandardCharsets.UTF_8)
                    object : ManagedChildProcess {
                        override val pid: Long = 4001L
                        override val stdoutStream: InputStream = ByteArrayInputStream(ByteArray(0))
                        override val stderrStream: InputStream = ByteArrayInputStream(ByteArray(0))
                        override val stdinStream: OutputStream = ByteArrayOutputStream()
                        override fun waitForExit(): Int {
                            oneshotRelease.await(5, TimeUnit.SECONDS)
                            return 137
                        }
                        override fun destroy() = Unit
                        override fun destroyForcibly() {
                            oneshotRelease.countDown()
                        }
                    }
                },
                rootCommandExecutor = RootCommandExecutor { script, _ ->
                    oneshotRootKills += script
                    RootCommandResult(0, "", "")
                },
                oneshotTimeoutMs = 60L,
                ioDispatcher = Dispatchers.IO,
            )

            val res = oneshotEngine.executeOneshot(
                RuntimeLaunchSpec(
                    command = listOf("/usr/local/bin/box64", "--version"),
                    workingDirectory = "/server",
                ),
            )
            assertEquals(124, res.exitCode)
            var killDispatched = false
            for (i in 0..40) {
                if (synchronized(oneshotRootKills) { oneshotRootKills.any { it.contains("kill -KILL 66442") } }) {
                    killDispatched = true
                    break
                }
                Thread.sleep(10)
            }
            assertTrue("executeOneshot timeout must dispatch safe root kill for real PID", killDispatched)
        }

    @Test
    fun `AdaptiveRuntimeEngine launches RootChroot when root succeeds, falls back to PRoot when denied, and reports backend in probeDiagnostics`() =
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
            val d1 = adaptive.probeDiagnostics()
            assertEquals(ProotRuntimeEngine.ENGINE_ID, d1.activeBackendId)
            assertNull(d1.backendFallbackReason)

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
            val d2 = adaptive.probeDiagnostics()
            assertEquals(RootChrootRuntimeEngine.ENGINE_ID, d2.activeBackendId)
            assertNull(d2.backendFallbackReason)
            assertTrue(d2.buildSanitizedDiagnosticsReport().contains("Backend: root-chroot-box64"))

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
            val d3 = adaptive.probeDiagnostics()
            assertEquals(ProotRuntimeEngine.ENGINE_ID, d3.activeBackendId)
            assertNotNull(d3.backendFallbackReason)
            assertTrue(d3.buildSanitizedDiagnosticsReport().contains("Backend fallback:"))
        }
}
