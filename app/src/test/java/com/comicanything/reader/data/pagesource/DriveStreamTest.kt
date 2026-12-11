package com.comicanything.reader.data.pagesource

import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.repository.DriveDownloadStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriveStreamTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val store by lazy { DriveDownloadStore(tempFolder.root) }

    private fun comic(format: ComicFormat, source: ComicSource = ComicSource.GOOGLE_DRIVE) = ComicItem(
        id = "id",
        title = "Book",
        pathOrUrl = "",
        source = source,
        format = format,
        folderName = "Manga"
    )

    @Test
    fun `CBZ and PDF on Drive are read in place`() {
        assertTrue(canStreamFromDrive(comic(ComicFormat.CBZ), { store }, sdk = 34))
        assertTrue(canStreamFromDrive(comic(ComicFormat.PDF), { store }, sdk = 34))
    }

    @Test
    fun `CBR and EPUB still need the whole file`() {
        assertFalse(canStreamFromDrive(comic(ComicFormat.CBR), { store }, sdk = 34))
        assertFalse(canStreamFromDrive(comic(ComicFormat.EPUB), { store }, sdk = 34))
    }

    @Test
    fun `PDF is downloaded on Android 7, which cannot read it in place`() {
        assertFalse(canStreamFromDrive(comic(ComicFormat.PDF), { store }, sdk = 25))
        assertTrue(canStreamFromDrive(comic(ComicFormat.CBZ), { store }, sdk = 24))
    }

    @Test
    fun `a comic already downloaded is read from the device`() {
        store.destinationFor("Manga", "Book").apply { parentFile!!.mkdirs() }.writeText("data")

        assertFalse(canStreamFromDrive(comic(ComicFormat.CBZ), { store }, sdk = 34))
    }

    @Test
    fun `a local comic never looks at the downloads folder`() {
        assertFalse(canStreamFromDrive(comic(ComicFormat.CBZ, ComicSource.LOCAL), { error("not needed") }, sdk = 34))
    }
}
