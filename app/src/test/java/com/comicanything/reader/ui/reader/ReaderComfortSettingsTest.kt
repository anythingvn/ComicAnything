package com.comicanything.reader.ui.reader

import android.app.Application
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.comicanything.reader.MainDispatcherRule
import com.comicanything.reader.data.repository.DriveConnectionRepository
import com.comicanything.reader.data.repository.DriveLibraryRepository
import com.comicanything.reader.data.repository.ReaderSettingsRepository
import com.comicanything.reader.data.repository.ReadingProgressRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Brightness and rotation lock are remembered from one reading session to the next. */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderComfortSettingsTest {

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
            ioDispatcher = Dispatchers.Unconfined,
            progressRepo = progressRepo,
            connectionRepo = connectionRepo,
            driveLibraryRepo = { driveLibraryRepo },
            settingsRepo = { settingsRepo }
        )
    }

    private fun kotlinx.coroutines.test.TestScope.restarted(): ReaderViewModel {
        val viewModel = viewModel()
        viewModel.loadReaderSettings()
        advanceUntilIdle()
        return viewModel
    }

    @Test
    fun `rotation is free until it is locked, and the choice is remembered`() = runTest {
        val viewModel = viewModel()
        assertEquals(false, viewModel.uiState.value.lockRotation)

        viewModel.toggleRotationLock()

        assertEquals(true, restarted().uiState.value.lockRotation)
    }

    @Test
    fun `brightness follows the phone until it is changed`() = runTest {
        assertEquals(SYSTEM_BRIGHTNESS, restarted().uiState.value.brightness)
    }

    @Test
    fun `a chosen brightness is still there next time`() = runTest {
        val viewModel = viewModel()

        viewModel.setBrightness(0.3f)
        viewModel.saveBrightness()

        assertEquals(0.3f, restarted().uiState.value.brightness)
    }

    @Test
    fun `brightness stays within what a screen can show, and never goes fully dark`() {
        val viewModel = viewModel()

        viewModel.setBrightness(7f)
        assertEquals(1f, viewModel.uiState.value.brightness)

        viewModel.setBrightness(-3f)
        assertEquals(0.01f, viewModel.uiState.value.brightness)
    }

    @Test
    fun `going back to the phone's brightness is remembered too`() = runTest {
        val viewModel = viewModel()
        viewModel.setBrightness(0.3f)
        viewModel.saveBrightness()

        viewModel.useSystemBrightness()

        assertEquals(SYSTEM_BRIGHTNESS, restarted().uiState.value.brightness)
    }
}
