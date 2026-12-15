package com.ishikawamodz.bedrockhost.ui.settings

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.core.app.NotificationManagerCompat

enum class PpkCheckStatus {
    NOT_NEEDED,
    DISABLED_SAFE,
    DEFAULT_CHECK_MANUALLY,
    CHECK_MANUALLY,
}

@Immutable
data class OsSurvivalStatus(
    val batteryUnrestricted: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val ppkStatus: PpkCheckStatus = PpkCheckStatus.CHECK_MANUALLY,
    val shizukuInstalled: Boolean = false,
    val dndAccessGranted: Boolean = false,
) {
    val isPpkPassed: Boolean
        get() = ppkStatus == PpkCheckStatus.NOT_NEEDED || ppkStatus == PpkCheckStatus.DISABLED_SAFE

    val passedVerifiableChecksCount: Int
        get() {
            var count = 0
            if (batteryUnrestricted) count += 1
            if (notificationsEnabled) count += 1
            if (isPpkPassed) count += 1
            return count
        }

    val totalVerifiableChecksCount: Int
        get() = 3
}

object OsSurvivalChecker {
    const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    const val SETTING_MONITOR_PHANTOM_PROCS = "settings_enable_monitor_phantom_procs"

    fun evaluatePpkStatus(
        sdkInt: Int,
        monitorSettingValueResult: Result<String?>,
    ): PpkCheckStatus {
        if (sdkInt < Build.VERSION_CODES.S) {
            return PpkCheckStatus.NOT_NEEDED
        }
        return monitorSettingValueResult.fold(
            onSuccess = { raw ->
                val normalized = raw?.trim()?.lowercase()
                when (normalized) {
                    "false", "0" -> PpkCheckStatus.DISABLED_SAFE
                    else -> PpkCheckStatus.DEFAULT_CHECK_MANUALLY
                }
            },
            onFailure = { PpkCheckStatus.CHECK_MANUALLY },
        )
    }

    fun evaluate(
        batteryUnrestricted: Boolean,
        notificationsEnabled: Boolean,
        sdkInt: Int,
        monitorSettingValueResult: Result<String?>,
        shizukuInstalled: Boolean,
        dndAccessGranted: Boolean = false,
    ): OsSurvivalStatus {
        return OsSurvivalStatus(
            batteryUnrestricted = batteryUnrestricted,
            notificationsEnabled = notificationsEnabled,
            ppkStatus = evaluatePpkStatus(sdkInt, monitorSettingValueResult),
            shizukuInstalled = shizukuInstalled,
            dndAccessGranted = dndAccessGranted,
        )
    }

    fun check(context: Context): OsSurvivalStatus {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBattery = runCatching {
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        }.getOrDefault(false)

        val notificationsEnabled = runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrDefault(false)

        val ppkSettingResult = runCatching {
            Settings.Global.getString(context.contentResolver, SETTING_MONITOR_PHANTOM_PROCS)
        }

        val shizukuInstalled = isPackageInstalled(context.packageManager, SHIZUKU_PACKAGE)

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val dndAccessGranted = runCatching {
            nm?.isNotificationPolicyAccessGranted == true
        }.getOrDefault(false)

        return evaluate(
            batteryUnrestricted = ignoringBattery,
            notificationsEnabled = notificationsEnabled,
            sdkInt = Build.VERSION.SDK_INT,
            monitorSettingValueResult = ppkSettingResult,
            shizukuInstalled = shizukuInstalled,
            dndAccessGranted = dndAccessGranted,
        )
    }

    private fun isPackageInstalled(pm: PackageManager, packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }
}
