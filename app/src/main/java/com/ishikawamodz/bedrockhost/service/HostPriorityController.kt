package com.ishikawamodz.bedrockhost.service

import android.app.NotificationManager
import android.content.Context
import android.os.Process
import com.ishikawamodz.bedrockhost.core.model.DiagnosticsSanitizer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import kotlin.coroutines.cancellation.CancellationException

data class RootCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

fun interface RootCommandExecutor {
    suspend fun execute(script: String, timeoutMs: Long): RootCommandResult
}

interface DndPolicyController {
    fun isPolicyAccessGranted(): Boolean
    fun getCurrentInterruptionFilter(): Int
    fun setInterruptionFilter(filter: Int): Boolean
}

fun interface CpuTopologyReader {
    /** Returns a map of logical CPU index (`0..63`) to `cpuinfo_max_freq` in kHz. */
    fun readCoreMaxFreqKhz(): Map<Int, Long>
}

data class FocusPriorityConfig(
    val focusPriorityModeEnabled: Boolean = false,
    val focusAutoDndEnabled: Boolean = false,
    val rootPriorityBoostEnabled: Boolean = false,
    val rootPinBigCoresEnabled: Boolean = true,
    val rootTrimBackgroundAppsEnabled: Boolean = false,
    val rootPerformanceGovernorEnabled: Boolean = false,
)

data class PriorityActivationResult(
    val dndActivated: Boolean = false,
    val dndSkippedReason: String? = null,
    val rootBoostApplied: Boolean = false,
    val rootBigCoreMask: String? = null,
    val rootTrimmedBackgroundApps: Boolean = false,
    val rootGovernorLocked: Boolean = false,
    val rootSkippedReason: String? = null,
)

/**
 * Computes big/performance CPU affinity bitmasks from heterogeneous ARM64 sysfs frequency tables.
 */
object CpuCoreMaskCalculator {
    const val DEFAULT_MIN_BIG_CORES: Int = 4
    internal val HEX_MASK_REGEX = Regex("^[0-9a-f]{1,16}$")
    private val CPU_DIR_REGEX = Regex("^cpu(\\d+)$")

    fun isValidHexMask(mask: String): Boolean = HEX_MASK_REGEX.matches(mask)

    fun isValidPid(pid: Long): Boolean = pid > 1L

    fun readSysfsTopology(sysCpuDir: File = File("/sys/devices/system/cpu")): Map<Int, Long> {
        val rootPath = sysCpuDir.toPath()
        if (Files.isSymbolicLink(rootPath) ||
            !Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)
        ) {
            return emptyMap()
        }
        val children = sysCpuDir.listFiles() ?: return emptyMap()
        val result = linkedMapOf<Int, Long>()
        for (child in children) {
            val match = CPU_DIR_REGEX.matchEntire(child.name) ?: continue
            val cpuIndex = match.groupValues[1].toIntOrNull() ?: continue
            if (cpuIndex !in 0..63) continue
            val childPath = child.toPath()
            if (Files.isSymbolicLink(childPath) ||
                !Files.isDirectory(childPath, LinkOption.NOFOLLOW_LINKS)
            ) {
                continue
            }
            val cpufreqDir = File(child, "cpufreq")
            if (Files.isSymbolicLink(cpufreqDir.toPath()) ||
                !Files.isDirectory(cpufreqDir.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                continue
            }
            val maxFreqFile = File(cpufreqDir, "cpuinfo_max_freq")
            val maxFreqPath = maxFreqFile.toPath()
            if (Files.isSymbolicLink(maxFreqPath) ||
                !Files.isRegularFile(maxFreqPath, LinkOption.NOFOLLOW_LINKS)
            ) {
                continue
            }
            val freqKhz = runCatching {
                maxFreqFile.readText(StandardCharsets.UTF_8).trim().toLongOrNull()
            }.getOrNull()
            if (freqKhz != null && freqKhz > 0L) {
                result[cpuIndex] = freqKhz
            }
        }
        return result
    }

