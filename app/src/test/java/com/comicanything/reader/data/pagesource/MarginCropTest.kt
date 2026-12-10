package com.comicanything.reader.data.pagesource

import org.junit.Assert.assertEquals
import org.junit.Test

class MarginCropTest {

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun page(isInk: (x: Int, y: Int) -> Boolean) =
        IntArray(400 * 600) { i -> if (isInk(i % 400, i / 400)) black else white }

    private val wholePage = ContentBounds(0, 0, 400, 600)

    @Test
    fun `white margins are cut down to the artwork`() {
        val pixels = page { x, y -> x in 40..359 && y in 60..539 }

        assertEquals(ContentBounds(40, 60, 360, 540), findContentBounds(pixels, 400, 600))
    }

    @Test
    fun `off-white scan paper counts as margin`() {
        val pixels = page { x, y -> x in 40..359 && y in 60..539 }
        pixels.indices.forEach { if (pixels[it] == white) pixels[it] = 0xFFF2EFEA.toInt() }

        assertEquals(ContentBounds(40, 60, 360, 540), findContentBounds(pixels, 400, 600))
    }

    @Test
    fun `a speck of scanner dust in the margin is ignored`() {
        val pixels = page { x, y -> (x in 40..359 && y in 60..539) || (x == 5 && y == 5) }

        assertEquals(ContentBounds(40, 60, 360, 540), findContentBounds(pixels, 400, 600))
    }

    @Test
    fun `a page printed to the edges is left whole`() {
        assertEquals(wholePage, findContentBounds(page { _, _ -> true }, 400, 600))
    }

    @Test
    fun `a blank page is left whole`() {
        assertEquals(wholePage, findContentBounds(page { _, _ -> false }, 400, 600))
    }

    @Test
    fun `no more than a quarter is ever cut from one side`() {
        val pixels = page { x, y -> x in 190..209 && y in 290..309 }

        assertEquals(ContentBounds(100, 150, 300, 450), findContentBounds(pixels, 400, 600))
    }
}
