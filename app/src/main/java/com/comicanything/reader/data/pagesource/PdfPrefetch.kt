package com.comicanything.reader.data.pagesource

import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.zip.Inflater

/**
 * Fetches every page's dictionary into [reader]'s cache, several at once.
 *
 * Before the PDF renderer can show a page it reads the dictionaries of all the pages in front of
 * it, one after another. In a scanned book each sits next to its own picture, so from a network
 * that is one round trip after another: most of a minute to reopen a comic at page 150.
 *
 * Only a head start. Anything this can't make sense of is left for the renderer to read itself,
 * so it never fails.
 */
fun prefetchPdfPages(reader: BlockCachedRangeReader, threads: Int = 16, isCancelled: () -> Boolean = { false }) {
    try {
        PdfPages(reader, isCancelled).fetch(threads)
    } catch (e: Exception) {
        // A damaged or unusual file, or a lost connection. Reading pages will report it.
    }
}

private const val MAX_OBJECT_BYTES = 4 * 1024 * 1024
private const val MAX_OBJECTS = 1_000_000

/** Where an object is: at a place in the file, or packed with others inside another object. */
private data class Location(val offset: Long, val inStream: Int?)

private val OBJECT_REFERENCE = Regex("""(\d+)\s+\d+\s+R""")
private val KIDS = Regex("""/Kids\s*\[([^\]]*)]""")
private val PAGES = Regex("""/Pages\s+(\d+)\s+\d+\s+R""")
private val ROOT = Regex("""/Root\s+(\d+)\s+\d+\s+R""")
private val WIDTHS = Regex("""/W\s*\[\s*(\d+)\s+(\d+)\s+(\d+)\s*]""")
private val INDEX = Regex("""/Index\s*\[([^\]]*)]""")
private val STREAM_START = Regex("""stream\r?\n""")

private fun String.number(key: String): Long? =
    Regex("""/$key\s+(\d+)(?!\d|\s+\d+\s+R)""").find(this)?.groupValues?.get(1)?.toLong()

private fun ByteArray.text() = String(this, Charsets.ISO_8859_1)

private class PdfPages(private val reader: BlockCachedRangeReader, private val isCancelled: () -> Boolean) {

    private val objects = HashMap<Int, Location>()
    private val objectStreams = ConcurrentHashMap<Int, Map<Int, String>>()

    fun fetch(threads: Int) {
        val root = readCrossReferences() ?: return
        val pages = PAGES.find(dictionary(root) ?: return)?.groupValues?.get(1)?.toInt() ?: return
        val executor = Executors.newFixedThreadPool(threads)
        try {
            val seen = hashSetOf(pages)
            var level = listOf(pages)
            while (level.isNotEmpty() && !isCancelled()) {
                val found = executor.invokeAll(level.map { number -> Callable { kidsOf(number) } })
                level = found.flatMap { it.get() }.filter { seen.add(it) }
            }
        } finally {
            executor.shutdown()
        }
    }

    /** The pages or groups of pages listed by [number]; reading it is what fetches it. */
    private fun kidsOf(number: Int): List<Int> {
        if (isCancelled()) return emptyList()
        val kids = KIDS.find(dictionary(number) ?: return emptyList()) ?: return emptyList()
        return OBJECT_REFERENCE.findAll(kids.groupValues[1]).map { it.groupValues[1].toInt() }.toList()
    }

    /** Fills [objects] from the newest table back to the oldest. Returns the catalog's number. */
    private fun readCrossReferences(): Int? {
        val tail = reader.peek(maxOf(reader.length - 2048, 0), 2048).text()
        var next: Long? = tail.substringAfterLast("startxref", "").trim().takeWhile { it.isDigit() }.toLongOrNull()
        var root: Int? = null
        val visited = HashSet<Long>()
        while (next != null && next < reader.length && visited.add(next) && !isCancelled()) {
            val start = reader.peek(next, 16).text()
            val trailer = if (start.startsWith("xref")) readTable(next) else readStream(next)
            trailer ?: return root
            root = root ?: ROOT.find(trailer)?.groupValues?.get(1)?.toInt()
            // A file kept readable for old software has its newer entries in a second place.
            trailer.number("XRefStm")?.let { if (visited.add(it)) readStream(it) }
            next = trailer.number("Prev")
        }
        return root
    }

    /** A plain-text table. Returns the trailer that follows it. */
    private fun readTable(offset: Long): String? {
        val text = readUntil(offset) { it.contains("startxref") } ?: return null
        val table = text.substringBefore("trailer")
        val words = table.removePrefix("xref").split(Regex("""\s+""")).filter { it.isNotEmpty() }
        var i = 0
        while (i + 1 < words.size) {
            val first = words[i].toInt()
            val count = words[i + 1].toInt()
            i += 2
            repeat(count) { n ->
                if (words[i + 2] == "n") objects.putIfAbsent(first + n, Location(words[i].toLong(), null))
                i += 3
            }
        }
        return text.substringAfter("trailer").substringBefore("startxref")
    }

