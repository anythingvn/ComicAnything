package com.comicanything.reader.data.pagesource

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif")
private const val TARGET_WIDTH_PX = 1080

/** Whether a file inside a comic archive is one of its pages. */
internal fun isImagePage(name: String): Boolean =
    !name.endsWith("/") &&
        !name.startsWith("__MACOSX/") &&
        !name.substringAfterLast('/').startsWith(".") &&
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

/** Decodes a page image no bigger than it needs to be. [open] is called twice. */
internal fun decodePageImage(open: () -> InputStream): Bitmap {
    val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().use { BitmapFactory.decodeStream(it, null, boundsOptions) }
    val decodeOptions = BitmapFactory.Options().apply {
        inSampleSize = calculateThumbnailSampleSize(boundsOptions.outWidth, TARGET_WIDTH_PX)
    }
    return open().use {
        BitmapFactory.decodeStream(it, null, decodeOptions)
            ?: throw IllegalStateException("decodeStream returned null")
    }
}

fun listImagePagesSorted(zipFile: ZipFile): List<ZipEntry> {
    return zipFile.entries().asSequence()
        .filter { entry -> !entry.isDirectory && isImagePage(entry.name) }
        .sortedWith(compareBy(naturalOrderComparator()) { it.name })
        .toList()
}

fun naturalOrderComparator(): Comparator<String> = Comparator { a, b ->
    val ax = Regex("\\d+|\\D+").findAll(a).map { it.value }.toList()
    val bx = Regex("\\d+|\\D+").findAll(b).map { it.value }.toList()
    for (i in 0 until minOf(ax.size, bx.size)) {
        val x = ax[i]
        val y = bx[i]
        val cmp = if (x.first().isDigit() && y.first().isDigit()) {
            x.toBigInteger().compareTo(y.toBigInteger())
        } else {
            x.compareTo(y)
        }
        if (cmp != 0) return@Comparator cmp
    }
    ax.size.compareTo(bx.size)
}

/** The order for names people see: "Vol 2" before "Vol 10", whatever their capitals. */
fun <T> byName(name: (T) -> String): Comparator<T> =
    compareBy(naturalOrderComparator()) { name(it).lowercase() }

class CbzPageSource(file: File) : ComicPageSource {
    private val zipFile = ZipFile(file)
    private val pageEntries: List<ZipEntry> = listImagePagesSorted(zipFile)

    override val pageCount: Int get() = pageEntries.size

    override suspend fun getPage(page: Int): Bitmap = withContext(Dispatchers.IO) {
        try {
            val entry = pageEntries[page - 1]
            decodePageImage { zipFile.getInputStream(entry) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw PageDecodeException(page, e)
        } catch (e: Exception) {
            throw PageDecodeException(page, e)
        }
    }

    override fun close() {
        zipFile.close()
    }
}
