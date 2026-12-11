package com.comicanything.reader.ui.reader

import android.app.Activity
import android.app.Application
import android.content.pm.ActivityInfo
import androidx.compose.runtime.MutableState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.swipe
import org.junit.Assert.assertEquals
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalOverscrollConfiguration
import androidx.compose.runtime.CompositionLocalProvider
import com.comicanything.reader.data.model.ReadingMode
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import android.graphics.Bitmap
import android.view.View
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.test.platform.app.InstrumentationRegistry
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.ui.createMainThreadComposeRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The things that make the reader comfortable to sit with. */
class ReaderComfortTest {

    @get:Rule
    val composeTestRule = createMainThreadComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun writeComic(file: File, pages: Int) {
        val page = ByteArrayOutputStream().also {
            Bitmap.createBitmap(400, 900, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        ZipOutputStream(file.outputStream()).use { zip ->
            for (i in 1..pages) {
                zip.putNextEntry(ZipEntry("page$i.jpg"))
                zip.write(page)
                zip.closeEntry()
            }
        }
    }

    /** Opens the first of [volumes] comics that sit together in one folder. */
    private fun openComic(pages: Int = 1, volumes: Int = 1): Pair<ReaderViewModel, ComicItem> {
        val folder = File(context.cacheDir, "comfort-${System.nanoTime()}").apply { mkdirs() }
        val files = (1..volumes).map { File(folder, "Vol $it.cbz").also { file -> writeComic(file, pages) } }
        val viewModel = ReaderViewModel(application = context.applicationContext as Application)
        val comic = ComicItem(
            id = "comfort-${System.nanoTime()}",
            title = "Vol 1.cbz",
            pathOrUrl = files.first().absolutePath,
            source = ComicSource.LOCAL,
            format = ComicFormat.CBZ
        )
        composeTestRule.runOnUiThread { viewModel.openComic(comic) }
        composeTestRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.currentPageBitmap != null }
        return viewModel to comic
    }

    // Without the stretch at the ends of a list: on the emulator, swiping past the end leaves it
    // redrawing for good, and the test never sees the screen go idle.
    @OptIn(ExperimentalFoundationApi::class)
    private fun showReader(viewModel: ReaderViewModel) {
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            CompositionLocalProvider(LocalOverscrollConfiguration provides null) {
                ReaderScreen(state.activeComic!!, viewModel, onBack = {})
            }
        }
        composeTestRule.waitForIdle()
    }

    /**
     * Moves the test's own clock on, which sleeping does not do. WebtoonReader spends its first
     * 600ms holding the list on the resume page, and a tap on a list that is still gliding only
     * stops it.
     */
    private fun letTheWebtoonSettle() {
        composeTestRule.mainClock.advanceTimeBy(1_000)
        composeTestRule.waitForIdle()
    }

    @Test
    fun theRotationLockHoldsOnlyWhileReading() {
        val (viewModel, comic) = openComic()
        val readerOpen = mutableStateOf(true)
        lateinit var activity: Activity
        composeTestRule.setContent {
            activity = LocalView.current.context as Activity
            if (readerOpen.value) ReaderScreen(comic, viewModel, onBack = {})
        }
        composeTestRule.waitForIdle()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)

        // Toggling also saves the choice to the real settings, so put it back at the end.
        composeTestRule.runOnUiThread { viewModel.toggleRotationLock() }
        try {
            composeTestRule.mainClock.advanceTimeByFrame()
            composeTestRule.waitForIdle()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_LOCKED, activity.requestedOrientation)

