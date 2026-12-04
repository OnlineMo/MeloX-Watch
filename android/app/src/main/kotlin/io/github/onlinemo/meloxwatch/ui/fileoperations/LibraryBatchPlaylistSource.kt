package io.github.onlinemo.meloxwatch.ui.fileoperations

import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionDraft
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionPageSource
import io.github.onlinemo.meloxwatch.data.playlists.FrozenPlaylistInput
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistException
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistInputPage
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistIssue
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistLimits
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistPageSource
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReference
import io.github.onlinemo.meloxwatch.model.TrackKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One attempt borrows the exact frozen draft; the Library owner closes its lease after the attempt settles. */
internal class LibraryBatchPlaylistSource(
    private val draft: FileSelectionDraft,
    private val open: suspend (FileSelectionDraft) -> FileSelectionPageSource,
) : PlaylistPageSource {
    val input = FrozenPlaylistInput(draft.selection.viewId, draft.view.revision, draft.selectedCount)
    private val mutex = Mutex()
    private var producer: FileSelectionPageSource? = null
    private var nextOffset = 0L
    private var closed = false

    override suspend fun read(offset: Long, limit: Int): PlaylistInputPage = mutex.withLock {
        if (closed || offset != nextOffset || offset !in 0L until input.totalCount || limit !in 1..PlaylistLimits.PAGE_SIZE) {
            throw PlaylistException(PlaylistIssue.INVALID_INPUT)
        }
        val borrowed = producer ?: open(draft).also { producer = it }
        val page = borrowed.read(offset, limit)
        val expected = minOf(limit.toLong(), input.totalCount - offset).toInt()
        val next = Math.addExact(offset, expected.toLong())
        if (page.selection != draft.selection || page.offset != offset || page.tracks.size != expected ||
            page.complete != (next == input.totalCount) || page.tracks.any { it.trackKey.providerId != TrackKey.LOCAL_PROVIDER }) {
            throw PlaylistException(PlaylistIssue.SOURCE_CHANGED)
        }
        val references = page.tracks.map { PlaylistReference(trackKey = it.trackKey) }
        nextOffset = next
        PlaylistInputPage(input, offset, references, page.complete)
    }

    suspend fun close() = withContext(NonCancellable) {
        mutex.withLock {
            if (!closed) {
                producer?.close()
                producer = null
                closed = true
            }
        }
    }
}
