package com.ishikawamodz.bedrockhost.ui.oled

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OledBurnInShiftTest {

    @Test
    fun `OLED burn-in shift produces bounded periodic non-static offsets`() {
        val offsets = (0 until 24).map { step ->
            OledBurnInShiftCalculator.offsetDpForStep(step)
        }
        assertTrue(offsets.distinct().size > 1)
        offsets.forEach { (dx, dy) ->
            assertTrue("dx out of bounds: $dx", abs(dx) <= 16)
            assertTrue("dy out of bounds: $dy", abs(dy) <= 16)
        }
        val negOffset = OledBurnInShiftCalculator.offsetDpForStep(-1)
        assertTrue(abs(negOffset.first) <= 16 && abs(negOffset.second) <= 16)
    }

    @Test
    fun `OledDisplayController manages awake, auto-blackout, double-tap wake, and double-tap exit`() {
        val initial = OledDisplayController.initialState()
        assertTrue(initial.detailsVisible)
        assertEquals(0, initial.shiftStep)
        assertFalse(initial.isHoldingExit)
        assertFalse(initial.backHintVisible)

        // Holding exit pauses auto-blackout
        val holding = OledDisplayController.onHoldExitChanged(initial, holding = true)
        assertTrue(holding.isHoldingExit)
        val ignoredBlackout = OledDisplayController.onAutoBlackoutElapsed(holding)
        assertTrue(ignoredBlackout.detailsVisible)

        // Releasing exit hold bumps wakeToken and allows auto-blackout
        val released = OledDisplayController.onHoldExitChanged(holding, holding = false)
        assertFalse(released.isHoldingExit)
        assertTrue(released.wakeToken > holding.wakeToken)

        val asleep = OledDisplayController.onAutoBlackoutElapsed(released)
        assertFalse(asleep.detailsVisible)
        assertFalse(asleep.backHintVisible)

        // Double-tap while asleep wakes HUD, increments shiftStep & wakeToken, does NOT exit
        val (woken, wakeAction) = OledDisplayController.onDoubleTap(asleep)
        assertEquals(OledGestureAction.WAKE_HUD, wakeAction)
        assertTrue(woken.detailsVisible)
        assertEquals(1, woken.shiftStep)
        assertTrue(woken.wakeToken > asleep.wakeToken)

        // Interacting with Sustained Perf resets blackout wakeToken while staying awake
        val perfReset = OledDisplayController.onSustainedPerfInteracted(woken)
        assertTrue(perfReset.detailsVisible)
        assertTrue(perfReset.wakeToken > woken.wakeToken)

        // Double-tap while awake exits OLED mode
        val (_, exitAction) = OledDisplayController.onDoubleTap(perfReset)
        assertEquals(OledGestureAction.EXIT_OLED, exitAction)
    }

    @Test
    fun `OledDisplayController Back button wakes asleep HUD first and exits only on second press within window`() {
        val asleep = OledDisplayController.onAutoBlackoutElapsed(OledDisplayController.initialState())
        assertFalse(asleep.detailsVisible)

        // First Back while asleep -> wakes HUD + shows hint + increments shift
        val (afterFirstBack, firstAction) = OledDisplayController.onBackPressed(asleep, nowEpochMs = 10_000L)
        assertEquals(OledGestureAction.WAKE_HUD, firstAction)
        assertTrue(afterFirstBack.detailsVisible)
        assertEquals(1, afterFirstBack.shiftStep)
        assertTrue(afterFirstBack.backHintVisible)

        // Back outside 2s window -> still wakes / refreshes hint instead of exiting
        val (afterLateBack, lateAction) = OledDisplayController.onBackPressed(afterFirstBack, nowEpochMs = 13_000L)
        assertEquals(OledGestureAction.WAKE_HUD, lateAction)
        assertTrue(afterLateBack.detailsVisible)

        // Back within 2s window -> exits OLED mode
        val (_, confirmExitAction) = OledDisplayController.onBackPressed(afterLateBack, nowEpochMs = 14_500L)
        assertEquals(OledGestureAction.EXIT_OLED, confirmExitAction)

        // Back hint expiry hides hint without hiding HUD
        val hintCleared = OledDisplayController.onBackHintExpired(afterLateBack)
        assertFalse(hintCleared.backHintVisible)
        assertTrue(hintCleared.detailsVisible)
    }
}
