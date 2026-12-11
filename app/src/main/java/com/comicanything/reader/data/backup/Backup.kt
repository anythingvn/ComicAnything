package com.comicanything.reader.data.backup

import com.comicanything.reader.data.repository.DriveLibraryEntry
import com.comicanything.reader.data.repository.ReaderSettings
import com.comicanything.reader.data.repository.ReadingProgress
import com.comicanything.reader.data.repository.SavedDriveLink
import com.google.gson.Gson
import com.google.gson.JsonParseException

/**
 * Everything about your reading that a reinstall or a new phone would otherwise lose. It holds no
 * comics and no sign-in details.
 */
data class Backup(
    val progress: Map<String, ReadingProgress>,
    val driveComics: Map<String, DriveLibraryEntry>,
    val favoriteFolders: List<SavedDriveLink>,
    val settings: ReaderSettings?
)

private const val APP_MARKER = "ComicAnything"

/** The shape of the file. Every field is optional because the file may be anything at all. */
private class BackupFile(
    val app: String? = null,
    val version: Int = 1,
    val progress: Map<String, ReadingProgress>? = null,
    val driveComics: Map<String, DriveLibraryEntry>? = null,
    val favoriteFolders: List<SavedDriveLink>? = null,
    val settings: ReaderSettings? = null
)

fun encodeBackup(backup: Backup): String = Gson().toJson(
    BackupFile(
        app = APP_MARKER,
        progress = backup.progress,
        driveComics = backup.driveComics,
        favoriteFolders = backup.favoriteFolders,
        settings = backup.settings
    )
)

/** Returns null if [text] is not a backup made by this app. */
fun decodeBackup(text: String): Backup? {
    val file = try {
        Gson().fromJson(text, BackupFile::class.java)
    } catch (e: JsonParseException) {
        null
    }
    if (file?.app != APP_MARKER) return null
    return Backup(
        progress = file.progress.orEmpty(),
        driveComics = file.driveComics.orEmpty(),
        favoriteFolders = file.favoriteFolders.orEmpty(),
        // A setting this version doesn't know comes through Gson as null; skip them all then.
        settings = file.settings?.takeIf { it.hasKnownModes() }
    )
}

@Suppress("SENSELESS_COMPARISON")
private fun ReaderSettings.hasKnownModes() = readingMode != null && filterMode != null

/**
 * Combines saved progress with a backup's: for each comic the more recently read wins, and a
 * favorite marked in either is kept. Returns only the entries that need writing.
 */
fun mergeProgress(
    current: Map<String, ReadingProgress>,
    restored: Map<String, ReadingProgress>
): Map<String, ReadingProgress> = restored.mapValues { (id, backedUp) ->
    val mine = current[id] ?: return@mapValues backedUp
    val newer = if (backedUp.lastReadTimestamp > mine.lastReadTimestamp) backedUp else mine
    newer.copy(isFavorite = mine.isFavorite || backedUp.isFavorite)
}
