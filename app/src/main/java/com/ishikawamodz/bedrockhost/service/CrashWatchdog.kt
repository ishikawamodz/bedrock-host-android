package com.ishikawamodz.bedrockhost.service

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.ishikawamodz.bedrockhost.core.model.Box64Preset

enum class KillCause {
    LOW_MEMORY_LMKD,
    PHANTOM_PROCESS_KILLER,
    UNKNOWN,
}

data class ProcessExitHint(
    val reasonCode: Int,
    val description: String? = null,
)

fun interface HistoricalExitReasonReader {
    fun readLatestExitHint(): ProcessExitHint?
}

class AndroidHistoricalExitReasonReader(
    private val context: Context,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
) : HistoricalExitReasonReader {
    override fun readLatestExitHint(): ProcessExitHint? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        val reasons = runCatching {
            am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
        }.getOrNull().orEmpty()
        val cutoffMs = nowEpochMs() - 60_000L
        val relevant = reasons.firstOrNull {
            it.timestamp >= cutoffMs &&
                it.reason != ApplicationExitInfo.REASON_EXIT_SELF &&
                it.reason != ApplicationExitInfo.REASON_USER_REQUESTED
        } ?: return null
        return ProcessExitHint(
            reasonCode = relevant.reason,
            description = relevant.description,
        )
    }
}

sealed interface WatchdogDecision {
    data class Halt(
        val exitCode: Int,
        val crashCountInWindow: Int,
        val reason: String,
    ) : WatchdogDecision

    data class NotifySigkill(
        val cause: KillCause,
        val crashCountInWindow: Int,
        val guidance: String,
    ) : WatchdogDecision

    data class RecoverSigsegv(
        val crashCountInWindow: Int,
        val wipeBox64Cache: Boolean = true,
        val disableDynaCacheNextLaunch: Boolean = true,
        val retryPreset: Box64Preset = Box64Preset.SAFE,
        val autoPromptRetry: Boolean = true,
    ) : WatchdogDecision

    data class RecordCrash(
        val exitCode: Int,
        val crashCountInWindow: Int,
        val message: String,
    ) : WatchdogDecision
}

/**
 * Smart crash watchdog distinguishing exit codes `137` (SIGKILL: LMKD vs Phantom Process Killer)
 * and `139` (SIGSEGV: wipe DynaCache, disable DynaCache, prompt 1 retry in [Box64Preset.SAFE]),
 * and halting after 3 crashes within a 5-minute window.
 */
class CrashWatchdog(
    private val exitReasonReader: HistoricalExitReasonReader = HistoricalExitReasonReader { null },
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
) {
    companion object {
        const val EXIT_SIGKILL = 137
        const val EXIT_SIGSEGV = 139
        const val CRASH_WINDOW_MS = 300_000L // 5 minutes
        const val MAX_CRASHES_IN_WINDOW = 3
        const val REASON_LOW_MEMORY_CODE = 3 // ApplicationExitInfo.REASON_LOW_MEMORY
    }

    private val lock = Any()
    private val crashTimestamps = ArrayDeque<Long>()
    private var sigsegvRetryPrompted = false

    fun onProcessExited(
        exitCode: Int,
        userRequestedStop: Boolean,
        crashReporterDetected: Boolean = false,
    ): WatchdogDecision? = synchronized(lock) {
        if (userRequestedStop || exitCode == 0) {
            crashTimestamps.clear()
            sigsegvRetryPrompted = false
            return null
        }

        val now = nowEpochMs()
        while (crashTimestamps.isNotEmpty() && now - crashTimestamps.first() > CRASH_WINDOW_MS) {
            crashTimestamps.removeFirst()
        }
        crashTimestamps.addLast(now)
        val count = crashTimestamps.size

        if (count >= MAX_CRASHES_IN_WINDOW) {
            return WatchdogDecision.Halt(
                exitCode = exitCode,
                crashCountInWindow = count,
                reason = "Halted after $count crashes within 5 minutes (last exit code: $exitCode).",
            )
        }

        val isDynarecCrash = exitCode == EXIT_SIGSEGV || (exitCode == 1 && crashReporterDetected)
        return when {
            exitCode == EXIT_SIGKILL -> {
                val hint = exitReasonReader.readLatestExitHint()
                val cause = classifySigkill(hint)
                val guidance = when (cause) {
                    KillCause.LOW_MEMORY_LMKD ->
                        "Android Low Memory Killer (LMKD) terminated the server (exit 137). Reduce view-distance or switch to Safe preset."
                    KillCause.PHANTOM_PROCESS_KILLER ->
                        "Android Phantom Process Killer terminated child processes (exit 137). Disable child-process restrictions in Developer Options."
                    KillCause.UNKNOWN ->
                        "Server killed with SIGKILL (exit 137). Check battery optimization and background process limits."
                }
                WatchdogDecision.NotifySigkill(
                    cause = cause,
                    crashCountInWindow = count,
                    guidance = guidance,
                )
            }

            isDynarecCrash -> {
                if (!sigsegvRetryPrompted) {
                    sigsegvRetryPrompted = true
                    WatchdogDecision.RecoverSigsegv(
                        crashCountInWindow = count,
                        wipeBox64Cache = true,
                        disableDynaCacheNextLaunch = true,
                        retryPreset = Box64Preset.SAFE,
                        autoPromptRetry = true,
                    )
                } else {
                    val detail = if (exitCode == EXIT_SIGSEGV) {
                        "Repeated SIGSEGV (exit 139)"
                    } else {
                        "Repeated BDS CrashReporter crash (exit $exitCode)"
                    }
                    WatchdogDecision.Halt(
                        exitCode = exitCode,
                        crashCountInWindow = count,
                        reason = "$detail even after SAFE recovery; halting auto-retry.",
                    )
                }
            }

            else -> WatchdogDecision.RecordCrash(
                exitCode = exitCode,
                crashCountInWindow = count,
                message = "Server exited abnormally with code $exitCode.",
            )
        }
    }

    fun reset() = synchronized(lock) {
        crashTimestamps.clear()
        sigsegvRetryPrompted = false
    }

    private fun classifySigkill(hint: ProcessExitHint?): KillCause {
        if (hint == null) return KillCause.PHANTOM_PROCESS_KILLER
        return if (hint.reasonCode == REASON_LOW_MEMORY_CODE) {
            KillCause.LOW_MEMORY_LMKD
        } else {
            KillCause.PHANTOM_PROCESS_KILLER
        }
    }
}
