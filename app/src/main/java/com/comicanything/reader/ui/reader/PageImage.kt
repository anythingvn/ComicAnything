package com.comicanything.reader.ui.reader

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.comicanything.reader.data.model.ColorFilterMode

/**
 * The 4x5 color matrix a reader theme applies to page images, or null if pages are shown as they
 * are. AMOLED black only changes the area around the page.
 */
internal fun pageColorMatrix(mode: ColorFilterMode): FloatArray? = when (mode) {
    ColorFilterMode.ORIGINAL, ColorFilterMode.AMOLED_BLACK -> null
    ColorFilterMode.SEPIA -> channelMatrix(0xFB / 255f, 0xF0 / 255f, 0xD9 / 255f)
    ColorFilterMode.NIGHT -> channelMatrix(0.70f, 0.65f, 0.55f)
    ColorFilterMode.HIGH_CONTRAST -> channelMatrix(1.4f, 1.4f, 1.4f, offset = 127.5f * (1f - 1.4f))
}

private fun channelMatrix(r: Float, g: Float, b: Float, offset: Float = 0f) = floatArrayOf(
    r, 0f, 0f, 0f, offset,
    0f, g, 0f, 0f, offset,
    0f, 0f, b, 0f, offset,
    0f, 0f, 0f, 1f, 0f
)

/** One comic page, drawn the way the reader settings ask for. Used by every paged-image mode. */
@Composable
internal fun ComicPageImage(
    page: Bitmap,
    contentDescription: String,
    state: ReaderUiState,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit
) {
    val colorFilter = remember(state.filterMode) {
        pageColorMatrix(state.filterMode)?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
    }
    Image(
        bitmap = page.asImageBitmap(),
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        colorFilter = colorFilter
    )
}
