package com.comicanything.reader.data.pagesource

import java.io.IOException
import java.util.concurrent.CountDownLatch

/** A file that can be read a piece at a time. Calls block, so keep them off the main thread. */
interface RangeReader {
    val length: Long

    /** [size] bytes starting at [offset]; fewer only where the file ends first. */
    fun read(offset: Long, size: Int): ByteArray
}

/**
 * Fetches [source] in whole blocks and keeps the recent ones, for readers that make thousands of
 * tiny reads (the PDF renderer does) from something where every read is a network request.
 *
 * Every request costs a round trip, but a big one also costs the time to fetch it. So a read that
 * jumps somewhere new fetches only what it needs, while a reader that keeps going forward is
 * fetched further and further ahead, up to [readAhead] bytes at a time. Safe to use from several
 * threads: whoever asks for a block already on its way waits for it instead of asking again.
 */
class BlockCachedRangeReader(
    private val source: RangeReader,
    val blockSize: Int = 32 * 1024,
    private val maxBlocks: Int = 768,
    readAhead: Int = 1024 * 1024
) : RangeReader {

    private class Request(val first: Long) {
        val done = CountDownLatch(1)

        // Null once done means the request failed.
        @Volatile
        var bytes: ByteArray? = null
    }

    private val maxAheadBlocks = minOf(readAhead / blockSize, maxBlocks / 2).coerceAtLeast(1)

    private val blocks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>) = size > maxBlocks
    }
    private val onTheWay = HashMap<Long, Request>()

    override val length: Long get() = source.length

    override fun read(offset: Long, size: Int): ByteArray = read(offset, size, ahead = true)

    /** Like [read], for a piece that says nothing about what will be wanted next. */
    fun peek(offset: Long, size: Int): ByteArray = read(offset, size, ahead = false)

    private fun read(offset: Long, size: Int, ahead: Boolean): ByteArray {
        val end = minOf(offset + size, length)
        if (end <= offset) return ByteArray(0)
        val result = ByteArray((end - offset).toInt())
        val last = (end - 1) / blockSize
        var position = offset
        while (position < end) {
            val index = position / blockSize
            val block = block(index, last, ahead)
            val from = (position - index * blockSize).toInt()
            val count = minOf(block.size - from, (end - position).toInt())
            block.copyInto(result, (position - offset).toInt(), from, from + count)
            position += count
        }
        return result
    }

    /** The block at [index]; [last] is the furthest one the current read needs. */
    private fun block(index: Long, last: Long, ahead: Boolean): ByteArray {
        while (true) {
            var mine = false
            var count = 0
            val request: Request
            synchronized(this) {
                blocks[index]?.let { return it }
                request = onTheWay[index] ?: Request(index).also {
                    mine = true
                    count = blocksToFetch(index, last, ahead)
                    for (i in index until index + count) onTheWay[i] = it
                }
            }
            if (mine) return fetch(request, count)
            request.done.await()
            // If someone else's request failed, go round again and make our own.
            request.bytes?.let { return slice(it, (index - request.first).toInt()) }
        }
    }

    /** How many blocks, from [index] on, the next request should ask for. */
    private fun blocksToFetch(index: Long, last: Long, ahead: Boolean): Int {
        fun held(i: Long) = blocks.containsKey(i) || onTheWay.containsKey(i)
        var wanted = last - index + 1
        if (ahead) {
            // How much has been read up to here decides how far beyond it to go.
            var behind = 0
            while (behind < maxAheadBlocks && held(index - behind - 1)) behind++
            wanted = maxOf(wanted, minOf(behind * 4, maxAheadBlocks).toLong())
        }
        val blocksInFile = (length + blockSize - 1) / blockSize
        var count = 1
        while (count < wanted && index + count < blocksInFile && !held(index + count)) count++
        return count
    }

    private fun fetch(request: Request, count: Int): ByteArray {
        val start = request.first * blockSize
        try {
            val bytes = source.read(start, count * blockSize)
            // A cut-off block must not be remembered as if it were the real contents.
            if (bytes.size < minOf(count.toLong() * blockSize, length - start)) {
                throw IOException("Incomplete read at $start")
            }
            synchronized(this) {
                for (i in 0 until count) blocks[request.first + i] = slice(bytes, i)
            }
            request.bytes = bytes
            return slice(bytes, 0)
        } finally {
            synchronized(this) {
                for (i in request.first until request.first + count) onTheWay.remove(i)
            }
            request.done.countDown()
        }
    }

    private fun slice(bytes: ByteArray, block: Int): ByteArray =
        bytes.copyOfRange(block * blockSize, minOf((block + 1) * blockSize, bytes.size))
}
