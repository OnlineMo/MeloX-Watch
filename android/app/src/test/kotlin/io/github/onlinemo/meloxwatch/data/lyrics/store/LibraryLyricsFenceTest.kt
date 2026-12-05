package io.github.onlinemo.meloxwatch.data.lyrics.store

import io.github.onlinemo.meloxwatch.data.database.withPreservedTransaction
import io.github.onlinemo.meloxwatch.data.backup.BackupMutationBarrier
import io.github.onlinemo.meloxwatch.data.library.LibraryTrackVersionEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
internal class LibraryLyricsFenceTest : LyricsRoomPlaybackFixture() {
    @Test(timeout = 30000L)
    fun aLibrarySelectionWritesWithoutChangingAnotherPlayingQueueAndRejectsRetiredRows() = runBlocking {
        val version = "library-lyrics-selected-version"
        database.withPreservedTransaction {
            database.libraryDao().insertTrackVersion(LibraryTrackVersionEntity(versionId = version,
                trackId = trackKey.trackId, providerId = trackKey.providerId, validFrom = 1L, validTo = null, member = true,
                firstAddedEpochMs = 1L, firstAddedSequence = 1L, filename = "audio.mp3", displayTitle = "Audio",
                title = "Audio", artist = null, artists = "[]", album = null, albumArtist = null, durationMs = 180_000L,
                discNumber = null, trackNumber = null, compilation = false, mimeType = "audio/mpeg", parserVersion = 1,
                metadataIssue = null, titleKey = "audio", artistKey = "unknown", albumSortKey = "unknown",
                filenameKey = "audio.mp3", albumKey = "unknown", searchText = "audio", titleSection = "A",
                artistSection = "#", albumSection = "#", filenameSection = "A", playCount = 0L, listeningMs = 0L))
        }
        execute("UPDATE queue_head SET activeGenerationId = '${LyricsRoomRows.OTHER_GENERATION_ID}', " +
            "currentEntryId = '${LyricsRoomRows.OTHER_ENTRY_ID}', queueRevision = 6")
        val selected = LyricsLibraryWriteFence(fence.audio, "lyrics-audio-alias", version)
        val proposal = LyricsTrackPreferences(trackKey, primary = LyricsRoomRows.association(), userDelayMs = 100)
        assertEquals(LyricsTrackCommitResult.Stale(null), store.commit(0L, proposal, fence) { true })
        val saved = proposal.copy(revision = 1L)
        assertEquals(LyricsTrackCommitResult.Saved(saved), store.commitLibrary(0L, proposal, selected) { true })
        assertEquals(1L, scalar("SELECT COUNT(*) FROM queue_head WHERE activeGenerationId = '${LyricsRoomRows.OTHER_GENERATION_ID}' " +
            "AND currentEntryId = '${LyricsRoomRows.OTHER_ENTRY_ID}' AND queueRevision = 6 AND checkpointRevision = 2 AND positionMs = 1200"))
        assertEquals(3L, scalar("SELECT COUNT(*) FROM queue_entries"))
        val barrier = BackupMutationBarrier()
        barrier.initializeStorage { }
        val oldEpoch = barrier.captureReadyEpoch()
        barrier.exclusively { }
        assertEquals(LyricsTrackCommitResult.Stale(null), store.commitLibrary(1L, saved.copy(userDelayMs = 200), selected) {
            barrier.matchesReadyEpoch(oldEpoch)
        })
        assertEquals(saved, ready())
        // A real native DML trigger retires the selected row after the preference UPDATE.
        execute("CREATE TRIGGER retire_lyrics_library_row AFTER UPDATE ON lyrics_track_preferences BEGIN " +
            "UPDATE local_track_versions SET member = 0 WHERE versionId = '$version'; END")
        assertEquals(LyricsTrackCommitResult.Stale(saved), store.commitLibrary(1L, saved.copy(userDelayMs = 200), selected) { true })
        assertEquals(saved, ready())
        assertEquals(1L, scalar("SELECT member FROM local_track_versions WHERE versionId = '$version'"))
        execute("DROP TRIGGER retire_lyrics_library_row")
        assertEquals(LyricsTrackCommitResult.Stale(null), store.commitLibrary(1L, saved.copy(userDelayMs = 200),
            selected.copy(aliasId = "lyrics-other-alias")) { true })
        execute("UPDATE local_track_versions SET validTo = 1 WHERE versionId = '$version'")
        assertEquals(LyricsTrackCommitResult.Stale(null), store.commitLibrary(1L, saved.copy(userDelayMs = 200), selected) { true })
        execute("UPDATE local_track_versions SET validTo = NULL WHERE versionId = '$version'")
        execute("UPDATE local_sources SET authEpoch = 3")
        assertEquals(LyricsTrackCommitResult.Stale(null), store.commitLibrary(1L, saved.copy(userDelayMs = 200), selected) { true })
        assertEquals(saved, ready())
        reopen()
        assertEquals(saved, ready())
        assertEquals(1L, scalar("SELECT COUNT(*) FROM lyrics_track_preferences"))
        assertEquals(6L, scalar("SELECT queueRevision FROM queue_head"))
        assertIntegrity()
    }
}
