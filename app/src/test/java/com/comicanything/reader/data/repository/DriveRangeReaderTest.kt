package com.comicanything.reader.data.repository

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class DriveRangeReaderTest {

    private val file = ByteArray(1000) { (it % 251).toByte() }
    private val requests = mutableListOf<Request>()

    /** A client that answers like Drive does, without any network. */
    private fun client(respond: (Request) -> Pair<Int, ByteArray> = ::serveRange) = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val (code, body) = respond(request)
            val (start, end) = rangeOf(request)
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .header("Content-Range", "bytes $start-${minOf(end, file.size - 1)}/${file.size}")
                .body(body.toResponseBody())
                .build()
        }
        .build()

    private fun rangeOf(request: Request): Pair<Int, Int> {
        val (start, end) = request.header("Range")!!.removePrefix("bytes=").split("-").map { it.toInt() }
        return start to end
    }

    private fun serveRange(request: Request): Pair<Int, ByteArray> {
        val (start, end) = rangeOf(request)
        return 206 to file.copyOfRange(start, minOf(end + 1, file.size))
    }

    @Test
    fun `asks Drive for just the bytes wanted`() {
        val reader = DriveRangeReader("abc", { "token-1" }, client())

        val bytes = reader.read(offset = 100, size = 50)

        assertArrayEquals(file.copyOfRange(100, 150), bytes)
        val request = requests.last()
        assertEquals("https://www.googleapis.com/drive/v3/files/abc?alt=media", request.url.toString())
        assertEquals("Bearer token-1", request.header("Authorization"))
        assertEquals("bytes=100-149", request.header("Range"))
    }

    @Test
    fun `learns the file size without downloading the file`() {
        val reader = DriveRangeReader("abc", { "token" }, client())

        assertEquals(1000L, reader.length)
        assertEquals("bytes=0-0", requests.single().header("Range"))
    }

    @Test
    fun `a read past the end returns only what is there`() {
        val reader = DriveRangeReader("abc", { "token" }, client())

        assertArrayEquals(file.copyOfRange(990, 1000), reader.read(offset = 990, size = 50))
    }

    @Test
    fun `uses whatever token is current for each request`() {
        var token = "old"
        val reader = DriveRangeReader("abc", { token }, client())

        reader.read(0, 1)
        token = "new"
        reader.read(1, 1)

        assertEquals("Bearer new", requests.last().header("Authorization"))
    }

    @Test
    fun `an error from Drive is reported with its status`() {
        val reader = DriveRangeReader("abc", { "token" }, client { 403 to ByteArray(0) })

        val error = assertThrows(DriveApiException::class.java) { reader.read(0, 10) }
        assertEquals("Couldn't read this file from Google Drive (HTTP 403)", error.message)
    }

    @Test
    fun `a dropped connection is reported as a connection problem`() {
        val reader = DriveRangeReader("abc", { "token" }, client { throw IOException("reset") })

        val error = assertThrows(DriveApiException::class.java) { reader.read(0, 10) }
        assertEquals("Couldn't reach Google Drive -- check your connection", error.message)
    }

    @Test
    fun `without a token nothing is requested`() {
        val reader = DriveRangeReader("abc", { null }, client())

        assertThrows(DriveApiException::class.java) { reader.read(0, 10) }
        assertEquals(0, requests.size)
    }
}
