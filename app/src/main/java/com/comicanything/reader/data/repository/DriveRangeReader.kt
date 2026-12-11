package com.comicanything.reader.data.repository

import com.comicanything.reader.data.pagesource.RangeReader
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

// Shared so that every comic reuses the same connections.
private val sharedClient by lazy { OkHttpClient() }

/** Reads parts of a Drive file with HTTP range requests, without downloading the rest. */
class DriveRangeReader(
    private val fileId: String,
    private val accessToken: () -> String?,
    private val client: OkHttpClient = sharedClient
) : RangeReader {

    override val length: Long by lazy {
        request(first = 0, last = 0) { response ->
            response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                ?: throw DriveApiException("Couldn't read this file from Google Drive (unknown size)")
        }
    }

    override fun read(offset: Long, size: Int): ByteArray {
        if (size <= 0) return ByteArray(0)
        return request(first = offset, last = offset + size - 1) { it.body!!.bytes() }
    }

    private fun <T> request(first: Long, last: Long, use: (Response) -> T): T {
        val token = accessToken() ?: throw DriveApiException("Not connected to Google Drive")
        val request = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            .header("Authorization", "Bearer $token")
            .header("Range", "bytes=$first-$last")
            .build()
        try {
            client.newCall(request).execute().use { response ->
                // Anything but "partial content" is an error, or the whole file on its way.
                if (response.code != 206) {
                    throw DriveApiException("Couldn't read this file from Google Drive (HTTP ${response.code})")
                }
                return use(response)
            }
        } catch (e: IOException) {
            throw DriveApiException("Couldn't reach Google Drive -- check your connection", e)
        }
    }
}
