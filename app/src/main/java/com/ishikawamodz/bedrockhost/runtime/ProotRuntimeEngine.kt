package com.ishikawamodz.bedrockhost.runtime

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import com.ishikawamodz.bedrockhost.core.model.Box64Preset
import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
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
import java.net.Inet4Address
import java.net.Inet6Address
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.cancellation.CancellationException

fun interface DnsServerProvider {
    fun getDnsServers(): List<String>
}

class AndroidDnsServerProvider(
    private val context: Context,
) : DnsServerProvider {
    override fun getDnsServers(): List<String> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return DEFAULT_DNS_SERVERS
        val network = runCatching { cm.activeNetwork }.getOrNull()
            ?: return DEFAULT_DNS_SERVERS
        val props = runCatching { cm.getLinkProperties(network) }.getOrNull()
            ?: return DEFAULT_DNS_SERVERS
        val servers = props.dnsServers
        if (servers.isEmpty()) return DEFAULT_DNS_SERVERS

        val ipv4 = servers.filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress?.takeIf(String::isNotBlank) }
        val ipv6 = servers.filterIsInstance<Inet6Address>()
            .mapNotNull { it.hostAddress?.substringBefore('%')?.takeIf(String::isNotBlank) }
        val ordered = (ipv4 + ipv6).distinct()
        return ordered.ifEmpty { DEFAULT_DNS_SERVERS }
    }

    companion object {
        val DEFAULT_DNS_SERVERS = listOf("1.1.1.1", "8.8.8.8")
    }
}

interface ManagedChildProcess {
    val pid: Long
    val stdoutStream: java.io.InputStream
    val stderrStream: java.io.InputStream
    val stdinStream: java.io.OutputStream
    fun waitForExit(): Int
    fun destroy()
    fun destroyForcibly()
}

fun interface ProcessExecutor {
    fun start(
        command: List<String>,
        environment: Map<String, String>,
        workingDirectory: File,
    ): ManagedChildProcess
}

object SystemProcessExecutor : ProcessExecutor {
    private val PID_REGEX = Regex("""pid=(\d+)""")
    private val fallbackPidGenerator = AtomicLong(10_000L)

    override fun start(
        command: List<String>,
        environment: Map<String, String>,
        workingDirectory: File,
    ): ManagedChildProcess {
        val builder = ProcessBuilder(command)
            .directory(workingDirectory)
        // Strictly clear inherited Android environment (LD_PRELOAD, LD_LIBRARY_PATH, ANDROID_*, etc.).
        builder.environment().clear()
        builder.environment().putAll(environment)
        val process = builder.start()
        val pid = extractPid(process)
        return object : ManagedChildProcess {
            override val pid: Long = pid
            override val stdoutStream = process.inputStream
            override val stderrStream = process.errorStream
            override val stdinStream = process.outputStream
            override fun waitForExit(): Int = process.waitFor()
            override fun destroy() = process.destroy()
            override fun destroyForcibly() {
                process.destroyForcibly()
            }
        }
    }

    internal fun extractPid(process: Process): Long {
        val match = PID_REGEX.find(process.toString())
        val parsed = match?.groupValues?.getOrNull(1)?.toLongOrNull()
        return if (parsed != null && parsed > 0L) parsed else fallbackPidGenerator.getAndIncrement()
    }
}

data class SelfCheckResult(
    val succeeded: Boolean,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val isDegradedNoSeccomp: Boolean,
    val diagnostics: RuntimeDiagnostics,
)

/**
 * Concrete [RuntimeEngine] running guest x86_64/ARM64 workloads inside Bionic PRoot + Box64 v0.4.4.
 */
