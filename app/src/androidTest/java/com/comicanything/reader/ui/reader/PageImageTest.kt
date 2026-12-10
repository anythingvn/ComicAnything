package com.comicanything.reader.ui.reader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.platform.app.InstrumentationRegistry
import com.comicanything.reader.data.model.ColorFilterMode
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.model.ReadingMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

/** Reader settings must change what is actually drawn, in every paged-image mode. */
class PageImageTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    /** A white page with a black block, leaving a 15% white margin on each side. */
    private fun openPageWithMargins(mode: ReadingMode, filter: ColorFilterMode, autoCrop: Boolean): ReaderViewModel {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val bitmap = Bitmap.createBitmap(400, 900, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.WHITE)
        Canvas(bitmap).drawRect(60f, 135f, 340f, 765f, Paint().apply { color = android.graphics.Color.BLACK })
        val page = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val file = File.createTempFile("page-${System.nanoTime()}", ".cbz", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("page1.png"))
            zip.write(page)
            zip.closeEntry()
        }
        val viewModel = ReaderViewModel(application = context.applicationContext as Application)
        val comic = ComicItem(
            id = "page-image-${System.nanoTime()}",
            title = "Page Image Test",
            pathOrUrl = file.absolutePath,
            source = ComicSource.LOCAL,
            format = ComicFormat.CBZ
        )
        composeTestRule.runOnUiThread {
            viewModel.openComic(comic)
            viewModel.setReadingMode(mode)
            viewModel.setFilterMode(filter)
            if (viewModel.uiState.value.autoCropMargins != autoCrop) viewModel.toggleAutoCrop()
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.currentPageBitmap != null }
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            Box(Modifier.fillMaxSize().background(Color.Blue)) {
                when (mode) {
                    ReadingMode.WEBTOON -> WebtoonReader(state, viewModel)
                    ReadingMode.DUAL_SPREAD -> DualPageSpreadReader(state, viewModel)
                    else -> SinglePageReader(state.activeComic!!, state, viewModel)
                }
            }
        }
        return viewModel
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out" }
            Thread.sleep(20)
        }
    }

    @Test
    fun aSlowCropDoesNotReplaceThePageTurnedToAfterIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val file = File.createTempFile("turns-${System.nanoTime()}", ".cbz", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            // The two pages differ in width so they can be told apart.
            listOf(400, 300).forEachIndexed { index, width ->
                zip.putNextEntry(ZipEntry("page${index + 1}.png"))
                Bitmap.createBitmap(width, 900, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
        val slowCropStarted = CountDownLatch(1)
        val releaseSlowCrop = CountDownLatch(1)
        val slowCropDone = CountDownLatch(1)
        val viewModel = ReaderViewModel(
            application = context.applicationContext as Application,
            cropPage = { page ->
                if (page.width == 300 && slowCropStarted.count > 0) {
                    slowCropStarted.countDown()
                    releaseSlowCrop.await(5, TimeUnit.SECONDS)
                    slowCropDone.countDown()
                }
                page
            }
        )
        val comic = ComicItem(
            id = "turns-${System.nanoTime()}",
            title = "Turns",
            pathOrUrl = file.absolutePath,
            source = ComicSource.LOCAL,
            format = ComicFormat.CBZ
        )
        instrumentation.runOnMainSync {
            if (!viewModel.uiState.value.autoCropMargins) viewModel.toggleAutoCrop()
            viewModel.openComic(comic)
        }
        waitFor { viewModel.uiState.value.currentPageBitmap?.width == 400 }

        instrumentation.runOnMainSync { viewModel.setPage(2) }
        check(slowCropStarted.await(5, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { viewModel.setPage(1) }
        Thread.sleep(300)
        releaseSlowCrop.countDown()
        check(slowCropDone.await(5, TimeUnit.SECONDS))
        Thread.sleep(300)

        assertEquals(400, viewModel.uiState.value.currentPageBitmap?.width)
    }

    /** Waits until the pixel at the given fraction of the screen is roughly [expected]. */
    private fun waitForColor(xFraction: Float, yFraction: Float, expected: Int) {
        composeTestRule.waitUntil(timeoutMillis = 8_000) {
            val pixels = composeTestRule.onRoot().captureToImage().toPixelMap()
            val actual = pixels[(pixels.width * xFraction).toInt(), (pixels.height * yFraction).toInt()].toArgb()
            listOf(16, 8, 0).all { abs(((actual shr it) and 0xFF) - ((expected shr it) and 0xFF)) <= 8 }
        }
    }

    private val sepiaPaper = 0xFFFBF0D9.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    // Near the left edge is the page's margin (a fitted page doesn't quite reach the screen edge,
    // hence 10% there against 5% for the full-width webtoon); y = 40% is level with the block.

    @Test
    fun sepiaTintsTheSinglePage() {
        openPageWithMargins(ReadingMode.LTR, ColorFilterMode.SEPIA, autoCrop = false)
        waitForColor(0.1f, 0.4f, sepiaPaper)
    }

    @Test
    fun sepiaTintsWebtoonPages() {
        openPageWithMargins(ReadingMode.WEBTOON, ColorFilterMode.SEPIA, autoCrop = false)
        waitForColor(0.05f, 0.4f, sepiaPaper)
    }

    @Test
    fun sepiaTintsTheDualSpread() {
        openPageWithMargins(ReadingMode.DUAL_SPREAD, ColorFilterMode.SEPIA, autoCrop = false)
        waitForColor(0.1f, 0.4f, sepiaPaper)
    }

    @Test
    fun withAutoCropOffTheMarginIsShown() {
        openPageWithMargins(ReadingMode.WEBTOON, ColorFilterMode.ORIGINAL, autoCrop = false)
        waitForColor(0.05f, 0.4f, white)
    }

    @Test
    fun autoCropRemovesTheMargin() {
        openPageWithMargins(ReadingMode.WEBTOON, ColorFilterMode.ORIGINAL, autoCrop = true)
        waitForColor(0.05f, 0.4f, black)
    }

    @Test
    fun turningAutoCropOffBringsTheMarginBack() {
        val viewModel = openPageWithMargins(ReadingMode.WEBTOON, ColorFilterMode.ORIGINAL, autoCrop = true)
        waitForColor(0.05f, 0.4f, black)

        composeTestRule.runOnUiThread { viewModel.toggleAutoCrop() }

        waitForColor(0.05f, 0.4f, white)
    }
}
