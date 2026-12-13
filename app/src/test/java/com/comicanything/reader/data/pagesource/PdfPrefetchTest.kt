package com.comicanything.reader.data.pagesource

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.DeflaterOutputStream

/** The page dictionaries are fetched ahead of the PDF renderer, which would ask for them one by one. */
class PdfPrefetchTest {

    private class CountingReader(private val bytes: ByteArray) : RangeReader {
        val requests = AtomicInteger()
        val fetched = AtomicLong()
        override val length: Long get() = bytes.size.toLong()
        override fun read(offset: Long, size: Int): ByteArray {
            val end = minOf(offset + size, length).toInt()
            requests.incrementAndGet()
            fetched.addAndGet(end - offset)
            return bytes.copyOfRange(offset.toInt(), end)
        }
    }

    /** Writes just enough of a PDF, noting where each object lands. */
    private class Pdf {
        val out = ByteArrayOutputStream()
        val offsets = sortedMapOf<Int, Int>()

        init {
            write("%PDF-1.5\n")
        }

        fun write(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))

        fun obj(number: Int, body: String) {
            offsets[number] = out.size()
            write("$number 0 obj\n$body\nendobj\n")
        }

        /** Stands in for a page's picture. */
        fun picture() = out.write(ByteArray(5_000) { 'x'.code.toByte() })

        /** A classic cross-reference table listing [numbers], then the trailer. */
        fun table(numbers: Collection<Int> = offsets.keys, previous: Int? = null): Int {
            val at = out.size()
            write("xref\n0 1\n0000000000 65535 f \n")
            for (number in numbers.sorted()) {
                write("$number 1\n%010d 00000 n \n".format(offsets.getValue(number)))
            }
            val prev = previous?.let { " /Prev $it" } ?: ""
            write("trailer\n<</Size ${offsets.lastKey() + 1} /Root 1 0 R$prev>>\nstartxref\n$at\n%%EOF\n")
            return at
        }

        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun refs(numbers: Iterable<Int>) = numbers.joinToString(" ") { "$it 0 R" }

    /** Fetches ahead, then reads each place the way the renderer would, and expects no new requests. */
    private fun assertAlreadyFetched(bytes: ByteArray, offsets: List<Int>) {
        val inner = CountingReader(bytes)
        val reader = BlockCachedRangeReader(inner, blockSize = 1024)

        prefetchPdfPages(reader, threads = 4)

        assertTrue("fetched ${inner.fetched} of ${bytes.size}", inner.fetched.get() < bytes.size / 2)
        val before = inner.requests.get()
        offsets.forEach { reader.read(it.toLong(), 100) }
        assertEquals(before, inner.requests.get())
    }

    @Test
    fun `every page dictionary is fetched before it is asked for`() {
        val pdf = Pdf()
        val pages = 3..32
        pdf.obj(1, "<</Type/Catalog/Pages 2 0 R>>")
        pdf.obj(2, "<</Type/Pages/Count ${pages.count()}/Kids[${refs(pages)}]>>")
        for (page in pages) {
            pdf.obj(page, "<</Type/Page/Parent 2 0 R>>")
            pdf.picture()
        }
        pdf.table()

        assertAlreadyFetched(pdf.bytes(), pages.map { pdf.offsets.getValue(it) })
    }

    @Test
    fun `page trees with several levels are followed`() {
        val pdf = Pdf()
        pdf.obj(1, "<</Type/Catalog/Pages 2 0 R>>")
        pdf.obj(2, "<</Type/Pages/Count 20/Kids[3 0 R 4 0 R]>>")
        pdf.obj(3, "<</Type/Pages/Parent 2 0 R/Count 10/Kids[${refs(10..19)}]>>")
        pdf.obj(4, "<</Type/Pages/Parent 2 0 R/Count 10/Kids[${refs(20..29)}]>>")
        for (page in 10..29) {
            pdf.obj(page, "<</Type/Page>>")
            pdf.picture()
        }
        pdf.table()

        assertAlreadyFetched(pdf.bytes(), (10..29).map { pdf.offsets.getValue(it) })
    }

