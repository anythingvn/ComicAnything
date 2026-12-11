package com.comicanything.reader.data.pagesource

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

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
