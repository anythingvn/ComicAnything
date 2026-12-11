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
import com.comicanything.reader.data.repository.LocalFileRepository
import com.comicanything.reader.data.repository.ReaderSettingsRepository
import com.comicanything.reader.data.repository.ReadingProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Reading one-handed: the volume keys turn pages. */
@OptIn(ExperimentalCoroutinesApi::class)
class VolumeKeyTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun dataStore(name: String) = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(Dispatchers.Unconfined),
        produceFile = { File(tempFolder.root, "$name-${System.nanoTime()}.preferences_pb") }
    )

    private val settingsRepo by lazy { ReaderSettingsRepository(dataStore("settings"), Dispatchers.Unconfined) }

    private fun viewModel(): ReaderViewModel {
        val progressRepo = ReadingProgressRepository(dataStore("progress"), Dispatchers.Unconfined)
        val connectionRepo = DriveConnectionRepository(dataStore("connection"), Dispatchers.Unconfined)
        val driveLibraryRepo = DriveLibraryRepository(dataStore("library"), Dispatchers.Unconfined)
        return ReaderViewModel(
            application = Application(),
            localRepo = LocalFileRepository(rootPath = tempFolder.root.absolutePath, ioDispatcher = Dispatchers.Unconfined),
            ioDispatcher = Dispatchers.Unconfined,
            progressRepo = progressRepo,
            connectionRepo = connectionRepo,
            driveLibraryRepo = { driveLibraryRepo },
            settingsRepo = { settingsRepo },
            epubExtractor = { _, _ -> null },
            epubCacheRoot = { tempFolder.root }
        )
    }

    private fun comic(format: ComicFormat = ComicFormat.CBZ): ComicItem {
        val file = tempFolder.newFile("keys-${System.nanoTime()}.cbz")
        ZipOutputStream(file.outputStream()).use { zip ->
            for (i in 1..3) {
                zip.putNextEntry(ZipEntry("page$i.jpg"))
                zip.write("fake-$i".toByteArray())
                zip.closeEntry()
            }
        }
        return ComicItem(id = file.name, title = file.name, pathOrUrl = file.absolutePath, source = ComicSource.LOCAL, format = format)
    }

    @Test
    fun `volume down goes forward a page and volume up goes back`() = runTest {
        val viewModel = viewModel()
        viewModel.openComic(comic())
        advanceUntilIdle()

        assertTrue(viewModel.onVolumeKey(forward = true, isNewPress = true))
        assertEquals(2, viewModel.uiState.value.currentPage)

        assertTrue(viewModel.onVolumeKey(forward = false, isNewPress = true))
        assertEquals(1, viewModel.uiState.value.currentPage)
    }

    @Test
    fun `holding or releasing the key is swallowed without turning more pages`() = runTest {
        val viewModel = viewModel()
        viewModel.openComic(comic())
        advanceUntilIdle()

        assertTrue(viewModel.onVolumeKey(forward = true, isNewPress = false))

        assertEquals(1, viewModel.uiState.value.currentPage)
    }

    @Test
    fun `the keys still change the volume when no comic is open`() {
        assertFalse(viewModel().onVolumeKey(forward = true, isNewPress = true))
    }

    @Test
    fun `the keys still change the volume in an EPUB`() = runTest {
        val viewModel = viewModel()
        viewModel.openComic(comic(ComicFormat.EPUB))

        assertFalse(viewModel.onVolumeKey(forward = true, isNewPress = true))
    }

    @Test
    fun `switching the setting off gives the keys back, and is remembered`() = runTest {
        val viewModel = viewModel()
        viewModel.openComic(comic())
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.volumeKeysTurnPages)

        viewModel.toggleVolumeKeys()

        assertFalse(viewModel.onVolumeKey(forward = true, isNewPress = true))
        val restarted = viewModel()
        restarted.loadReaderSettings()
        advanceUntilIdle()
        assertFalse(restarted.uiState.value.volumeKeysTurnPages)
    }

    @Test
    fun `in webtoon mode the keys ask the page to scroll`() = runTest {
        val viewModel = viewModel()
        viewModel.openComic(comic())
        advanceUntilIdle()
        viewModel.setReadingMode(ReadingMode.WEBTOON)
        val scrolls = mutableListOf<Boolean>()
        val listener = launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.webtoonScrolls.collect { scrolls.add(it) }
        }

        viewModel.onVolumeKey(forward = true, isNewPress = true)
        viewModel.onVolumeKey(forward = false, isNewPress = true)

        assertEquals(listOf(true, false), scrolls)
        listener.cancel()
    }
}
