package com.comicanything.reader.data.pagesource

import java.io.IOException

/** A file that can be read a piece at a time. Calls block, so keep them off the main thread. */
interface RangeReader {
    val length: Long

    /** [size] bytes starting at [offset]; fewer only where the file ends first. */
    fun read(offset: Long, size: Int): ByteArray
}

/**
 * Fetches [source] in whole blocks and keeps the recent ones, for readers that make thousands of
 * tiny reads (the PDF renderer does) from something where every read is a network request.
 */
class BlockCachedRangeReader(
    private val source: RangeReader,
    private val blockSize: Int = 256 * 1024,
    private val maxBlocks: Int = 64
) : RangeReader {

    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > maxBlocks
    }

    override val length: Long get() = source.length

    @Synchronized
    override fun read(offset: Long, size: Int): ByteArray {
        val end = minOf(offset + size, length)
        if (end <= offset) return ByteArray(0)
        val result = ByteArray((end - offset).toInt())
        var position = offset
        while (position < end) {
            val index = position / blockSize
            val block = blocks[index] ?: fetch(index)
            val from = (position - index * blockSize).toInt()
            val count = minOf(block.size - from, (end - position).toInt())
            block.copyInto(result, (position - offset).toInt(), from, from + count)
            position += count
        }
        return result
    }

    private fun fetch(index: Long): ByteArray {
        val start = index * blockSize
        val block = source.read(start, blockSize)
        // A cut-off block must not be remembered as if it were the real contents.
        if (block.size < minOf(blockSize.toLong(), length - start)) throw IOException("Incomplete read at $start")
        blocks[index] = block
        return block
    }
}
