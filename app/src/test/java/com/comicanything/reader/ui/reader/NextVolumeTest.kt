package com.comicanything.reader.ui.reader

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.comicanything.reader.MainDispatcherRule
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.model.ReadingMode
import com.comicanything.reader.data.repository.DriveConnectionRepository
import com.comicanything.reader.data.repository.DriveEntry
import com.comicanything.reader.data.repository.DriveLibraryRepository
import com.comicanything.reader.data.repository.LocalEntry
import com.comicanything.reader.data.repository.LocalFileRepository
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

/** Reading past the end of one volume carries on into the next. */
@OptIn(ExperimentalCoroutinesApi::class)
class NextVolumeTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var localRepo: LocalFileRepository
    private lateinit var progressRepo: ReadingProgressRepository

    private fun dataStore(name: String) = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(Dispatchers.Unconfined),
        produceFile = { File(tempFolder.root, "$name-${System.nanoTime()}.preferences_pb") }
    )

    @Before
    fun setUp() {
        localRepo = LocalFileRepository(rootPath = tempFolder.root.absolutePath, ioDispatcher = Dispatchers.Unconfined)
        progressRepo = ReadingProgressRepository(dataStore("progress"), Dispatchers.Unconfined)
    }

    private fun viewModel(
        driveEntries: List<DriveEntry> = emptyList(),
        driveFile: File? = null
    ): ReaderViewModel {
        val connectionRepo = DriveConnectionRepository(dataStore("connection"), Dispatchers.Unconfined)
        val driveLibraryRepo = DriveLibraryRepository(dataStore("library"), Dispatchers.Unconfined)
        val settingsRepo = ReaderSettingsRepository(dataStore("settings"), Dispatchers.Unconfined)
        return ReaderViewModel(
            application = Application(),
            localRepo = localRepo,
            ioDispatcher = Dispatchers.Unconfined,
            progressRepo = progressRepo,
            connectionRepo = connectionRepo,
            driveLibraryRepo = { driveLibraryRepo },
            settingsRepo = { settingsRepo },
            driveAccessToken = { "token" },
            comicFileResolver = { comic, _, _ -> driveFile ?: File(comic.pathOrUrl) },
            fetchDriveFolderContents = { _, _ -> driveEntries }
        )
    }

    private fun writeCbz(file: File, pages: Int) {
        ZipOutputStream(file.outputStream()).use { zip ->
            for (i in 1..pages) {
                zip.putNextEntry(ZipEntry("page$i.jpg"))
                zip.write("fake-$i".toByteArray())
                zip.closeEntry()
            }
        }
    }

    /** A folder of three-page volumes, returned the way the Storage tab lists them. */
    private suspend fun series(vararg names: String): Map<String, ComicItem> {
        val folder = tempFolder.newFolder("Series")
        names.forEach { writeCbz(File(folder, it), pages = 3) }
        return localRepo.listDirectory(folder.absolutePath)
            .filterIsInstance<LocalEntry.ComicFile>()
            .associate { it.comic.title to it.comic }
    }

    @Test
    fun `turning forward on the last page opens the next volume by number`() = runTest {
        val volumes = series("Vol 1.cbz", "Vol 2.cbz", "Vol 10.cbz")
        val viewModel = viewModel()
        viewModel.openComic(volumes.getValue("Vol 2.cbz"))
        advanceUntilIdle()
        viewModel.setPage(3)

        viewModel.turnPage(forward = true)
        advanceUntilIdle()

        assertEquals("Vol 10.cbz", viewModel.uiState.value.activeComic?.title)
        assertEquals(1, viewModel.uiState.value.currentPage)
    }

    @Test
    fun `turning pages inside a volume stays in it`() = runTest {
        val volumes = series("Vol 1.cbz", "Vol 2.cbz")
        val viewModel = viewModel()
        viewModel.openComic(volumes.getValue("Vol 1.cbz"))
        advanceUntilIdle()

        viewModel.turnPage(forward = true)
        assertEquals(2, viewModel.uiState.value.currentPage)
        viewModel.turnPage(forward = false)
        viewModel.turnPage(forward = false)

        assertEquals(1, viewModel.uiState.value.currentPage)
        assertEquals("Vol 1.cbz", viewModel.uiState.value.activeComic?.title)
    }

    @Test
    fun `turning forward on the last two-page spread opens the next volume`() = runTest {
        val volumes = series("Vol 1.cbz", "Vol 2.cbz")
        val viewModel = viewModel()
        viewModel.openComic(volumes.getValue("Vol 1.cbz"))
        advanceUntilIdle()
        viewModel.setReadingMode(ReadingMode.DUAL_SPREAD)
        viewModel.setPage(2) // shows pages 2 and 3

        viewModel.turnPage(forward = true)
        advanceUntilIdle()

        assertEquals("Vol 2.cbz", viewModel.uiState.value.activeComic?.title)
    }

    @Test
    fun `the last volume has nothing after it`() = runTest {
        val volumes = series("Vol 1.cbz", "Vol 2.cbz")
        val viewModel = viewModel()
        viewModel.openComic(volumes.getValue("Vol 2.cbz"))
        advanceUntilIdle()
        viewModel.setPage(3)

        viewModel.turnPage(forward = true)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.nextComic)
        assertEquals("Vol 2.cbz", viewModel.uiState.value.activeComic?.title)
        assertEquals(3, viewModel.uiState.value.currentPage)
    }

    @Test
    fun `moving on keeps the finished volume's last page saved`() = runTest {
        val volumes = series("Vol 1.cbz", "Vol 2.cbz")
        val viewModel = viewModel()
        viewModel.openComic(volumes.getValue("Vol 1.cbz"))
        advanceUntilIdle()
        viewModel.setPage(3)

        viewModel.openNextComic()
        advanceUntilIdle()

        assertEquals(3, progressRepo.getAll()[volumes.getValue("Vol 1.cbz").id]?.currentPage)
    }

    @Test
    fun `a next volume that was already finished starts from the beginning`() = runTest {
        val volumes = series("Vol 1.cbz", "Vol 2.cbz")
        progressRepo.save(volumes.getValue("Vol 2.cbz").id, ReadingProgress(3, 3, 1f, 1L, false))
        val viewModel = viewModel()
        viewModel.openComic(volumes.getValue("Vol 1.cbz"))
        advanceUntilIdle()

        viewModel.openNextComic()
        advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.currentPage)
    }

    @Test
    fun `a Drive volume is followed by the next one in the folder it was opened from`() = runTest {
        fun drive(id: String) = ComicItem(
            id = id, title = "$id.cbz", pathOrUrl = "https://drive/$id",
            source = ComicSource.GOOGLE_DRIVE, format = ComicFormat.CBZ
        )
        val file = tempFolder.newFile("downloaded.cbz").also { writeCbz(it, pages = 2) }
        val viewModel = viewModel(
            driveEntries = listOf(DriveEntry.ComicFile(drive("one")), DriveEntry.ComicFile(drive("two"))),
            driveFile = file
        )
        viewModel.navigateToLinkedFolderInJumpTab("folder", "Series")
        advanceUntilIdle()

        viewModel.openComic(drive("one"))
        advanceUntilIdle()

        assertEquals("two", viewModel.uiState.value.nextComic?.id)
    }
}
