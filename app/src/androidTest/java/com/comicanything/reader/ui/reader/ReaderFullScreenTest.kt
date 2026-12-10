package com.comicanything.reader.ui.reader

import android.app.Application
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.model.ReadingMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The reader hides the status and navigation bars together with its own controls. */
class ReaderFullScreenTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun buildZip(suffix: String, entries: Map<String, String>): File {
        val file = File.createTempFile("fullscreen-${System.nanoTime()}", suffix, context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun open(file: File, format: ComicFormat): Pair<ReaderViewModel, ComicItem> {
        val viewModel = ReaderViewModel(application = context.applicationContext as Application)
        val comic = ComicItem(
            id = "full-screen-${System.nanoTime()}",
            title = "Full Screen Test",
            pathOrUrl = file.absolutePath,
            source = ComicSource.LOCAL,
            format = format
        )
        composeTestRule.runOnUiThread { viewModel.openComic(comic) }
        return viewModel to comic
    }

    private fun openCbz() = open(buildZip(".cbz", mapOf("page1.jpg" to "x", "page2.jpg" to "y")), ComicFormat.CBZ)

    /** A CBZ whose one page really decodes, tall and narrow like a comic page. */
    private fun openImageCbz(): Pair<ReaderViewModel, ComicItem> {
        val page = ByteArrayOutputStream().also {
            Bitmap.createBitmap(80, 140, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }.toByteArray()
        val file = File.createTempFile("fullscreen-${System.nanoTime()}", ".cbz", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("page1.jpg"))
            zip.write(page)
            zip.closeEntry()
        }
        val opened = open(file, ComicFormat.CBZ)
        composeTestRule.waitUntil(timeoutMillis = 5_000) { opened.first.uiState.value.currentPageBitmap != null }
        return opened
    }

    private fun openEpub() = open(
        buildZip(
            ".epub",
            mapOf(
                "META-INF/container.xml" to """<?xml version="1.0"?>
                    <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                    <rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                    </container>""".trimIndent(),
                "content.opf" to """<?xml version="1.0"?>
                    <package xmlns="http://www.idpf.org/2007/opf" version="2.0">
                    <manifest><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/></manifest>
                    <spine><itemref idref="c1"/></spine>
                    </package>""".trimIndent(),
                "c1.xhtml" to """<html xmlns="http://www.w3.org/1999/xhtml"><body><p>Chapter one</p></body></html>"""
            )
        ),
        ComicFormat.EPUB
    )

    private fun isVisible(type: Int): Boolean = composeTestRule.runOnUiThread {
        ViewCompat.getRootWindowInsets(composeTestRule.activity.window.decorView)!!.isVisible(type)
    }

    private fun waitForSystemBars(visible: Boolean) {
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            isVisible(WindowInsetsCompat.Type.statusBars()) == visible &&
                isVisible(WindowInsetsCompat.Type.navigationBars()) == visible
        }
    }

    private fun toggleControls(viewModel: ReaderViewModel) {
        composeTestRule.runOnUiThread { viewModel.toggleControls() }
    }

    @Test
    fun hidingControlsHidesSystemBarsAndShowingThemBringsTheBarsBack() {
        val (viewModel, comic) = openCbz()
        composeTestRule.setContent { ReaderScreen(comic, viewModel, onBack = {}) }
        waitForSystemBars(visible = true)

        toggleControls(viewModel)
        waitForSystemBars(visible = false)

        toggleControls(viewModel)
        waitForSystemBars(visible = true)
    }

    @Test
    fun leavingTheReaderRestoresSystemBars() {
        val (viewModel, comic) = openCbz()
        val readerOpen = mutableStateOf(true)
        composeTestRule.setContent {
            if (readerOpen.value) ReaderScreen(comic, viewModel, onBack = {})
        }
        toggleControls(viewModel)
        waitForSystemBars(visible = false)

        composeTestRule.runOnUiThread { readerOpen.value = false }
        waitForSystemBars(visible = true)
    }

    @Test
    fun thePageUsesTheWholeScreen() {
        val (viewModel, comic) = openImageCbz()
        composeTestRule.runOnUiThread { viewModel.setReadingMode(ReadingMode.LTR) }
        composeTestRule.setContent { ReaderScreen(comic, viewModel, onBack = {}) }
        toggleControls(viewModel)
        waitForSystemBars(visible = false)
        composeTestRule.waitForIdle()

        val screen = composeTestRule.onRoot().fetchSemanticsNode().size
        val page = composeTestRule.onNodeWithContentDescription("${comic.title}, page 1").fetchSemanticsNode().size
        assertEquals(screen, page)
    }

    @Test
    fun aDualSpreadSitsInTheMiddleOfTheScreen() {
        val (viewModel, comic) = openImageCbz()
        composeTestRule.runOnUiThread { viewModel.setReadingMode(ReadingMode.DUAL_SPREAD) }
        composeTestRule.setContent { ReaderScreen(comic, viewModel, onBack = {}) }
        toggleControls(viewModel)
        waitForSystemBars(visible = false)
        composeTestRule.waitUntil(timeoutMillis = 5_000) {
            composeTestRule.onAllNodesWithContentDescription("Page 1").fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.waitForIdle()

        val screen = composeTestRule.onRoot().fetchSemanticsNode().boundsInRoot
        val page = composeTestRule.onNodeWithContentDescription("Page 1").fetchSemanticsNode().boundsInRoot
        assertEquals(screen.center.y, page.center.y, 2f)
    }

    @Test
    fun tappingAnEpubPageEntersFullScreen() {
        val (viewModel, _) = openEpub()
        composeTestRule.waitUntil(timeoutMillis = 10_000) { viewModel.uiState.value.epubBook != null }
        composeTestRule.setContent {
            val state by viewModel.uiState.collectAsState()
            EpubReaderScreen(state.activeComic!!, viewModel, onBack = {})
        }
        composeTestRule.waitForIdle()

        composeTestRule.onRoot().performTouchInput { click(center) }

        composeTestRule.waitUntil(timeoutMillis = 5_000) { !viewModel.uiState.value.isControlsVisible }
        waitForSystemBars(visible = false)
    }
}
