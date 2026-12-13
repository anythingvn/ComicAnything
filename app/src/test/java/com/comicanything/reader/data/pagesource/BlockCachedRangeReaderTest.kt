package com.comicanything.reader.data.pagesource

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class BlockCachedRangeReaderTest {

    private val file = ByteArray(1000) { (it % 251).toByte() }

    @Test
    fun `returns the right bytes across block boundaries and at the end`() {
        val reader = BlockCachedRangeReader(MemoryRangeReader(file), blockSize = 64)

        assertArrayEquals(file.copyOfRange(60, 300), reader.read(60, 240))
        assertArrayEquals(file.copyOfRange(990, 1000), reader.read(990, 50))
    }

    @Test
    fun `many small reads of the same area fetch it once`() {
        val inner = MemoryRangeReader(file)
        val reader = BlockCachedRangeReader(inner, blockSize = 256)

        repeat(20) { reader.read(it * 10L, 10) }

        assertEquals(1, inner.reads)
    }

    @Test
    fun `missing blocks that sit together are fetched in one request`() {
        val inner = MemoryRangeReader(file)
        val reader = BlockCachedRangeReader(inner, blockSize = 64)

        reader.read(0, 640)

        assertEquals(1, inner.reads)
    }

    @Test
    fun `a jump fetches only the block it lands in`() {
        val inner = MemoryRangeReader(file)
        val reader = BlockCachedRangeReader(inner, blockSize = 64, readAhead = 640)

        reader.read(10, 5)
        reader.read(500, 5)

        assertEquals(128L, inner.bytesRead)
    }

    @Test
    fun `reading onward fetches further and further ahead`() {
        val inner = MemoryRangeReader(file)
        val reader = BlockCachedRangeReader(inner, blockSize = 10, maxBlocks = 100, readAhead = 500)

        for (offset in 0L until 1000 step 10) reader.read(offset, 10)

        assertEquals(1000L, inner.bytesRead)
        assertTrue("${inner.reads} requests", inner.reads <= 6)
    }

    @Test
    fun `a peek never fetches ahead`() {
        val inner = MemoryRangeReader(file)
        val reader = BlockCachedRangeReader(inner, blockSize = 64, readAhead = 640)

        reader.peek(0, 64)
        reader.peek(64, 64)

        assertEquals(128L, inner.bytesRead)
    }

    @Test
    fun `two readers wanting the same block share one request`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        val slow = object : RangeReader {
            override val length = file.size.toLong()
            override fun read(offset: Long, size: Int): ByteArray {
                requests.incrementAndGet()
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                return file.copyOfRange(offset.toInt(), offset.toInt() + size)
            }
        }
        val reader = BlockCachedRangeReader(slow, blockSize = 64)
        var other = ByteArray(0)
        val first = thread { reader.read(0, 10) }
        started.await(5, TimeUnit.SECONDS)
        val second = thread { other = reader.read(5, 10) }
        Thread.sleep(100)

        release.countDown()
        first.join(5_000)
        second.join(5_000)

        assertEquals(1, requests.get())
        assertArrayEquals(file.copyOfRange(5, 15), other)
    }

    @Test
    fun `a failed fetch is tried again next time`() {
        var online = false
        val flaky = object : RangeReader {
            override val length = file.size.toLong()
            override fun read(offset: Long, size: Int): ByteArray {
                if (!online) throw IOException("offline")
                return file.copyOfRange(offset.toInt(), offset.toInt() + size)
            }
        }
        val reader = BlockCachedRangeReader(flaky, blockSize = 64)
        assertEquals("offline", assertThrows(IOException::class.java) { reader.read(0, 10) }.message)

        online = true

        assertArrayEquals(file.copyOfRange(0, 10), reader.read(0, 10))
    }

    @Test
    fun `old blocks are dropped once the cache is full`() {
        val inner = MemoryRangeReader(file)
        val reader = BlockCachedRangeReader(inner, blockSize = 100, maxBlocks = 2)

        reader.read(0, 1)
        reader.read(100, 1)
        reader.read(200, 1)
        reader.read(0, 1)

        assertEquals(4, inner.reads)
    }
}
