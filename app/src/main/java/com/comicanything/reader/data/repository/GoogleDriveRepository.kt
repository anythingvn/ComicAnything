package com.comicanything.reader.data.repository

import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.model.ComicItem
import com.comicanything.reader.data.model.ComicSource
import com.comicanything.reader.data.pagesource.byName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

sealed interface DriveEntry {
    data class Folder(val id: String, val name: String) : DriveEntry
    data class ComicFile(val comic: ComicItem) : DriveEntry
}

/** A search match plus the chain of folders between the search root and this entry (exclusive of both). */
data class DriveSearchHit(val entry: DriveEntry, val parentPath: List<DriveEntry.Folder>)

class DriveApiException(message: String, cause: Throwable? = null) : Exception(message, cause)

class GoogleDriveRepository {

    private val client = OkHttpClient()

    fun extractFolderId(input: String): String {
        return if (input.contains("/folders/")) {
            val parts = input.split("/folders/")
            if (parts.size > 1) {
                parts[1].split("?")[0].split("/")[0]
            } else input.trim()
        } else {
            input.trim()
        }
    }

    // Deliberately just 'in parents and trashed = false' with no mimeType/name-contains clauses.
    // Drive API v3's `name contains 'X'` operator does prefix-WORD matching, not substring
    // matching (documented Drive API behavior), so a query built from `name contains '.epub'`
    // does not reliably match a real filename like "MyBook.epub" -- EPUB/CBR previously had no
    // mimeType clause to fall back on and likely never matched in production. Rather than trying
    // to enumerate every mimeType Drive might assign a .cbr/.cbz file (inconsistent -- sometimes
    // application/x-rar-compressed, sometimes application/octet-stream, etc.), format filtering
    // is now done entirely client-side in parseDriveEntriesUnsorted from the filename extension,
    // which parseDriveEntries already computed anyway. `trashed = false` additionally excludes
    // deleted-but-not-purged Drive files from the listing.
    internal fun buildFolderQuery(folderId: String): String {
        return "'$folderId' in parents and trashed = false"
    }

    internal fun buildFolderListRequest(folderId: String, accessToken: String, pageToken: String? = null): Request {
        val encodedQuery = URLEncoder.encode(buildFolderQuery(folderId), "UTF-8")
        val pageTokenParam = pageToken?.let { "&pageToken=${URLEncoder.encode(it, "UTF-8")}" } ?: ""
        val url = "https://www.googleapis.com/drive/v3/files?q=$encodedQuery" +
            "&fields=nextPageToken,files(id,name,mimeType,thumbnailLink)&pageSize=1000$pageTokenParam"
        return Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .build()
    }

    /**
     * Parses one page's worth of `files.list` response body into unsorted [DriveEntry] values.
     * Non-folder entries whose name doesn't end in one of the four supported comic extensions are
     * skipped entirely (previously such entries defaulted to [ComicFormat.PDF], silently
     * mislabeling e.g. a plain `.zip` file). Left unsorted (unlike the public [parseDriveEntries])
     * so [fetchFolderContents] can accumulate entries across multiple pages and sort once at the
     * end via [sortDriveEntries], instead of producing results that are sorted-per-page-then-
     * concatenated.
     */
    private fun parseDriveEntriesUnsorted(responseBody: String): List<DriveEntry> {
        val json = JSONObject(responseBody)
        val filesArray = json.optJSONArray("files") ?: return emptyList()
        val entries = mutableListOf<DriveEntry>()
        for (i in 0 until filesArray.length()) {
            val f = filesArray.getJSONObject(i)
            val name = f.optString("name", "Untitled")
            val id = f.optString("id")
            val mimeType = f.optString("mimeType")
            if (mimeType == "application/vnd.google-apps.folder") {
                entries.add(DriveEntry.Folder(id = id, name = name))
            } else {
                val format = when {
                    name.endsWith(".cbz", ignoreCase = true) -> ComicFormat.CBZ
                    name.endsWith(".epub", ignoreCase = true) -> ComicFormat.EPUB
                    name.endsWith(".cbr", ignoreCase = true) -> ComicFormat.CBR
                    name.endsWith(".pdf", ignoreCase = true) -> ComicFormat.PDF
                    else -> null
                }
                if (format != null) {
                    val thumbnailLink = f.optString("thumbnailLink").ifEmpty { null }
                    entries.add(
                        DriveEntry.ComicFile(
                            ComicItem(
                                id = id,
                                title = name,
                                pathOrUrl = "https://www.googleapis.com/drive/v3/files/$id?alt=media",
                                source = ComicSource.GOOGLE_DRIVE,
                                format = format,
                                coverUrl = thumbnailLink
                            )
                        )
                    )
                }
            }
        }
        return entries
    }

    private fun sortDriveEntries(entries: List<DriveEntry>): List<DriveEntry> {
        val sortedFolders = entries.filterIsInstance<DriveEntry.Folder>().sortedWith(byName { it.name })
        val sortedFiles = entries.filterIsInstance<DriveEntry.ComicFile>().sortedWith(byName { it.comic.title })
        return sortedFolders + sortedFiles
    }

    internal fun parseDriveEntries(responseBody: String): List<DriveEntry> {
        return sortDriveEntries(parseDriveEntriesUnsorted(responseBody))
    }

    /** Reads a single page's `nextPageToken`, or null when this is the last page. */
    internal fun extractNextPageToken(responseBody: String): String? {
        return JSONObject(responseBody).optString("nextPageToken").ifEmpty { null }
    }

