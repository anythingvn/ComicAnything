package com.comicanything.reader.ui.reader

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.comicanything.reader.MainDispatcherRule
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.model.ReadingMode
import com.comicanything.reader.data.repository.DriveConnectionRepository
import com.comicanything.reader.data.repository.DriveLibraryRepository
import com.comicanything.reader.data.repository.ReaderSettingsRepository
import com.comicanything.reader.data.repository.ReadingProgress
import com.comicanything.reader.data.repository.ReadingProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The file lists show which volumes have been read, and how far into the others you are. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadMarkTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var progressRepo: ReadingProgressRepository

    private fun dataStore(name: String) = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(Dispatchers.Unconfined),
        produceFile = { File(tempFolder.root, "$name-${System.nanoTime()}.preferences_pb") }
    )

    @Before
    fun setUp() {
        progressRepo = ReadingProgressRepository(dataStore("progress"), Dispatchers.Unconfined)
    }

    private fun viewModel(): ReaderViewModel {
        val connectionRepo = DriveConnectionRepository(dataStore("connection"), Dispatchers.Unconfined)
        val driveLibraryRepo = DriveLibraryRepository(dataStore("library"), Dispatchers.Unconfined)
        val settingsRepo = ReaderSettingsRepository(dataStore("settings"), Dispatchers.Unconfined)
        return ReaderViewModel(
            application = Application(),
            ioDispatcher = Dispatchers.Unconfined,
            progressRepo = progressRepo,
            connectionRepo = connectionRepo,
            driveLibraryRepo = { driveLibraryRepo },
            settingsRepo = { settingsRepo }
        )
    }

    private fun comic(pages: Int): ComicItem {
        val file = tempFolder.newFile("marks-${System.nanoTime()}.cbz")
        ZipOutputStream(file.outputStream()).use { zip ->
            for (i in 1..pages) {
                zip.putNextEntry(ZipEntry("page$i.jpg"))
                zip.write("fake-$i".toByteArray())
                zip.closeEntry()
            }
        }
        return ComicItem(id = file.name, title = file.name, pathOrUrl = file.absolutePath, source = ComicSource.LOCAL, format = ComicFormat.CBZ)
    }

    private fun progress(page: Int, total: Int, fraction: Float = page.toFloat() / total) =
        ReadingProgress(page, total, fraction, 1L, false)

    @Test
    fun `a finished comic is marked read`() {
        assertEquals("✓ Read", readingStatus(progress(20, 20), ComicFormat.CBZ))
    }

    @Test
    fun `a comic partway through shows its percentage`() {
        assertEquals("45%", readingStatus(progress(9, 20), ComicFormat.CBZ))
    }

    @Test
    fun `a comic never opened, or only glanced at, shows nothing`() {
        assertNull(readingStatus(null, ComicFormat.CBZ))
        assertNull(readingStatus(progress(1, 20), ComicFormat.CBZ))
    }

    @Test
    fun `a long comic one page short of the end is not yet read`() {
        assertEquals("99%", readingStatus(progress(999, 1000), ComicFormat.CBZ))
    }

    @Test
    fun `an EPUB scrolled to very nearly the end counts as read`() {
        assertEquals("✓ Read", readingStatus(progress(1, 1, fraction = 0.99f), ComicFormat.EPUB))
        assertEquals("30%", readingStatus(progress(1, 1, fraction = 0.3f), ComicFormat.EPUB))
    }

    @Test
    fun `saved progress is there for the lists as soon as the app starts`() = runTest {
        progressRepo.save("old", progress(5, 10))
        val viewModel = viewModel()

        viewModel.loadReadingProgress()
        advanceUntilIdle()

        assertEquals(5, viewModel.uiState.value.readingProgress["old"]?.currentPage)
    }

    @Test
    fun `reading updates the lists without reloading anything`() = runTest {
        val viewModel = viewModel()
        val comic = comic(pages = 4)
        viewModel.openComic(comic)
        advanceUntilIdle()

        viewModel.setPage(3)
        viewModel.closeComic()
        advanceUntilIdle()

        assertEquals(3, viewModel.uiState.value.readingProgress[comic.id]?.currentPage)
    }

    @Test
    fun `reaching the last two-page spread finishes the comic`() = runTest {
        val viewModel = viewModel()
        val comic = comic(pages = 5)
        viewModel.openComic(comic)
        advanceUntilIdle()
        viewModel.setReadingMode(ReadingMode.DUAL_SPREAD)

        viewModel.setPage(4) // shows pages 4 and 5
        viewModel.closeComic()
        advanceUntilIdle()

        assertEquals("✓ Read", readingStatus(progressRepo.getAll()[comic.id], ComicFormat.CBZ))

        // ...and stays finished when opened again.
        viewModel.openComic(comic)
        advanceUntilIdle()
        viewModel.closeComic()
        advanceUntilIdle()
        assertEquals("✓ Read", readingStatus(progressRepo.getAll()[comic.id], ComicFormat.CBZ))
    }
}