    /** A compressed table. Its own dictionary serves as the trailer. */
    private fun readStream(offset: Long): String? {
        val (dictionary, data) = readStreamObject(offset) ?: return null
        val widths = WIDTHS.find(dictionary)?.groupValues?.drop(1)?.map { it.toInt() } ?: return null
        val size = dictionary.number("Size") ?: return null
        val ranges = INDEX.find(dictionary)?.groupValues?.get(1)
            ?.split(Regex("""\s+"""))?.filter { it.isNotEmpty() }?.map { it.toInt() }
            ?: listOf(0, size.toInt())
        var position = 0
        fun field(width: Int): Long {
            var value = 0L
            repeat(width) { value = value * 256 + (data[position++].toInt() and 0xFF) }
            return value
        }
        for ((first, count) in ranges.chunked(2)) {
            if (count > MAX_OBJECTS) return null
            repeat(count) { n ->
                val type = if (widths[0] == 0) 1L else field(widths[0])
                val second = field(widths[1])
                field(widths[2])
                when (type) {
                    1L -> objects.putIfAbsent(first + n, Location(second, null))
                    2L -> objects.putIfAbsent(first + n, Location(0, second.toInt()))
                }
            }
        }
        return dictionary
    }

    private fun dictionary(number: Int): String? {
        val location = objects[number] ?: return null
        val holder = location.inStream ?: return head(location.offset)
        return objectStreams.getOrPut(holder) { unpack(holder) }[number]
    }

    /** The objects packed inside object [number]. */
    private fun unpack(number: Int): Map<Int, String> {
        val offset = objects[number]?.takeIf { it.inStream == null }?.offset ?: return emptyMap()
        val (dictionary, data) = readStreamObject(offset) ?: return emptyMap()
        val count = dictionary.number("N")?.toInt() ?: return emptyMap()
        val first = dictionary.number("First")?.toInt() ?: return emptyMap()
        val text = data.text()
        val header = text.substring(0, first).split(Regex("""\s+""")).filter { it.isNotEmpty() }.map { it.toInt() }
        return (0 until count).associate { i ->
            val start = first + header[i * 2 + 1]
            val end = if (i + 1 < count) first + header[i * 2 + 3] else text.length
            header[i * 2] to text.substring(start, end)
        }
    }

    /**
     * The text of the object at [offset], up to its stream if it has one. Also fetches what the
     * renderer will read around it: it asks for a 4 KB page and then some way past it.
     */
    private fun head(offset: Long): String? {
        val start = offset - offset % (reader.blockSize / 8)
        val skip = (offset - start).toInt()
        val text = readUntil(start, skip + reader.blockSize * 5 / 8) {
            it.indexOf("endobj", skip) >= 0 || it.indexOf("stream", skip) >= 0
        } ?: return null
        return text.substring(skip).substringBefore("endobj").substringBefore("stream")
    }

    /** The dictionary and unpacked contents of the stream object at [offset]. */
    private fun readStreamObject(offset: Long): Pair<String, ByteArray>? {
        val head = readUntil(offset) { STREAM_START.containsMatchIn(it) } ?: return null
        val marker = STREAM_START.find(head) ?: return null
        val dictionary = head.substring(0, marker.range.first)
        val dataStart = offset + marker.range.last + 1
        val length = dictionary.number("Length")
        val compressed = dictionary.contains("/FlateDecode")
        if (!compressed && (dictionary.contains("/Filter") || length == null)) return null

        var size = length?.toInt() ?: reader.blockSize
        while (size in 0..MAX_OBJECT_BYTES) {
            val raw = reader.peek(dataStart, size)
            val data = if (compressed) inflate(raw) else raw
            if (data != null) return dictionary to undoPredictor(data, dictionary)
            if (length != null || raw.size < size) return null
            size *= 2
        }
        return null
    }

    /** Null if [raw] stops before the compressed data does. */
    private fun inflate(raw: ByteArray): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(raw)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0 && !inflater.finished()) return null
                out.write(buffer, 0, read)
                if (out.size() > MAX_OBJECT_BYTES) return null
            }
            return out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    /** Reverses the row filters PNG defines, which tables are often put through before packing. */
    private fun undoPredictor(data: ByteArray, dictionary: String): ByteArray {
        if ((dictionary.number("Predictor") ?: 1) < 10) return data
        val columns = dictionary.number("Columns")?.toInt() ?: 1
        val out = ByteArray(data.size / (columns + 1) * columns)
        var from = 0
        for (row in 0 until out.size / columns) {
            val filter = data[from++].toInt()
            for (column in 0 until columns) {
                val at = row * columns + column
                val left = if (column > 0) out[at - 1].toInt() and 0xFF else 0
                val up = if (row > 0) out[at - columns].toInt() and 0xFF else 0
                val upLeft = if (row > 0 && column > 0) out[at - columns - 1].toInt() and 0xFF else 0
                val predicted = when (filter) {
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> paeth(left, up, upLeft)
                    else -> 0
                }
                out[at] = (data[from++] + predicted).toByte()
            }
        }
        return out
    }

    private fun paeth(left: Int, up: Int, upLeft: Int): Int {
        val estimate = left + up - upLeft
        val byLeft = Math.abs(estimate - left)
        val byUp = Math.abs(estimate - up)
        val byUpLeft = Math.abs(estimate - upLeft)
        return if (byLeft <= byUp && byLeft <= byUpLeft) left else if (byUp <= byUpLeft) up else upLeft
    }

    /** Text from [offset], read in growing pieces until [complete] or the file ends. */
    private fun readUntil(offset: Long, first: Int = 1024, complete: (String) -> Boolean): String? {
        var size = first
        while (size <= MAX_OBJECT_BYTES) {
            val bytes = reader.peek(offset, size)
            val text = bytes.text()
            if (complete(text)) return text
            if (bytes.size < size) return null
            size *= 2
        }
        return null
    }
}
