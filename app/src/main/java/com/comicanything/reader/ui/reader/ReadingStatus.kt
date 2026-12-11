package com.comicanything.reader.ui.reader

import com.comicanything.reader.data.model.ComicFormat
import com.comicanything.reader.data.repository.ReadingProgress
import kotlin.math.roundToInt

/** What a file list says about how far a comic has been read, or null if it hasn't been started. */
fun readingStatus(progress: ReadingProgress?, format: ComicFormat): String? {
    if (progress == null) return null
    // An EPUB's position is a scroll offset, which rarely lands exactly on the end.
    val isEpub = format == ComicFormat.EPUB
    if (progress.progressPercentage >= if (isEpub) 0.98f else 0.9999f) return "✓ Read"
    val started = if (isEpub) progress.progressPercentage >= 0.01f else progress.currentPage > 1
    if (!started) return null
    return "${(progress.progressPercentage * 100).roundToInt().coerceAtMost(99)}%"
}
