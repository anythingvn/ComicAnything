package com.comicanything.reader.ui.reader

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.comicanything.reader.MainDispatcherRule
import com.comicanything.reader.data.model.ColorFilterMode
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ReadingMode
import com.comicanything.reader.data.repository.DriveConnectionRepository
import com.comicanything.reader.data.repository.DriveLibraryEntry
import com.comicanything.reader.data.repository.DriveLibraryRepository
import com.comicanything.reader.data.repository.ReaderSettingsRepository
import com.comicanything.reader.data.repository.ReadingProgress
import com.comicanything.reader.data.repository.ReadingProgressRepository
import com.comicanything.reader.data.repository.SavedDriveLinkRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Reading history survives a reinstall or a new phone, by way of a backup file. */
@OptIn(ExperimentalCoroutinesApi::class)
class BackupTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun dataStore(name: String) = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(Dispatchers.Unconfined),
        produceFile = { File(tempFolder.root, "$name-${System.nanoTime()}.preferences_pb") }
    )

    /** One installation of the app, with its own storage. */
    private inner class Phone {
        val progress = ReadingProgressRepository(dataStore("progress"), Dispatchers.Unconfined)
        val library = DriveLibraryRepository(dataStore("library"), Dispatchers.Unconfined)
        val folders = SavedDriveLinkRepository(dataStore("folders"), Dispatchers.Unconfined)
        val settings = ReaderSettingsRepository(dataStore("settings"), Dispatchers.Unconfined)
        private val connection = DriveConnectionRepository(dataStore("connection"), Dispatchers.Unconfined)
        val viewModel = ReaderViewModel(
            application = Application(),
            ioDispatcher = Dispatchers.Unconfined,
            progressRepo = progress,
            connectionRepo = connection,
            driveLibraryRepo = { library },
            savedDriveLinkRepo = { folders },
            settingsRepo = { settings }
        )
    }

    private val comicFromDrive = DriveLibraryEntry("Vol 1.cbz", "https://drive/abc", ComicFormat.CBZ, null, "Kotaro")

    @Test
    fun `everything comes back on a new phone`() = runTest {
        val old = Phone()
        old.progress.save("abc", ReadingProgress(7, 20, 0.35f, 100L, true))
        old.library.save("abc", comicFromDrive)
        old.folders.setFavorite("folder-1", true, "Kotaro")
        old.viewModel.setReadingMode(ReadingMode.RTL)
        old.viewModel.setFilterMode(ColorFilterMode.SEPIA)
        val file = old.viewModel.createBackup()

        val new = Phone()
        assertTrue(new.viewModel.restoreBackup(file))
        advanceUntilIdle()

        assertEquals(ReadingProgress(7, 20, 0.35f, 100L, true), new.progress.getAll()["abc"])
        assertEquals(comicFromDrive, new.library.getAll()["abc"])
        assertEquals("Kotaro", new.folders.getAll().single().customName)
        assertEquals(ReadingMode.RTL, new.viewModel.uiState.value.readingMode)
        assertEquals(ColorFilterMode.SEPIA, new.viewModel.uiState.value.filterMode)
        assertEquals(7, new.viewModel.uiState.value.readingProgress["abc"]?.currentPage)
        assertEquals("folder-1", new.viewModel.uiState.value.savedDriveLinks.single().folderId)
    }

    @Test
    fun `restoring an old backup does not undo newer reading`() = runTest {
        val phone = Phone()
        phone.progress.save("read-since", ReadingProgress(3, 20, 0.15f, 100L, true))
        phone.progress.save("untouched", ReadingProgress(9, 20, 0.45f, 100L, false))
        val file = phone.viewModel.createBackup()
        phone.progress.save("read-since", ReadingProgress(15, 20, 0.75f, 500L, false))
        phone.progress.save("untouched", ReadingProgress(2, 20, 0.1f, 50L, false))

        phone.viewModel.restoreBackup(file)
        advanceUntilIdle()

        val after = phone.progress.getAll()
        assertEquals(15, after.getValue("read-since").currentPage)
        // A favorite marked in either place is kept.
        assertTrue(after.getValue("read-since").isFavorite)
        assertEquals(9, after.getValue("untouched").currentPage)
    }

    @Test
    fun `a file that is not a backup is turned away and changes nothing`() = runTest {
        val phone = Phone()
        phone.progress.save("abc", ReadingProgress(7, 20, 0.35f, 100L, false))

        for (notABackup in listOf("", "hello", "[1,2]", "{}", """{"app":"SomethingElse","progress":{}}""", """{"app":"ComicAnything","progress":""")) {
            assertFalse(notABackup, phone.viewModel.restoreBackup(notABackup))
        }
        advanceUntilIdle()

        assertEquals(setOf("abc"), phone.progress.getAll().keys)
    }
}
