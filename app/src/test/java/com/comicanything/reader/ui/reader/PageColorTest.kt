package com.comicanything.reader.ui.reader

import com.comicanything.reader.data.model.ColorFilterMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class PageColorTest {

    /** What a grey (or white, or black) pixel of a page turns into under [mode]. */
    private fun tint(mode: ColorFilterMode, grey: Int): IntArray {
        val m = pageColorMatrix(mode)!!
        return IntArray(3) { row ->
            (grey * (m[row * 5] + m[row * 5 + 1] + m[row * 5 + 2]) + m[row * 5 + 4]).roundToInt().coerceIn(0, 255)
        }
    }

    @Test
    fun `original and AMOLED black leave the page untouched`() {
        assertNull(pageColorMatrix(ColorFilterMode.ORIGINAL))
        assertNull(pageColorMatrix(ColorFilterMode.AMOLED_BLACK))
    }

    @Test
    fun `sepia turns white paper into the sepia paper colour and keeps ink black`() {
        assertArrayEquals(intArrayOf(0xFB, 0xF0, 0xD9), tint(ColorFilterMode.SEPIA, 255))
        assertArrayEquals(intArrayOf(0, 0, 0), tint(ColorFilterMode.SEPIA, 0))
    }

    @Test
    fun `night dims white paper and warms it`() {
        val (r, g, b) = tint(ColorFilterMode.NIGHT, 255).toList()
        assertTrue(r < 190)
        assertTrue(r > g && g > b)
    }

    @Test
    fun `high contrast pushes light and dark apart`() {
        assertTrue(tint(ColorFilterMode.HIGH_CONTRAST, 190)[0] > 210)
        assertTrue(tint(ColorFilterMode.HIGH_CONTRAST, 65)[0] < 45)
    }
}