    @Test
    fun `pages changed by a later save are found where they now are`() {
        val pdf = Pdf()
        val pages = 3..22
        pdf.obj(1, "<</Type/Catalog/Pages 2 0 R>>")
        pdf.obj(2, "<</Type/Pages/Count ${pages.count()}/Kids[${refs(pages)}]>>")
        for (page in pages) {
            pdf.obj(page, "<</Type/Page>>")
            pdf.picture()
        }
        val first = pdf.table()
        pdf.obj(5, "<</Type/Page/Rotate 90>>")
        repeat(4) { pdf.picture() }
        pdf.table(numbers = listOf(5), previous = first)

        assertAlreadyFetched(pdf.bytes(), pages.map { pdf.offsets.getValue(it) })
    }

    private fun deflate(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(bytes) } }.toByteArray()

    @Test
    fun `compressed cross-reference and object streams are understood`() {
        val pdf = Pdf()
        val pages = 10..29
        for (page in pages) {
            pdf.obj(page, "<</Type/Page>>")
            pdf.picture()
        }
        // The catalog and the page tree's root are packed into an object stream, as newer tools do.
        val catalog = "<</Type/Catalog/Pages 2 0 R>>"
        val tree = "<</Type/Pages/Count ${pages.count()}/Kids[${refs(pages)}]>>"
        val header = "1 0 2 ${catalog.length + 1} "
        val packed = deflate("$header$catalog $tree".toByteArray())
        pdf.offsets[3] = pdf.out.size()
        pdf.write("3 0 obj\n<</Type/ObjStm/N 2/First ${header.length}/Filter/FlateDecode/Length ${packed.size}>>\nstream\n")
        pdf.out.write(packed)
        pdf.write("\nendstream\nendobj\n")
        pdf.picture()

        // The cross-reference stream: type, offset (or holding stream), index; PNG "up" predicted.
        val at = pdf.out.size()
        pdf.offsets[4] = at
        val rows = (0..29).map { number ->
            val (type, field) = when (number) {
                1, 2 -> 2 to 3
                in pdf.offsets.keys -> 1 to pdf.offsets.getValue(number)
                else -> 0 to 0
            }
            byteArrayOf(type.toByte(), (field shr 16).toByte(), (field shr 8).toByte(), field.toByte(), 0)
        }
        val predicted = ByteArrayOutputStream()
        var above = ByteArray(5)
        for (row in rows) {
            predicted.write(2)
            row.indices.forEach { predicted.write(row[it] - above[it]) }
            above = row
        }
        val table = deflate(predicted.toByteArray())
        pdf.write(
            "4 0 obj\n<</Type/XRef/Size 30/W[1 3 1]/Root 1 0 R/Filter/FlateDecode" +
                "/DecodeParms<</Columns 5/Predictor 12>>/Length ${table.size}>>\nstream\n"
        )
        pdf.out.write(table)
        pdf.write("\nendstream\nendobj\nstartxref\n$at\n%%EOF\n")

        assertAlreadyFetched(pdf.bytes(), pages.map { pdf.offsets.getValue(it) } + pdf.offsets.getValue(3))
    }

    @Test
    fun `a file it cannot make sense of is left to the renderer`() {
        val odd = listOf(
            ByteArray(0),
            "not a pdf at all".toByteArray(),
            "%PDF-1.4\nstartxref\n999999\n%%EOF".toByteArray(),
            "%PDF-1.4\nxref\n0 1\n0000000000 65535 f \ntrailer\n<</Root 7 0 R>>\nstartxref\n9\n%%EOF".toByteArray()
        )

        odd.forEach { prefetchPdfPages(BlockCachedRangeReader(CountingReader(it))) }
    }

    @Test
    fun `losing the connection just ends it`() {
        val offline = object : RangeReader {
            override val length = 100_000L
            override fun read(offset: Long, size: Int): ByteArray = throw IOException("offline")
        }

        prefetchPdfPages(BlockCachedRangeReader(offline))
    }
}
