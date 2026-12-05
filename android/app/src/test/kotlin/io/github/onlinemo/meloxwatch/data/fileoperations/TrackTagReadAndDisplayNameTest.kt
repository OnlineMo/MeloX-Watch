package io.github.onlinemo.meloxwatch.data.fileoperations

import androidx.core.net.toUri
import io.github.onlinemo.meloxwatch.data.fileoperations.fixture.WaveWriteFixtures
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryQuery
import io.github.onlinemo.meloxwatch.data.library.metadata
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackTagReadAndDisplayNameTest : FileOperationRoomTestFixture() {
    @Test fun explicitReadonlyTagInspectionReturnsOriginalYearAndGenreWithoutExecutableJournalOrFileChanges() = runBlocking {
        val bytes = WaveWriteFixtures.pcm()
        val id = tree.putAudio("read-tags.wav", bytes, "audio/wav")
        scan(id)
        val selected = selected(id)
        val port = repository()
        tree.writable = false
        val result = port.readTagFields(selected) { descriptor ->
            val facts = io.read { signal -> context.contentResolver.openAssetFileDescriptor(descriptor.location.uri.toUri(), "r", signal)!!.use { file ->
                file.createInputStream().use { AudioTagFileCodec().inspect(it, signal) }
            } }
            FileTagReadResult(selected, facts.values, writableFormat = true)
        }
        assertEquals(selected, result.selected)
        assertTrue(result.writableFormat)
        assertEquals(5, result.fieldCount)
        assertEquals(listOf("2001"), result.values[AudioTagField.YEAR])
        assertEquals(listOf("Before genre"), result.values[AudioTagField.GENRE])
        assertEquals(null, result.values[AudioTagField.DISC_NUMBER])
        assertTrue(port.pending().isEmpty())
        assertFalse(io.read { journal.hasUncoordinatedWork() })
        assertArrayEquals(bytes, tree.bytes(id))
        assertEquals(0, tree.creates.get()); assertEquals(0, tree.renames.get()); assertEquals(0, tree.deletes.get())
    }

    @Test fun displayNameCasPreservesOriginalTagsAndSurvivesScanWhileStaleRevisionAndEpochCannotWrite() = runBlocking {
        val bytes = WaveWriteFixtures.pcm()
        val id = tree.putAudio("display-name.wav", bytes, "audio/wav")
        scan(id)
        val key = selected(id).trackKey
        val original = checkNotNull(database.libraryDao().currentTrack(key.trackId)).metadata()
        val before = library.readTrackDisplayName(key)
        val saved = library.commitTrackDisplayName(key, before.revision, "显示修正") { true }
        assertEquals("显示修正", saved.name); assertEquals("显示修正", saved.displayTitle)
        assertEquals(original, checkNotNull(database.libraryDao().currentTrack(key.trackId)).metadata())
        expectConflict { library.commitTrackDisplayName(key, before.revision, "Stale") { true } }
        expectConflict { library.commitTrackDisplayName(key, saved.revision, "Retired") { false } }
        scan(id)
        val rescanned = library.readTrackDisplayName(key)
        assertEquals("显示修正", rescanned.name); assertEquals("显示修正", rescanned.displayTitle)
        assertEquals(original, checkNotNull(database.libraryDao().currentTrack(key.trackId)).metadata())
        val view = library.openView(LibraryQuery())
        try { assertEquals("显示修正", library.page(view).tracks.single().title) }
        finally { library.closeView(view.viewId) }
        val cleared = library.commitTrackDisplayName(key, rescanned.revision, null) { true }
        assertEquals(null, cleared.name); assertEquals("Before", cleared.displayTitle)
        assertArrayEquals(bytes, tree.bytes(id))
        assertEquals(0, tree.creates.get()); assertEquals(0, tree.renames.get()); assertEquals(0, tree.deletes.get())
    }

    private suspend fun expectConflict(action: suspend () -> Any?) {
        try { action(); throw AssertionError("Expected revision or epoch conflict") }
        catch (failure: LibraryException) { assertEquals(LibraryIssue.CONFLICT, failure.issue) }
    }
}