            composeTestRule.runOnUiThread { readerOpen.value = false }
            composeTestRule.waitForIdle()
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, activity.requestedOrientation)
        } finally {
            composeTestRule.runOnUiThread { viewModel.toggleRotationLock() }
        }
    }

    @Test
    fun theScreenStaysAwakeOnlyWhileReading() {
        val (viewModel, comic) = openComic()
        val readerOpen = mutableStateOf(true)
        lateinit var view: View
        composeTestRule.setContent {
            view = LocalView.current
            if (readerOpen.value) ReaderScreen(comic, viewModel, onBack = {})
        }
        composeTestRule.waitForIdle()
        assertTrue(view.keepScreenOn)

        composeTestRule.runOnUiThread { readerOpen.value = false }
        composeTestRule.waitForIdle()

        assertFalse(view.keepScreenOn)
    }

    @Test
    fun theEndOfAWebtoonLeadsToTheNextVolume() {
        val (viewModel, _) = openComic(pages = 2, volumes = 2)
        composeTestRule.runOnUiThread {
            viewModel.setReadingMode(ReadingMode.WEBTOON)
            viewModel.toggleControls() // the bottom bar would cover the end of the page
        }
        showReader(viewModel)
        composeTestRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.nextComic != null }
        letTheWebtoonSettle()

        repeat(6) {
            composeTestRule.onRoot().performTouchInput { swipeUp() }
            composeTestRule.waitForIdle()
        }
        letTheWebtoonSettle()
        composeTestRule.onNodeWithText("Next: Vol 2.cbz").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            viewModel.uiState.value.activeComic?.title == "Vol 2.cbz"
        }
    }

    @Test
    fun aVolumeKeyScrollsAWebtoon() {
        val (viewModel, _) = openComic(pages = 3)
        composeTestRule.runOnUiThread { viewModel.setReadingMode(ReadingMode.WEBTOON) }
        showReader(viewModel)
        letTheWebtoonSettle()
        fun firstPageTop() = composeTestRule.onNodeWithContentDescription("Page 1").fetchSemanticsNode().positionInRoot.y
        val before = firstPageTop()

        composeTestRule.runOnUiThread { viewModel.onVolumeKey(forward = true, isNewPress = true) }

        composeTestRule.waitUntil(timeoutMillis = 5_000) { firstPageTop() < before - 300f }
    }

    /** Shows the reader and hands back a way to read the brightness it asks the window for. */
    private fun showReaderWithBrightness(viewModel: ReaderViewModel, readerOpen: MutableState<Boolean>): () -> Float {
        lateinit var view: View
        composeTestRule.setContent {
            view = LocalView.current
            val state by viewModel.uiState.collectAsState()
            if (readerOpen.value) ReaderScreen(state.activeComic!!, viewModel, onBack = {})
        }
        composeTestRule.waitForIdle()
        return { (view.context as Activity).window.attributes.screenBrightness }
    }

    @Test
    fun swipingTheLeftEdgeChangesBrightnessUntilTheReaderCloses() {
        val (viewModel, _) = openComic()
        composeTestRule.runOnUiThread { viewModel.setBrightness(0.5f) }
        val readerOpen = mutableStateOf(true)
        val windowBrightness = showReaderWithBrightness(viewModel, readerOpen)

        composeTestRule.onRoot().performTouchInput {
            swipe(start = Offset(20f, height * 0.7f), end = Offset(20f, height * 0.4f), durationMillis = 300)
        }
        composeTestRule.waitForIdle()
        val brighter = windowBrightness()
        assertTrue("swiping up should brighten, got $brighter", brighter > 0.6f)

        composeTestRule.onRoot().performTouchInput {
            swipe(start = Offset(20f, height * 0.4f), end = Offset(20f, height * 0.7f), durationMillis = 300)
        }
        composeTestRule.waitForIdle()
        assertTrue("swiping down should dim", windowBrightness() < brighter - 0.2f)

        composeTestRule.runOnUiThread { readerOpen.value = false }
        composeTestRule.waitForIdle()
        assertEquals(-1f, windowBrightness(), 0f)
    }

    @Test
    fun swipingTheMiddleLeavesBrightnessAlone() {
        val (viewModel, _) = openComic()
        val windowBrightness = showReaderWithBrightness(viewModel, mutableStateOf(true))

        composeTestRule.onRoot().performTouchInput {
            swipe(start = Offset(width * 0.5f, height * 0.7f), end = Offset(width * 0.5f, height * 0.4f), durationMillis = 300)
        }
        composeTestRule.waitForIdle()

        assertEquals(-1f, windowBrightness(), 0f)
    }

    @Test
    fun aTapOnTheLeftEdgeStillTurnsBackAPage() {
        val (viewModel, _) = openComic(pages = 3)
        composeTestRule.runOnUiThread { viewModel.setPage(2) }
        showReaderWithBrightness(viewModel, mutableStateOf(true))

        composeTestRule.onRoot().performTouchInput { click(Offset(20f, height * 0.5f)) }
        composeTestRule.waitForIdle()

        assertEquals(1, viewModel.uiState.value.currentPage)
    }
}
