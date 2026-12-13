package com.comicanything.reader.data.pagesource

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import androidx.test.platform.app.InstrumentationRegistry
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.repository.DriveApiException
import com.comicanything.reader.ui.reader.ReaderViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** Comics read piece by piece, the way they come from Drive. */
class DriveStreamingTest {

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private class MemoryReader(private val bytes: ByteArray) : RangeReader {
        private val read = java.util.concurrent.atomic.AtomicLong()
        val bytesRead get() = read.get()
        @Volatile var offline = false
        val size get() = bytes.size

        override val length: Long get() = bytes.size.toLong()

        override fun read(offset: Long, size: Int): ByteArray {
            if (offline) throw DriveApiException(OFFLINE)
            val end = minOf(offset + size, length).toInt()
            read.addAndGet(end - offset)
            return bytes.copyOfRange(offset.toInt(), end)
        }
    }

    /** Noise doesn't compress, so every page takes real space in the file. */
    private fun noise(width: Int, height: Int, seed: Int): Bitmap {
        val random = Random(seed)
        val pixels = IntArray(width * height) { random.nextInt() or 0xFF000000.toInt() }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /** Ten pages; page 7 is wider than the rest. */
    private fun cbz(): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for (page in 1..10) {
                zip.putNextEntry(ZipEntry("page$page.png"))
                noise(if (page == 7) 500 else 400, 600, page).compress(Bitmap.CompressFormat.PNG, 100, zip)
                zip.closeEntry()
            }
        }
    }.toByteArray()

    /** Ten pages; page 7 is twice as tall as the rest. */
    private fun pdf(): ByteArray {
        val document = PdfDocument()
        for (number in 1..10) {
            val height = if (number == 7) 600 else 300
            val page = document.startPage(PdfDocument.PageInfo.Builder(300, height, number).create())
            val canvas: Canvas = page.canvas
            canvas.drawBitmap(noise(300, 300, number), null, Rect(0, 0, 300, 300), null)
            document.finishPage(page)
        }
        return ByteArrayOutputStream().also { document.writeTo(it); document.close() }.toByteArray()
    }

    @Test
    fun cbzPageIsReadWithoutFetchingTheWholeFile() = runBlocking {
        val reader = MemoryReader(cbz())
        val source = openStreamingPageSource(context, ComicFormat.CBZ, reader)

        assertEquals(10, source.pageCount)
        assertEquals(500, source.getPage(7).width)
        assertTrue("fetched ${reader.bytesRead} of ${reader.size}", reader.bytesRead < reader.size / 4)
        source.close()
    }

    @Test
    fun pdfPageIsRenderedWithoutFetchingTheWholeFile() = runBlocking {
        val reader = MemoryReader(pdf())
        val source = openStreamingPageSource(context, ComicFormat.PDF, reader)

        assertEquals(10, source.pageCount)
        val page = source.getPage(7)
        assertEquals(page.width * 2, page.height)
        assertTrue("fetched ${reader.bytesRead} of ${reader.size}", reader.bytesRead < reader.size / 2)
        source.close()
    }

    /**
     * Laid out as scanners and most converters do it: each page's dictionary next to its own
     * picture, so the dictionaries are spread from one end of the file to the other.
     */
    private fun scannedPdf(pages: Int): ByteArray {
        val jpeg = ByteArrayOutputStream().also { noise(400, 600, 1).compress(Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray()
        val out = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()
        fun write(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
        fun obj(body: () -> Unit) {
            offsets.add(out.size())
            write("${offsets.size} 0 obj\n")
            body()
            write("\nendobj\n")
        }
        write("%PDF-1.4\n")
        obj { write("<</Type/Catalog/Pages 2 0 R>>") }
        obj { write("<</Type/Pages/Count $pages/Kids[${(0 until pages).joinToString(" ") { "${3 + 3 * it} 0 R" }}]>>") }
        repeat(pages) { index ->
            val page = 3 + 3 * index
            obj { write("<</Type/Page/Parent 2 0 R/MediaBox[0 0 400 600]/Contents ${page + 1} 0 R/Resources<</XObject<</I ${page + 2} 0 R>>>>>>") }
            val draw = "q 400 0 0 600 0 0 cm /I Do Q"
            obj { write("<</Length ${draw.length}>>\nstream\n$draw\nendstream") }
            obj {
                write("<</Type/XObject/Subtype/Image/Width 400/Height 600/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode/Length ${jpeg.size}>>\nstream\n")
                out.write(jpeg)
                write("\nendstream")
            }
        }
        val table = out.size()
        write("xref\n0 ${offsets.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { write("%010d 00000 n \n".format(it)) }
        write("trailer\n<</Size ${offsets.size + 1}/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        return out.toByteArray()
    }

    @Test
    fun jumpingDeepIntoAPdfDoesNotFetchWhatLiesBetween() = runBlocking {
        val reader = MemoryReader(scannedPdf(pages = 60))
        val source = openStreamingPageSource(context, ComicFormat.PDF, reader)

        val page = source.getPage(60)

        assertEquals(page.width * 3 / 2, page.height)
        assertTrue("fetched ${reader.bytesRead} of ${reader.size}", reader.bytesRead < reader.size / 4)
        source.close()
    }

    @Test
    fun losingTheConnectionOnACbzPageSaysSo() {
        val reader = MemoryReader(cbz())
        val source = openStreamingPageSource(context, ComicFormat.CBZ, reader)
        reader.offline = true

        val error = assertThrows(PageDecodeException::class.java) { runBlocking { source.getPage(5) } }

        assertEquals(OFFLINE, error.message)
        source.close()
    }

    @Test
    fun losingTheConnectionOnAPdfPageIsAnErrorNotABlankPage() {
        val reader = MemoryReader(pdf())
        val source = openStreamingPageSource(context, ComicFormat.PDF, reader)
        reader.offline = true

        val error = assertThrows(PageDecodeException::class.java) { runBlocking { source.getPage(5) } }

        assertEquals(OFFLINE, error.message)
        source.close()
    }

    @Test
    fun theReaderOpensADriveComicWithoutDownloadingIt() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val reader = MemoryReader(cbz())
        var downloads = 0
        val viewModel = ReaderViewModel(
            application = context.applicationContext as Application,
            comicFileResolver = { _, _, _ -> downloads++; error("downloaded") },
            openDriveStream = { comic, _, _ -> openStreamingPageSource(context, comic.format, reader) }
        )
        val comic = ComicItem(
            id = "stream-${System.nanoTime()}",
            title = "Streamed.cbz",
            pathOrUrl = "https://example.invalid",
            source = ComicSource.GOOGLE_DRIVE,
            format = ComicFormat.CBZ
        )

        instrumentation.runOnMainSync { viewModel.openComic(comic) }

        val deadline = System.currentTimeMillis() + 5_000
        while (viewModel.uiState.value.currentPageBitmap == null && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        assertNull(viewModel.uiState.value.pageLoadError)
        assertEquals(10, viewModel.uiState.value.totalPages)
        assertTrue(viewModel.uiState.value.currentPageBitmap != null)
        assertEquals(0, downloads)
    }

    private companion object {
        const val OFFLINE = "Couldn't reach Google Drive -- check your connection"
    }
}
