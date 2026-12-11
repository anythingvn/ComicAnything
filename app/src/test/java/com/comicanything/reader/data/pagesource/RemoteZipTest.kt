package com.comicanything.reader.data.pagesource

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** A file held in memory that records how much of it was asked for. */
class MemoryRangeReader(private val bytes: ByteArray) : RangeReader {
    var bytesRead = 0L
    var reads = 0

    override val length: Long get() = bytes.size.toLong()

    override fun read(offset: Long, size: Int): ByteArray {
        val end = minOf(offset + size, length).toInt()
        reads++
        bytesRead += end - offset
        return bytes.copyOfRange(offset.toInt(), end)
    }
}

class RemoteZipTest {

    private fun zip(build: ZipOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { out -> ZipOutputStream(out).use(build) }.toByteArray()

    private fun ZipOutputStream.deflated(name: String, content: ByteArray) {
        putNextEntry(ZipEntry(name))
        write(content)
        closeEntry()
    }

    private fun ZipOutputStream.stored(name: String, content: ByteArray) {
        putNextEntry(ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = content.size.toLong()
            crc = CRC32().apply { update(content) }.value
        })
        write(content)
        closeEntry()
    }

    @Test
    fun `lists entries and reads both compressed and stored ones`() {
        val text = "page one ".repeat(500).toByteArray()
        val noise = Random(1).nextBytes(3000)
        val remote = RemoteZip(MemoryRangeReader(zip {
            deflated("a/page1.png", text)
            stored("a/trang 2 – cuối.jpg", noise)
        }))

        assertEquals(listOf("a/page1.png", "a/trang 2 – cuối.jpg"), remote.entries.map { it.name })
        assertArrayEquals(text, remote.read(remote.entries[0]))
        assertArrayEquals(noise, remote.read(remote.entries[1]))
    }

    @Test
    fun `reading one page of a big archive fetches only that page`() {
        val pages = List(20) { Random(it).nextBytes(200_000) }
        val file = zip { pages.forEachIndexed { i, page -> stored("page$i.png", page) } }
        val reader = MemoryRangeReader(file)
        val remote = RemoteZip(reader)

        assertArrayEquals(pages[7], remote.read(remote.entries[7]))

        assertTrue("fetched ${reader.bytesRead} of ${file.size}", reader.bytesRead < 400_000)
    }

    @Test
    fun `reads an archive in the ZIP64 format`() {
        // More than 65535 entries forces ZipOutputStream to write the ZIP64 records.
        val remote = RemoteZip(MemoryRangeReader(zip {
            repeat(66_000) { deflated("$it", ByteArray(0)) }
            deflated("last.png", "hello".toByteArray())
        }))

        assertEquals(66_001, remote.entries.size)
        assertArrayEquals("hello".toByteArray(), remote.read(remote.entries.last()))
    }

    @Test
    fun `a file that is not a zip is rejected`() {
        assertThrows(IOException::class.java) { RemoteZip(MemoryRangeReader(Random(2).nextBytes(5000))) }
    }
}
