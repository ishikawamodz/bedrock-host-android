package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import com.ishikawamodz.bedrockhost.service.RootCommandExecutor
import com.ishikawamodz.bedrockhost.service.SystemRootCommandExecutor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

/**
 * Universal Zero-PRoot [RuntimeEngine] executing Box64 + BDS inside an isolated private Linux
 * mount namespace (`unshare -m` + fail-closed `rslave`/`rprivate`), private minimal `tmpfs` `/dev`,
 * and privilege-dropped Ubuntu 24.04 ARM64 `chroot` (`--userspec=<uid>:<uid> --groups=<uid>,3003`).
 *
 * Security & universal compatibility invariants:
 * - Zero cold-start `su` probes (root is probed strictly on demand when launching or user-tested).
 * - Zero unescaped user strings in `su -c`: all paths, env entries, and args are canonicalized,
 *   contained inside `filesDir` or `cacheDir`, and POSIX single-quoted via [quotePosixArg].
 * - Pre-creates the PID file as the non-root app process so SELinux MLS categories remain readable,
 *   then overwrites it in-place right before `exec`.
 * - Verifies `/proc/<pid>/cmdline` contains `box64` or `bedrock_server` before issuing root kills.
 * - Restores ownership and SELinux context via `chown` + `chcon --reference` / `restorecon` BEFORE
 *   completing `exitCode` so post-exit file operations and hot backups never fail under enforcing SELinux.
 */
