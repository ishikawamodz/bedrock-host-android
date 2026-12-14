package com.ishikawamodz.bedrockhost.ui.oled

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
}
