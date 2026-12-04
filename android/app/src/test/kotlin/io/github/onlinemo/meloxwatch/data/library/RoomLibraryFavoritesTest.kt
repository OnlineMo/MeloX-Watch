package io.github.onlinemo.meloxwatch.data.library

import android.content.Context
import io.github.onlinemo.meloxwatch.data.database.withPreservedTransaction
import io.github.onlinemo.meloxwatch.data.database.withTestWriterSql
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistLimits
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutation
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutationRequest
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReference
import io.github.onlinemo.meloxwatch.data.transfer.CompanionRoomFixture
import java.io.File
import java.util.UUID
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

/** Native Room heads and payload generations decorate an already frozen catalog page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RoomLibraryFavoritesTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var fixture: CompanionRoomFixture

    @Before fun open() = runBlocking {
        fixture = CompanionRoomFixture(RuntimeEnvironment.getApplication() as Context,
            File(temporary.root, "library-favorites-room.db"))
        fixture.initialize()
    }

    @After fun close() { fixture.close() }

    @Test(timeout = 30_000L)
    fun activeMetadataHeadUsesItsPayloadAndRefreshesOnlyTheOriginalHundredRows() = runBlocking {
        val source = fixture.source()
        fixture.append(source, (0..100).map { "song-$it" to LocalAudioMetadata(title = "Song ${it.toString().padStart(3, '0')}") })
        val view = fixture.library.openView()
        val observed = MutableStateFlow<LibraryOverview?>(null)
        val observer = launch { fixture.library.observeOverview().collect { observed.value = it } }
        try {
            withTimeout(10_000L) { observed.filterNotNull().first() }
            val page = fixture.library.page(view)
            val selected = page.tracks.first()
            assertEquals(100, page.tracks.size)
            assertEquals(101L, view.totalCount)
            setFavorite(selected, true)
            val header = publishMetadataHeader()
            val latest = withTimeout(10_000L) { observed.filterNotNull().first { it.favoriteSnapshot == header } }
            assertEquals(view.revision, latest.revision)
            assertEquals(101L, latest.visibleTracks)

            val refreshed = fixture.library.refreshFavorites(page)
            assertEquals(header, refreshed.favoriteSnapshot)
            assertEquals(view, refreshed.view)
            assertEquals(page.nextCursor, refreshed.nextCursor)
            assertEquals(page.previousCursor, refreshed.previousCursor)
            assertEquals(page.tracks.map { it.copy(favorite = null) }, refreshed.tracks.map { it.copy(favorite = null) })
            assertEquals(listOf(selected.trackKey), refreshed.tracks.filter { it.favorite == true }.map { it.trackKey })
            assertTrue(refreshed.tracks.all { it.favorite != null })

            val projection = fixture.database.libraryDao().favoriteRows(LibrarySql.favoritesForKeys(page.tracks.map { it.trackKey }))
            assertEquals(100, projection.size)
            assertEquals(page.tracks.map { it.trackKey }.toSet(), projection.map { io.github.onlinemo.meloxwatch.model.TrackKey(it.providerId, it.trackId) }.toSet())
            setFavorite(selected, false)
            assertFalse(fixture.library.refreshFavorites(page).tracks.any { it.favorite == true })
        } finally {
            observer.cancelAndJoin()
            fixture.library.closeView(view.viewId)
        }
    }

    @Test(timeout = 30_000L)
    fun malformedPublishedHeadNeverTurnsARecordedMemberIntoAConfirmedFavorite() = runBlocking {
        fixture.append(fixture.source(), listOf("one" to LocalAudioMetadata(title = "One")))
        val view = fixture.library.openView()
        try {
            val page = fixture.library.page(view)
            setFavorite(page.tracks.single(), true)
            val dao = fixture.database.playlistDao()
            val header = publishMetadataHeader()
            val generation = checkNotNull(dao.generation(header.generationId))
            val owner = checkNotNull(dao.generation(generation.dataGenerationId))
            assertEquals(true, fixture.library.refreshFavorites(page).tracks.single().favorite)
            val corruptions = listOf(
                Triple(generation.generationId, "validFrom", null to generation.validFrom),
                Triple(generation.generationId, "memberCount", -1L to generation.memberCount),
                Triple(generation.generationId, "bindingSourceId", "unexpected-binding" to generation.bindingSourceId),
                Triple(generation.generationId, "name", " ${generation.name} " to generation.name),
                Triple(owner.generationId, "validFrom", null to owner.validFrom),
            )
            for ((id, column, values) in corruptions) {
                fixture.database.withTestWriterSql { execute("UPDATE playlist_generations SET $column = ? WHERE generationId = ?", values.first, id) }
                try {
                    val unknown = fixture.library.refreshFavorites(page)
                    assertNull(unknown.favoriteSnapshot)
                    assertNull(unknown.tracks.single().favorite)
                    assertEquals(view, unknown.view)
                } finally {
                    fixture.database.withTestWriterSql { execute("UPDATE playlist_generations SET $column = ? WHERE generationId = ?", values.second, id) }
                }
            }
            assertEquals(true, fixture.library.refreshFavorites(page).tracks.single().favorite)
        } finally { fixture.library.closeView(view.viewId) }
    }

    private suspend fun setFavorite(track: LibraryTrack, enabled: Boolean) {
        val snapshot = checkNotNull(fixture.playlists.snapshot(PlaylistLimits.FAVORITES_ID))
        fixture.playlists.apply(PlaylistMutationRequest("favorite-test:${UUID.randomUUID()}", snapshot.playlistId,
            snapshot.revision, PlaylistMutation.SetFavorite(PlaylistReference(trackKey = track.trackKey), enabled)))
    }

    private suspend fun publishMetadataHeader(): LibraryFavoriteSnapshot {
        val dao = fixture.database.playlistDao()
        val head = checkNotNull(dao.head(PlaylistLimits.FAVORITES_ID))
        val owner = checkNotNull(dao.generation(checkNotNull(head.activeGenerationId)))
        val revision = head.revision + 1L
        val header = owner.copy(generationId = "favorite-header:${UUID.randomUUID()}", dataGenerationId = owner.dataGenerationId,
            operationId = "favorite-header-operation:${UUID.randomUUID()}", revision = revision, validFrom = revision, validTo = null)
        fixture.database.withPreservedTransaction {
            dao.insertGeneration(header)
            assertEquals(1, dao.closeGeneration(owner.generationId, head.revision))
            assertEquals(1, dao.publishHead(head.playlistId, head.revision, checkNotNull(head.activeGenerationId), header.generationId, revision, false))
        }
        return LibraryFavoriteSnapshot(header.generationId, revision)
    }
}
