package io.github.onlinemo.meloxwatch.data.playlists

import android.app.Application
import android.content.Context
import io.github.onlinemo.meloxwatch.data.database.MeloXDatabase
import io.github.onlinemo.meloxwatch.data.database.withTestWriterTransaction
import io.github.onlinemo.meloxwatch.data.database.hasCurrentWriterTransaction
import io.github.onlinemo.meloxwatch.model.TrackKey
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
// The DAO fixture owns startup; application recovery must not reclaim its staged generation.
@Config(sdk = [26], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RoomTrackPlaylistDetailTest {
    private lateinit var context: Context
    private lateinit var database: MeloXDatabase
    private lateinit var repository: RoomPlaylistRepository

    @Before fun openProductionDatabase() = runBlocking {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(MeloXDatabase.FILE_NAME)
        database = MeloXDatabase.open(context)
        repository = RoomPlaylistRepository(database, database.playlistDao(), elapsedMs = { 1_000L }, epochMs = { 1_794_787_200_000L })
        assertEquals(PlaylistOverview(0L, 0L, 0L), repository.initialize())
    }
    @After fun closeProductionDatabase() {
        database.close()
        context.deleteDatabase(MeloXDatabase.FILE_NAME)
    }
    @Test(timeout = 30000L)
    fun membershipUsesTheExactCatalogGenerationAcrossAddAndSharedDataRename() = runBlocking {
        val selected = reference(1L)
        val first = create("detail-first", references = listOf(selected))
        val second = create("detail-second", references = listOf(reference(2L)))
        val oldCatalog = repository.openCatalogView()
        val oldPage = repository.catalogPage(oldCatalog)
        assertEquals(setOf(first.playlistId), repository.catalogMembership(oldPage, checkNotNull(selected.trackKey)))
        val input = FrozenPlaylistInput("detail-add-input", 0L, 1L)
        val added = checkNotNull(repository.apply(request("detail-add", second, PlaylistMutation.Add(input)),
            listSource(input, listOf(selected))).snapshot)
        val renamed = checkNotNull(repository.apply(request("detail-rename", added, PlaylistMutation.Rename("Renamed"))).snapshot)
        assertEquals(setOf(first.playlistId), repository.catalogMembership(oldPage, checkNotNull(selected.trackKey)))
        val currentCatalog = repository.openCatalogView()
        val currentPage = repository.catalogPage(currentCatalog)
        assertEquals(renamed, currentPage.playlists.single { it.playlistId == second.playlistId })
        assertEquals(setOf(first.playlistId, second.playlistId), repository.catalogMembership(currentPage, checkNotNull(selected.trackKey)))
        repository.closeView(oldCatalog.viewId)
        repository.closeView(currentCatalog.viewId)
        integrity()
    }

    @Test(timeout = 30000L)
    fun aCreatedPlaylistSurvivesFailedAddAndTheExactAddRequestRetriesWithoutDuplicates() = runBlocking {
        val created = create("detail-created", "Created and retained")
        val input = FrozenPlaylistInput("detail-created-input", 0L, 1L)
        val selected = reference(8L)
        val add = request("detail-created-add", created, PlaylistMutation.Add(input))
        expectIssue(PlaylistIssue.STORAGE_FULL) {
            repository.apply(add, PlaylistPageSource { _, _ -> throw PlaylistException(PlaylistIssue.STORAGE_FULL) })
        }
        assertEquals(created, repository.snapshot(created.playlistId))
        assertEquals(1L, repository.overview().playlistCount)
        val success = repository.apply(add, listSource(input, listOf(selected)))
        val replay = repository.apply(add, listSource(input, listOf(selected)))
        assertTrue(replay.wasReplay)
        assertEquals(success.copy(wasReplay = true), replay)
        assertEquals(1L, checkNotNull(repository.snapshot(created.playlistId)).memberCount)
        val view = repository.openView(created.playlistId)
        val members = repository.page(view).members
        assertEquals(1, members.size)
        assertEquals(selected, members.single().reference)
        assertTrue(repository.page(view).nextOrdinal == null)
        repository.closeView(view.viewId)
        integrity()
    }

    private suspend fun create(id: String, name: String = id, references: List<PlaylistReference> = emptyList()): PlaylistSnapshot {
        val input = references.takeIf { it.isNotEmpty() }?.let { FrozenPlaylistInput("input-$id", 0L, it.size.toLong()) }
        return checkNotNull(repository.apply(PlaylistMutationRequest("create-$id", id, 0L,
            PlaylistMutation.Create(name, input)), input?.let { listSource(it, references) }).snapshot)
    }
    private fun reference(index: Long) = PlaylistReference(TrackKey(TrackKey.LOCAL_PROVIDER, "track-$index"), titleHint = "Track $index")
    private fun request(operation: String, snapshot: PlaylistSnapshot, mutation: PlaylistMutation) =
        PlaylistMutationRequest(operation, snapshot.playlistId, snapshot.revision, mutation)
    private fun listSource(input: FrozenPlaylistInput, references: List<PlaylistReference>) = PlaylistPageSource { offset, limit ->
        assertFalse(database.hasCurrentWriterTransaction())
        assertTrue(limit in 1..PlaylistLimits.PAGE_SIZE)
        val end = minOf(references.size.toLong(), offset + limit).toInt()
        PlaylistInputPage(input, offset, references.subList(offset.toInt(), end).toList(), end.toLong() == input.totalCount)
    }
    private suspend fun expectIssue(expected: PlaylistIssue, action: suspend () -> Unit) {
        try { action() }
        catch (failure: PlaylistException) { assertEquals(expected, failure.issue); return }
        throw AssertionError("Expected $expected")
    }
    private suspend fun integrity() = database.withTestWriterTransaction {
        query("PRAGMA foreign_key_check") { assertFalse(it.step()) }
        query("PRAGMA integrity_check") { assertTrue(it.step()); assertEquals("ok", it.getText(0)) }
    }
}