    /**
     * Selects all cores whose max frequency strictly exceeds the minimum frequency across readable
     * cores, returning a validated lowercase hex bitmask (e.g., `"f0"`, `"fe"`), or `null` when
     * fewer than [minBigCores] big cores exist or on symmetric/unreadable topologies.
     */
    fun calculateBigCoreHexMask(
        coreMaxFreqKhz: Map<Int, Long>,
        minBigCores: Int = DEFAULT_MIN_BIG_CORES,
    ): String? {
        val valid = coreMaxFreqKhz.filter { (cpu, freq) -> cpu in 0..63 && freq > 0L }
        if (valid.size < 2) return null

        val minFreq = valid.values.min()
        val maxFreq = valid.values.max()
        if (maxFreq <= minFreq) return null

        var mask = 0UL
        var bigCoreCount = 0
        for ((cpu, freq) in valid) {
            if (freq > minFreq) {
                mask = mask or (1UL shl cpu)
                bigCoreCount += 1
            }
        }
        if (bigCoreCount < minBigCores.coerceAtLeast(1) || mask == 0UL) return null
        val hex = mask.toString(16).lowercase()
        return hex.takeIf { HEX_MASK_REGEX.matches(it) }
    }

    fun calculateBigCoreHexMask(
        reader: CpuTopologyReader,
        minBigCores: Int = DEFAULT_MIN_BIG_CORES,
    ): String? {
        return calculateBigCoreHexMask(reader.readCoreMaxFreqKhz(), minBigCores = minBigCores)
    }
}

class AndroidDndPolicyController(
    context: Context,
) : DndPolicyController {
    private val appContext = context.applicationContext

    private fun notificationManager(): NotificationManager? {
        return appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    }

    override fun isPolicyAccessGranted(): Boolean {
        return runCatching {
            notificationManager()?.isNotificationPolicyAccessGranted == true
        }.getOrDefault(false)
    }

    override fun getCurrentInterruptionFilter(): Int {
        return runCatching {
            notificationManager()?.currentInterruptionFilter
                ?: NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        }.getOrDefault(NotificationManager.INTERRUPTION_FILTER_UNKNOWN)
    }

    override fun setInterruptionFilter(filter: Int): Boolean {
        return runCatching {
            val nm = notificationManager() ?: return false
            if (!nm.isNotificationPolicyAccessGranted) return false
            nm.setInterruptionFilter(filter)
            true
        }.getOrDefault(false)
    }
}

class SystemRootCommandExecutor(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RootCommandExecutor {

    override suspend fun execute(script: String, timeoutMs: Long): RootCommandResult =
        withContext(ioDispatcher) {
            val process = try {
                ProcessBuilder("su", "-c", script).start()
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                return@withContext RootCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = t.message ?: "su binary not available",
                )
            }

            try {
                withTimeout(timeoutMs) {
                    coroutineScope {
                        val stdoutDeferred = async {
                            try {
                                process.inputStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                            } catch (t: CancellationException) {
                                throw t
                            } catch (_: java.io.IOException) {
                                ""
                            }
                        }
                        val stderrDeferred = async {
                            try {
                                process.errorStream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
                            } catch (t: CancellationException) {
                                throw t
                            } catch (_: java.io.IOException) {
                                ""
                            }
                        }
                        val code = runInterruptible { process.waitFor() }
                        RootCommandResult(
                            exitCode = code,
                            stdout = stdoutDeferred.await(),
                            stderr = stderrDeferred.await(),
                        )
                    }
                }
            } catch (_: TimeoutCancellationException) {
                process.destroyForcibly()
                RootCommandResult(
                    exitCode = 124,
                    stdout = "",
                    stderr = "Root command timed out after ${timeoutMs}ms",
                )
            } catch (t: Throwable) {
                process.destroyForcibly()
                if (t is CancellationException) throw t
                RootCommandResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = t.message ?: "Root command execution error",
                )
            }
        }
}

