package com.comicanything.reader.ui.reader

import android.app.Application
import android.graphics.Bitmap
import android.os.Environment
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.comicanything.reader.data.backup.Backup
import com.comicanything.reader.data.backup.decodeBackup
import com.comicanything.reader.data.backup.encodeBackup
import com.comicanything.reader.data.backup.mergeProgress
import androidx.lifecycle.viewModelScope
import com.comicanything.reader.data.epub.EpubBook
import com.comicanything.reader.data.epub.extractEpub
import com.comicanything.reader.data.model.ColorFilterMode
import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.model.ReadingMode
import com.comicanything.reader.data.pagesource.ComicPageSource
import com.comicanything.reader.data.pagesource.PageBitmapCache
import com.comicanything.reader.data.pagesource.PageDecodeException
import com.comicanything.reader.data.pagesource.UnsupportedFormatException
import com.comicanything.reader.data.pagesource.createPageSource
import com.comicanything.reader.data.pagesource.cropWhiteMargins
import com.comicanything.reader.data.pagesource.decodeThumbnail
import com.comicanything.reader.data.repository.DriveConnectionHint
import com.comicanything.reader.data.repository.DriveConnectionRepository
import com.comicanything.reader.data.repository.DriveDownloadStore
import com.comicanything.reader.data.repository.DriveEntry
import com.comicanything.reader.data.repository.DriveLibraryEntry
import com.comicanything.reader.data.repository.DriveLibraryRepository
import com.comicanything.reader.data.repository.DriveSearchHit
import com.comicanything.reader.data.repository.GoogleDriveRepository
import com.comicanything.reader.data.repository.LocalEntry
import com.comicanything.reader.data.repository.LocalFileRepository
import com.comicanything.reader.data.repository.ReaderSettings
import com.comicanything.reader.data.repository.ReaderSettingsRepository
import com.comicanything.reader.data.repository.ReadingProgress
import com.comicanything.reader.data.repository.ReadingProgressRepository
import com.comicanything.reader.data.repository.SavedDriveLink
import com.comicanything.reader.data.repository.SavedDriveLinkRepository
import com.comicanything.reader.data.repository.resolveComicFile
import com.comicanything.reader.service.DefaultDriveDownloadCoordinator
import com.comicanything.reader.service.DriveDownloadCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicReference

data class DriveBreadcrumb(val folderId: String, val name: String)
data class LocalBreadcrumb(val path: String, val name: String)

data class ReaderUiState(
    val libraryComics: List<ComicItem> = emptyList(),
    // The Go to Folder tab's Drive browsing session -- covers a pasted link/ID, a favorited or
    // recent folder, AND the pinned "My Drive" entry (navigated to via
    // navigateToLinkedFolderInJumpTab("root", "My Drive")). This used to be one of TWO parallel
    // sessions (this one, plus a separate drive*-prefixed session dedicated to a now-removed
    // Google Drive tab permanently anchored at My Drive) -- with only one Drive-browsing surface
    // left in the app, that duplication no longer earns its keep.
    val jumpToBreadcrumbs: List<DriveBreadcrumb> = emptyList(),
    val jumpToEntries: List<DriveEntry> = emptyList(),
    val jumpToError: String? = null,
    val isLoadingJumpTo: Boolean = false,
    val jumpToSearchResults: List<DriveSearchHit>? = null,
    val isSearchingJumpToTree: Boolean = false,
    val jumpToSearchError: String? = null,
    // The user's favorited Drive folders -- see SavedDriveLinkRepository's doc comment.
    // Independent of jumpToBreadcrumbs/jumpToEntries (which track wherever the user currently
    // is), this is the persisted list shown before any link has been pasted yet.
    val savedDriveLinks: List<SavedDriveLink> = emptyList(),
    val localEntries: List<LocalEntry> = emptyList(),
    val localBreadcrumbs: List<LocalBreadcrumb> = emptyList(),
    val localSearchResults: List<LocalEntry>? = null,
    val isSearchingLocalTree: Boolean = false,
    val isLoadingLocalFolder: Boolean = false,
    val activeComic: ComicItem? = null,
    // What follows activeComic in its folder, once it's been looked up. Null when it's the last.
    val nextComic: ComicItem? = null,
    // Saved progress by comic id, for the file lists to mark what has been read.
    val readingProgress: Map<String, ReadingProgress> = emptyMap(),
    // How the last backup or restore went, for the dialog that started it.
    val backupMessage: String? = null,
    val currentPage: Int = 1,
    val totalPages: Int = 48,
    val readingMode: ReadingMode = ReadingMode.LTR,
    val filterMode: ColorFilterMode = ColorFilterMode.AMOLED_BLACK,
    val autoCropMargins: Boolean = true,
    // Home screen's Continue Reading (Recent) tab grid-vs-list toggle. Lives here alongside the
    // other simple global preferences (readingMode/filterMode/autoCropMargins) rather than as
    // local Compose state in HomeScreenState, specifically so it persists across app restarts the
    // same way they do.
    val isGridLayout: Boolean = true,
    val volumeKeysTurnPages: Boolean = true,
    val brightness: Float = SYSTEM_BRIGHTNESS,
    val lockRotation: Boolean = false,
    val isControlsVisible: Boolean = true,
    // Mirrors activeComic.isFavorite. ComicItem is mutated in place, which Compose can't see, so
    // the bookmark icon is drawn from this.
    val isActiveComicFavorite: Boolean = false,
    val hasStoragePermission: Boolean = false,
    val isScanningLocal: Boolean = false,
    val currentPageBitmap: Bitmap? = null,
    val pageLoadError: String? = null,
    val isPageLoading: Boolean = false,
    val pageSourceGeneration: Int = 0,
    val isDriveConnected: Boolean = false,
    val driveAccountEmail: String? = null,
    // Set only by an explicit, user-initiated connect/switch-account attempt that failed (see
    // onDriveConnectFailed's doc comment) -- never by the silent background re-check, which must
    // stay invisible to the user. Cleared on the next successful connect.
    val driveAuthError: String? = null,
    val epubBook: EpubBook? = null,
    // Drive file ids currently mid-download (either a single-file "download for offline reading"
    // tap, or one being processed as part of a folder batch) -- drives the spinner shown in place
    // of the download/delete icon on that row.
    val driveDownloadingIds: Set<String> = emptySet(),
    // Drive file ids known to have a downloaded copy on disk (see DriveDownloadStore), updated by
    // this session's own downloadDriveComic/downloadDriveFolder/deleteDriveComicCache/
    // clearDriveCache calls -- drives whether a row shows the download icon or the delete icon.
    // Also reconciled against the filesystem every time a folder's entries load (see
    // DriveDownloadCoordinator.refreshCachedStatus), since a file downloaded in an EARLIER app
    // process would otherwise look undownloaded until re-tapped -- this coordinator instance has
    // no memory of that process's downloads, only of what's actually still on disk.
    val driveCachedIds: Set<String> = emptySet(),
    // Folder ids currently running a "download everything directly in this folder" batch.
    val driveDownloadingFolderIds: Set<String> = emptySet(),
    // Backs the Go to Folder tab's "Downloaded" management view -- every file DriveDownloadStore
    // finds on disk right now, across every folder, rebuilt fresh each time that view is opened
    // (see showDownloadedFiles) rather than kept live, since it's a deliberate "check what I have"
    // action rather than something the rest of the UI needs to react to continuously.
    val downloadedComics: List<ComicItem> = emptyList(),
    val isLoadingDownloadedFiles: Boolean = false
)

sealed interface PageLoadState {
    data object Loading : PageLoadState
    data class Loaded(val bitmap: Bitmap) : PageLoadState
    data object Failed : PageLoadState
}

sealed interface CoverLoadState {
    data object Loading : CoverLoadState
    data class Loaded(val bitmap: Bitmap) : CoverLoadState
    data object Unavailable : CoverLoadState
}

