package com.ishikawamodz.bedrockhost.core.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemePaletteTest {

    @Test
    fun `Soft Graphite and Cobalt scheme uses exact locked hex colors`() {
        assertEquals(Color(0xFF0D0F14), SoftGraphiteColorScheme.background)
        assertEquals(Color(0xFF13161D), SoftGraphiteColorScheme.surface)
        assertEquals(Color(0xFF191D26), SoftGraphiteColorScheme.surfaceVariant)
        assertEquals(Color(0xFF252A37), SoftGraphiteColorScheme.outline)
        assertEquals(Color(0xFF4F6EF7), SoftGraphiteColorScheme.primary)
        assertEquals(Color(0xFFE6E9EF), SoftGraphiteColorScheme.onBackground)
        assertEquals(Color(0xFFE6E9EF), SoftGraphiteColorScheme.onSurface)
    }

    @Test
    fun `BedrockNumericStyles enforce monospace family and tabular numerals`() {
        val numericStyles = listOf(
            BedrockNumericStyles.displayNumeric,
            BedrockNumericStyles.titleNumeric,
            BedrockNumericStyles.bodyNumeric,
            BedrockNumericStyles.labelNumeric,
        )

        for (style in numericStyles) {
            assertEquals(FontFamily.Monospace, style.fontFamily)
            assertEquals("tnum", style.fontFeatureSettings)
        }
    }
}
