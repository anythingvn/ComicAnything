package com.comicanything.reader.data.pagesource

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

class PdfPageSource(
    private val fileDescriptor: ParcelFileDescriptor,
    // Set when the file is fetched as it's read: why the latest read failed, if one did.
    private val takeReadFailure: () -> Exception? = { null }
) : ComicPageSource {
    constructor(file: File) : this(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY))

    private val renderer = try {
        PdfRenderer(fileDescriptor)
    } catch (e: Exception) {
        fileDescriptor.close()
        throw takeReadFailure() ?: e
    }
    private val mutex = Mutex()

    override val pageCount: Int get() = renderer.pageCount

    override suspend fun getPage(page: Int): Bitmap = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                takeReadFailure()
                val rendered = renderer.openPage(page - 1).use { pdfPage ->
                    val scale = TARGET_WIDTH_PX.toFloat() / pdfPage.width
                    val bitmap = Bitmap.createBitmap(
                        TARGET_WIDTH_PX,
                        (pdfPage.height * scale).toInt(),
                        Bitmap.Config.ARGB_8888
                    )
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
                // The renderer draws what it can and says nothing about the rest.
                takeReadFailure()?.let { throw it }
                rendered
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw PageDecodeException(page, takeReadFailure() ?: e)
            }
        }
    }

    override fun close() {
        renderer.close()
        fileDescriptor.close()
    }

    companion object {
        private const val TARGET_WIDTH_PX = 1080
    }
}
