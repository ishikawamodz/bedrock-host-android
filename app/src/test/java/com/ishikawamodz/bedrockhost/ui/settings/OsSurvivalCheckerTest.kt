package com.ishikawamodz.bedrockhost.ui.settings

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OsSurvivalCheckerTest {

    @Test
    fun `evaluatePpkStatus maps SDK below 31, false or 0, true or null, and SecurityException accurately`() {
        assertEquals(
            PpkCheckStatus.NOT_NEEDED,
            OsSurvivalChecker.evaluatePpkStatus(
                sdkInt = Build.VERSION_CODES.R,
                monitorSettingValueResult = Result.success(null),
            ),
        )

        assertEquals(
            PpkCheckStatus.DISABLED_SAFE,
            OsSurvivalChecker.evaluatePpkStatus(
                sdkInt = Build.VERSION_CODES.S,
                monitorSettingValueResult = Result.success("false"),
            ),
        )

        assertEquals(
            PpkCheckStatus.DISABLED_SAFE,
            OsSurvivalChecker.evaluatePpkStatus(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                monitorSettingValueResult = Result.success(" 0 "),
            ),
        )

        assertEquals(
            PpkCheckStatus.DEFAULT_CHECK_MANUALLY,
            OsSurvivalChecker.evaluatePpkStatus(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                monitorSettingValueResult = Result.success("true"),
            ),
        )

        assertEquals(
            PpkCheckStatus.DEFAULT_CHECK_MANUALLY,
            OsSurvivalChecker.evaluatePpkStatus(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                monitorSettingValueResult = Result.success(null),
            ),
        )

        assertEquals(
            PpkCheckStatus.CHECK_MANUALLY,
            OsSurvivalChecker.evaluatePpkStatus(
                sdkInt = Build.VERSION_CODES.TIRAMISU,
                monitorSettingValueResult = Result.failure(SecurityException("denied")),
            ),
        )
    }

    @Test
    fun `evaluate computes summary count and reflects battery, notifications, PPK, and Shizuku`() {
        val twoPassed = OsSurvivalChecker.evaluate(
            batteryUnrestricted = true,
            notificationsEnabled = true,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            monitorSettingValueResult = Result.success(null),
            shizukuInstalled = true,
        )
        assertEquals(2, twoPassed.passedVerifiableChecksCount)
        assertEquals(3, twoPassed.totalVerifiableChecksCount)
        assertFalse(twoPassed.isPpkPassed)
        assertTrue(twoPassed.shizukuInstalled)

        val allThreePassed = OsSurvivalChecker.evaluate(
            batteryUnrestricted = true,
            notificationsEnabled = true,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            monitorSettingValueResult = Result.success("false"),
            shizukuInstalled = false,
        )
        assertEquals(3, allThreePassed.passedVerifiableChecksCount)
        assertTrue(allThreePassed.isPpkPassed)
        assertFalse(allThreePassed.shizukuInstalled)

        val api29Passed = OsSurvivalChecker.evaluate(
            batteryUnrestricted = true,
            notificationsEnabled = false,
            sdkInt = Build.VERSION_CODES.Q,
            monitorSettingValueResult = Result.failure(RuntimeException("unused")),
            shizukuInstalled = false,
        )
        assertEquals(2, api29Passed.passedVerifiableChecksCount)
        assertEquals(PpkCheckStatus.NOT_NEEDED, api29Passed.ppkStatus)
        assertTrue(api29Passed.isPpkPassed)
        assertFalse(api29Passed.dndAccessGranted)

        val withDndGranted = OsSurvivalChecker.evaluate(
            batteryUnrestricted = true,
            notificationsEnabled = true,
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            monitorSettingValueResult = Result.success("false"),
            shizukuInstalled = false,
            dndAccessGranted = true,
        )
        assertTrue(withDndGranted.dndAccessGranted)
    }
}
