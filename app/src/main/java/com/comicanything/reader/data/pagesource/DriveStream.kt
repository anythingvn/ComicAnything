package com.comicanything.reader.data.pagesource

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.repository.DriveDownloadStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.concurrent.thread

/**
 * Whether a comic can be read straight from Drive, a page at a time. Everything else is
 * downloaded first: CBR and EPUB need the whole file, and so does PDF before Android 8. A comic
 * that is already downloaded is read from the device.
 */
fun canStreamFromDrive(comic: ComicItem, store: () -> DriveDownloadStore, sdk: Int = Build.VERSION.SDK_INT): Boolean =
    comic.source == ComicSource.GOOGLE_DRIVE &&
        (comic.format == ComicFormat.CBZ || (comic.format == ComicFormat.PDF && sdk >= Build.VERSION_CODES.O)) &&
        store().cachedFile(comic.folderName, comic.title) == null

/** Opens a CBZ or PDF that is fetched as it's read. Blocks while reading the file's index. */
fun openStreamingPageSource(context: Context, format: ComicFormat, reader: RangeReader): ComicPageSource = when {
    format == ComicFormat.CBZ -> StreamingCbzPageSource(reader)
    format == ComicFormat.PDF && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
        val cached = BlockCachedRangeReader(reader)
        val file = RangeFile(context, cached)
        PdfPageSource(file.open(), file::takeFailure).also {
            thread(name = "pdf-prefetch", isDaemon = true) { prefetchPdfPages(cached) { file.isReleased } }
        }
    }
    else -> throw UnsupportedFormatException(format)
}

private class StreamingCbzPageSource(reader: RangeReader) : ComicPageSource {
    private val zip = RemoteZip(reader)
    private val pages = zip.entries
        .filter { isImagePage(it.name) }
        .sortedWith(compareBy(naturalOrderComparator()) { it.name })

    override val pageCount: Int get() = pages.size

    override suspend fun getPage(page: Int): Bitmap = withContext(Dispatchers.IO) {
        try {
            val bytes = zip.read(pages[page - 1])
            decodePageImage { bytes.inputStream() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw PageDecodeException(page, e)
        } catch (e: Exception) {
            throw PageDecodeException(page, e)
        }
    }

    override fun close() = Unit
}
