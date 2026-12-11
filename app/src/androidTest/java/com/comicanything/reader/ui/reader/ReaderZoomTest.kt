package com.comicanything.reader.ui.reader

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.test.platform.app.InstrumentationRegistry
import com.comicanything.reader.ui.createMainThreadComposeRule
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.model.ReadingMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Zooming in each paged-image reading mode: two fingers, or a double tap. */
class ReaderZoomTest {

    @get:Rule
    val composeTestRule = createMainThreadComposeRule()

    private val pageDescription = "Page 1"

    private fun openComic(mode: ReadingMode): ReaderViewModel {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val page = ByteArrayOutputStream().also {
            Bitmap.createBitmap(400, 900, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        val file = File.createTempFile("zoom-${System.nanoTime()}", ".cbz", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            for (i in 1..4) {
                zip.putNextEntry(ZipEntry("page$i.jpg"))
                zip.write(page)
                zip.closeEntry()
            }
        }
        val viewModel = ReaderViewModel(application = context.applicationContext as Application)
        val comic = ComicItem(
            id = "zoom-${System.nanoTime()}",
            title = "Zoom Test",
            pathOrUrl = file.absolutePath,
            source = ComicSource.LOCAL,
            format = ComicFormat.CBZ
        )
        composeTestRule.runOnUiThread {
            viewModel.openComic(comic)
            viewModel.setReadingMode(mode)
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.uiState.value.totalPages == 4 && viewModel.uiState.value.currentPageBitmap != null
        }
        return viewModel
    }

    private fun waitForPage(description: String) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()
    }

    /** Where the page's top-left corner is drawn. Zooming in around the middle pushes it off-screen. */
    private fun pageCorner(description: String = pageDescription): Offset =
        composeTestRule.onNodeWithContentDescription(description).fetchSemanticsNode().positionInRoot

    private fun spreadFingers() {
        composeTestRule.onRoot().performTouchInput {
            pinch(
                start0 = center - Offset(80f, 0f), end0 = center - Offset(320f, 0f),
                start1 = center + Offset(80f, 0f), end1 = center + Offset(320f, 0f)
            )
        }
        composeTestRule.waitForIdle()
    }

    private fun closeFingers() {
        composeTestRule.onRoot().performTouchInput {
            pinch(
                start0 = center - Offset(450f, 0f), end0 = center - Offset(30f, 0f),
                start1 = center + Offset(450f, 0f), end1 = center + Offset(30f, 0f)
            )
        }
        composeTestRule.waitForIdle()
    }

    private fun showWebtoon(): ReaderViewModel {
        val viewModel = openComic(ReadingMode.WEBTOON)
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            WebtoonReader(state, viewModel)
        }
        waitForPage(pageDescription)
        // WebtoonReader spends ~600ms settling on the resume page before it is ready.
        passTime()
        return viewModel
    }

    /** Moves the test's own clock on, past the reader's delays and the double-tap window. */
    private fun passTime() {
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.waitForIdle()
    }

    private fun doubleTapMiddle() {
        composeTestRule.onRoot().performTouchInput { doubleClick(center) }
        passTime()
    }

    @Test
    fun singlePageZoomsWithADoubleTapAndBackWithAnother() {
        val viewModel = openComic(ReadingMode.LTR)
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            SinglePageReader(state.activeComic!!, state, viewModel)
        }
        waitForPage("Zoom Test, page 1")

        doubleTapMiddle()
        assertTrue(pageCorner("Zoom Test, page 1").x < -50f)
        assertTrue(viewModel.uiState.value.isControlsVisible)

        doubleTapMiddle()
        assertEquals(0f, pageCorner("Zoom Test, page 1").x, 1f)
    }

    @Test
    fun aSingleTapInTheMiddleStillShowsAndHidesTheControls() {
        val viewModel = openComic(ReadingMode.LTR)
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            SinglePageReader(state.activeComic!!, state, viewModel)
        }
        waitForPage("Zoom Test, page 1")

        composeTestRule.onRoot().performTouchInput { click(center) }
        passTime()

        assertFalse(viewModel.uiState.value.isControlsVisible)
    }

    @Test
    fun quickTapsAtTheSideTurnPagesInsteadOfZooming() {
        val viewModel = openComic(ReadingMode.LTR)
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            SinglePageReader(state.activeComic!!, state, viewModel)
        }
        waitForPage("Zoom Test, page 1")

        composeTestRule.onRoot().performTouchInput {
            click(Offset(width * 0.9f, center.y))
            advanceEventTime(80)
            click(Offset(width * 0.9f, center.y))
        }
        passTime()

        assertEquals(3, viewModel.uiState.value.currentPage)
    }

    @Test
    fun dualSpreadZoomsWithADoubleTap() {
        val viewModel = openComic(ReadingMode.DUAL_SPREAD)
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            DualPageSpreadReader(state, viewModel)
        }
        waitForPage(pageDescription)

        doubleTapMiddle()

        assertTrue(pageCorner().x < -50f)
    }

    @Test
    fun webtoonZoomsWithADoubleTapAndBackWithAnother() {
        val viewModel = showWebtoon()

        doubleTapMiddle()
        assertTrue(pageCorner().x < -50f)
        assertTrue(viewModel.uiState.value.isControlsVisible)

        doubleTapMiddle()
        assertEquals(0f, pageCorner().x, 1f)
    }

    @Test
    fun singlePageZoomsWithTwoFingers() {
        val viewModel = openComic(ReadingMode.LTR)
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            SinglePageReader(state.activeComic!!, state, viewModel)
        }
        waitForPage("Zoom Test, page 1")

        spreadFingers()

        assertTrue(pageCorner("Zoom Test, page 1").x < -50f)
    }

    @Test
    fun dualSpreadZoomsWithTwoFingers() {
        val viewModel = openComic(ReadingMode.DUAL_SPREAD)
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            DualPageSpreadReader(state, viewModel)
        }
        waitForPage(pageDescription)

        spreadFingers()

        assertTrue(pageCorner().x < -50f)
    }

    @Test
    fun webtoonZoomsWithTwoFingersAndZoomsBackOut() {
        showWebtoon()
        assertEquals(0f, pageCorner().x, 1f)

        spreadFingers()
        assertTrue(pageCorner().x < -50f)

        closeFingers()
        assertEquals(0f, pageCorner().x, 1f)
    }

    @Test
    fun zoomedWebtoonStillScrollsDownWithOneFinger() {
        showWebtoon()
        spreadFingers()
        val before = pageCorner().y

        composeTestRule.onRoot().performTouchInput {
            swipe(start = center + Offset(0f, 200f), end = center - Offset(0f, 200f), durationMillis = 600)
        }
        composeTestRule.waitForIdle()

        assertTrue(pageCorner().y < before - 100f)
    }

    @Test
    fun zoomedWebtoonPansSidewaysWithoutTogglingControls() {
        val viewModel = showWebtoon()
        spreadFingers()
        val before = pageCorner().x

        composeTestRule.onRoot().performTouchInput {
            swipe(start = center - Offset(150f, 0f), end = center + Offset(150f, 0f), durationMillis = 600)
        }
        composeTestRule.waitForIdle()

        assertTrue(pageCorner().x > before + 100f)
        assertTrue(viewModel.uiState.value.isControlsVisible)
    }
}
