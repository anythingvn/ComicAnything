package com.comicanything.reader.data.pagesource

import android.graphics.Bitmap

/** The part of a page worth showing; [right] and [bottom] are exclusive. */
data class ContentBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** A pixel with every channel at least this bright is paper. */
private const val PAPER_BRIGHTNESS = 225

/** A page that is mostly empty keeps some margin rather than being blown up around a few words. */
private const val MAX_CROP_PER_SIDE = 0.25f

/** Finds the artwork inside a page's white margins. [pixels] are ARGB, row by row. */
fun findContentBounds(pixels: IntArray, width: Int, height: Int): ContentBounds {
    fun isInk(pixel: Int) =
        ((pixel shr 16) and 0xFF) < PAPER_BRIGHTNESS ||
            ((pixel shr 8) and 0xFF) < PAPER_BRIGHTNESS ||
            (pixel and 0xFF) < PAPER_BRIGHTNESS

    // A line with only a few dark pixels is scanner dust, not artwork.
    fun hasContent(length: Int, pixelAt: (Int) -> Int): Boolean {
        var ink = 0
        for (i in 0 until length) {
            if (isInk(pixelAt(i)) && ++ink > length / 200) return true
        }
        return false
    }

    fun rowHasContent(y: Int) = hasContent(width) { x -> pixels[y * width + x] }
    fun columnHasContent(x: Int) = hasContent(height) { y -> pixels[y * width + x] }

    val wholePage = ContentBounds(0, 0, width, height)
    val top = (0 until height).firstOrNull(::rowHasContent) ?: return wholePage
    val left = (0 until width).firstOrNull(::columnHasContent) ?: return wholePage
    val bottom = (height - 1 downTo 0).first(::rowHasContent) + 1
    val right = (width - 1 downTo 0).first(::columnHasContent) + 1

    val maxX = (width * MAX_CROP_PER_SIDE).toInt()
    val maxY = (height * MAX_CROP_PER_SIDE).toInt()
    return ContentBounds(
        left = minOf(left, maxX),
        top = minOf(top, maxY),
        right = maxOf(right, width - maxX),
        bottom = maxOf(bottom, height - maxY)
    )
}

/** This page without its white margins, or this same bitmap if there is nothing to cut. */
fun Bitmap.cropWhiteMargins(): Bitmap {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    val bounds = findContentBounds(pixels, width, height)
    if (bounds == ContentBounds(0, 0, width, height)) return this
    return Bitmap.createBitmap(this, bounds.left, bounds.top, bounds.right - bounds.left, bounds.bottom - bounds.top)
}