class ReaderViewModel @JvmOverloads constructor(
    application: Application,
    private val localRepo: LocalFileRepository = LocalFileRepository(),
    private val driveRepo: GoogleDriveRepository = GoogleDriveRepository(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val progressRepo: ReadingProgressRepository = ReadingProgressRepository(application),
    private val connectionRepo: DriveConnectionRepository = DriveConnectionRepository(application),
    // Lazy supplier for the same reason as settingsRepo/driveDownloadStore below: a plain
    // `= SavedDriveLinkRepository(application)` default would construct eagerly at every
    // ReaderViewModel construction, touching Context.getApplicationContext() (throws "not mocked"
    // in plain JVM unit tests) even for the ~70 existing test cases that never touch saved Drive
    // links at all. Wrapping it as a supplier defers that construction to actual use.
    private val savedDriveLinkRepo: () -> SavedDriveLinkRepository = { SavedDriveLinkRepository(application) },
    private val thumbnailDecoder: suspend (ComicItem) -> Bitmap? = ::decodeThumbnail,
    private val epubExtractor: suspend (File, File) -> EpubBook? = ::extractEpub,
    private val epubCacheRoot: () -> File = { File(application.cacheDir, "epub_temp") },
    private val cbrCacheRoot: () -> File = { File(application.cacheDir, "cbr_temp") },
    // A plain (non-lambda) default pointing straight at Environment.getExternalStoragePublicDirectory
    // would construct eagerly at every ReaderViewModel construction (Kotlin evaluates constructor
    // parameter defaults unconditionally when the caller omits the argument), immediately touching
    // an Android stub-jar method that throws "not mocked" in plain JVM unit tests, exactly like the
    // progressRepo/connectionRepo hazard documented in ReaderViewModelTest. Wrapping it as a
    // `() -> DriveDownloadStore` supplier, matching the existing epubCacheRoot/cbrCacheRoot pattern,
    // defers that construction to actual use. Downloads land in the device's public Downloads
    // folder (Download/ComicAnything/<folder>) rather than app-private storage, so they survive
    // app updates/reinstalls and are visible to the user outside the app -- see
    // DriveDownloadStore's doc comment for why there's no size cap here unlike the old cache.
    private val driveDownloadStore: () -> DriveDownloadStore = {
        DriveDownloadStore(File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "ComicAnything"))
    },
    // Lazy supplier for the same reason as driveDownloadStore above: a plain
    // `= ReaderSettingsRepository(application)` default would construct eagerly at every
    // ReaderViewModel construction, touching Context.getApplicationContext() (throws "not
    // mocked" in plain JVM unit tests) even for the ~50 existing test cases that never touch
    // reader settings at all. Wrapping it as a supplier defers that construction to actual use.
    private val settingsRepo: () -> ReaderSettingsRepository = { ReaderSettingsRepository(application) },
    // Lazy supplier for the same reason as settingsRepo above. Remembers the title/format/cover of
    // every Drive comic that's actually been opened, so it can be redisplayed in Recent later --
    // see [DriveLibraryRepository]'s doc comment for why local comics don't need this.
    private val driveLibraryRepo: () -> DriveLibraryRepository = { DriveLibraryRepository(application) },
    // Backing state for the token-push mechanism (see [updateDriveAccessToken]), boxed in an
    // AtomicReference rather than exposed as a plain `var` property. A plain
    // `private var pushedDriveAccessToken: String? = null` constructor parameter was tried first,
    // with `driveAccessToken`'s default reading it directly -- but a primary-constructor
    // parameter default that references an EARLIER parameter by name captures that parameter's
    // construction-time VALUE (a local in the constructor's initialization scope), not a live
    // read of the resulting property, so updateDriveAccessToken()'s later reassignment was
    // invisible to the captured lambda (confirmed via a failing test: pushedDriveAccessToken read
    // "real-token" directly while driveAccessToken() still returned null). Boxing the mutable
    // state in a stable object sidesteps this: `pushedDriveAccessToken` itself is a `val` (the
    // AtomicReference instance never changes, so its capture is unambiguous), and mutation
    // happens through `.set()`/`.get()` on that object's own internal state instead.
    private val pushedDriveAccessToken: AtomicReference<String?> = AtomicReference(null),
    // Defaults to reading `pushedDriveAccessToken` above rather than closing over anything
    // Activity-owned. MainActivity used to pass `driveAccessToken = { lastAccessToken }`, a
    // closure capturing `this@MainActivity` directly -- that kept a possibly-destroyed Activity
    // instance reachable from this retained ViewModel, and if the Activity WAS recreated, the
    // closure kept reading the OLD (dead) instance's field forever, going permanently stale.
    // MainActivity now instead PUSHES fresh tokens in via [updateDriveAccessToken] at the moment
    // it obtains them. The parameter itself is kept (rather than removed) since it's still useful
    // for direct test injection -- a test passing `driveAccessToken = { "token" }` or `{ null }`
    // explicitly overrides the whole lambda, bypassing `pushedDriveAccessToken` entirely.
    private val driveAccessToken: () -> String? = { pushedDriveAccessToken.get() },
    // The LOCAL short-circuit is duplicated here (matching resolveComicFile's own LOCAL check)
    // so that a LOCAL comic open never invokes `storeProvider()` at all -- preserving the same
    // "never touches a lazy resource it doesn't need" guarantee cbrCacheRoot already has for
    // non-CBR formats. Calling resolveComicFile(comic, storeProvider(), ...) unconditionally would
    // defeat driveDownloadStore's laziness, since Kotlin evaluates function arguments (including
    // storeProvider()) before the callee runs, regardless of what branch resolveComicFile takes
    // internally.
    private val comicFileResolver: suspend (ComicItem, () -> DriveDownloadStore, () -> String?) -> File =
        { comic, storeProvider, token ->
            if (comic.source == ComicSource.LOCAL) {
                File(comic.pathOrUrl)
            } else {
                resolveComicFile(comic, storeProvider(), driveRepo::downloadFile, token)
            }
        },
    private val fetchDriveFolderContents: suspend (String, String) -> List<DriveEntry> = driveRepo::fetchFolderContents,
    // A plain `driveRepo::searchTree` bound reference doesn't work here: searchTree's full
    // signature carries two trailing parameters with defaults (maxDepth, fetchFolder), and Kotlin
    // won't bind a method reference to a narrower functional type by dropping them. Wrapping in an
    // explicit lambda sidesteps that -- the maxDepth/fetchFolder defaults still apply underneath.
    private val searchDriveFolderTree: suspend (String, String, String) -> List<DriveSearchHit> =
        { folderId, query, token -> driveRepo.searchTree(folderId, query, token) },
    private val searchLocalFolderTree: suspend (String, String) -> List<LocalEntry> = localRepo::searchTree,
    private val cropPage: (Bitmap) -> Bitmap = { it.cropWhiteMargins() },
    // Opens a comic that can be read straight from Drive; null means it has to be downloaded.
    // MainActivity supplies the real one, since it needs a Context.
    private val openDriveStream: (ComicItem, () -> DriveDownloadStore, () -> String?) -> ComicPageSource? =
        { _, _, _ -> null },
    // Null (the default every existing test above still gets, since none of them pass this
    // parameter) means "build the default viewModelScope-backed coordinator below" -- that default
    // can't live directly in THIS parameter list since it needs `viewModelScope`, an extension
    // property on `this`, which isn't available yet while primary-constructor parameter defaults
    // are being evaluated (this@ReaderViewModel doesn't exist as a usable receiver until the
    // AndroidViewModel(application) superclass call below completes). MainActivity's factory
    // instead passes a real ServiceBoundDriveDownloadCoordinator here, which runs downloads on
    // DriveDownloadService's own scope (independent of this ViewModel/Activity) so they can keep
    // going -- with a visible progress notification -- after the app is backgrounded or this
    // ViewModel is destroyed.
    driveDownloadCoordinatorOverride: DriveDownloadCoordinator? = null
) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private val driveDownloadCoordinator: DriveDownloadCoordinator = driveDownloadCoordinatorOverride
        ?: DefaultDriveDownloadCoordinator(
            scope = viewModelScope,
            driveDownloadStore = driveDownloadStore,
            driveAccessToken = driveAccessToken,
            comicFileResolver = comicFileResolver,
            fetchFolderContents = fetchDriveFolderContents
        )

    init {
        // Mirrors driveDownloadCoordinator's own state into the matching driveDownloadingIds/
        // driveCachedIds/driveDownloadingFolderIds fields above -- kept as separate ReaderUiState
        // fields (rather than exposing DriveDownloadState directly) so HomeScreen's existing
        // contract doesn't change regardless of which coordinator is behind it.
        viewModelScope.launch {
            driveDownloadCoordinator.state.collect { s ->
                _uiState.value = _uiState.value.copy(
                    driveDownloadingIds = s.downloadingIds,
                    driveCachedIds = s.cachedIds,
                    driveDownloadingFolderIds = s.downloadingFolderIds
                )
            }
        }
    }

    private var pageCache: PageBitmapCache? = null
    private var debounceJob: Job? = null
    private var epubExtractedDir: File? = null
    private var localSearchJob: Job? = null
    private var jumpToSearchJob: Job? = null

    /**
     * Tracks the coroutine currently performing an `openComic`/`openEpubComic` open, so that
     * starting a new open can cancel any still-in-flight previous one. Without this, opening
     * comic A (slow extraction/decode), backing out, then quickly opening comic B could let A's
     * coroutine finish later and unconditionally overwrite B's already-applied state -- and for
     * EPUB specifically, two overlapping opens of the *same* comic id could race
     * `extractionDir.deleteRecursively()` against a still-in-progress extraction into that same
     * path. Cancellation alone isn't guaranteed to land before every suspension point, so result
     * application is additionally guarded by an `activeComic?.id` check (see [openComic] and
     * [openEpubComic]) as belt-and-suspenders.
     */
    private var activeOpenJob: Job? = null
    private val thumbnailCache = object : LinkedHashMap<String, Bitmap?>(THUMBNAIL_CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap?>) =
            size > THUMBNAIL_CACHE_SIZE
    }
    private val thumbnailMutex = Mutex()

    fun setPermissionGranted(granted: Boolean) {
        val wasGranted = _uiState.value.hasStoragePermission
        _uiState.value = _uiState.value.copy(hasStoragePermission = granted)
        if (granted && !wasGranted) {
            loadLocalLibrary()
        } else if (!granted && wasGranted) {
            _uiState.value = _uiState.value.copy(
                libraryComics = emptyList(),
                localEntries = emptyList(),
                localBreadcrumbs = emptyList()
            )
        }
    }

    fun refreshLibrary() {
        if (_uiState.value.hasStoragePermission) {
            loadLocalLibrary()
        }
    }

    fun loadLocalLibrary() {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isScanningLocal = true)
            val scanned = localRepo.scanStorageDirectories()
            val persisted = progressRepo.getAll()
            val merged = scanned.map { comic ->
                persisted[comic.id]?.let { progress ->
                    comic.apply {
                        currentPage = progress.currentPage
                        totalPages = progress.totalPages
                        progressPercentage = progress.progressPercentage
                        lastReadTimestamp = progress.lastReadTimestamp
                        isFavorite = progress.isFavorite
                    }
                } ?: comic
            }
            // Drive comics aren't found by scanning storage, so they're rediscovered from
            // driveLibraryRepo instead -- and only included once they actually have saved
            // progress (persisted[id] != null), i.e. once they've been opened at least once.
            // This keeps a downloaded-but-never-opened comic out of Recent, and means deleting
            // its cached file later has no effect here -- opening it again just re-streams from
            // Drive, exactly like any other Drive comic.
            val driveComics = driveLibraryRepo().getAll().mapNotNull { (id, entry) ->
                val progress = persisted[id] ?: return@mapNotNull null
                ComicItem(
                    id = id,
                    title = entry.title,
                    pathOrUrl = entry.pathOrUrl,
                    source = ComicSource.GOOGLE_DRIVE,
                    format = entry.format,
                    coverUrl = entry.coverUrl,
                    folderName = entry.folderName,
                    currentPage = progress.currentPage,
                    totalPages = progress.totalPages,
                    progressPercentage = progress.progressPercentage,
                    lastReadTimestamp = progress.lastReadTimestamp,
                    isFavorite = progress.isFavorite
                )
            }
            _uiState.value = _uiState.value.copy(
                libraryComics = merged + driveComics,
                readingProgress = persisted,
                isScanningLocal = false
            )
        }
    }

    /** The contents of a backup file for everything saved now. */
    suspend fun createBackup(): String = encodeBackup(
        Backup(
            progress = progressRepo.getAll(),
            driveComics = driveLibraryRepo().getAll(),
            favoriteFolders = savedDriveLinkRepo().getAll(),
            settings = settingsRepo().get()
        )
    )

    /** Adds what [text] holds to what is saved now. Returns false if it isn't a backup. */
    suspend fun restoreBackup(text: String): Boolean {
        val backup = decodeBackup(text) ?: return false
        progressRepo.saveAll(mergeProgress(progressRepo.getAll(), backup.progress))
        driveLibraryRepo().saveAll(backup.driveComics - driveLibraryRepo().getAll().keys)
        val folders = savedDriveLinkRepo().getAll().map { it.folderId }.toSet()
        backup.favoriteFolders.filterNot { it.folderId in folders }.forEach {
            savedDriveLinkRepo().setFavorite(it.folderId, true, it.customName)
        }
        backup.settings?.let { settingsRepo().save(it) }

        loadReaderSettings()
        loadReadingProgress()
        loadSavedDriveLinks()
        refreshLibrary()
        return true
    }

    fun exportBackup(destination: Uri) {
        viewModelScope.launch {
            val contents = createBackup()
            val saved = withContext(ioDispatcher) {
                runCatching {
                    // "wt" empties a file being written over, so none of its old contents remain.
                    getApplication<Application>().contentResolver.openOutputStream(destination, "wt")!!.use {
                        it.write(contents.toByteArray())
                    }
                }.isSuccess
            }
            showBackupMessage(if (saved) "Backup saved" else "Couldn't save the backup")
        }
    }

    fun importBackup(source: Uri) {
        viewModelScope.launch {
            val contents = withContext(ioDispatcher) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(source)!!.use {
                        it.readBytes().decodeToString()
                    }
                }.getOrNull()
            }
            val message = when {
                contents == null -> "Couldn't read that file"
                restoreBackup(contents) -> "Backup restored"
                else -> "That file isn't a ComicAnything backup"
            }
            showBackupMessage(message)
        }
    }

    fun showBackupMessage(message: String?) {
        _uiState.value = _uiState.value.copy(backupMessage = message)
    }

    /** Folder listings need this even before storage permission lets the library be scanned. */
    fun loadReadingProgress() {
        viewModelScope.launch {
            val saved = progressRepo.getAll()
            _uiState.value = _uiState.value.copy(readingProgress = saved)
        }
    }

    /**
     * Stamps [folderName] onto every comic file in this listing -- DriveEntry.ComicFile's own
     * comic has no idea what folder it was just listed in (GoogleDriveRepository only knows the
     * folder's id, not its display name), but the caller fetching this listing always does, via
     * the current breadcrumb. Used to pick the Download/ComicAnything/<folderName> destination
     * subfolder when a comic is downloaded, whether now or lazily much later from Recent.
     */
    private fun List<DriveEntry>.stampFolderName(folderName: String): List<DriveEntry> = map { entry ->
        if (entry is DriveEntry.ComicFile) DriveEntry.ComicFile(entry.comic.copy(folderName = folderName)) else entry
    }

    /**
     * Reconciles the coordinator's cachedIds against what's actually on disk for [entries]' comic
     * files -- see [DriveDownloadCoordinator.refreshCachedStatus] for why this is needed (its
     * cachedIds only remembers downloads from THIS app process, so a relaunch otherwise makes
     * every already-downloaded comic look undownloaded until re-tapped). Runs the disk check on
     * ioDispatcher since it's synchronous file I/O, not a suspend function.
     *
     * Best-effort: this is a nice-to-have reconciliation, not core to displaying the folder, so
     * any failure (e.g. storage briefly unavailable) is swallowed here rather than surfacing as a
     * jumpToError that would hide the folder listing this call is layered on top of.
     */
    private suspend fun refreshCachedStatus(entries: List<DriveEntry>) {
        val comics = entries.filterIsInstance<DriveEntry.ComicFile>().map { it.comic }
        if (comics.isEmpty()) return
        try {
            withContext(ioDispatcher) {
                driveDownloadCoordinator.refreshCachedStatus(comics)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // See doc comment above -- deliberately not surfaced.
        }
    }

    /** Downloads [comic] into the Drive cache ahead of time, without opening the reader. A no-op if it's already cached or already downloading. Delegates to [driveDownloadCoordinator], which does the actual work and reports back through the state mirrored in the `init` block above. */
    fun downloadDriveComic(comic: ComicItem) {
        driveDownloadCoordinator.enqueueComic(comic)
    }

    /** Removes [comic]'s downloaded file, if any, so it no longer counts toward the Drive downloads. Available any time, independent of read progress. */
    fun deleteDriveComicCache(comic: ComicItem) {
        driveDownloadCoordinator.deleteCache(comic)
    }

    /** Downloads every comic file directly inside [folderId] (not recursing into subfolders) sequentially, skipping ones already downloaded. [folderName] is stamped onto each so they land in Download/ComicAnything/<folderName>. A no-op if this folder's batch is already running. */
    fun downloadDriveFolder(folderId: String, folderName: String) {
        driveDownloadCoordinator.enqueueFolder(folderId, folderName)
    }

    /** Clears every Drive file currently cached on disk. */
    fun clearDriveCache() {
        driveDownloadCoordinator.clearCache()
    }

    /**
     * (Re-)scans disk for every downloaded file across every folder, backing the Downloaded tab --
     * a deliberate point-in-time check rather than something kept continuously live, called fresh
     * every time that tab is selected (see DownloadedTabContent's LaunchedEffect) so
     * downloading/deleting elsewhere in the app while some other tab is showing won't retroactively
     * update it until the Downloaded tab is revisited.
     */
    fun showDownloadedFiles() {
        _uiState.value = _uiState.value.copy(isLoadingDownloadedFiles = true)
        viewModelScope.launch {
            val comics = withContext(ioDispatcher) {
                driveDownloadStore().listAll().map { downloaded ->
                    ComicItem(
                        // Derived from the file's own path rather than a real Drive file id --
                        // this view is built from what's on disk (DriveDownloadStore.listAll), not
                        // from Drive API listings, so no such id is available for a comic that was
                        // batch-downloaded via "Download all files" and never individually opened.
                        // Stable across rescans since the path doesn't change, which is all
                        // reading progress/persistence needs.
                        id = downloaded.file.absolutePath.hashCode().toString(),
                        title = downloaded.title,
                        pathOrUrl = downloaded.file.absolutePath,
                        source = ComicSource.LOCAL,
                        format = formatForFileName(downloaded.title),
                        folderName = downloaded.folderName
                    )
                }
            }
            _uiState.value = _uiState.value.copy(downloadedComics = comics, isLoadingDownloadedFiles = false)
        }
    }

    /** Deletes [comic]'s file from disk and removes it from the currently-open Downloaded view's own list. */
    fun deleteDownloadedComic(comic: ComicItem) {
        driveDownloadCoordinator.deleteCache(comic)
        _uiState.value = _uiState.value.copy(downloadedComics = _uiState.value.downloadedComics.filterNot { it.id == comic.id })
    }

    private fun formatForFileName(name: String): ComicFormat = when {
        name.endsWith(".cbz", ignoreCase = true) -> ComicFormat.CBZ
        name.endsWith(".cbr", ignoreCase = true) -> ComicFormat.CBR
        name.endsWith(".epub", ignoreCase = true) -> ComicFormat.EPUB
        else -> ComicFormat.PDF
    }

    // -- "Jump to Folder" tab: the app's one Drive browsing session (see
    // ReaderUiState.jumpToBreadcrumbs' doc comment).

    /**
     * Starts a fresh browsing session at the pasted folder, discarding whatever breadcrumb trail
     * was there before -- pasting a new link is a deliberate "start over here" action, unlike
     * [navigateJumpToFolder] which descends from wherever the user already is.
     */
    fun navigateToLinkedFolderInJumpTab(folderUrlOrId: String, displayName: String? = null) {
        val folderId = driveRepo.extractFolderId(folderUrlOrId)
        clearJumpToSearch()
        _uiState.value = _uiState.value.copy(jumpToBreadcrumbs = listOf(DriveBreadcrumb(folderId, displayName ?: folderId)))
        fetchCurrentJumpToFolder()
    }

    fun loadSavedDriveLinks() {
        viewModelScope.launch {
            // The suspending call is resolved to a local BEFORE building the .copy() -- calling
            // `_uiState.value.copy(savedDriveLinks = savedDriveLinkRepo().getAll())` directly reads
            // `_uiState.value` (the copy receiver) BEFORE the suspend argument runs, per Kotlin's
            // left-to-right evaluation order. If ANY other coroutine updates `_uiState.value` while
            // this call is suspended awaiting the DataStore read (confirmed on-device: this races
            // against onResume()'s permission check on cold start, since this is launched from
            // onCreate() before permission state is known), resuming here would overwrite that
            // update with the stale pre-suspension snapshot -- reintroducing the exact
            // "settings/permission silently revert" bug this session fixed elsewhere.
            val links = savedDriveLinkRepo().getAll()
            _uiState.value = _uiState.value.copy(savedDriveLinks = links)
        }
    }

    /** Stars or un-stars [folderId], creating a saved entry for it first if it doesn't have one yet (e.g. favoriting a folder immediately after jumping to it). [customName] is only applied when non-null -- un-starring an entry doesn't clear its name. Shared by both the Google Drive tab and the Jump to Folder tab -- favorites aren't scoped to whichever tab a folder was found through. */
    fun setFolderFavorite(folderId: String, isFavorite: Boolean, customName: String? = null) {
        // Synchronous -- see navigateToLinkedFolderInJumpTab's comment above.
        runBlocking(ioDispatcher) {
            val repo = savedDriveLinkRepo()
            repo.setFavorite(folderId, isFavorite, customName)
            _uiState.value = _uiState.value.copy(savedDriveLinks = repo.getAll())
        }
    }

    fun removeSavedDriveLink(folderId: String) {
        // Synchronous -- see navigateToLinkedFolderInJumpTab's comment above.
        runBlocking(ioDispatcher) {
            val repo = savedDriveLinkRepo()
            repo.remove(folderId)
            _uiState.value = _uiState.value.copy(savedDriveLinks = repo.getAll())
        }
    }

    fun navigateJumpToFolder(folderId: String, name: String) {
        _uiState.value = _uiState.value.copy(
            jumpToBreadcrumbs = _uiState.value.jumpToBreadcrumbs + DriveBreadcrumb(folderId, name)
        )
        fetchCurrentJumpToFolder()
    }

    fun navigateJumpToUp(toIndex: Int) {
        val breadcrumbs = _uiState.value.jumpToBreadcrumbs
        if (toIndex !in breadcrumbs.indices) return
        _uiState.value = _uiState.value.copy(jumpToBreadcrumbs = breadcrumbs.take(toIndex + 1))
        fetchCurrentJumpToFolder()
    }

    fun retryJumpToFolder() {
        fetchCurrentJumpToFolder()
    }

    private fun fetchCurrentJumpToFolder() {
        val current = _uiState.value.jumpToBreadcrumbs.lastOrNull() ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingJumpTo = true, jumpToError = null)
            val token = driveAccessToken()
            if (token == null) {
                _uiState.value = _uiState.value.copy(
                    isLoadingJumpTo = false,
                    jumpToError = "Connect your Google Drive to browse it"
                )
                return@launch
            }
            try {
                val entries = fetchDriveFolderContents(current.folderId, token).stampFolderName(current.name)
                refreshCachedStatus(entries)
                _uiState.value = _uiState.value.copy(jumpToEntries = entries, isLoadingJumpTo = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoadingJumpTo = false,
                    jumpToError = e.message ?: "Couldn't load this folder"
                )
            }
        }
    }

    fun searchJumpToTree(query: String) {
        jumpToSearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _uiState.value = _uiState.value.copy(jumpToSearchResults = null, jumpToSearchError = null, isSearchingJumpToTree = false)
            return
        }
        val current = _uiState.value.jumpToBreadcrumbs.lastOrNull() ?: return
        jumpToSearchJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSearchingJumpToTree = true, jumpToSearchError = null)
            val token = driveAccessToken()
            if (token == null) {
                _uiState.value = _uiState.value.copy(
                    isSearchingJumpToTree = false,
                    jumpToSearchResults = null,
                    jumpToSearchError = "Not connected to Google Drive"
                )
                return@launch
            }
            try {
                val results = searchDriveFolderTree(current.folderId, trimmed, token)
                _uiState.value = _uiState.value.copy(jumpToSearchResults = results, isSearchingJumpToTree = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isSearchingJumpToTree = false,
                    jumpToSearchResults = null,
                    jumpToSearchError = e.message ?: "Search failed -- try again"
                )
            }
        }
    }

    fun clearJumpToSearch() {
        jumpToSearchJob?.cancel()
        _uiState.value = _uiState.value.copy(jumpToSearchResults = null, jumpToSearchError = null, isSearchingJumpToTree = false)
    }

    /** Jumps straight to a folder found via [searchJumpToTree], replacing the breadcrumb trail. */
    fun navigateJumpToBreadcrumbs(breadcrumbs: List<DriveBreadcrumb>) {
        clearJumpToSearch()
        _uiState.value = _uiState.value.copy(jumpToBreadcrumbs = breadcrumbs)
        fetchCurrentJumpToFolder()
    }

    /** Returns the Jump to Folder tab to its starting state (the Favorites/Recent list) without touching the main Google Drive tab. */
    fun clearJumpToFolder() {
        clearJumpToSearch()
        _uiState.value = _uiState.value.copy(jumpToBreadcrumbs = emptyList(), jumpToEntries = emptyList(), jumpToError = null)
    }

    fun navigateLocalFolder(path: String, name: String) {
        _uiState.value = _uiState.value.copy(
            localBreadcrumbs = _uiState.value.localBreadcrumbs + LocalBreadcrumb(path, name)
        )
        fetchCurrentLocalFolder()
    }

    fun navigateLocalUp(toIndex: Int) {
        val breadcrumbs = _uiState.value.localBreadcrumbs
        if (toIndex !in breadcrumbs.indices) return
        _uiState.value = _uiState.value.copy(localBreadcrumbs = breadcrumbs.take(toIndex + 1))
        fetchCurrentLocalFolder()
    }

    private fun fetchCurrentLocalFolder() {
        val current = _uiState.value.localBreadcrumbs.lastOrNull() ?: return
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoadingLocalFolder = true)
            val entries = localRepo.listDirectory(current.path)
            _uiState.value = _uiState.value.copy(localEntries = entries, isLoadingLocalFolder = false)
        }
    }

    /**
     * Recursively searches the CURRENT local folder and everything beneath it for a folder or
     * file name containing [query], replacing [ReaderUiState.localSearchResults]. See
     * [searchDriveTree]'s doc for the debounce expectation -- a full recursive filesystem walk
     * per keystroke would be wasteful on a large storage tree.
     */
    fun searchLocalTree(query: String) {
        localSearchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _uiState.value = _uiState.value.copy(localSearchResults = null, isSearchingLocalTree = false)
            return
        }
        val current = _uiState.value.localBreadcrumbs.lastOrNull() ?: return
        localSearchJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSearchingLocalTree = true)
            val results = searchLocalFolderTree(current.path, trimmed)
            _uiState.value = _uiState.value.copy(localSearchResults = results, isSearchingLocalTree = false)
        }
    }

    fun clearLocalSearch() {
        localSearchJob?.cancel()
        _uiState.value = _uiState.value.copy(localSearchResults = null, isSearchingLocalTree = false)
    }

    /** Jumps straight to a folder found via [searchLocalTree], replacing the breadcrumb trail. */
    fun navigateLocalToBreadcrumbs(breadcrumbs: List<LocalBreadcrumb>) {
        clearLocalSearch()
        _uiState.value = _uiState.value.copy(localBreadcrumbs = breadcrumbs)
        fetchCurrentLocalFolder()
    }

    /**
     * Called by MainActivity every time it obtains a fresh Drive access token (interactive
     * consent success, silent re-check success, or explicit connect success), and with `null` on
     * disconnect. Replaces the old pull-based `driveAccessToken = { lastAccessToken }` closure
     * MainActivity used to pass at ViewModel construction, which captured the Activity instance
     * itself -- see [driveAccessToken]'s doc comment for the staleness/leak hazard that created.
     *
     * Also fixes the related cold-start race: `loadDriveConnectionState()` (a fast DataStore
     * read) and the slow Play Services silent-auth round-trip that actually produces a token run
     * concurrently on every onResume(); the fast one almost always finishes first, flipping
     * isDriveConnected = true before a real token exists yet, which previously left a stale
     * "Connect your Google Drive to browse it" jumpToError on screen for an already-connected user
     * with no automatic retry. Re-fetching here when a real token lands while that specific error
     * is still showing closes that gap automatically.
     */
    fun updateDriveAccessToken(token: String?) {
        pushedDriveAccessToken.set(token)
        // DefaultDriveDownloadCoordinator (the default above) reads pushedDriveAccessToken itself,
        // so this is a no-op for it -- but ServiceBoundDriveDownloadCoordinator has no access to
        // that AtomicReference (it isn't in the same process-local object graph the Service
        // reconstructs its own coordinator from), so it needs the fresh token pushed explicitly.
        driveDownloadCoordinator.updateAccessToken(token)
        if (token != null && _uiState.value.jumpToError != null && _uiState.value.jumpToBreadcrumbs.isNotEmpty()) {
            fetchCurrentJumpToFolder()
        }
    }

    fun loadDriveConnectionState() {
        viewModelScope.launch {
            val hint = connectionRepo.get()
            _uiState.value = _uiState.value.copy(
                isDriveConnected = hint.isConnected,
                driveAccountEmail = hint.accountEmail
            )
        }
    }

    fun onDriveAuthorized(accountEmail: String?) {
        // Clearing jumpToEntries/jumpToBreadcrumbs here matters for the account-switch path
        // (MainActivity.switchDriveAccount()): without it, browsing state from the PREVIOUS
        // account (a folder ID deep in someone else's Drive) would stick around and get
        // re-fetched against the NEW account's token, either erroring out or leaking a stale
        // view. A fresh connect already starts with empty breadcrumbs, so this is a no-op there.
        _uiState.value = _uiState.value.copy(
            isDriveConnected = true,
            driveAccountEmail = accountEmail,
            driveAuthError = null,
            jumpToEntries = emptyList(),
            jumpToBreadcrumbs = emptyList(),
            jumpToError = null
        )
        // Synchronous -- see persistReaderSettings()'s comment: connecting Drive and then
        // immediately navigating away must not abandon the write mid-flight, and NonCancellable
        // alone doesn't guarantee that against a killed process.
        runBlocking(ioDispatcher) {
            connectionRepo.save(DriveConnectionHint(isConnected = true, accountEmail = accountEmail))
        }
    }

    /** Silent background re-check (every onResume()) downgrading a stale "connected" state -- deliberately shows nothing to the user. See checkDriveAuthorizationSilently()'s comment for why this must stay invisible. */
    fun onDriveAuthorizationFailed() {
        _uiState.value = _uiState.value.copy(isDriveConnected = false, driveAccountEmail = null)
    }

    /** An explicit, user-initiated Connect/Switch-account attempt failed (Play Services returned an error, or the interactive consent intent itself failed) -- unlike onDriveAuthorizationFailed(), this DOES surface a message, since the user is actively watching for a result right now. */
    fun onDriveConnectFailed() {
        _uiState.value = _uiState.value.copy(
            isDriveConnected = false,
            driveAccountEmail = null,
            driveAuthError = "Couldn't connect to Google Drive. Please try again."
        )
    }

    fun onDriveSilentCheckSucceeded() {
        viewModelScope.launch {
            val hint = connectionRepo.get()
            if (hint.isConnected) {
                _uiState.value = _uiState.value.copy(isDriveConnected = true, driveAccountEmail = hint.accountEmail)
            }
            // If the persisted hint says disconnected, ignore this success. Play Services' grant is
            // still valid (clearToken() only clears the local token cache, it doesn't revoke the
            // grant server-side), so authorize() succeeding here does NOT mean the user wants to be
            // reconnected -- it just means Google still thinks the app has access. Silently
            // re-establishing "connected" from this signal would undo an explicit disconnectDrive()
            // on the very next app resume. Only an explicit Connect tap (onDriveAuthorized) may
            // establish a connected state; this method may only confirm one that already exists.
        }
    }

    fun disconnectDrive() {
        _uiState.value = _uiState.value.copy(
            isDriveConnected = false,
            driveAccountEmail = null,
            driveAuthError = null,
            jumpToEntries = emptyList(),
            jumpToBreadcrumbs = emptyList(),
            jumpToError = null
        )
        // Synchronous -- see persistReaderSettings()'s comment.
        runBlocking(ioDispatcher) {
            connectionRepo.save(DriveConnectionHint(isConnected = false, accountEmail = null))
        }
    }

    fun openComic(comic: ComicItem, startOverIfFinished: Boolean = false) {
        activeOpenJob?.cancel()
        if (comic.format == ComicFormat.EPUB) {
            openEpubComic(comic, startOverIfFinished)
            return
        }
        val (previousCache, previousExtractedDir) = capturePreviousComicResources()
        _uiState.value = _uiState.value.copy(
            activeComic = comic,
            nextComic = null,
            isActiveComicFavorite = comic.isFavorite,
            currentPage = comic.currentPage,
            totalPages = if (comic.totalPages > 0) comic.totalPages else 48,
            isControlsVisible = true,
            currentPageBitmap = null,
            pageLoadError = null,
            epubBook = null,
            pageSourceGeneration = _uiState.value.pageSourceGeneration + 1
        )
        activeOpenJob = viewModelScope.launch {
            closePreviousComicResources(previousCache, previousExtractedDir)
            restoreSavedProgress(comic, startOverIfFinished)
            val source = try {
                withTimeout(OPEN_TIMEOUT_MS) {
                    withContext(ioDispatcher) {
                        openDriveStream(comic, driveDownloadStore, driveAccessToken)
                            ?: createPageSource(comic, cbrCacheRoot, comicFileResolver(comic, driveDownloadStore, driveAccessToken))
                    }
                }
            } catch (e: UnsupportedFormatException) {
                // A newer open may have superseded this one while the page source was being
                // created -- only surface this error if this open is still the active one, so a
                // stale failure can't stomp a newer comic's already-applied state.
                if (_uiState.value.activeComic?.id == comic.id) {
                    _uiState.value = _uiState.value.copy(pageLoadError = "This format isn't supported yet")
                }
                return@launch
            } catch (e: TimeoutCancellationException) {
                // TimeoutCancellationException is itself a CancellationException, so it must be
                // caught ahead of the blanket CancellationException rethrow below or it would be
                // silently swallowed as if a newer open had just superseded this one, leaving the
                // UI stuck on its loading spinner forever. Confirmed on-device: opening a large
                // (100+MB) PDF freshly downloaded from Google Drive could hang indefinitely with
                // no feedback -- this timeout turns that into a recoverable error instead. Note
                // the underlying blocking call this races against (native PdfRenderer construction
                // in particular) isn't itself interruptible, so a genuinely stuck attempt leaks
                // its worker thread rather than truly stopping; the timeout's job here is only to
                // stop the UI from waiting on it forever and let the user retry.
                if (_uiState.value.activeComic?.id == comic.id) {
                    _uiState.value = _uiState.value.copy(pageLoadError = "This is taking too long to open -- try again")
                }
                return@launch
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_uiState.value.activeComic?.id == comic.id) {
                    _uiState.value = _uiState.value.copy(pageLoadError = e.message ?: "Failed to open comic")
                }
                return@launch
            }
            val cache = PageBitmapCache(source)
            val pageCount = cache.pageCount
            if (pageCount <= 0) {
                cache.close()
                if (_uiState.value.activeComic?.id == comic.id) {
                    _uiState.value = _uiState.value.copy(pageLoadError = "This comic has no readable pages")
                }
                return@launch
            }
            if (_uiState.value.activeComic?.id != comic.id) {
                // A newer open superseded this one while the page source was being created --
                // discard this result instead of assigning a cache nothing will reference.
                cache.close()
                return@launch
            }
            pageCache = cache
            val resumePage = _uiState.value.currentPage.coerceIn(1, pageCount)
            _uiState.value = _uiState.value.copy(
                totalPages = pageCount,
                currentPage = resumePage,
                pageSourceGeneration = _uiState.value.pageSourceGeneration + 1
            )
            comic.totalPages = pageCount
            comic.currentPage = resumePage
            comic.progressPercentage = fractionRead(resumePage, pageCount)
            persistProgress(comic)
            launch {
                val next = comicAfter(comic)
                if (_uiState.value.activeComic?.id == comic.id) {
                    _uiState.value = _uiState.value.copy(nextComic = next)
                }
            }
            loadPage(cache, resumePage)
        }
    }

    /** The comic that follows [comic] in the folder it was opened from: the next volume of a series. */
    private suspend fun comicAfter(comic: ComicItem): ComicItem? {
        val siblings = if (comic.source == ComicSource.LOCAL) {
            val folder = File(comic.pathOrUrl).parent ?: return null
            localRepo.listDirectory(folder).filterIsInstance<LocalEntry.ComicFile>().map { it.comic }
        } else {
            _uiState.value.jumpToEntries.filterIsInstance<DriveEntry.ComicFile>().map { it.comic }
        }
        val index = siblings.indexOfFirst { it.pathOrUrl == comic.pathOrUrl }
        return if (index < 0) null else siblings.getOrNull(index + 1)
    }

    fun openNextComic() {
        val next = _uiState.value.nextComic ?: return
        // Opening another comic drops any save still waiting, so write this one's last page now.
        _uiState.value.activeComic?.let { persistProgress(it) }
        openComic(next, startOverIfFinished = true)
    }

    /**
     * One step through the comic in reading order: a page, or a two-page spread. Going forward
     * from the end carries on into the next volume.
     */
    fun turnPage(forward: Boolean) {
        val state = _uiState.value
        var first = state.currentPage
        var last = state.currentPage
        if (state.readingMode == ReadingMode.DUAL_SPREAD) {
            val (left, right) = spreadPagesFor(state.currentPage, state.totalPages)
            first = left
            last = right ?: left
        }
        when {
            forward && last >= state.totalPages -> openNextComic()
            forward -> setPage(last + 1)
            first > 1 -> setPage(first - 1)
        }
    }

    /**
     * Captures whichever of [pageCache] (from a previously-open PDF/CBZ) or [epubExtractedDir]
     * (from a previously-open EPUB) is currently active -- regardless of which format is about to
     * be opened next -- and clears both fields immediately so the new open can proceed without
     * racing the old resource's teardown. At most one of the two will ever be non-null in
     * practice (each open path clears the other's field), but capturing both unconditionally here
     * is what makes cross-format switches (PDF/CBZ -> EPUB or EPUB -> PDF/CBZ) safe: without this,
     * only the field matching the *new* format's own open path got captured/cleared, silently
     * leaking the *other* format's resource (an open [PageBitmapCache] or an extracted directory
     * on disk) for as long as the new comic stayed open.
     */
    private fun capturePreviousComicResources(): Pair<PageBitmapCache?, File?> {
        val previousCache = pageCache
        val previousExtractedDir = epubExtractedDir
        pageCache = null
        epubExtractedDir = null
        return previousCache to previousExtractedDir
    }

    /**
     * Closes/deletes whatever [capturePreviousComicResources] captured, under [NonCancellable] so
     * the cleanup always completes even if this coroutine is cancelled by a subsequent open.
     */
    private suspend fun closePreviousComicResources(previousCache: PageBitmapCache?, previousExtractedDir: File?) {
        withContext(ioDispatcher + NonCancellable) {
            previousCache?.close()
            previousExtractedDir?.let { runCatching { it.deleteRecursively() } }
        }
    }

    private fun openEpubComic(comic: ComicItem, startOverIfFinished: Boolean) {
        activeOpenJob?.cancel()
        val (previousCache, previousExtractedDir) = capturePreviousComicResources()
        _uiState.value = _uiState.value.copy(
            activeComic = comic,
            nextComic = null,
            isActiveComicFavorite = comic.isFavorite,
            isControlsVisible = true,
            pageLoadError = null,
            epubBook = null,
            currentPageBitmap = null,
            pageSourceGeneration = _uiState.value.pageSourceGeneration + 1
        )
        activeOpenJob = viewModelScope.launch {
            closePreviousComicResources(previousCache, previousExtractedDir)
            restoreSavedProgress(comic, startOverIfFinished)
            val extractionDir = File(epubCacheRoot(), comic.id)
            val book = try {
                withContext(ioDispatcher) {
                    val file = comicFileResolver(comic, driveDownloadStore, driveAccessToken)
                    epubExtractor(file, extractionDir)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_uiState.value.activeComic?.id == comic.id) {
                    _uiState.value = _uiState.value.copy(pageLoadError = e.message ?: "Couldn't open this EPUB file")
                }
                return@launch
            }
            if (_uiState.value.activeComic?.id != comic.id) {
                // A newer open superseded this one while extraction was in flight -- discard
                // this result and clean up its directory rather than applying stale state.
                book?.let { runCatching { it.extractedDir.deleteRecursively() } }
                return@launch
            }
            if (book == null) {
                _uiState.value = _uiState.value.copy(pageLoadError = "Couldn't open this EPUB file")
                return@launch
            }
            epubExtractedDir = book.extractedDir
            _uiState.value = _uiState.value.copy(epubBook = book)
        }
    }

    fun closeComic() {
        flushAndTeardown()
        _uiState.value = _uiState.value.copy(
            activeComic = null,
            nextComic = null,
            currentPageBitmap = null,
            pageLoadError = null,
            epubBook = null
        )
    }

    fun toggleFavorite(comic: ComicItem) {
        comic.isFavorite = !comic.isFavorite
        if (_uiState.value.activeComic?.id == comic.id) {
            _uiState.value = _uiState.value.copy(isActiveComicFavorite = comic.isFavorite)
        }
        persistProgress(comic)
    }

    /**
     * A comic picked from a folder listing carries no reading history. Fill in what was saved for
     * it, so that opening it doesn't overwrite its page and favorite with blanks.
     */
    private suspend fun restoreSavedProgress(comic: ComicItem, startOverIfFinished: Boolean) {
        var saved = progressRepo.getAll()[comic.id] ?: return
        if (startOverIfFinished && saved.progressPercentage >= 1f) {
            saved = saved.copy(currentPage = 1, progressPercentage = 0f)
        }
        if (_uiState.value.activeComic?.id != comic.id) return
        comic.currentPage = saved.currentPage
        comic.totalPages = saved.totalPages
        comic.progressPercentage = saved.progressPercentage
        comic.isFavorite = saved.isFavorite
        _uiState.value = _uiState.value.copy(
            currentPage = saved.currentPage,
            totalPages = saved.totalPages.coerceAtLeast(1),
            isActiveComicFavorite = saved.isFavorite
        )
    }

    override fun onCleared() {
        super.onCleared()
        flushAndTeardown()
        driveDownloadCoordinator.close()
    }

    internal fun clearForTest() = onCleared()

    /**
     * Captures the active cache and comic, flushes (or cancels) any pending persistence, and
     * closes the cache. Shared by [closeComic] and [onCleared] since both need the same
     * capture-then-teardown sequence; [onCleared] additionally relies on the flush running under
     * [NonCancellable] since viewModelScope's backing job is already cancelled by the time
     * onCleared() is invoked (ViewModel.clear() cancels the scope before calling onCleared()).
     */
    private fun flushAndTeardown() {
        activeOpenJob?.cancel()
        val cacheToClose = pageCache
        val extractedDirToClean = epubExtractedDir
        val comicToFlush = _uiState.value.activeComic
        pageCache = null
        epubExtractedDir = null
        if (comicToFlush != null) {
            persistProgress(comicToFlush)
        } else {
            debounceJob?.cancel()
        }
        if (cacheToClose != null) {
            viewModelScope.launch(ioDispatcher + NonCancellable) {
                cacheToClose.close()
            }
        }
        if (extractedDirToClean != null) {
            viewModelScope.launch(ioDispatcher + NonCancellable) {
                runCatching { extractedDirToClean.deleteRecursively() }
            }
        }
    }

    fun setCurrentPageIndicator(page: Int): Int {
        val clamped = page.coerceIn(1, _uiState.value.totalPages)
        _uiState.value = _uiState.value.copy(currentPage = clamped)
        _uiState.value.activeComic?.let { comic ->
            comic.currentPage = clamped
            comic.progressPercentage = fractionRead(clamped, _uiState.value.totalPages)
            comic.lastReadTimestamp = System.currentTimeMillis()
            schedulePersist(comic)
        }
        return clamped
    }

    /** How much has been read with [page] on screen. A two-page spread shows the page after it too. */
    private fun fractionRead(page: Int, totalPages: Int): Float {
        val lastShown = if (_uiState.value.readingMode == ReadingMode.DUAL_SPREAD) {
            spreadPagesFor(page, totalPages).let { (left, right) -> right ?: left }
        } else {
            page
        }
        return lastShown.toFloat() / totalPages.toFloat()
    }

    fun setEpubScrollProgress(percentage: Float) {
        val clamped = percentage.coerceIn(0f, 1f)
        _uiState.value.activeComic?.let { comic ->
            comic.progressPercentage = clamped
            comic.lastReadTimestamp = System.currentTimeMillis()
            schedulePersist(comic)
        }
    }

    fun setPage(page: Int) {
        val clamped = setCurrentPageIndicator(page)
        val cache = pageCache ?: return
        viewModelScope.launch {
            loadPage(cache, clamped)
        }
    }

    suspend fun loadPageBitmap(page: Int): PageLoadState {
        // pageCache is null both when no comic is open (Failed is correct -- nothing to show)
        // and, transiently, while openComic() is still resolving the file and building the page
        // source for a comic that IS open (activeComic already set). Treating that second case as
        // Loading instead of Failed keeps every page item's placeholder at a uniform height
        // (400dp) throughout the open sequence -- WebtoonReader's initial resume-to-page scroll
        // depends on that: if some items flash to the smaller Failed placeholder before the real
        // page source is ready, LazyColumn's "first visible item" drifts during that settling
        // window (confirmed on-device: reopening a comic parked at page 3/4 landed on page 1).
        val cache = pageCache
            ?: return if (_uiState.value.activeComic != null) PageLoadState.Loading else PageLoadState.Failed
        return try {
            PageLoadState.Loaded(pageForDisplay(cache, page))
        } catch (e: PageDecodeException) {
            PageLoadState.Failed
        }
    }

    suspend fun loadCoverThumbnail(comic: ComicItem): CoverLoadState {
        thumbnailMutex.withLock {
            if (thumbnailCache.containsKey(comic.id)) {
                val cached = thumbnailCache.getValue(comic.id)
                return if (cached != null) CoverLoadState.Loaded(cached) else CoverLoadState.Unavailable
            }
        }
        val bitmap = thumbnailDecoder(comic)
        thumbnailMutex.withLock { thumbnailCache[comic.id] = bitmap }
        return if (bitmap != null) CoverLoadState.Loaded(bitmap) else CoverLoadState.Unavailable
    }

    /** A page as the reader settings want it shown. The cache keeps pages uncropped. */
    private suspend fun pageForDisplay(cache: PageBitmapCache, page: Int): Bitmap {
        val bitmap = cache.getPage(page)
        if (!_uiState.value.autoCropMargins) return bitmap
        return withContext(ioDispatcher) { cropPage(bitmap) }
    }

    // Cropping runs off the main thread, so an earlier request can finish after a later one.
    private var latestPageRequest = 0

    private suspend fun loadPage(cache: PageBitmapCache, page: Int) {
        val request = ++latestPageRequest
        _uiState.value = _uiState.value.copy(isPageLoading = true)
        try {
            val bitmap = pageForDisplay(cache, page)
            if (request != latestPageRequest) return
            _uiState.value = _uiState.value.copy(
                currentPageBitmap = bitmap,
                pageLoadError = null,
                isPageLoading = false
            )
        } catch (e: PageDecodeException) {
            if (request != latestPageRequest) return
            _uiState.value = _uiState.value.copy(
                currentPageBitmap = null,
                pageLoadError = e.message,
                isPageLoading = false
            )
        }
        cache.prefetch(listOf(page - 1, page + 1))
    }

    private fun ComicItem.toReadingProgress() = ReadingProgress(
        currentPage = currentPage,
        totalPages = totalPages,
        progressPercentage = progressPercentage,
        lastReadTimestamp = lastReadTimestamp,
        isFavorite = isFavorite
    )

    private fun persistProgress(comic: ComicItem) {
        debounceJob?.cancel()
        viewModelScope.launch(NonCancellable) {
            saveProgress(comic)
        }
    }

    private fun schedulePersist(comic: ComicItem) {
        debounceJob?.cancel()
        debounceJob = viewModelScope.launch {
            delay(1_500)
            saveProgress(comic)
        }
    }

    private suspend fun saveProgress(comic: ComicItem) {
        val progress = comic.toReadingProgress()
        _uiState.value = _uiState.value.copy(
            readingProgress = _uiState.value.readingProgress + (comic.id to progress)
        )
        progressRepo.save(comic.id, progress)
        persistDriveLibraryEntryIfNeeded(comic)
    }

    /**
     * Remembers [comic]'s title/format/cover the moment its reading progress is saved, so a Drive
     * comic that's been opened can still be found and redisplayed in Recent later -- see
     * [DriveLibraryRepository]'s doc comment. A no-op for local comics, which are rediscovered by
     * scanning device storage instead.
     */
    private suspend fun persistDriveLibraryEntryIfNeeded(comic: ComicItem) {
        if (comic.source != ComicSource.GOOGLE_DRIVE) return
        driveLibraryRepo().save(
            comic.id,
            DriveLibraryEntry(
                title = comic.title,
                pathOrUrl = comic.pathOrUrl,
                format = comic.format,
                coverUrl = comic.coverUrl,
                folderName = comic.folderName
            )
        )
    }

    fun toggleControls() {
        _uiState.value = _uiState.value.copy(isControlsVisible = !_uiState.value.isControlsVisible)
    }

    fun setReadingMode(mode: ReadingMode) {
        _uiState.value = _uiState.value.copy(readingMode = mode)
        persistReaderSettings()
    }

    fun setFilterMode(mode: ColorFilterMode) {
        _uiState.value = _uiState.value.copy(filterMode = mode)
        persistReaderSettings()
    }

    fun toggleAutoCrop() {
        _uiState.value = _uiState.value.copy(autoCropMargins = !_uiState.value.autoCropMargins)
        persistReaderSettings()
        // Webtoon and dual pages reload themselves; the single page lives in state.
        pageCache?.let { cache ->
            viewModelScope.launch { loadPage(cache, _uiState.value.currentPage) }
        }
    }

    fun toggleGridLayout() {
        _uiState.value = _uiState.value.copy(isGridLayout = !_uiState.value.isGridLayout)
        persistReaderSettings()
    }

    fun toggleVolumeKeys() {
        _uiState.value = _uiState.value.copy(volumeKeysTurnPages = !_uiState.value.volumeKeysTurnPages)
        persistReaderSettings()
    }

    fun toggleRotationLock() {
        _uiState.value = _uiState.value.copy(lockRotation = !_uiState.value.lockRotation)
        persistReaderSettings()
    }

    /** While a swipe is changing the brightness. Call [saveBrightness] once it ends. */
    fun setBrightness(level: Float) {
        _uiState.value = _uiState.value.copy(brightness = level.coerceIn(MIN_BRIGHTNESS, 1f))
    }

    fun saveBrightness() {
        persistReaderSettings()
    }

    fun useSystemBrightness() {
        _uiState.value = _uiState.value.copy(brightness = SYSTEM_BRIGHTNESS)
        persistReaderSettings()
    }

    // A webtoon has no pages to turn, so the volume keys ask its list to scroll: true is down.
    private val _webtoonScrolls = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)
    val webtoonScrolls: SharedFlow<Boolean> = _webtoonScrolls.asSharedFlow()

    /**
     * A volume key event. Returns false if the key should do its usual job of changing the volume.
     * Only a new press moves; holding the key down and letting go are swallowed along with it.
     */
    fun onVolumeKey(forward: Boolean, isNewPress: Boolean): Boolean {
        val state = _uiState.value
        val comic = state.activeComic ?: return false
        if (!state.volumeKeysTurnPages || comic.format == ComicFormat.EPUB) return false
        if (isNewPress) {
            if (state.readingMode == ReadingMode.WEBTOON) _webtoonScrolls.tryEmit(forward) else turnPage(forward)
        }
        return true
    }

    /**
     * Loads the persisted Quick Settings (reading mode, color filter, auto-crop, Recent tab
     * grid/list layout) and applies them to state. Called once from MainActivity.onCreate() --
     * these are simple global preferences, not permission- or connection-gated, so a single load
     * per app launch is enough (no need to re-check like Drive's connection state does).
     */
    fun loadReaderSettings() {
        viewModelScope.launch {
            val settings = settingsRepo().get()
            _uiState.value = _uiState.value.copy(
                readingMode = settings.readingMode,
                filterMode = settings.filterMode,
                autoCropMargins = settings.autoCropMargins,
                isGridLayout = settings.isGridLayout,
                volumeKeysTurnPages = settings.volumeKeysTurnPages,
                brightness = settings.brightness,
                lockRotation = settings.lockRotation
            )
        }
    }

    // Deliberately synchronous (blocks the calling thread until the write is actually durable),
    // not a fire-and-forget `viewModelScope.launch`. A prior attempt used
    // `viewModelScope.launch(NonCancellable)`, reasoning that the risk was viewModelScope being
    // cancelled -- but that only protects against the coroutine's OWN scope going away; it does
    // nothing if the OS kills the whole process outright, which is exactly what happens on
    // confirmed reports: many Android builds (aggressive OEM task killers in particular, but also
    // plain force-stop) can SIGKILL an app within a moment of it being backgrounded/swiped away,
    // with no general guarantee that in-flight background coroutines get to finish first --
    // NonCancellable or not, a killed process runs no more Kotlin code at all. The only way to
    // truly guarantee this write survives is to make it happen INSIDE the same call stack as the
    // user's tap, before this function (and therefore the Compose click handler that invoked it)
    // ever returns control to the OS -- at which point the process is, by definition, still alive
    // and actively running (an app can't be mid-event-handler and already killed). The settings
    // file this writes is a few dozen bytes, so this blocks the main thread for on the order of a
    // millisecond -- imperceptible, and vastly cheaper than losing the user's choice entirely.
    private fun persistReaderSettings() {
        val state = _uiState.value
        runBlocking(ioDispatcher) {
            settingsRepo().save(
                ReaderSettings(
                    readingMode = state.readingMode,
                    filterMode = state.filterMode,
                    autoCropMargins = state.autoCropMargins,
                    isGridLayout = state.isGridLayout,
                    volumeKeysTurnPages = state.volumeKeysTurnPages,
                    brightness = state.brightness,
                    lockRotation = state.lockRotation
                )
            )
        }
    }

    companion object {
        private const val THUMBNAIL_CACHE_SIZE = 60
        // Confirmed on-device: a large (100+MB, 150-200 page) PDF freshly downloaded from Google
        // Drive can legitimately take close to a minute to open on its first attempt in a
        // session (0% CPU throughout -- an I/O wait, not a slow decode), then opens in seconds on
        // any later attempt. 90s gives that real-but-slow case comfortable room rather than
        // racing it, while still guaranteeing the UI never waits silently forever.
        private const val OPEN_TIMEOUT_MS = 90_000L
    }
}
