package com.comicanything.reader.data.pagesource

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.util.concurrent.atomic.AtomicReference

/** Presents a [RangeReader] as an ordinary seekable file, which is what PdfRenderer needs. */
@RequiresApi(Build.VERSION_CODES.O)
class RangeFile(private val context: Context, private val reader: RangeReader) : ProxyFileDescriptorCallback() {

    // Asked for up front, so a connection problem is reported as one rather than as a bad file.
    private val size = reader.length
    private val failure = AtomicReference<Exception?>(null)
    private val thread = HandlerThread("range-file").apply { start() }

    /** True once the descriptor has been closed and nothing will read this again. */
    @Volatile
    var isReleased = false
        private set

    /** Closing the returned descriptor releases everything. */
    fun open(): ParcelFileDescriptor = try {
        context.getSystemService(StorageManager::class.java)
            .openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, this, Handler(thread.looper))
    } catch (e: Exception) {
        thread.quitSafely()
        throw e
    }

    /** Why a read failed since this was last asked. Whoever reads the file only sees "I/O error". */
    fun takeFailure(): Exception? = failure.getAndSet(null)

    override fun onGetSize(): Long = size

    override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
        val bytes = reader.read(offset, size)
        bytes.copyInto(data)
        bytes.size
    } catch (e: Exception) {
        failure.set(e)
        throw ErrnoException("onRead", OsConstants.EIO)
    }

    override fun onRelease() {
        isReleased = true
        thread.quitSafely()
    }
}