class ProotRuntimeEngine(
    private val filesDir: File,
    private val cacheDir: File,
    private val nativeLibraryDir: File,
    private val posixOps: PosixOps = AndroidPosixOps,
    private val dnsServerProvider: DnsServerProvider = DnsServerProvider {
        AndroidDnsServerProvider.DEFAULT_DNS_SERVERS
    },
    private val processExecutor: ProcessExecutor = SystemProcessExecutor,
    private val cpuCoreCountProvider: () -> Int = {
        Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    },
    private val memoryInfoProvider: () -> Pair<Long, Long> = { 0L to 0L },
    private val uptimeSecondsProvider: () -> Long = { 3_600L },
    private val oneshotTimeoutMs: Long = DEFAULT_ONESHOT_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RuntimeEngine {

    companion object {
        const val ENGINE_ID = "proot-box64"
        const val DEFAULT_ONESHOT_TIMEOUT_MS = 15_000L
        private const val LAUNCH_OUTPUT_CHANNEL_CAPACITY = 512
        private const val MODE_TMP_WORLD = 511 // 0777
        private const val MODE_FILE_PLAIN = 420 // 0644

        private val FORBIDDEN_GUEST_ENV_KEYS = setOf(
            "LD_PRELOAD",
            "LD_LIBRARY_PATH",
            "ANDROID_ROOT",
            "ANDROID_DATA",
            "ANDROID_RUNTIME_ROOT",
            "ANDROID_TZDATA_ROOT",
            "ANDROID_ART_ROOT",
            "ANDROID_I18N_ROOT",
            "BOOTCLASSPATH",
            "DEX2OATBOOTCLASSPATH",
            "BOX64_DYNACACHE_COMPRESS",
            "PROOT_NO_SECCOMP",
        )

        fun defaultMemoryProvider(context: Context): () -> Pair<Long, Long> = {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val info = ActivityManager.MemoryInfo()
                am.getMemoryInfo(info)
                info.totalMem.coerceAtLeast(0L) to info.availMem.coerceAtLeast(0L)
            } else {
                0L to 0L
            }
        }
    }

    override val id: String = ENGINE_ID

    @Volatile
    var enableLink2Symlink: Boolean = true

    @Volatile
    var isDegradedNoSeccomp: Boolean = false
        private set

    @Volatile
    var forceNoSeccomp: Boolean = false

    val effectiveNoSeccomp: Boolean
        get() = isDegradedNoSeccomp || forceNoSeccomp

    @Volatile
    var lastBox64Version: String? = null
        private set

    @Volatile
    var lastSelfCheckOutput: String? = null
        private set

    val runtimeRootDir: File get() = File(filesDir, "runtime")
    val rootfsDir: File get() = File(runtimeRootDir, RuntimeProvisioner.ROOTFS_DIR_NAME)
    val fakeProcDir: File get() = File(runtimeRootDir, "fake_proc")
    val fakeProcStatFile: File get() = File(fakeProcDir, "stat")
    val fakeProcLoadavgFile: File get() = File(fakeProcDir, "loadavg")
    val fakeProcUptimeFile: File get() = File(fakeProcDir, "uptime")
    val fakeSysCpuDir: File get() = File(runtimeRootDir, "fake_sys_cpu")
    val fakeSysCpuPossibleFile: File get() = File(fakeSysCpuDir, "possible")
    val fakeSysCpuOnlineFile: File get() = File(fakeSysCpuDir, "online")
    val fakeSysCpuPresentFile: File get() = File(fakeSysCpuDir, "present")
    val prootTmpDir: File get() = File(cacheDir, "proot_tmp")
    val box64CacheDir: File get() = File(cacheDir, "box64_cache")
    val playitBinary: File get() = File(runtimeRootDir, "playit/playitd")
    val prootBinary: File get() = File(nativeLibraryDir, ArtifactManifest.PROOT_BIONIC.fileName)
    val prootLoaderBinary: File get() = File(nativeLibraryDir, ArtifactManifest.PROOT_LOADER_BIONIC.fileName)

    fun restorePersistedSelfCheck(
        box64Version: String?,
        output: String?,
        degradedNoSeccomp: Boolean,
    ) {
        if (!box64Version.isNullOrBlank()) {
            lastBox64Version = box64Version
        }
        if (!output.isNullOrBlank()) {
            lastSelfCheckOutput = output
        }
        isDegradedNoSeccomp = degradedNoSeccomp
    }

    fun clearSelfCheckState() {
        lastBox64Version = null
        lastSelfCheckOutput = null
        isDegradedNoSeccomp = false
    }

    fun prepareRootfsHygiene() {
        prootTmpDir.mkdirs()
        box64CacheDir.mkdirs()
        fakeProcDir.mkdirs()
        fakeSysCpuDir.mkdirs()

        val rootfsServer = File(rootfsDir, "server").apply { mkdirs() }
        val rootfsBox64Cache = File(rootfsDir, "box64_cache").apply { mkdirs() }
        val rootfsTmp = File(rootfsDir, "tmp").apply { mkdirs() }
        val rootfsEtc = File(rootfsDir, "etc").apply { mkdirs() }
        File(rootfsDir, "proc").mkdirs()
        File(rootfsDir, "dev").mkdirs()
        File(rootfsDir, "dev/pts").mkdirs()
        val rootfsDevShm = File(rootfsDir, "dev/shm").apply { mkdirs() }
        File(rootfsDir, "sys").mkdirs()
        val rootfsSysCpu = File(rootfsDir, "sys/devices/system/cpu").apply { mkdirs() }
        check(rootfsServer.isDirectory && rootfsBox64Cache.isDirectory) {
            "Failed to prepare rootfs runtime directories"
        }
        posixOps.chmod(box64CacheDir.absolutePath, MODE_TMP_WORLD)
        posixOps.chmod(rootfsBox64Cache.absolutePath, MODE_TMP_WORLD)
        posixOps.chmod(rootfsTmp.absolutePath, MODE_TMP_WORLD)
        posixOps.chmod(rootfsDevShm.absolutePath, MODE_TMP_WORLD)

        val dnsList = dnsServerProvider.getDnsServers().ifEmpty {
            AndroidDnsServerProvider.DEFAULT_DNS_SERVERS
        }
        val resolvFile = File(rootfsEtc, "resolv.conf")
        if (Files.isSymbolicLink(resolvFile.toPath())) {
            resolvFile.delete()
        }
        val resolvContent = buildString {
            for (dns in dnsList) {
                append("nameserver ").append(dns).append('\n')
            }
        }
        resolvFile.writeText(resolvContent, StandardCharsets.UTF_8)
        posixOps.chmod(resolvFile.absolutePath, MODE_FILE_PLAIN)

        val hostsFile = File(rootfsEtc, "hosts")
        val existingHosts = if (hostsFile.isFile) hostsFile.readText(StandardCharsets.UTF_8) else ""
        if (!existingHosts.contains("127.0.0.1") || !existingHosts.contains("localhost")) {
            val updatedHosts = buildString {
                if (existingHosts.isNotBlank()) {
                    append(existingHosts.trimEnd()).append('\n')
                }
                append("127.0.0.1 localhost\n")
                append("::1 localhost\n")
            }
            hostsFile.writeText(updatedHosts, StandardCharsets.UTF_8)
            posixOps.chmod(hostsFile.absolutePath, MODE_FILE_PLAIN)
        }

        val uid = posixOps.myUid()
        val passwdUser = "aid_$uid"
        val passwdEntry = "$passwdUser:x:$uid:$uid::/server:/bin/sh"
        val passwdFile = File(rootfsEtc, "passwd")
        val existingPasswd = if (passwdFile.isFile) passwdFile.readText(StandardCharsets.UTF_8) else ""
        val hasUidLine = existingPasswd.lineSequence().any { it.startsWith("$passwdUser:") }
        if (!hasUidLine) {
            val updatedPasswd = buildString {
                if (existingPasswd.isNotBlank()) {
                    append(existingPasswd.trimEnd()).append('\n')
                } else {
                    append("root:x:0:0:root:/root:/bin/sh\n")
                }
                append(passwdEntry).append('\n')
            }
            passwdFile.writeText(updatedPasswd, StandardCharsets.UTF_8)
            posixOps.chmod(passwdFile.absolutePath, MODE_FILE_PLAIN)
        }

        val groupFile = File(rootfsEtc, "group")
        if (Files.isSymbolicLink(groupFile.toPath())) {
            groupFile.delete()
        }
        val existingGroup = if (groupFile.isFile) groupFile.readText(StandardCharsets.UTF_8) else ""
        val aidInetEntry = "aid_inet:x:3003:$passwdUser"
        val hasAidInetMember = existingGroup.lineSequence().any { line ->
            line.startsWith("aid_inet:x:3003:") &&
                line.substringAfter("aid_inet:x:3003:")
                    .split(',')
                    .any { it.trim() == passwdUser }
        }
        if (!hasAidInetMember) {
            val updatedGroup = buildString {
                if (existingGroup.isNotBlank()) {
                    var patchedLine = false
                    for (line in existingGroup.trimEnd().lines()) {
                        if (line.startsWith("aid_inet:x:3003:")) {
                            val members = line.substringAfter("aid_inet:x:3003:")
                                .split(',')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .toMutableList()
                            if (passwdUser !in members) {
                                members += passwdUser
                            }
                            append("aid_inet:x:3003:").append(members.joinToString(",")).append('\n')
                            patchedLine = true
                        } else {
                            append(line).append('\n')
                        }
                    }
                    if (!patchedLine) {
                        append(aidInetEntry).append('\n')
                    }
                } else {
                    append("root:x:0:\n")
                    append(aidInetEntry).append('\n')
                }
            }
            groupFile.writeText(updatedGroup, StandardCharsets.UTF_8)
            posixOps.chmod(groupFile.absolutePath, MODE_FILE_PLAIN)
        }

        val cores = cpuCoreCountProvider().coerceAtLeast(1)
        val statContent = buildString {
            append("cpu  12000 100 3500 450000 120 0 80 0 0 0\n")
            for (core in 0 until cores) {
                append("cpu$core 3000 25 875 112500 30 0 20 0 0 0\n")
            }
            append("intr 25000\n")
            append("ctxt 90000\n")
            append("btime 1765000000\n")
            append("processes 256\n")
            append("procs_running 1\n")
            append("procs_blocked 0\n")
        }
        fakeProcStatFile.writeText(statContent, StandardCharsets.UTF_8)
        posixOps.chmod(fakeProcStatFile.absolutePath, MODE_FILE_PLAIN)

        fakeProcLoadavgFile.writeText("0.35 0.25 0.20 1/128 1000\n", StandardCharsets.UTF_8)
        posixOps.chmod(fakeProcLoadavgFile.absolutePath, MODE_FILE_PLAIN)

        val uptimeSec = uptimeSecondsProvider().coerceAtLeast(1L)
        val idleSec = uptimeSec * cores
        fakeProcUptimeFile.writeText("$uptimeSec.00 $idleSec.00\n", StandardCharsets.UTF_8)
        posixOps.chmod(fakeProcUptimeFile.absolutePath, MODE_FILE_PLAIN)

        val cpuRangeContent = if (cores > 1) "0-${cores - 1}\n" else "0\n"
        listOf(
            fakeSysCpuPossibleFile to File(rootfsSysCpu, "possible"),
            fakeSysCpuOnlineFile to File(rootfsSysCpu, "online"),
            fakeSysCpuPresentFile to File(rootfsSysCpu, "present"),
        ).forEach { (hostFakeFile, guestMountpoint) ->
            hostFakeFile.writeText(cpuRangeContent, StandardCharsets.UTF_8)
            posixOps.chmod(hostFakeFile.absolutePath, MODE_FILE_PLAIN)
            if (Files.isSymbolicLink(guestMountpoint.toPath())) {
                guestMountpoint.delete()
            }
            if (!guestMountpoint.isFile) {
                guestMountpoint.writeText("", StandardCharsets.UTF_8)
                posixOps.chmod(guestMountpoint.absolutePath, MODE_FILE_PLAIN)
            }
        }
    }

    fun buildProotCommand(
        spec: RuntimeLaunchSpec,
        enableLink2Symlink: Boolean = this.enableLink2Symlink,
    ): List<String> {
        val executable = spec.command.first()
        require(!executable.startsWith("/system/bin/")) {
            "PRoot must never execute Android /system/bin/* binaries: $executable"
        }

        val args = mutableListOf(
            prootBinary.absolutePath,
            "--kill-on-exit",
        )
        if (enableLink2Symlink) {
            args += "--link2symlink"
        }
        args += listOf(
            "-r",
            rootfsDir.absolutePath,
            "-w",
            spec.workingDirectory,
        )
        if (!spec.bindMounts.values.contains("/box64_cache")) {
            args += listOf("-b", "${box64CacheDir.absolutePath}:/box64_cache")
        }
        args += listOf(
            "-b",
            "/proc:/proc",
            "-b",
            "/dev/zero:/dev/zero",
            "-b",
            "${fakeProcStatFile.absolutePath}:/proc/stat",
            "-b",
            "${fakeProcLoadavgFile.absolutePath}:/proc/loadavg",
            "-b",
            "${fakeProcUptimeFile.absolutePath}:/proc/uptime",
            "-b",
            "${fakeSysCpuPossibleFile.absolutePath}:/sys/devices/system/cpu/possible",
            "-b",
            "${fakeSysCpuOnlineFile.absolutePath}:/sys/devices/system/cpu/online",
            "-b",
            "${fakeSysCpuPresentFile.absolutePath}:/sys/devices/system/cpu/present",
            "-b",
            "/dev/urandom:/dev/urandom",
            "-b",
            "/dev/null:/dev/null",
        )
        for ((hostPath, guestPath) in spec.bindMounts) {
            args += listOf("-b", "$hostPath:$guestPath")
        }
        args += spec.command
        return args
    }

    fun buildSanitizedEnvironment(
        specEnv: Map<String, String> = emptyMap(),
        useNoSeccomp: Boolean = effectiveNoSeccomp,
    ): Map<String, String> {
        val env = linkedMapOf(
            "PROOT_TMP_DIR" to prootTmpDir.absolutePath,
            "PROOT_LOADER" to prootLoaderBinary.absolutePath,
            "HOME" to "/server",
            "TMPDIR" to "/tmp",
            "XDG_CACHE_HOME" to "/box64_cache",
            "PATH" to "/usr/local/bin:/usr/bin:/bin",
            "BOX64_LD_LIBRARY_PATH" to "/server:/usr/lib/box64-x86_64-linux-gnu",
            "CURL_CA_BUNDLE" to "/etc/ssl/certs/ca-certificates.crt",
            "SSL_CERT_FILE" to "/etc/ssl/certs/ca-certificates.crt",
        )
        for ((key, value) in specEnv) {
            if (key !in FORBIDDEN_GUEST_ENV_KEYS) {
                env[key] = value
            }
        }
        if (useNoSeccomp) {
            env["PROOT_NO_SECCOMP"] = "1"
        }
        return env
    }

    override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
        if (processExecutor === SystemProcessExecutor &&
            spec.command.firstOrNull() == "/usr/local/bin/box64"
        ) {
            check(File(rootfsDir, "usr/local/bin/box64").isFile) {
                "Ubuntu rootfs / Box64 not installed"
            }
        }
        withContext(ioDispatcher) {
            prepareRootfsHygiene()
        }
        val command = buildProotCommand(spec)
        val env = buildSanitizedEnvironment(spec.environment, useNoSeccomp = effectiveNoSeccomp)
        val child = withContext(ioDispatcher) {
            processExecutor.start(command, env, rootfsDir)
        }
        val stdinWriter = BufferedWriter(OutputStreamWriter(child.stdinStream, StandardCharsets.UTF_8))
        val exitDeferred = CompletableDeferred<Int>()
        val outputChannel = Channel<String>(
            capacity = LAUNCH_OUTPUT_CHANNEL_CAPACITY,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val exceptionHandler = CoroutineExceptionHandler { _, _ ->
            // Swallow background pipe-close errors during abrupt process stop/exit.
        }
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
                outputChannel.close()
                exitDeferred.complete(code)
            } catch (t: Throwable) {
                child.destroyForcibly()
                outputChannel.close()
                if (!exitDeferred.isCompleted) {
                    exitDeferred.completeExceptionally(t)
                }
                if (t is CancellationException) throw t
            } finally {
                runCatching { stdinWriter.close() }
                processScope.cancel()
            }
        }

        val outputFlow: Flow<String> = outputChannel.receiveAsFlow()

        return object : RuntimeProcessHandle {
            override val pid: Long = child.pid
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
                child.destroy()
            }

            override fun destroyForcibly() {
                child.destroyForcibly()
            }
        }
    }

    override suspend fun executeOneshot(spec: RuntimeLaunchSpec): RuntimeExecResult {
        return executeOneshotWithSeccompOption(spec, useNoSeccomp = effectiveNoSeccomp)
    }

    suspend fun runSelfCheck(): SelfCheckResult {
        withContext(ioDispatcher) {
            prepareRootfsHygiene()
        }
        val selfCheckSpec = RuntimeLaunchSpec(
            command = listOf("/usr/local/bin/box64", "--version"),
            workingDirectory = "/server",
            environment = Box64Preset.SAFE.toEnvMap(dynaCacheEnabled = false),
        )

        val seccompOnResult = executeOneshotWithSeccompOption(selfCheckSpec, useNoSeccomp = false)
        val finalResult: RuntimeExecResult
        val degraded: Boolean
        if (seccompOnResult.exitCode == 0) {
            finalResult = seccompOnResult
            degraded = false
        } else {
            val seccompOffResult = executeOneshotWithSeccompOption(selfCheckSpec, useNoSeccomp = true)
            if (seccompOffResult.exitCode == 0) {
                finalResult = seccompOffResult
                degraded = true
            } else {
                finalResult = seccompOnResult
                degraded = false
            }
        }

        isDegradedNoSeccomp = degraded
        val combinedOutput = buildString {
            if (finalResult.stdout.isNotBlank()) appendLine(finalResult.stdout.trim())
            if (finalResult.stderr.isNotBlank()) appendLine(finalResult.stderr.trim())
        }.trim()
        lastSelfCheckOutput = combinedOutput.ifBlank { null }
        lastBox64Version = parseBox64VersionLine(combinedOutput)

        val diagnostics = probeDiagnostics()
        return SelfCheckResult(
            succeeded = finalResult.exitCode == 0,
            exitCode = finalResult.exitCode,
            stdout = finalResult.stdout,
            stderr = finalResult.stderr,
            isDegradedNoSeccomp = degraded,
            diagnostics = diagnostics,
        )
    }

    override suspend fun probeDiagnostics(): RuntimeDiagnostics = withContext(ioDispatcher) {
        val pageSize = runCatching { posixOps.sysconfPageSize() }.getOrDefault(4096)
        val abis: Array<String>? = Build.SUPPORTED_ABIS
        val abi = abis?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "arm64-v8a"
        val (totalRam, availRam) = memoryInfoProvider()
        val markerFile = File(rootfsDir, RuntimeProvisioner.ROOTFS_MARKER_FILE_NAME)
        val markerValid = markerFile.isFile && runCatching {
            val storedDigest = markerFile.readText(StandardCharsets.UTF_8).trim()
            ArtifactManifest.constantTimeHashEquals(
                ArtifactManifest.UBUNTU_ROOTFS_ARM64.sha256,
                storedDigest,
            )
        }.getOrDefault(false)
        val rootfsInstalled = markerValid && File(rootfsDir, "usr/local/bin/box64").isFile
        val cacheSize = computeDirectorySize(box64CacheDir)

        RuntimeDiagnostics(
            deviceAbi = abi,
            pageSizeBytes = pageSize,
            prootPresent = prootBinary.isFile,
            prootLoaderPresent = prootLoaderBinary.isFile,
            rootfsInstalled = rootfsInstalled,
            box64Version = lastBox64Version,
            playitInstalled = playitBinary.isFile,
            freeStorageBytes = filesDir.usableSpace.coerceAtLeast(0L),
            totalRamBytes = totalRam,
            availableRamBytes = availRam,
            cpuCoreCount = cpuCoreCountProvider().coerceAtLeast(1),
            seccompEnabled = !effectiveNoSeccomp,
            isDegradedNoSeccomp = effectiveNoSeccomp,
            dynaCacheEnabled = true,
            dynaCacheSizeBytes = cacheSize,
            selfCheckOutput = lastSelfCheckOutput,
        )
    }

    private suspend fun executeOneshotWithSeccompOption(
        spec: RuntimeLaunchSpec,
        useNoSeccomp: Boolean,
    ): RuntimeExecResult = withContext(ioDispatcher) {
        prepareRootfsHygiene()
        val command = buildProotCommand(spec)
        val env = buildSanitizedEnvironment(spec.environment, useNoSeccomp = useNoSeccomp)
        val child = processExecutor.start(command, env, rootfsDir)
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
            child.destroyForcibly()
            RuntimeExecResult(
                exitCode = 124,
                stdout = "",
                stderr = "Command timed out after ${oneshotTimeoutMs}ms",
            )
        } catch (t: Throwable) {
            child.destroyForcibly()
            if (t is CancellationException) throw t
            throw t
        }
    }

    private fun parseBox64VersionLine(output: String): String? {
        return output.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.contains("Box64", ignoreCase = true) }
            ?: output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    }

    private fun computeDirectorySize(dir: File): Long {
        if (!dir.exists() || Files.isSymbolicLink(dir.toPath())) return 0L
        var total = 0L
        dir.walkTopDown()
            .onEnter { !Files.isSymbolicLink(it.toPath()) }
            .forEach { file ->
                if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    total += file.length().coerceAtLeast(0L)
                }
            }
        return total
    }
}