class RootChrootRuntimeEngine(
    private val filesDir: File,
    private val cacheDir: File,
    private val prootEngine: ProotRuntimeEngine,
    private val posixOps: PosixOps = AndroidPosixOps,
    private val processExecutor: ProcessExecutor = SystemProcessExecutor,
    private val rootCommandExecutor: RootCommandExecutor = SystemRootCommandExecutor(),
    private val pidPollTimeoutMs: Long = DEFAULT_PID_POLL_TIMEOUT_MS,
    private val pidPollIntervalMs: Long = DEFAULT_PID_POLL_INTERVAL_MS,
    private val relabelTimeoutMs: Long = DEFAULT_RELABEL_TIMEOUT_MS,
    private val rootProbeTimeoutMs: Long = DEFAULT_ROOT_PROBE_TIMEOUT_MS,
    private val oneshotTimeoutMs: Long = DEFAULT_ONESHOT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val asyncPidPollTimeoutMs: Long = DEFAULT_ASYNC_PID_POLL_TIMEOUT_MS,
) : RuntimeEngine {

    companion object {
        const val ENGINE_ID = "root-chroot-box64"
        const val DEFAULT_PID_POLL_TIMEOUT_MS = 1_000L
        const val DEFAULT_ASYNC_PID_POLL_TIMEOUT_MS = 15_000L
        const val DEFAULT_PID_POLL_INTERVAL_MS = 25L
        const val DEFAULT_RELABEL_TIMEOUT_MS = 4_000L
        const val DEFAULT_ROOT_PROBE_TIMEOUT_MS = 3_000L
        const val DEFAULT_ONESHOT_TIMEOUT_MS = 15_000L
        const val ROOT_KILL_TIMEOUT_MS = 3_000L
        private const val LAUNCH_OUTPUT_CHANNEL_CAPACITY = 512

        private const val DEFAULT_HOST_SU_PATH =
            "/product/bin:/apex/com.android.runtime/bin:/apex/com.android.art/bin:/system_ext/bin:/system/bin:/system/xbin:/odm/bin:/vendor/bin:/vendor/xbin:/sbin:/debug_ramdisk"

        private val ENV_KEY_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")

        private val FORBIDDEN_GUEST_ENV_KEYS = setOf(
            "LD_PRELOAD",
            "LD_LIBRARY_PATH",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH",
            "BOX64_DYNACACHE_COMPRESS",
        )

        private val RESERVED_GUEST_MOUNT_PATHS = setOf(
            "/",
            "/proc",
            "/sys",
            "/dev",
            "/dev/pts",
            "/dev/shm",
        )

        /**
         * Safely quotes any string as a single POSIX shell word using single quotes.
         * Rejects NUL bytes which cannot exist in POSIX argv/env.
         */
        fun quotePosixArg(value: String): String {
            require(!value.contains('\u0000')) { "POSIX argument must not contain NUL byte" }
            return "'" + value.replace("'", "'\"'\"'") + "'"
        }

        /**
         * Builds a safe root kill command that verifies `/proc/<pid>/cmdline` still belongs to
         * `box64` or `bedrock_server` before signaling the process, guarding against PID reuse.
         */
        fun buildSafeRootKillScript(pid: Long, force: Boolean): String {
            require(pid > 1L) { "Target PID must be > 1 (got $pid)" }
            val signal = if (force) "KILL" else "TERM"
            return "if [ -r /proc/$pid/cmdline ]; then " +
                "CMDLINE=\"\$(tr '\\0' ' ' < /proc/$pid/cmdline 2>/dev/null || true)\"; " +
                "case \"\$CMDLINE\" in " +
                "*box64*|*bedrock_server*) kill -$signal $pid 2>/dev/null || true ;; " +
                "esac; " +
                "fi"
        }
    }

    override val id: String = ENGINE_ID

    private val exceptionHandler = CoroutineExceptionHandler { _, _ ->
        // Swallow background pipe-close or detached cleanup exceptions.
    }
    private val detachedOpsScope = CoroutineScope(SupervisorJob() + ioDispatcher + exceptionHandler)

    val rootfsDir: File get() = prootEngine.rootfsDir
    val box64CacheDir: File get() = prootEngine.box64CacheDir
    val chrootRunDir: File get() = File(cacheDir, "chroot_run")

    /**
     * On-demand root probe (`su -c id` -> exit `0` + `uid=0`).
     * NEVER invoked automatically on app cold start.
     */
    suspend fun isRootAvailable(): Boolean {
        val result = runCatching {
            rootCommandExecutor.execute("id", rootProbeTimeoutMs)
        }.getOrNull() ?: return false
        return result.exitCode == 0 && result.stdout.contains("uid=0")
    }

    /**
     * Builds a sanitized guest environment for Ubuntu 24.04 ARM64 + Box64 inside native chroot.
     *
     * Strips `PROOT_*`, `ANDROID_*`, `LD_PRELOAD`, and `LD_LIBRARY_PATH` so Ubuntu's native
     * `/etc/ld.so.cache` resolves ARM64 glibc libraries cleanly while keeping
     * `BOX64_LD_LIBRARY_PATH=/server:/usr/lib/box64-x86_64-linux-gnu`.
     */
    fun buildSanitizedGuestEnvironment(
        specEnv: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val env = linkedMapOf(
            "HOME" to "/server",
            "TMPDIR" to "/tmp",
            "XDG_CACHE_HOME" to "/box64_cache",
            "PATH" to "/usr/local/bin:/usr/bin:/bin",
            "BOX64_LD_LIBRARY_PATH" to "/server:/usr/lib/box64-x86_64-linux-gnu",
            "CURL_CA_BUNDLE" to "/etc/ssl/certs/ca-certificates.crt",
            "SSL_CERT_FILE" to "/etc/ssl/certs/ca-certificates.crt",
        )
        for ((key, value) in specEnv) {
            if (!ENV_KEY_REGEX.matches(key)) continue
            if (key.startsWith("PROOT_") || key.startsWith("ANDROID_")) continue
            if (key in FORBIDDEN_GUEST_ENV_KEYS) continue
            if (value.contains('\u0000') || value.contains('\n') || value.contains('\r')) continue
            env[key] = value
        }
        return env
    }

    /**
     * Builds the fail-closed `su -c` launch script using an isolated private mount namespace
     * (`unshare -m`), fail-closed `rslave`/`rprivate` mount propagation isolation, minimal private
     * `tmpfs` `/dev`, in-place PID recording, privilege drop (`--userspec` + `--groups`), clean
     * `env -i`, and explicit `cd <workingDirectory>` before `exec`.
     */
    fun buildChrootLaunchScript(
        spec: RuntimeLaunchSpec,
        appUid: Int,
        pidFile: File,
    ): String {
        val innerScript = buildInnerChrootScript(spec = spec, appUid = appUid, pidFile = pidFile)
        val quotedInner = quotePosixArg(innerScript)
        return buildString {
            appendLine("set -eu")
            appendLine("if command -v unshare >/dev/null 2>&1; then")
            appendLine("  exec unshare -m /system/bin/sh -eu -c $quotedInner")
            appendLine("elif [ -x /system/bin/toybox ]; then")
            appendLine("  exec /system/bin/toybox unshare -m /system/bin/sh -eu -c $quotedInner")
            appendLine("else")
            appendLine("  echo 'unshare binary not found' >&2")
            appendLine("  exit 1")
            appendLine("fi")
        }.trimEnd()
    }

    internal fun buildInnerChrootScript(
        spec: RuntimeLaunchSpec,
        appUid: Int,
        pidFile: File,
    ): String {
        require(appUid > 0) { "appUid must be > 0 (got $appUid)" }
        require(spec.command.isNotEmpty()) { "Launch command must not be empty" }
        val workingDir = validateGuestPath(spec.workingDirectory, allowReserved = false)

        val canonicalRootfs = requireContainedHostPath(rootfsDir, "rootfsDir")
        val canonicalCache = requireContainedHostPath(box64CacheDir, "box64CacheDir")
        val canonicalPidFile = requireContainedHostPath(pidFile, "pidFile", requireUnderCache = true)

        val validatedMounts = linkedMapOf<String, String>()
        if (!spec.bindMounts.values.contains("/box64_cache")) {
            validatedMounts[canonicalCache.absolutePath] = "/box64_cache"
        }
        for ((rawHost, rawGuest) in spec.bindMounts) {
            val safeHost = requireContainedHostPath(File(rawHost), "bindMount host path")
            val safeGuest = validateGuestPath(rawGuest, allowReserved = false)
            validatedMounts[safeHost.absolutePath] = safeGuest
        }

        val guestEnv = buildSanitizedGuestEnvironment(spec.environment)
        val envArgs = guestEnv.entries.joinToString(" ") { (k, v) -> quotePosixArg("$k=$v") }
        val quotedCommand = spec.command.joinToString(" ") { arg ->
            require(!arg.contains('\u0000')) { "Command argument must not contain NUL" }
            quotePosixArg(arg)
        }
        val quotedWorkDir = quotePosixArg(workingDir)
        val chrootTail = "/usr/sbin/chroot --userspec=\"$appUid:$appUid\" --groups=\"$appUid,3003\" / " +
            "/usr/bin/env -i $envArgs /bin/sh -c 'cd \"\$1\" && shift && exec \"\$@\"' -- " +
            "$quotedWorkDir $quotedCommand"

        return buildString {
            appendLine("set -eu")
            appendLine("ROOTFS=${quotePosixArg(canonicalRootfs.absolutePath)}")
            appendLine("PID_FILE=${quotePosixArg(canonicalPidFile.absolutePath)}")
            appendLine("HOST_CHROOT=\"\$(command -v chroot 2>/dev/null || true)\"")
            appendLine("if [ -z \"\$HOST_CHROOT\" ] && [ ! -x /system/bin/toybox ]; then")
            appendLine("  echo 'chroot binary not found' >&2")
            appendLine("  exit 1")
            appendLine("fi")
            // Fail-closed mount propagation isolation (never || true).
            appendLine(
                "mount --make-rslave / 2>/dev/null || " +
                    "mount -o rslave / / 2>/dev/null || " +
                    "mount -o rslave rootfs / 2>/dev/null || " +
                    "mount -o rprivate / / 2>/dev/null || " +
                    "mount -o rprivate rootfs / 2>/dev/null || " +
                    "{ echo 'Failed to isolate mount namespace' >&2; exit 1; }",
            )
            appendLine("mkdir -p \"\$ROOTFS/proc\" \"\$ROOTFS/sys\" \"\$ROOTFS/dev\"")
            appendLine("mount --bind /proc \"\$ROOTFS/proc\" || mount -t proc proc \"\$ROOTFS/proc\"")
            appendLine("mount --bind /sys \"\$ROOTFS/sys\"")
            // Isolated private tmpfs /dev (NEVER bind full host /dev).
            // Use mknod for char devices first because Android Toybox mount rejects
            // S_ISCHR -> S_ISREG bind mounts; fall back to bind mount if mknod is restricted.
            appendLine("mount -t tmpfs -o rw,nosuid,noexec,mode=0755 tmpfs \"\$ROOTFS/dev\"")
            appendLine(
                "mknod -m 0666 \"\$ROOTFS/dev/null\" c 1 3 2>/dev/null || " +
                    "{ : > \"\$ROOTFS/dev/null\" && mount --bind /dev/null \"\$ROOTFS/dev/null\"; }",
            )
            appendLine(
                "mknod -m 0666 \"\$ROOTFS/dev/zero\" c 1 5 2>/dev/null || " +
                    "{ : > \"\$ROOTFS/dev/zero\" && mount --bind /dev/zero \"\$ROOTFS/dev/zero\"; }",
            )
            appendLine(
                "mknod -m 0666 \"\$ROOTFS/dev/random\" c 1 8 2>/dev/null || " +
                    "{ : > \"\$ROOTFS/dev/random\" && mount --bind /dev/random \"\$ROOTFS/dev/random\"; }",
            )
            appendLine(
                "mknod -m 0666 \"\$ROOTFS/dev/urandom\" c 1 9 2>/dev/null || " +
                    "{ : > \"\$ROOTFS/dev/urandom\" && mount --bind /dev/urandom \"\$ROOTFS/dev/urandom\"; }",
            )
            appendLine("ln -sf /proc/self/fd \"\$ROOTFS/dev/fd\"")
            appendLine("ln -sf /proc/self/fd/0 \"\$ROOTFS/dev/stdin\"")
            appendLine("ln -sf /proc/self/fd/1 \"\$ROOTFS/dev/stdout\"")
            appendLine("ln -sf /proc/self/fd/2 \"\$ROOTFS/dev/stderr\"")
            appendLine("mkdir -p \"\$ROOTFS/dev/pts\" \"\$ROOTFS/dev/shm\"")
            appendLine(
                "mount -t devpts -o rw,nosuid,noexec,gid=5,mode=0620 devpts \"\$ROOTFS/dev/pts\" 2>/dev/null || " +
                    "mount -t devpts devpts \"\$ROOTFS/dev/pts\"",
            )
            appendLine("mount -t tmpfs -o rw,nosuid,nodev,mode=1777 tmpfs \"\$ROOTFS/dev/shm\"")

            for ((hostPath, guestPath) in validatedMounts) {
                val targetMountPoint = "${canonicalRootfs.absolutePath}$guestPath"
                appendLine("mkdir -p ${quotePosixArg(targetMountPoint)}")
                appendLine("mount --bind ${quotePosixArg(hostPath)} ${quotePosixArg(targetMountPoint)}")
            }

            // Overwrite pre-created PID file in-place right before exec so SELinux MLS labels stay intact.
            appendLine("printf '%s\\n' \"\$\$\" > \"\$PID_FILE\"")
            appendLine("if [ -n \"\$HOST_CHROOT\" ]; then")
            appendLine("  exec \"\$HOST_CHROOT\" \"\$ROOTFS\" $chrootTail")
            appendLine("else")
            appendLine("  exec /system/bin/toybox chroot \"\$ROOTFS\" $chrootTail")
            appendLine("fi")
        }.trimEnd()
    }

    /**
     * Builds the non-fatal ownership + SELinux MLS relabel script executed after process exit
     * (before `exitCode` completes) and before live hot-backup reads.
     */
    fun buildRelabelScript(
        appUid: Int,
        referenceDir: File,
        targetPaths: List<File>,
    ): String {
        require(appUid > 0) { "appUid must be > 0 (got $appUid)" }
        val canonicalRef = requireContainedHostPath(referenceDir, "referenceDir")
        val safeTargets = targetPaths
            .map { requireContainedHostPath(it, "relabel target path").absolutePath }
            .distinct()
        require(safeTargets.isNotEmpty()) { "At least one relabel target path is required" }

        val quotedRef = quotePosixArg(canonicalRef.absolutePath)
        val quotedTargets = safeTargets.joinToString(" ") { quotePosixArg(it) }
        return buildString {
            appendLine("chown -R $appUid:$appUid $quotedTargets 2>/dev/null || true")
            appendLine("chcon -R --reference=$quotedRef $quotedTargets 2>/dev/null || restorecon -R $quotedTargets 2>/dev/null || true")
        }.trimEnd()
    }

    /**
     * Non-fatal helper invoked right after `save hold` during hot backups when Root Chroot is
     * active so enforcing SELinux never blocks app-process reads of freshly created LevelDB files.
     */
    suspend fun relabelPathsForLiveRead(targetPaths: List<File>) {
        if (targetPaths.isEmpty()) return
        val uid = posixOps.myUid()
        if (uid <= 0) return
        val existingTargets = targetPaths.filter { it.exists() }
        if (existingTargets.isEmpty()) return
        runCatching {
            val script = buildRelabelScript(
                appUid = uid,
                referenceDir = filesDir,
                targetPaths = existingTargets,
            )
            rootCommandExecutor.execute(script, relabelTimeoutMs)
        }
    }

    override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
        if (processExecutor === SystemProcessExecutor &&
            spec.command.firstOrNull() == "/usr/local/bin/box64"
        ) {
            check(File(rootfsDir, "usr/local/bin/box64").isFile) {
                "Ubuntu rootfs / Box64 not installed"
            }
        }
        val appUid = posixOps.myUid()
        require(appUid > 0) { "Invalid appUid: $appUid" }

        val pidFile = withContext(ioDispatcher) {
            prootEngine.prepareRootfsHygiene()
            chrootRunDir.mkdirs()
            File(chrootRunDir, "${UUID.randomUUID()}.pid").apply {
                writeText("", StandardCharsets.UTF_8)
            }
        }

        val script = try {
            buildChrootLaunchScript(spec = spec, appUid = appUid, pidFile = pidFile)
        } catch (t: Throwable) {
            pidFile.delete()
            throw t
        }

        val relabelTargets = buildList {
            add(box64CacheDir)
            spec.bindMounts.keys.forEach { add(File(it)) }
        }

        val child = try {
            withContext(ioDispatcher) {
                processExecutor.start(
                    command = listOf("su", "-c", script),
                    environment = buildHostSuEnvironment(),
                    workingDirectory = filesDir,
                )
            }
        } catch (t: Throwable) {
            pidFile.delete()
            throw t
        }

        val stdinWriter = BufferedWriter(OutputStreamWriter(child.stdinStream, StandardCharsets.UTF_8))
        val exitDeferred = CompletableDeferred<Int>()
        val outputChannel = Channel<String>(
            capacity = LAUNCH_OUTPUT_CHANNEL_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val processScope = CoroutineScope(SupervisorJob() + ioDispatcher + exceptionHandler)

        val stdoutJob = processScope.launch {
            try {
                BufferedReader(InputStreamReader(child.stdoutStream, StandardCharsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        outputChannel.trySend(line)
                    }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: IOException) {
                // pipe closed on stop/exit
            }
        }
        val stderrJob = processScope.launch {
            try {
                BufferedReader(InputStreamReader(child.stderrStream, StandardCharsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        outputChannel.trySend(line)
                    }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (_: IOException) {
                // pipe closed on stop/exit
            }
        }

        processScope.launch {
            try {
                val code = runInterruptible(ioDispatcher) { child.waitForExit() }
                stdoutJob.join()
                stderrJob.join()
                // Relabel AFTER process exit and BEFORE completing exitDeferred so post-exit file
                // reads/writes by the non-root app process never race with SELinux MLS labeling.
                relabelServerFilesAfterExit(appUid = appUid, targetPaths = relabelTargets)
                outputChannel.close()
                exitDeferred.complete(code)
            } catch (t: Throwable) {
                runCatching { child.destroyForcibly() }
                outputChannel.close()
                if (!exitDeferred.isCompleted) {
                    exitDeferred.completeExceptionally(t)
                }
                if (t is CancellationException) throw t
            } finally {
                runCatching { stdinWriter.close() }
                runCatching { pidFile.delete() }
                processScope.cancel()
            }
        }

        val pidRef = AtomicLong(child.pid)
        val realPidCaptured = AtomicBoolean(false)
        val initialRealPid = pollRealPidFromFile(pidFile, exitDeferred, pidPollTimeoutMs)
        if (initialRealPid != null) {
            pidRef.set(initialRealPid)
            realPidCaptured.set(true)
        } else if (!exitDeferred.isCompleted && asyncPidPollTimeoutMs > 0L) {
            processScope.launch {
                val delayedPid = pollRealPidFromFile(pidFile, exitDeferred, asyncPidPollTimeoutMs)
                if (delayedPid != null) {
                    pidRef.set(delayedPid)
                    realPidCaptured.set(true)
                }
            }
        }
        val outputFlow: Flow<String> = outputChannel.receiveAsFlow()

        return object : RuntimeProcessHandle {
            override val pid: Long get() = pidRef.get()
            override val outputLines: Flow<String> = outputFlow
            override val exitCode: kotlinx.coroutines.Deferred<Int> = exitDeferred

            override suspend fun writeStdinLine(line: String) {
                withContext(ioDispatcher) {
                    stdinWriter.write(line)
                    stdinWriter.write("\n")
                    stdinWriter.flush()
                }
            }

            override fun destroy() {
                runCatching { child.destroy() }
                if (!exitDeferred.isCompleted && realPidCaptured.get()) {
                    val realPid = pidRef.get()
                    if (realPid > 1L) {
                        dispatchSafeRootKill(realPid, force = false)
                    }
                }
            }

            override fun destroyForcibly() {
                runCatching { child.destroyForcibly() }
                if (!exitDeferred.isCompleted && realPidCaptured.get()) {
                    val realPid = pidRef.get()
                    if (realPid > 1L) {
                        dispatchSafeRootKill(realPid, force = true)
                    }
                }
            }
        }
    }

    override suspend fun executeOneshot(spec: RuntimeLaunchSpec): RuntimeExecResult =
        withContext(ioDispatcher) {
            val appUid = posixOps.myUid()
            require(appUid > 0) { "Invalid appUid: $appUid" }
            prootEngine.prepareRootfsHygiene()
            chrootRunDir.mkdirs()
            val pidFile = File(chrootRunDir, "${UUID.randomUUID()}.pid").apply {
                writeText("", StandardCharsets.UTF_8)
            }
            val script = try {
                buildChrootLaunchScript(spec = spec, appUid = appUid, pidFile = pidFile)
            } catch (t: Throwable) {
                pidFile.delete()
                throw t
            }
            val child = try {
                processExecutor.start(
                    command = listOf("su", "-c", script),
                    environment = buildHostSuEnvironment(),
                    workingDirectory = filesDir,
                )
            } catch (t: Throwable) {
                pidFile.delete()
                throw t
            }
            try {
                withTimeout(oneshotTimeoutMs) {
                    coroutineScope {
                        val stdoutDeferred = async {
                            try {
                                child.stdoutStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                            } catch (t: CancellationException) {
                                throw t
                            } catch (_: IOException) {
                                ""
                            }
                        }
                        val stderrDeferred = async {
                            try {
                                child.stderrStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                            } catch (t: CancellationException) {
                                throw t
                            } catch (_: IOException) {
                                ""
                            }
                        }
                        val code = runInterruptible { child.waitForExit() }
                        RuntimeExecResult(
                            exitCode = code,
                            stdout = stdoutDeferred.await(),
                            stderr = stderrDeferred.await(),
                        )
                    }
                }
            } catch (_: TimeoutCancellationException) {
                val realPid = readValidPidFromFile(pidFile)
                runCatching { child.destroyForcibly() }
                if (realPid != null) {
                    dispatchSafeRootKill(realPid, force = true)
                }
                RuntimeExecResult(
                    exitCode = 124,
                    stdout = "",
                    stderr = "Command timed out after ${oneshotTimeoutMs}ms",
                )
            } catch (t: Throwable) {
                val realPid = readValidPidFromFile(pidFile)
                runCatching { child.destroyForcibly() }
                if (realPid != null) {
                    dispatchSafeRootKill(realPid, force = true)
                }
                if (t is CancellationException) throw t
                throw t
            } finally {
                runCatching { pidFile.delete() }
            }
        }

    override suspend fun probeDiagnostics(): RuntimeDiagnostics {
        return prootEngine.probeDiagnostics().copy(activeBackendId = ENGINE_ID)
    }

    private fun readValidPidFromFile(pidFile: File): Long? {
        return runCatching {
            if (pidFile.isFile) {
                pidFile.readText(StandardCharsets.UTF_8).trim().toLongOrNull()
            } else {
                null
            }
        }.getOrNull()?.takeIf { it > 1L }
    }

    private suspend fun pollRealPidFromFile(
        pidFile: File,
        exitDeferred: CompletableDeferred<Int>,
        timeoutMs: Long,
    ): Long? {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (true) {
            val parsed = withContext(ioDispatcher) { readValidPidFromFile(pidFile) }
            if (parsed != null) {
                return parsed
            }
            if (exitDeferred.isCompleted || System.currentTimeMillis() >= deadline) {
                return null
            }
            delay(pidPollIntervalMs.coerceAtLeast(1L))
        }
    }

    private fun dispatchSafeRootKill(pid: Long, force: Boolean) {
        val killScript = buildSafeRootKillScript(pid = pid, force = force)
        detachedOpsScope.launch {
            runCatching {
                rootCommandExecutor.execute(killScript, ROOT_KILL_TIMEOUT_MS)
            }
        }
    }

    private suspend fun relabelServerFilesAfterExit(
        appUid: Int,
        targetPaths: List<File>,
    ) {
        val existingTargets = targetPaths.filter { it.exists() }
        if (existingTargets.isEmpty()) return
        runCatching {
            val script = buildRelabelScript(
                appUid = appUid,
                referenceDir = filesDir,
                targetPaths = existingTargets,
            )
            rootCommandExecutor.execute(script, relabelTimeoutMs)
        }
    }

    private fun buildHostSuEnvironment(): Map<String, String> {
        val path = System.getenv("PATH")?.takeIf { it.isNotBlank() } ?: DEFAULT_HOST_SU_PATH
        return mapOf("PATH" to path)
    }

    private fun requireContainedHostPath(
        file: File,
        label: String,
        requireUnderCache: Boolean = false,
    ): File {
        val rawPath = file.path
        require(!rawPath.contains('\u0000') && !rawPath.contains('\n') && !rawPath.contains('\r')) {
            "$label contains forbidden control characters"
        }
        val canonical = file.canonicalFile
        val canonicalPath = canonical.toPath()
        val canonicalFiles = filesDir.canonicalFile.toPath()
        val canonicalCache = cacheDir.canonicalFile.toPath()
        val allowed = if (requireUnderCache) {
            canonicalPath.startsWith(canonicalCache)
        } else {
            canonicalPath.startsWith(canonicalFiles) || canonicalPath.startsWith(canonicalCache)
        }
        require(allowed) {
            "$label escapes allowed app storage directories: ${canonical.absolutePath}"
        }
        return canonical
    }

    private fun validateGuestPath(
        guestPath: String,
        allowReserved: Boolean,
    ): String {
        require(
            !guestPath.contains('\u0000') &&
                !guestPath.contains('\n') &&
                !guestPath.contains('\r'),
        ) {
            "Guest path contains forbidden control characters"
        }
        require(guestPath.startsWith('/')) {
            "Guest path must be absolute: $guestPath"
        }
        val segments = guestPath.split('/')
        require(segments.none { it == ".." }) {
            "Guest path must not contain '..' traversal: $guestPath"
        }
        val normalized = if (guestPath.length > 1) guestPath.trimEnd('/') else guestPath
        if (!allowReserved) {
            require(normalized !in RESERVED_GUEST_MOUNT_PATHS) {
                "Guest path must not overwrite reserved mountpoint: $normalized"
            }
        }
        return normalized
    }
}
