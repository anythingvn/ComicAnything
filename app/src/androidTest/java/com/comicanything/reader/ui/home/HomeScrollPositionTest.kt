package com.comicanything.reader.ui.home

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.platform.app.InstrumentationRegistry
import com.comicanything.reader.data.repository.DriveDownloadStore
import com.comicanything.reader.data.repository.DriveEntry
import com.comicanything.reader.data.repository.LocalFileRepository
import com.comicanything.reader.data.repository.ReadingProgress
import com.comicanything.reader.data.repository.ReadingProgressRepository
import com.comicanything.reader.ui.createMainThreadComposeRule
import com.comicanything.reader.ui.reader.ReaderViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A list the user has scrolled down stays there after they look at something else and come back. */
class HomeScrollPositionTest {

    @get:Rule
    val composeTestRule = createMainThreadComposeRule()

    private val application =
        InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application

    private val home = HomeScreenState()

    // False stands in for the reader covering the home screen.
    private var showHome by mutableStateOf(true)

    private fun emptyDir(name: String) =
        File(application.cacheDir, "$name-${System.nanoTime()}").apply { mkdirs() }

    private fun show(viewModel: ReaderViewModel, tab: Int) {
        home.selectedTab = tab
        composeTestRule.setContent {
            if (showHome) {
                HomeScreen(
                    viewModel = viewModel,
                    homeScreenState = home,
                    onOpenComic = {},
                    onRequestPermission = {},
                    onConnectDrive = {},
                    onDisconnectDrive = {},
                    onSwitchDriveAccount = {}
                )
            }
        }
    }

    private fun waitForText(text: String) {
        composeTestRule.waitUntil(timeoutMillis = 10_000) {
            runCatching { composeTestRule.onNodeWithText(text).assertExists() }.isSuccess
        }
    }

    // The list is the last scrollable thing on every tab (Recent has a row of filters above it).
    private fun scrollListTo(index: Int, text: String) {
        composeTestRule.onAllNodes(hasScrollToNodeAction()).onLast().performScrollToIndex(index)
        // The scroll is a queued coroutine; the test dispatcher only runs it when time moves on.
        // (performScrollToNode waits for it without moving time, and never returns.)
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText(text).assertIsDisplayed()
    }

    private fun switchToTabAndBack(other: Int) {
        val original = home.selectedTab
        selectTab(other)
        selectTab(original)
    }

    private fun selectTab(tab: Int) {
        composeTestRule.runOnUiThread { home.selectedTab = tab }
        composeTestRule.waitForIdle()
        // Lets what the tab starts on arrival (Downloaded rescans the disk) actually start.
        composeTestRule.mainClock.advanceTimeByFrame()
        composeTestRule.waitForIdle()
    }

    private fun storageViewModel(): ReaderViewModel {
        val folder = emptyDir("scroll-storage")
        (1..60).forEach { File(folder, "Folder %02d".format(it)).mkdirs() }
        val viewModel = ReaderViewModel(application, localRepo = LocalFileRepository(rootPath = folder.absolutePath))
        composeTestRule.runOnUiThread {
            viewModel.setPermissionGranted(true)
            viewModel.navigateLocalFolder(folder.absolutePath, "Test folder")
        }
        return viewModel
    }

    @Test
    fun storageFolderKeepsItsPlaceAfterSwitchingTabs() {
        show(storageViewModel(), tab = 3)
        waitForText("Folder 01")
        scrollListTo(49, "Folder 50")

        switchToTabAndBack(other = 0)

        composeTestRule.onNodeWithText("Folder 50").assertIsDisplayed()
    }

    @Test
    fun storageFolderKeepsItsPlaceAfterReadingAComic() {
        show(storageViewModel(), tab = 3)
        waitForText("Folder 01")
        scrollListTo(49, "Folder 50")

        composeTestRule.runOnUiThread { showHome = false }
        composeTestRule.waitForIdle()
        composeTestRule.runOnUiThread { showHome = true }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText("Folder 50").assertIsDisplayed()
    }

    @Test
    fun driveFolderKeepsItsPlaceAfterSwitchingTabs() {
        val viewModel = ReaderViewModel(
            application,
            driveAccessToken = { "test-token" },
            fetchDriveFolderContents = { _, _ ->
                (1..60).map { DriveEntry.Folder("id$it", "Series %02d".format(it)) }
            }
        )
        composeTestRule.runOnUiThread {
            viewModel.onDriveAuthorized(null)
            viewModel.navigateToLinkedFolderInJumpTab("shelf", "Shelf")
        }
        show(viewModel, tab = 1)
        waitForText("Series 01")
        scrollListTo(49, "Series 50")

        switchToTabAndBack(other = 0)

        composeTestRule.onNodeWithText("Series 50").assertIsDisplayed()
    }

    @Test
    fun downloadedFolderStaysOpenAndKeepsItsPlaceAfterSwitchingTabs() {
        val downloads = emptyDir("scroll-downloads")
        val series = File(downloads, "My series").apply { mkdirs() }
        (1..60).forEach { File(series, "Book %02d.cbz".format(it)).writeText("x") }
        val viewModel = ReaderViewModel(application, driveDownloadStore = { DriveDownloadStore(downloads) })
        show(viewModel, tab = 2)
        waitForText("My series")
        composeTestRule.onNodeWithText("My series").performClick()
        composeTestRule.waitForIdle()
        // Files come back in whatever order the disk lists them, so pick one off the screen.
        val farDown = viewModel.uiState.value.downloadedComics[50].title
        scrollListTo(50, farDown)

        switchToTabAndBack(other = 0)
        composeTestRule.waitUntil(timeoutMillis = 10_000) { !viewModel.uiState.value.isLoadingDownloadedFiles }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithText(farDown).assertIsDisplayed()
    }

    @Test
    fun recentListKeepsItsPlaceAfterSwitchingTabs() {
        val folder = emptyDir("scroll-recent")
        (1..40).forEach { File(folder, "Comic %02d.cbz".format(it)).writeText("x") }
        val localRepo = LocalFileRepository(rootPath = folder.absolutePath)
        val progressRepo = ReadingProgressRepository(
            PreferenceDataStoreFactory.create { File(emptyDir("scroll-progress"), "progress.preferences_pb") }
        )
        runBlocking {
            localRepo.scanStorageDirectories().sortedBy { it.title }.forEachIndexed { index, comic ->
                progressRepo.save(comic.id, ReadingProgress(2, 10, 0.2f, 1_000L - index, false))
            }
        }
        val viewModel = ReaderViewModel(application, localRepo = localRepo, progressRepo = progressRepo)
        composeTestRule.runOnUiThread { viewModel.setPermissionGranted(true) }
        show(viewModel, tab = 0)
        waitForText("Comic 01.cbz")
        scrollListTo(8, "Comic 09.cbz")

        switchToTabAndBack(other = 2)

        composeTestRule.onNodeWithText("Comic 09.cbz").assertIsDisplayed()
    }
}
