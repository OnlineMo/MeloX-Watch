package io.github.onlinemo.meloxwatch.ui.fileoperations

import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectedTrack
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionDraft
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionPage
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionPageSource
import io.github.onlinemo.meloxwatch.data.fileoperations.FileSelectionToken
import io.github.onlinemo.meloxwatch.model.TrackKey
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryBatchPlaylistSourceTest {
    @Test(timeout = 15_000L)
    fun retryReopensTheSameFrozenSelectionAndPreservesItsOrderBeyondOnePage() = runBlocking {
        val draft = draft(101L)
        val keys = (0..100).reversed().map { TrackKey(TrackKey.LOCAL_PROVIDER, "selected-$it") }
        var opened = 0
        var closed = 0
        val factory: suspend (FileSelectionDraft) -> FileSelectionPageSource = { captured ->
            assertEquals(draft, captured)
            val attempt = ++opened
            var next = 0L
            object : FileSelectionPageSource {
                override suspend fun read(offset: Long, limit: Int): FileSelectionPage {
                    assertEquals(next, offset)
                    val end = minOf(keys.size, offset.toInt() + limit)
                    next = end.toLong()
                    if (attempt == 1 && offset == 100L) throw IllegalStateException("controlled late page failure")
                    // Identified missing tracks have no current location and remain valid playlist references.
                    return FileSelectionPage(draft.selection, offset,
                        keys.subList(offset.toInt(), end).map { FileSelectedTrack(it, null, null) }, end == keys.size)
                }
                override suspend fun close() { closed++ }
            }
        }
        val first = LibraryBatchPlaylistSource(draft, factory)
        assertEquals(100, first.read(0L, 100).references.size)
        try { first.read(100L, 100); throw AssertionError("late page must fail") }
        catch (_: IllegalStateException) { /* The retry below must not reuse the advanced producer. */ }
        finally { first.close() }
        val retry = LibraryBatchPlaylistSource(draft, factory)
        assertEquals(first.input, retry.input)
        val references = retry.read(0L, 100).references + retry.read(100L, 100).references
        assertEquals(keys, references.map { it.trackKey })
        retry.close()
        assertEquals(2, opened)
        assertEquals(2, closed)
        val replayWithoutReading = LibraryBatchPlaylistSource(draft, factory)
        replayWithoutReading.close()
        assertEquals(2, opened)
    }

    @Test(timeout = 15_000L)
    fun closeWaitsForTheBorrowedPhysicalReadToReturnAfterCancellation() = runBlocking {
        val draft = draft(1L)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var closed = false
        val source = LibraryBatchPlaylistSource(draft) {
            object : FileSelectionPageSource {
                override suspend fun read(offset: Long, limit: Int): FileSelectionPage = withContext(NonCancellable) {
                    started.complete(Unit)
                    release.await()
                    FileSelectionPage(draft.selection, 0L,
                        listOf(FileSelectedTrack(TrackKey(TrackKey.LOCAL_PROVIDER, "held-track"), null, null)), true)
                }
                override suspend fun close() { closed = true }
            }
        }
        val reading = async { source.read(0L, 100) }
        try {
            started.await()
            reading.cancel()
            val closing = launch { source.close() }
            yield()
            assertFalse(closing.isCompleted)
            assertFalse(closed)
            release.complete(Unit)
            reading.join()
            closing.join()
            assertTrue(closed)
        } finally {
            release.complete(Unit)
            reading.cancel()
            reading.join()
            source.close()
        }
    }

    private fun draft(count: Long) = FileSelectionDraft(UUID.randomUUID().toString(),
        FileSelectionToken("original-library-view", 4L, 201L), revision = count + 2L, ordinalSequence = count, selectedCount = count)
}
