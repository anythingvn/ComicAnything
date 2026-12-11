package com.comicanything.reader.data.pagesource

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Inflater

private const val END_SIGNATURE = 0x06054b50
private const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50
private const val ZIP64_END_SIGNATURE = 0x06064b50
private const val DIRECTORY_SIGNATURE = 0x02014b50
private const val LOCAL_SIGNATURE = 0x04034b50

private const val END_SIZE = 22
private const val ZIP64_LOCATOR_SIZE = 20
private const val ZIP64_END_SIZE = 56
private const val DIRECTORY_ENTRY_SIZE = 46
private const val LOCAL_HEADER_SIZE = 30

/** The value of a 32-bit field whose real value is in the ZIP64 records. */
private const val IN_ZIP64 = 0xFFFFFFFFL

private const val MAX_COMMENT_SIZE = 0xFFFF
private const val MAX_BLOCK_SIZE = 128L * 1024 * 1024

/** Room for the local header's own "extra" field, so one request usually gets a whole entry. */
private const val EXTRA_SLACK = 1024

/**
 * A ZIP archive read piece by piece: the directory at the end of the file first, then only the
 * entries asked for. [java.util.zip.ZipFile] needs the whole file on disk.
 */
class RemoteZip(private val reader: RangeReader) {

    class Entry(
        val name: String,
        val method: Int,
        val compressedSize: Long,
        val size: Long,
        val headerOffset: Long
    )

    val entries: List<Entry> = readDirectory()

    fun read(entry: Entry): ByteArray {
        val compressedSize = checkedSize(entry.compressedSize)
        val wanted = LOCAL_HEADER_SIZE + entry.name.toByteArray().size + EXTRA_SLACK + compressedSize
        val chunk = reader.read(entry.headerOffset, wanted)
        if (chunk.size < LOCAL_HEADER_SIZE || chunk.little().getInt(0) != LOCAL_SIGNATURE) throw damaged()
        val header = chunk.little()
        val dataStart = LOCAL_HEADER_SIZE + header.u16(26) + header.u16(28)
        val data = if (dataStart + compressedSize <= chunk.size) {
            chunk.copyOfRange(dataStart, dataStart + compressedSize)
        } else {
            reader.read(entry.headerOffset + dataStart, compressedSize)
        }
        if (data.size != compressedSize) throw damaged()
        return when (entry.method) {
            0 -> data
            8 -> inflate(data, checkedSize(entry.size))
            else -> throw IOException("Unsupported compression in this archive")
        }
    }

    private fun readDirectory(): List<Entry> {
        val length = reader.length
        val tailSize = minOf(length, (ZIP64_LOCATOR_SIZE + END_SIZE + MAX_COMMENT_SIZE).toLong()).toInt()
        val tail = reader.read(length - tailSize, tailSize)
        val end = tail.little()
        val endAt = (tail.size - END_SIZE downTo 0).firstOrNull { end.getInt(it) == END_SIGNATURE } ?: throw damaged()
        var directorySize = end.u32(endAt + 12)
        var directoryOffset = end.u32(endAt + 16)

        val locatorAt = endAt - ZIP64_LOCATOR_SIZE
        if (locatorAt >= 0 && end.getInt(locatorAt) == ZIP64_LOCATOR_SIGNATURE) {
            val record = reader.read(end.getLong(locatorAt + 8), ZIP64_END_SIZE)
            if (record.size < ZIP64_END_SIZE || record.little().getInt(0) != ZIP64_END_SIGNATURE) throw damaged()
            directorySize = record.little().getLong(40)
            directoryOffset = record.little().getLong(48)
        }

        val bytes = reader.read(directoryOffset, checkedSize(directorySize))
        return try {
            parseDirectory(bytes)
        } catch (e: IndexOutOfBoundsException) {
            throw damaged()
        }
    }

    private fun parseDirectory(bytes: ByteArray): List<Entry> {
        val directory = bytes.little()
        val result = mutableListOf<Entry>()
        var at = 0
        while (at + DIRECTORY_ENTRY_SIZE <= bytes.size && directory.getInt(at) == DIRECTORY_SIGNATURE) {
            var compressedSize = directory.u32(at + 20)
            var size = directory.u32(at + 24)
            var headerOffset = directory.u32(at + 42)
            val nameLength = directory.u16(at + 28)
            val extraLength = directory.u16(at + 30)
            val commentLength = directory.u16(at + 32)
            val name = String(bytes, at + DIRECTORY_ENTRY_SIZE, nameLength, Charsets.UTF_8)

            var field = at + DIRECTORY_ENTRY_SIZE + nameLength
            val extraEnd = field + extraLength
            while (field + 4 <= extraEnd) {
                if (directory.u16(field) == 1) {
                    // ZIP64: holds, in this order, only the values that didn't fit above.
                    var value = field + 4
                    if (size == IN_ZIP64) size = directory.getLong(value).also { value += 8 }
                    if (compressedSize == IN_ZIP64) compressedSize = directory.getLong(value).also { value += 8 }
                    if (headerOffset == IN_ZIP64) headerOffset = directory.getLong(value)
                }
                field += 4 + directory.u16(field + 2)
            }

            result += Entry(name, directory.u16(at + 10), compressedSize, size, headerOffset)
            at = extraEnd + commentLength
        }
        return result
    }

    private fun inflate(data: ByteArray, size: Int): ByteArray {
        val inflater = Inflater(true)
        try {
            // Raw deflate streams need one byte of padding after the data.
            inflater.setInput(data.copyOf(data.size + 1))
            val result = ByteArray(size)
            var filled = 0
            while (filled < size) {
                val count = inflater.inflate(result, filled, size - filled)
                if (count == 0) break
                filled += count
            }
            if (filled != size) throw damaged()
            return result
        } catch (e: java.util.zip.DataFormatException) {
            throw damaged()
        } finally {
            inflater.end()
        }
    }

    private fun checkedSize(size: Long): Int =
        if (size in 0..MAX_BLOCK_SIZE) size.toInt() else throw damaged()

    private fun damaged() = IOException("This file isn't a readable CBZ archive")

    private fun ByteArray.little(): ByteBuffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    private fun ByteBuffer.u16(at: Int): Int = getShort(at).toInt() and 0xFFFF
    private fun ByteBuffer.u32(at: Int): Long = getInt(at).toLong() and 0xFFFFFFFFL
}