    suspend fun fetchFolderContents(folderId: String, accessToken: String): List<DriveEntry> = withContext(Dispatchers.IO) {
        try {
            val accumulated = mutableListOf<DriveEntry>()
            var pageToken: String? = null
            do {
                val request = buildFolderListRequest(folderId, accessToken, pageToken)
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw DriveApiException("Couldn't load this folder (HTTP ${resp.code})")
                    }
                    val body = resp.body?.string() ?: "{}"
                    accumulated.addAll(parseDriveEntriesUnsorted(body))
                    pageToken = extractNextPageToken(body)
                }
            } while (pageToken != null)
            sortDriveEntries(accumulated)
        } catch (e: DriveApiException) {
            throw e
        } catch (e: Exception) {
            // Covers both a dropped connection during execute()/body read (raw IOException) and a
            // non-JSON response body, e.g. a captive-portal HTML page returned with a 200 status
            // (org.json.JSONException from parseDriveEntriesUnsorted/extractNextPageToken).
            throw DriveApiException("Couldn't reach Google Drive -- check your connection", e)
        }
    }

    /**
     * Recursively searches every folder under [rootFolderId] (up to [maxDepth] levels below it)
     * for folders and comic files whose name contains [query]. Sibling folders at each level are
     * walked concurrently (one Drive API round trip per folder, otherwise fully sequential) --
     * confirmed on-device that a real, moderately-wide comic-sharing folder tree walked
     * sequentially could take upwards of a minute with no progress feedback beyond a spinner,
     * indistinguishable from "broken" to a user who gives up waiting.
     *
     * A folder that fails to load below the root (e.g. a permission hiccup on one subfolder) is
     * skipped rather than aborting the whole search -- everything else already found, or
     * reachable through a different branch, still comes back. A failure loading [rootFolderId]
     * itself is NOT swallowed the same way: that's the one call every search makes unconditionally,
     * so its failure (an expired token, no connection) means the search never really ran at all --
     * confirmed this was previously being reported back to the user identically to "searched
     * everything, found nothing," which is misleading enough to read as the feature being broken.
     *
     * [fetchFolder] defaults to [fetchFolderContents] but is overridable so tests can search a
     * fake in-memory tree without touching the network.
     */
    suspend fun searchTree(
        rootFolderId: String,
        query: String,
        accessToken: String,
        maxDepth: Int = MAX_SEARCH_DEPTH,
        fetchFolder: suspend (String, String) -> List<DriveEntry> = { folderId, token -> fetchFolderContents(folderId, token) }
    ): List<DriveSearchHit> = coroutineScope {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return@coroutineScope emptyList()
        val results = mutableListOf<DriveSearchHit>()
        val resultsMutex = Mutex()

        suspend fun walk(folderId: String, path: List<DriveEntry.Folder>, depth: Int) {
            val children = try {
                fetchFolder(folderId, accessToken)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (depth == 0) throw e
                return
            }
            val hits = children.filter { child ->
                when (child) {
                    is DriveEntry.Folder -> child.name.contains(trimmedQuery, ignoreCase = true)
                    is DriveEntry.ComicFile -> child.comic.title.contains(trimmedQuery, ignoreCase = true)
                }
            }.map { DriveSearchHit(it, path) }
            if (hits.isNotEmpty()) resultsMutex.withLock { results.addAll(hits) }

            if (depth < maxDepth) {
                children.filterIsInstance<DriveEntry.Folder>()
                    .map { folder -> async { walk(folder.id, path + folder, depth + 1) } }
                    .awaitAll()
            }
        }

        walk(rootFolderId, emptyList(), 0)
        results
    }

    internal fun buildDownloadRequest(fileId: String, accessToken: String): Request {
        return Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/$fileId?alt=media")
            .header("Authorization", "Bearer $accessToken")
            .build()
    }

    suspend fun downloadFile(fileId: String, destination: File, accessToken: String) = withContext(Dispatchers.IO) {
        val request = buildDownloadRequest(fileId, accessToken)
        try {
            client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw DriveApiException("Couldn't download this file (HTTP ${resp.code})")
                }
                val body = resp.body ?: throw DriveApiException("Empty response from Google Drive")
                destination.outputStream().use { out ->
                    body.byteStream().copyTo(out)
                    // A plain close() flushes this stream's own buffers but doesn't guarantee the
                    // data is durably visible to a DIFFERENT file descriptor opened moments later
                    // -- confirmed on-device that a freshly-downloaded large (100+MB) PDF opened
                    // via PdfRenderer/ParcelFileDescriptor immediately after this download
                    // completed would hang indefinitely on its first read, every time, while the
                    // identical bytes opened fine on any later attempt (retry, or a fresh app
                    // process). Forcing an explicit fsync here, before any other code gets a
                    // chance to open this file through a different fd/mmap path, eliminates that
                    // window.
                    out.fd.sync()
                }
            }
        } catch (e: DriveApiException) {
            throw e
        } catch (e: Exception) {
            // Covers a dropped connection mid-download (byteStream().copyTo(out) is a raw,
            // blocking IOException source), in addition to the connection-open failure already
            // covered before this change.
            throw DriveApiException("Couldn't reach Google Drive -- check your connection", e)
        }
    }

    companion object {
        private const val MAX_SEARCH_DEPTH = 8
    }
}