/**
 * Coordinates Focus & Priority Mode while hosting:
 * - Standard zero-root Auto-DND (preserves pre-existing user DND and restores strictly on deactivate)
 * - Strictly opt-in Root (`su`) OS priority boost (renice, ionice, big-core taskset for 4+ big cores,
 *   oom_score_adj, optional one-shot background trim, and optional CPU `performance` governor lock)
 *   with zero cold-start probes and lifecycle-safe detached revert.
 */
class HostPriorityController(
    private val dndPolicyController: DndPolicyController,
    private val rootCommandExecutor: RootCommandExecutor = SystemRootCommandExecutor(),
    private val cpuTopologyReader: CpuTopologyReader = CpuTopologyReader {
        CpuCoreMaskCalculator.readSysfsTopology()
    },
    private val appPidProvider: () -> Long = { Process.myPid().toLong() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val governorRestoreFile: File? = null,
) {
    companion object {
        const val INTERRUPTION_FILTER_ALL: Int = NotificationManager.INTERRUPTION_FILTER_ALL
        const val INTERRUPTION_FILTER_PRIORITY: Int = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        const val ROOT_PROBE_TIMEOUT_MS: Long = 4_000L
        const val ROOT_BOOST_TIMEOUT_MS: Long = 8_000L
        const val ROOT_REVERT_TIMEOUT_MS: Long = 4_000L

        private fun quoteValidatedMarkerPath(restoreMarkerPath: String): String {
            require(restoreMarkerPath.isNotBlank()) { "restoreMarkerPath must not be blank" }
            require(restoreMarkerPath.startsWith('/')) {
                "restoreMarkerPath must be absolute: $restoreMarkerPath"
            }
            require(
                !restoreMarkerPath.contains('\u0000') &&
                    !restoreMarkerPath.contains('\n') &&
                    !restoreMarkerPath.contains('\r'),
            ) {
                "restoreMarkerPath contains forbidden control characters"
            }
            require(restoreMarkerPath.split('/').none { it == ".." }) {
                "restoreMarkerPath must not contain '..': $restoreMarkerPath"
            }
            return com.ishikawamodz.bedrockhost.runtime.RootChrootRuntimeEngine.quotePosixArg(
                restoreMarkerPath,
            )
        }

        /**
         * Builds a strictly parameterized POSIX `sh` script interpolating ONLY validated numeric
         * PIDs (`> 1L`) and a validated lowercase hex CPU mask (`^[0-9a-f]{1,16}$`) — zero user
         * strings, paths, or server names.
         */
        fun buildRootBoostScript(
            appPid: Long,
            rootChildPid: Long,
            bigCoreHexMask: String?,
            trimBackgroundApps: Boolean,
        ): String {
            require(CpuCoreMaskCalculator.isValidPid(appPid)) {
                "appPid must be > 1 (got $appPid)"
            }
            require(CpuCoreMaskCalculator.isValidPid(rootChildPid)) {
                "rootChildPid must be > 1 (got $rootChildPid)"
            }
            if (bigCoreHexMask != null) {
                require(CpuCoreMaskCalculator.isValidHexMask(bigCoreHexMask)) {
                    "Invalid CPU affinity hex mask: $bigCoreHexMask"
                }
            }

            return buildString {
                appendLine("APP_PID=$appPid")
                appendLine("QUEUE=\"$rootChildPid\"")
                appendLine("VISITED=\"\"")
                appendLine("while [ -n \"\$QUEUE\" ]; do")
                appendLine("  NEXT_QUEUE=\"\"")
                appendLine("  for P in \$QUEUE; do")
                appendLine("    case \" \$VISITED \" in")
                appendLine("      *\" \$P \"*) continue ;;")
                appendLine("    esac")
                appendLine("    [ -d \"/proc/\$P\" ] || continue")
                appendLine("    VISITED=\"\$VISITED \$P\"")
                appendLine("    FOUND_CHILDREN=\"\"")
                appendLine("    for CF in /proc/\$P/task/*/children; do")
                appendLine("      [ -r \"\$CF\" ] || continue")
                appendLine("      CVAL=\"\$(cat \"\$CF\" 2>/dev/null || true)\"")
                appendLine("      if [ -n \"\$CVAL\" ]; then")
                appendLine("        FOUND_CHILDREN=\"\$FOUND_CHILDREN \$CVAL\"")
                appendLine("      fi")
                appendLine("    done")
                appendLine("    if [ -z \"\$FOUND_CHILDREN\" ]; then")
                appendLine("      for STATF in /proc/[0-9]*/stat; do")
                appendLine("        [ -r \"\$STATF\" ] || continue")
                appendLine("        CPID=\"\${STATF#/proc/}\"")
                appendLine("        CPID=\"\${CPID%/stat}\"")
                appendLine("        LINE=\"\$(cat \"\$STATF\" 2>/dev/null || true)\"")
                appendLine("        REST=\"\${LINE##*) }\"")
                appendLine("        PPID_VAL=\"\$(printf '%s\\n' \"\$REST\" | cut -d' ' -f2)\"")
                appendLine("        if [ \"\$PPID_VAL\" = \"\$P\" ]; then")
                appendLine("          FOUND_CHILDREN=\"\$FOUND_CHILDREN \$CPID\"")
                appendLine("        fi")
                appendLine("      done")
                appendLine("    fi")
                appendLine("    if [ -n \"\$FOUND_CHILDREN\" ]; then")
                appendLine("      NEXT_QUEUE=\"\$NEXT_QUEUE \$FOUND_CHILDREN\"")
                appendLine("    fi")
                appendLine("  done")
                appendLine("  QUEUE=\"\$NEXT_QUEUE\"")
                appendLine("done")
                appendLine("for pid in \$VISITED; do")
                appendLine("  ionice -c 1 -n 0 -p \$pid 2>/dev/null || ionice -c 2 -n 0 -p \$pid 2>/dev/null || true")
                appendLine("  echo -200 > /proc/\$pid/oom_score_adj 2>/dev/null || true")
                appendLine("  for TDIR in /proc/\$pid/task/*; do")
                appendLine("    [ -d \"\$TDIR\" ] || continue")
                appendLine("    tid=\"\${TDIR##*/}\"")
                appendLine("    renice -n -10 -p \$tid 2>/dev/null || true")
                if (bigCoreHexMask != null) {
                    appendLine("    taskset -p $bigCoreHexMask \$tid 2>/dev/null || true")
                }
                appendLine("  done")
                appendLine("done")
                appendLine("echo -200 > /proc/\$APP_PID/oom_score_adj 2>/dev/null || true")
                if (trimBackgroundApps) {
                    appendLine("am kill-all 2>/dev/null || true")
                }
            }.trimEnd()
        }

        fun buildRootRevertScript(appPid: Long): String {
            require(CpuCoreMaskCalculator.isValidPid(appPid)) {
                "appPid must be > 1 (got $appPid)"
            }
            return "echo 0 > /proc/$appPid/oom_score_adj 2>/dev/null || true"
        }

        /**
         * Dynamically iterates `/sys/devices/system/cpu/cpufreq/policy*`, saves `policy|gov|minFreq`
         * to [restoreMarkerPath] ONLY if the marker does not already exist (idempotent across
         * retries/restarts), then sets `scaling_governor` to `performance` (falling back to pinning
         * `scaling_min_freq` to `scaling_max_freq` if rejected by the kernel).
         */
        fun buildGovernorLockScript(restoreMarkerPath: String): String {
            val quotedMarker = quoteValidatedMarkerPath(restoreMarkerPath)
            return buildString {
                appendLine("MARKER=$quotedMarker")
                appendLine("mkdir -p \"\$(dirname \"\$MARKER\")\" 2>/dev/null || true")
                appendLine("if [ ! -f \"\$MARKER\" ]; then")
                appendLine("  TMP_MARKER=\"\$MARKER.tmp\"")
                appendLine("  : > \"\$TMP_MARKER\"")
                appendLine("  for POLICY in /sys/devices/system/cpu/cpufreq/policy*; do")
                appendLine("    [ -d \"\$POLICY\" ] || continue")
                appendLine("    GOV=\"\$(cat \"\$POLICY/scaling_governor\" 2>/dev/null || true)\"")
                appendLine("    MINF=\"\$(cat \"\$POLICY/scaling_min_freq\" 2>/dev/null || true)\"")
                appendLine("    printf '%s|%s|%s\\n' \"\$POLICY\" \"\$GOV\" \"\$MINF\" >> \"\$TMP_MARKER\"")
                appendLine("  done")
                appendLine("  mv \"\$TMP_MARKER\" \"\$MARKER\" 2>/dev/null || true")
                appendLine("fi")
                appendLine("for POLICY in /sys/devices/system/cpu/cpufreq/policy*; do")
                appendLine("  [ -d \"\$POLICY\" ] || continue")
                appendLine("  if ! (echo performance > \"\$POLICY/scaling_governor\" 2>/dev/null); then")
                appendLine("    MAXF=\"\$(cat \"\$POLICY/scaling_max_freq\" 2>/dev/null || cat \"\$POLICY/cpuinfo_max_freq\" 2>/dev/null || true)\"")
                appendLine("    if [ -n \"\$MAXF\" ]; then")
                appendLine("      echo \"\$MAXF\" > \"\$POLICY/scaling_min_freq\" 2>/dev/null || true")
                appendLine("    fi")
                appendLine("  fi")
                appendLine("done")
            }.trimEnd()
        }

        /**
         * Restores `scaling_governor` FIRST (falling back to `schedutil`) and THEN restores
         * `scaling_min_freq` from [restoreMarkerPath], removing the marker file afterward.
         */
        fun buildGovernorRestoreScript(restoreMarkerPath: String): String {
            val quotedMarker = quoteValidatedMarkerPath(restoreMarkerPath)
            return buildString {
                appendLine("MARKER=$quotedMarker")
                appendLine("if [ -f \"\$MARKER\" ]; then")
                appendLine("  while IFS='|' read -r POLICY GOV MINF; do")
                appendLine("    [ -d \"\$POLICY\" ] || continue")
                appendLine("    case \"\$POLICY\" in")
                appendLine("      /sys/devices/system/cpu/cpufreq/policy*) ;;")
                appendLine("      *) continue ;;")
                appendLine("    esac")
                appendLine("    if [ -n \"\$GOV\" ]; then")
                appendLine("      echo \"\$GOV\" > \"\$POLICY/scaling_governor\" 2>/dev/null || echo schedutil > \"\$POLICY/scaling_governor\" 2>/dev/null || true")
                appendLine("    else")
                appendLine("      echo schedutil > \"\$POLICY/scaling_governor\" 2>/dev/null || true")
                appendLine("    fi")
                appendLine("    if [ -n \"\$MINF\" ]; then")
                appendLine("      echo \"\$MINF\" > \"\$POLICY/scaling_min_freq\" 2>/dev/null || true")
                appendLine("    fi")
                appendLine("  done < \"\$MARKER\"")
                appendLine("  rm -f \"\$MARKER\" 2>/dev/null || true")
                appendLine("fi")
            }.trimEnd()
        }
    }

    // Internal detached scope for lifecycle-safe root revert (independent of Service lifecycle).
    private val revertExceptionHandler = kotlinx.coroutines.CoroutineExceptionHandler { _, _ ->
        // Swallow detached root cleanup errors.
    }
    private val detachedRevertScope = CoroutineScope(SupervisorJob() + ioDispatcher + revertExceptionHandler)
    private val stateLock = Any()

    private var previousInterruptionFilter: Int? = null
    private var appliedRootAppPid: Long? = null
    private var governorLockedActive: Boolean = false

    suspend fun probeRootAccess(): Boolean {
        val result = rootCommandExecutor.execute("id", ROOT_PROBE_TIMEOUT_MS)
        return result.exitCode == 0 && result.stdout.contains("uid=0")
    }

    /**
     * Activates configured Focus & Priority Mode actions for a running server process tree.
     *
     * @param isSecondPass When `true`, skips DND, one-shot `am kill-all` background trimming,
     *   and governor locking while re-applying renice/ionice/taskset to newly spawned BDS workers.
     */
    suspend fun activate(
        config: FocusPriorityConfig,
        rootChildPid: Long,
        consoleBuffer: ConsoleRingBuffer? = null,
        isSecondPass: Boolean = false,
    ): PriorityActivationResult {
        if (!config.focusPriorityModeEnabled) {
            return PriorityActivationResult()
        }

        var dndActivated = false
        var dndSkippedReason: String? = null
        if (!isSecondPass && config.focusAutoDndEnabled) {
            if (!dndPolicyController.isPolicyAccessGranted()) {
                dndSkippedReason = "DND access not granted"
            } else {
                val alreadyModified = synchronized(stateLock) { previousInterruptionFilter != null }
                if (!alreadyModified) {
                    val current = dndPolicyController.getCurrentInterruptionFilter()
                    if (current == INTERRUPTION_FILTER_ALL) {
                        val applied = runCatching {
                            dndPolicyController.setInterruptionFilter(INTERRUPTION_FILTER_PRIORITY)
                        }.getOrDefault(false)
                        if (applied) {
                            synchronized(stateLock) {
                                previousInterruptionFilter = INTERRUPTION_FILTER_ALL
                            }
                            dndActivated = true
                        } else {
                            dndSkippedReason = "Failed to enable DND"
                        }
                    } else {
                        dndSkippedReason = "DND already active"
                    }
                } else {
                    dndActivated = true
                }
            }
        }

        var rootBoostApplied = false
        var rootBigCoreMask: String? = null
        var rootTrimmedBg = false
        var rootGovernorLocked = false
        var rootSkippedReason: String? = null

        if (config.rootPriorityBoostEnabled) {
            val appPid = appPidProvider()
            if (!CpuCoreMaskCalculator.isValidPid(appPid) ||
                !CpuCoreMaskCalculator.isValidPid(rootChildPid)
            ) {
                rootSkippedReason = "Invalid process PID"
            } else {
                val mask = if (config.rootPinBigCoresEnabled) {
                    withContext(ioDispatcher) {
                        CpuCoreMaskCalculator.calculateBigCoreHexMask(cpuTopologyReader)
                    }
                } else {
                    null
                }
                val shouldTrim = !isSecondPass && config.rootTrimBackgroundAppsEnabled
                val script = buildRootBoostScript(
                    appPid = appPid,
                    rootChildPid = rootChildPid,
                    bigCoreHexMask = mask,
                    trimBackgroundApps = shouldTrim,
                )
                val execResult = rootCommandExecutor.execute(script, ROOT_BOOST_TIMEOUT_MS)
                if (execResult.exitCode == 0) {
                    synchronized(stateLock) {
                        appliedRootAppPid = appPid
                    }
                    rootBoostApplied = true
                    rootBigCoreMask = mask
                    rootTrimmedBg = shouldTrim
                } else {
                    val detail = DiagnosticsSanitizer.sanitize(
                        execResult.stderr.lineSequence().firstOrNull { it.isNotBlank() }
                            ?: "exit ${execResult.exitCode}",
                    )
                    rootSkippedReason = "Root denied/unavailable ($detail)"
                }
            }
        }

        val restoreFile = governorRestoreFile
        if (!isSecondPass &&
            config.rootPerformanceGovernorEnabled &&
            restoreFile != null
        ) {
            val govScript = buildGovernorLockScript(restoreFile.absolutePath)
            val govResult = rootCommandExecutor.execute(govScript, ROOT_BOOST_TIMEOUT_MS)
            if (govResult.exitCode == 0) {
                synchronized(stateLock) {
                    governorLockedActive = true
                }
                rootGovernorLocked = true
            } else if (rootSkippedReason == null) {
                val detail = DiagnosticsSanitizer.sanitize(
                    govResult.stderr.lineSequence().firstOrNull { it.isNotBlank() }
                        ?: "exit ${govResult.exitCode}",
                )
                rootSkippedReason = "Governor lock failed ($detail)"
            }
        }

        val outcome = PriorityActivationResult(
            dndActivated = dndActivated,
            dndSkippedReason = dndSkippedReason,
            rootBoostApplied = rootBoostApplied,
            rootBigCoreMask = rootBigCoreMask,
            rootTrimmedBackgroundApps = rootTrimmedBg,
            rootGovernorLocked = rootGovernorLocked,
            rootSkippedReason = rootSkippedReason,
        )

        if (!isSecondPass && consoleBuffer != null) {
            val summary = formatSummaryLine(outcome)
            if (summary != null) {
                consoleBuffer.append(summary, isErrorStream = false)
            }
        }

        return outcome
    }

    /**
     * Synchronously restores Auto-DND (only if this controller changed it) and dispatches any
     * root `oom_score_adj` revert and CPU governor restore (including recovering any leftover
     * restore marker file) asynchronously on [detachedRevertScope] so service teardown
     * (`onDestroy()`) can never cancel the revert or block the main thread.
     */
    fun deactivate() {
        val prevFilter: Int?
        val rootPidToRevert: Long?
        val wasGovernorLocked: Boolean
        synchronized(stateLock) {
            prevFilter = previousInterruptionFilter
            rootPidToRevert = appliedRootAppPid
            wasGovernorLocked = governorLockedActive
            previousInterruptionFilter = null
            appliedRootAppPid = null
            governorLockedActive = false
        }

        if (prevFilter != null) {
            runCatching {
                dndPolicyController.setInterruptionFilter(prevFilter)
            }
        }

        val restoreMarker = governorRestoreFile
        if (rootPidToRevert != null || wasGovernorLocked || restoreMarker != null) {
            detachedRevertScope.launch {
                if (rootPidToRevert != null && CpuCoreMaskCalculator.isValidPid(rootPidToRevert)) {
                    val revertScript = buildRootRevertScript(rootPidToRevert)
                    runCatching {
                        rootCommandExecutor.execute(revertScript, ROOT_REVERT_TIMEOUT_MS)
                    }
                }
                if (restoreMarker != null && (wasGovernorLocked || restoreMarker.isFile)) {
                    val restoreScript = buildGovernorRestoreScript(restoreMarker.absolutePath)
                    runCatching {
                        rootCommandExecutor.execute(restoreScript, ROOT_REVERT_TIMEOUT_MS)
                    }
                }
            }
        }
    }

    private fun formatSummaryLine(outcome: PriorityActivationResult): String? {
        val parts = mutableListOf<String>()
        if (outcome.dndActivated) {
            parts += "Auto-DND ON"
        } else if (outcome.dndSkippedReason != null) {
            parts += "Auto-DND skipped (${outcome.dndSkippedReason})"
        }
        if (outcome.rootBoostApplied) {
            val extras = buildList {
                if (outcome.rootBigCoreMask != null) add("mask=${outcome.rootBigCoreMask}")
                if (outcome.rootTrimmedBackgroundApps) add("bg-trim")
                if (outcome.rootGovernorLocked) add("gov=performance")
            }
            val detail = if (extras.isNotEmpty()) " (${extras.joinToString(", ")})" else ""
            parts += "Root priority boost applied$detail"
        } else {
            if (outcome.rootGovernorLocked) {
                parts += "CPU governor locked (gov=performance)"
            }
            if (outcome.rootSkippedReason != null) {
                parts += outcome.rootSkippedReason
            }
        }
        if (parts.isEmpty()) return null
        return DiagnosticsSanitizer.sanitize("[Host] Focus & Priority: ${parts.joinToString(" • ")}")
    }
}
