package io.github.onlinemo.meloxwatch.ui.library

import android.app.Application
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.ui.ProbePaneNavigationCapture
import io.github.onlinemo.meloxwatch.ui.ProbePaneVisit
import io.github.onlinemo.meloxwatch.data.backup.BackupStartupState
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.data.preferences.ResetConfirmation
import io.github.onlinemo.meloxwatch.data.database.MeloXDatabase
import io.github.onlinemo.meloxwatch.data.library.LibraryCursor
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryFolder
import io.github.onlinemo.meloxwatch.data.library.LibraryGroupKind
import io.github.onlinemo.meloxwatch.data.library.LibraryGroupPage
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibraryLimits
import io.github.onlinemo.meloxwatch.data.library.LibraryOverview
import io.github.onlinemo.meloxwatch.data.library.LibraryPage
import io.github.onlinemo.meloxwatch.data.library.LibraryQuery
import io.github.onlinemo.meloxwatch.data.library.LibrarySort
import io.github.onlinemo.meloxwatch.data.library.LibraryViewOwner
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.library.LocalAudioMetadata
import io.github.onlinemo.meloxwatch.data.library.LocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.library.RoomLocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.library.RoomPlaylistFences
import io.github.onlinemo.meloxwatch.data.local.LocalGrantObservation
import io.github.onlinemo.meloxwatch.data.local.LocalNodeKind
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.LocalSourceSpec
import io.github.onlinemo.meloxwatch.data.local.ObservedCandidate
import io.github.onlinemo.meloxwatch.data.local.ObservedCapability
import io.github.onlinemo.meloxwatch.data.scan.MetadataOutcome
import io.github.onlinemo.meloxwatch.data.scan.ScanCounters
import io.github.onlinemo.meloxwatch.data.scan.ScanCoverage
import io.github.onlinemo.meloxwatch.data.scan.ScanMode
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistLimits
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutation
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistMutationRequest
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistReference
import io.github.onlinemo.meloxwatch.data.playlists.RoomPlaylistRepository
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.LibraryListContext
import io.github.onlinemo.meloxwatch.model.CoverRefreshScope
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.playback.LibraryQueueAction
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

/** Real indexed Room results; gates control late delivery, not matching, paging or lease creation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = MeloXApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LibraryViewModelSearchTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var app: MeloXApplication
    private lateinit var database: MeloXDatabase
    private lateinit var library: RoomLocalLibraryRepository
    private lateinit var controlled: ControlledLibrary
    @Volatile private var fixtureElapsedMs = 1_000L
    private var fixtureEpochMs = 1_790_000_000_000L
    private val models = mutableListOf<LibraryViewModel>()
    private val stores = mutableListOf<ViewModelStore>()

    @Before fun prepareLibrary() = runBlocking {
        app = RuntimeEnvironment.getApplication() as MeloXApplication
        awaitCondition { app.backups.startup.value !is BackupStartupState.Loading }
        assertTrue(app.backups.startup.value is BackupStartupState.Ready)
        database = Room.databaseBuilder(app, MeloXDatabase::class.java, File(temporaryFolder.root, "search.db").absolutePath)
            .setDriver(BundledSQLiteDriver()).addMigrations(MeloXDatabase.MIGRATION_1_2).build()
        library = RoomLocalLibraryRepository(database, { fixtureElapsedMs }, { fixtureEpochMs })
        library.initialize()
        controlled = ControlledLibrary(library)
    }

    @After fun releaseLibrary() = runBlocking {
        try {
            if (::controlled.isInitialized) controlled.releaseAll()
            models.forEach { it.onHidden() }
            stores.forEach { it.clear() }
            if (::controlled.isInitialized) awaitCondition { controlled.activeCount == 0 }
        } finally { if (::database.isInitialized) database.close() }
    }

    @Test(timeout = 30_000L)
    fun artistAlbumsOpenCompleteCollectionsAndRestoreTheirSourceAfterDetailAndRecreation() = runBlocking {
        index(listOf(Fixture("a-shared.mp3", "A shared", "Artist A", "Shared", "Various artists"),
            Fixture("b-shared.mp3", "B shared", "Artist B", "Shared", "Various artists"),
            Fixture("solo.mp3", "Solo", "Artist A", "Solo", "Artist A")))
        val saved = SavedStateHandle()
        val first = visibleModel(saved)
        first.show(LibraryScreen.ARTISTS)
        val root = awaitState(first) { !it.loading && it.groupPage != null }
        val artist = checkNotNull(root.groupPage).groups.single { it.title == "Artist A" }
        first.openGroup(artist, LibraryGroupKind.ARTIST, checkNotNull(root.groupPage).view, checkNotNull(root.groupPageOwner))
        var artistPage = awaitState(first) { !it.loading && it.isArtistGroup && it.groupPage != null }
        val artistScrollId = artistPage.browseScrollId
        val artistOwner = first.navigation.value
        assertEquals(setOf("A shared", "Solo"), artistPage.page?.tracks?.map { it.title }?.toSet())
        val shared = checkNotNull(artistPage.groupPage).groups.single { it.title == "Shared" }
        assertEquals(1L, shared.trackCount)
        first.openDetail(checkNotNull(artistPage.page).tracks.first())
        assertTrue(first.back())
        assertEquals(artistPage.groupPage?.view, first.uiState.value.groupPage?.view)
        first.openGroup(shared, LibraryGroupKind.ALBUM, checkNotNull(artistPage.groupPage).view, artistOwner)
        assertEquals(artist.key, first.uiState.value.query.artistKey)
        artistPage = first.uiState.value
        first.openGroup(shared, LibraryGroupKind.ALBUM, checkNotNull(artistPage.groupPage).view, checkNotNull(artistPage.groupPageOwner))
        assertFalse(artistOwner.isCurrent)
        val albumPage = awaitState(first) { !it.loading && it.query.albumKey == shared.key && it.page != null }
        assertNull(albumPage.query.artistKey)
        assertEquals(2L, albumPage.page?.view?.totalCount)
        assertEquals(setOf("A shared", "B shared"), albumPage.page?.tracks?.map { it.title }?.toSet())
        assertNull(albumPage.playDraft)
        first.openDetail(checkNotNull(albumPage.page).tracks.first())
        assertTrue(first.back())
        assertEquals(shared.key, first.uiState.value.query.albumKey)
        first.onHidden()
        awaitCondition { controlled.activeCount == 0 }

        val restored = model(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        restored.onVisible()
        awaitState(restored) { !it.loading && it.query.albumKey == shared.key && it.page != null }
        val albumOwner = restored.navigation.value
        assertTrue(restored.back())
        assertFalse(albumOwner.isCurrent)
        val returnedArtist = awaitState(restored) { !it.loading && it.isArtistGroup && it.groupPage != null }
        assertEquals(artistScrollId, returnedArtist.browseScrollId)
        assertEquals(artist.key, returnedArtist.query.artistKey)
        assertEquals(setOf("Shared", "Solo"), returnedArtist.groupPage?.groups?.map { it.title }?.toSet())
        assertEquals(setOf("A shared", "Solo"), returnedArtist.page?.tracks?.map { it.title }?.toSet())
        assertTrue(restored.back())
        val returnedRoot = awaitState(restored) { !it.loading && it.screen == LibraryScreen.ARTISTS && it.groupPage != null }
        assertEquals(root.browseScrollId, returnedRoot.browseScrollId)
        assertEquals(1, controlled.maximumActiveCount)
    }

    @Test(timeout = 30_000L)
    fun artistAlbumReturnPreservesPagedWindowsAndRetiresLateGroupReplies() = runBlocking {
        index((0..204).map { Fixture("artist-$it.mp3", "Track $it", "Artist", "Album %03d".format(it), "Artist") })
        val model = visibleModel()
        model.show(LibraryScreen.ARTISTS)
        val root = awaitState(model) { !it.loading && it.groupPage != null }
        val artist = checkNotNull(root.groupPage).groups.single()
        model.openGroup(artist, LibraryGroupKind.ARTIST, checkNotNull(root.groupPage).view, checkNotNull(root.groupPageOwner))
        awaitState(model) { !it.loading && it.isArtistGroup && it.groupPage != null }
        model.nextPage()
        val trackWindow = awaitState(model) { !it.loading && it.pageStart == 100L }
        model.nextGroups(checkNotNull(trackWindow.groupPage).view, checkNotNull(trackWindow.groupPageOwner))
        val second = awaitState(model) { !it.loading && it.groupAfterKey != null }
        val sourceAnchor = checkNotNull(second.page).tracks.first().trackKey
        val sourceScrollId = second.browseScrollId
        val album = checkNotNull(second.groupPage).groups.first()
        model.openGroup(album, LibraryGroupKind.ALBUM, checkNotNull(second.groupPage).view, checkNotNull(second.groupPageOwner))
        awaitState(model) { !it.loading && it.query.albumKey == album.key && it.page != null }
        assertTrue(model.back())
        val returned = awaitState(model) { !it.loading && it.isArtistGroup && it.groupPage != null }
        assertEquals(sourceScrollId, returned.browseScrollId)
        assertEquals(second.groupAfterKey, returned.groupAfterKey)
        assertEquals(second.groupPage?.groups, returned.groupPage?.groups)
        assertEquals(checkNotNull(second.browseWindowIdentity), returned.browseWindowIdentity)
        assertEquals(100L, returned.pageStart)
        assertEquals(sourceAnchor, returned.page?.tracks?.first()?.trackKey)

        val gate = controlled.blockGroups(artist.key)
        val oldOwner = model.navigation.value
        model.nextGroups(checkNotNull(returned.groupPage).view, checkNotNull(returned.groupPageOwner))
        awaitCondition { gate.entered.isCompleted }
        model.show(LibraryScreen.ALL)
        assertFalse(oldOwner.isCurrent)
        assertTrue(checkNotNull(gate.owner).isCancelled)
        awaitState(model) { !it.loading && it.query == LibraryQuery() && it.page != null }
        gate.release.complete(Unit)
        awaitCondition { gate.finished.isCompleted }
        assertEquals(LibraryQuery(), model.uiState.value.query)
        assertNull(model.uiState.value.groupPage)
        assertNull(model.uiState.value.groupAfterKey)
        assertEquals(205L, model.uiState.value.page?.view?.totalCount)
        assertEquals(1, controlled.maximumActiveCount)
    }

    @Test(timeout = 30_000L)
    fun rootAndLocalHomeRetireDistinctOwnersAndReuseTheCompleteBrowseView() = runBlocking {
        index((0..100).map { Fixture("song-$it.mp3", "Song $it") })
        val saved = SavedStateHandle()
        val first = model(saved)
        first.onVisible()
        awaitState(first) { !it.loading && it.overview != null }
        assertEquals(LibraryLevel.ROOT, first.uiState.value.level)
        assertNull(first.uiState.value.page)
        assertEquals(0, controlled.activeCount)
        val rootOwner = first.navigation.value

        var continuation: (() -> Unit)? = null
        var targetVisit: ProbePaneVisit? = null
        var deferEntry = true
        val returned = mutableListOf<Pair<ProbePaneVisit, ProbePaneVisit>>()
        val capture = object : ProbePaneNavigationCapture {
            override fun beforeEnter(from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
                onRejected: () -> Unit, resume: () -> Unit): Boolean {
                if (!deferEntry) return false
                assertEquals(first.backPreviewPane, from)
                assertEquals(from.key, parentKey)
                targetVisit = target
                continuation = resume
                return true
            }
            override fun returned(from: ProbePaneVisit, target: ProbePaneVisit) { returned += from to target }
        }
        val oldCapture = first.bindBackPreviewNavigation(capture)
        first.showLocalHome()
        assertEquals(LibraryLevel.ROOT, first.uiState.value.level)
        assertTrue(rootOwner.isCurrent)
        assertEquals(0, controlled.activeCount)
        oldCapture.close()
        checkNotNull(continuation).invoke()
        assertEquals(LibraryLevel.ROOT, first.uiState.value.level)
        val currentCapture = first.bindBackPreviewNavigation(capture)

        first.showLocalHome()
        oldCapture.close()
        checkNotNull(continuation).invoke()
        val home = awaitState(first) { !it.loading && it.level == LibraryLevel.LOCAL_HOME && it.page != null }
        checkNotNull(continuation).invoke()
        assertEquals(targetVisit, first.backPreviewPane)
        deferEntry = false
        assertFalse(rootOwner.isCurrent)
        val homeOwner = first.navigation.value
        first.show(LibraryScreen.ALL)
        assertFalse(homeOwner.isCurrent)
        assertEquals(home.page?.view, first.uiState.value.page?.view)
        awaitState(first) { !it.loading }
        first.nextPage()
        val lastPage = awaitState(first) { !it.loading && it.pageStart == 100L }
        assertTrue(first.back())
        assertEquals(LibraryLevel.LOCAL_HOME, first.uiState.value.level)
        assertEquals(lastPage.page?.view, first.uiState.value.page?.view)
        assertEquals(lastPage.page?.tracks, first.uiState.value.page?.tracks)
        assertEquals(100L, first.uiState.value.pageStart)
        assertEquals(101L, first.uiState.value.page?.view?.totalCount)
        assertEquals(1, returned.size)
        assertEquals(first.backPreviewPane, returned.single().second)

        deferEntry = true
        first.show(LibraryScreen.ALBUMS)
        first.onHidden()
        checkNotNull(continuation).invoke()
        assertEquals(LibraryLevel.LOCAL_HOME, first.uiState.value.level)
        currentCapture.close()
        awaitCondition { controlled.activeCount == 0 }
        val restored = model(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        assertEquals(LibraryLevel.LOCAL_HOME, restored.uiState.value.level)
        restored.onVisible()
        awaitState(restored) { !it.loading && it.page != null }
        assertTrue(restored.back())
        awaitCondition { controlled.activeCount == 0 }
        assertEquals(LibraryLevel.ROOT, restored.uiState.value.level)
        assertNull(restored.uiState.value.page)
        assertFalse(restored.uiState.value.canPlay)
        assertFalse(restored.back())
        assertEquals(1, controlled.maximumActiveCount)
    }

    @Test(timeout = 30_000L)
    fun expiredHomeReuseAndDetailReloadRequireANewPlayIntentAtTheNewFrozenView() = runBlocking {
        val original = Fixture("old.mp3", "Original")
        index(listOf(original))
        val model = visibleModel()
        val committed = mutableListOf<LibraryQueueCommand>()
        model.show(LibraryScreen.ALL)
        val initial = checkNotNull(awaitState(model) { !it.loading && it.page != null }.page)
        val selected = initial.tracks.single().trackKey
        model.preparePlay(selected) { committed += it }
        val oldDraft = checkNotNull(awaitState(model) { !it.playPreparing && it.playDraft != null }.playDraft)
        assertTrue(committed.isEmpty())

        fixtureElapsedMs += LibraryLimits.VIEW_LEASE_MS + 1L
        index(listOf(original, Fixture("new.mp3", "New")))
        val oldOwner = model.navigation.value
        model.showLocalHome()
        assertFalse(oldOwner.isCurrent)
        assertFalse(model.uiState.value.canPlay)
        model.confirmPlay(LibraryQueueAction.REPLACE_COMPLETE_LIST) { committed += it }
        val home = awaitState(model) { !it.loading && it.level == LibraryLevel.LOCAL_HOME &&
            it.page?.view?.viewId != initial.view.viewId && it.page != null }
        val fresh = checkNotNull(home.page)
        assertEquals(selected, fresh.tracks.first().trackKey)
        assertEquals(2L, fresh.view.totalCount)
        assertTrue(fresh.view.revision > oldDraft.command.viewRevision)
        assertNull(home.playDraft)
        assertTrue(committed.isEmpty())
        val oldFailure = runCatching { library.validateView(initial.view) }.exceptionOrNull()
        assertEquals(LibraryIssue.VIEW_EXPIRED, (oldFailure as? LibraryException)?.issue)

        // A valid navigation renews only its held lease, without reopening a collection.
        fixtureElapsedMs += 100L
        model.show(LibraryScreen.ALL)
        assertFalse(model.uiState.value.canPlay)
        val browse = awaitState(model) { !it.loading && it.level == LibraryLevel.BROWSE }
        assertEquals(fresh.view, browse.page?.view)
        assertEquals(fixtureElapsedMs + LibraryLimits.VIEW_LEASE_MS,
            database.libraryDao().view(fresh.view.viewId)?.expiresElapsedMs)

        model.openDetail(checkNotNull(browse.page).tracks.first())
        fixtureElapsedMs += LibraryLimits.VIEW_LEASE_MS + 1L
        model.preparePlay(selected) { committed += it }
        val expired = awaitState(model) { !it.playPreparing && it.playIssue == LibraryIssue.VIEW_EXPIRED }
        assertNull(expired.playDraft)
        assertTrue(committed.isEmpty())
        model.cancelPlay()
        model.preparePlay(null, LibraryQueueAction.REPLACE_COMPLETE_LIST) { committed += it }
        awaitState(model) { !it.playPreparing && it.playIssue == LibraryIssue.VIEW_EXPIRED }
        assertNull(model.uiState.value.playDraft)
        assertTrue(committed.isEmpty())
        model.reload()
        assertFalse(model.uiState.value.canPlay)
        model.confirmPlay(LibraryQueueAction.REPLACE_COMPLETE_LIST) { committed += it }
        val restored = awaitState(model) { !it.loading && it.screen == LibraryScreen.DETAIL &&
            it.page?.view?.viewId != fresh.view.viewId && it.detail != null }
        assertEquals(selected, restored.detail?.trackKey)
        assertNull(restored.playDraft)
        assertNull(restored.playIssue)
        assertTrue(committed.isEmpty())

        model.preparePlay(selected) { committed += it }
        val newDraft = checkNotNull(awaitState(model) { !it.playPreparing && it.playDraft != null }.playDraft)
        assertEquals(restored.page?.view?.viewId, newDraft.command.viewId)
        assertTrue(oldDraft.command.operationId != newDraft.command.operationId)
        assertEquals(initial.view.viewId, oldDraft.command.viewId)
        assertEquals(initial.view.revision, oldDraft.command.viewRevision)
        assertEquals(1L, oldDraft.command.viewCount)
        assertTrue(committed.isEmpty())
        model.confirmPlay(LibraryQueueAction.REPLACE_COMPLETE_LIST) { committed += it }
        assertEquals(listOf(newDraft.command), committed)
        assertEquals(1, controlled.maximumActiveCount)
        Unit
    }

    @Test(timeout = 30_000L)
    fun recentAndSearchReturnToTheHomeThatOpenedThemAfterRestoration() = runBlocking {
        val old = Fixture("old.mp3", "Old")
        fixtureEpochMs = System.currentTimeMillis() - 31L * 24 * 60 * 60 * 1_000
        index(listOf(old))
        fixtureEpochMs = System.currentTimeMillis()
        index(listOf(old, Fixture("new.mp3", "New")))
        val saved = SavedStateHandle()
        val first = model(saved)
        first.onVisible()
        awaitState(first) { !it.loading && it.overview != null }
        first.show(LibraryScreen.RECENT)
        val recent = awaitState(first) { !it.loading && it.screen == LibraryScreen.RECENT && it.page != null }
        assertEquals(LibraryLevel.ROOT, first.uiState.value.browseParent)
        assertEquals(2L, recent.overview?.visibleTracks)
        assertEquals(listOf("New"), recent.page?.tracks?.map { it.title })
        first.openDetail(checkNotNull(recent.page).tracks.single())
        assertEquals(LibraryScreen.DETAIL, first.uiState.value.screen)
        assertEquals(LibraryListContext.RECENT, first.uiState.value.context)
        first.onHidden()
        awaitCondition { controlled.activeCount == 0 }

        val restored = model(SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) }))
        assertEquals(LibraryScreen.DETAIL, restored.uiState.value.screen)
        assertEquals(LibraryLevel.BROWSE, restored.uiState.value.level)
        assertEquals(LibraryLevel.ROOT, restored.uiState.value.browseParent)
        assertEquals(LibraryListContext.RECENT, restored.uiState.value.context)
        assertNotNull(restored.uiState.value.query.addedSinceEpochMs)
        restored.onVisible()
        val detail = awaitState(restored) { !it.loading && it.page != null && it.detail != null }
        assertEquals("New", detail.detail?.title)
        assertEquals(listOf("New"), detail.page?.tracks?.map { it.title })
        assertEquals(detail.query, detail.page?.view?.query)
        assertTrue(restored.back())
        assertEquals(LibraryScreen.RECENT, restored.uiState.value.screen)
        assertEquals(detail.query, restored.uiState.value.query)
        assertEquals(detail.page?.view, restored.uiState.value.page?.view)
        assertEquals(listOf("New"), restored.uiState.value.page?.tracks?.map { it.title })
        assertTrue(restored.back())
        assertEquals(LibraryLevel.ROOT, restored.uiState.value.level)
        restored.show(LibraryScreen.SEARCH)
        restored.updateSearch("root draft")
        assertTrue(restored.back())
        assertEquals(LibraryLevel.ROOT, restored.uiState.value.level)
        assertEquals("", restored.uiState.value.searchDraft)

        restored.showLocalHome()
        awaitState(restored) { !it.loading && it.page != null }
        restored.show(LibraryScreen.RECENT)
        awaitState(restored) { !it.loading && it.screen == LibraryScreen.RECENT && it.page != null }
        assertTrue(restored.back())
        awaitState(restored) { !it.loading && it.level == LibraryLevel.LOCAL_HOME && it.page != null }
        restored.show(LibraryScreen.SEARCH)
        restored.updateSearch("local draft")
        assertTrue(restored.back())
        awaitState(restored) { !it.loading && it.level == LibraryLevel.LOCAL_HOME && it.page != null }
        assertEquals("", restored.uiState.value.searchDraft)
        assertEquals(1, controlled.maximumActiveCount)
    }

    @Test(timeout = 30_000L)
    fun editingRetiresAnIgnoringNextPageBeforeASubmittedReplacement() = runBlocking {
        index((0..100).map { Fixture("alpha-$it.mp3", "Alpha $it") } + Fixture("beta.mp3", "Beta"))
        val model = visibleModel()
        search(model, "alpha")
        awaitState(model) { !it.loading && it.page?.view?.query?.search == "alpha" }
        val gate = controlled.blockPage("alpha", afterOnly = true)
        model.nextPage()
        awaitCondition { gate.entered.isCompleted }

        model.updateSearch("beta")
        assertTrue(checkNotNull(gate.owner).isCancelled)
        assertNull(model.uiState.value.page)
        assertFalse(model.uiState.value.canPlay)
        assertFalse(model.uiState.value.canReload)
        assertTrue(model.uiState.value.searchIdle)
        model.submitSearch()
        val latest = awaitState(model) { !it.loading && it.page?.view?.query?.search == "beta" }
        assertEquals(listOf("Beta"), latest.page?.tracks?.map { it.title })

        gate.release.complete(Unit)
        awaitCondition { gate.finished.isCompleted }
        assertEquals(latest.page?.view, model.uiState.value.page?.view)
        assertEquals(listOf("Beta"), model.uiState.value.page?.tracks?.map { it.title })
        assertNull(model.uiState.value.issue)
    }

    @Test(timeout = 30_000L)
    fun aCancelledInitialPageCannotPublishItsLateError() = runBlocking {
        index(listOf(Fixture("alpha.mp3", "Alpha"), Fixture("beta.mp3", "Beta")))
        val model = visibleModel()
        val gate = controlled.blockPage("alpha", failure = LibraryIssue.STORAGE_UNAVAILABLE)
        search(model, "alpha")
        awaitCondition { gate.entered.isCompleted }
        model.updateSearch("beta")
        assertTrue(checkNotNull(gate.owner).isCancelled)
        model.submitSearch()
        gate.release.complete(Unit)
        awaitCondition { gate.finished.isCompleted }
        val latest = awaitState(model) { !it.loading && it.page?.view?.query?.search == "beta" }
        assertEquals(listOf("Beta"), latest.page?.tracks?.map { it.title })
        assertNull(latest.issue)
        assertTrue(latest.canPlay)
    }

    @Test(timeout = 30_000L)
    fun aCancelledMiddleWaiterCannotOpenBeforeTheOldLeaseCloses() = runBlocking {
        index(listOf(Fixture("alpha.mp3", "Alpha"), Fixture("beta.mp3", "Beta"), Fixture("gamma.mp3", "Gamma")))
        val model = visibleModel()
        search(model, "alpha")
        awaitState(model) { !it.loading && it.page?.view?.query?.search == "alpha" }
        val gate = controlled.blockClose("alpha")
        model.updateSearch("beta")
        awaitCondition { gate.entered.isCompleted }
        model.submitSearch()
        model.updateSearch("gamma")
        model.submitSearch()
        var playbackCommits = 0
        model.preparePlay(null) { playbackCommits += 1 }

        assertEquals(0, playbackCommits)
        assertEquals(1, controlled.activeCount)
        assertFalse("beta" in controlled.openedSearches)
        assertFalse("gamma" in controlled.openedSearches)
        gate.release.complete(Unit)
        val latest = awaitState(model) { !it.loading && it.page?.view?.query?.search == "gamma" }
        assertEquals(listOf("Gamma"), latest.page?.tracks?.map { it.title })
        assertFalse("beta" in controlled.openedSearches)
        assertEquals(1, controlled.maximumActiveCount)
    }

    @Test(timeout = 30_000L)
    fun searchMatchesEveryIndexedFieldAndBoundsEmptyAndOversizedInput() = runBlocking {
        index(listOf(Fixture("one.mp3", "Title Needle"), Fixture("two.mp3", "Second", artist = "Artist Needle"),
            Fixture("three.mp3", "Third", album = "Album Needle"), Fixture("File Needle.mp3", "Fourth"),
            Fixture("100%_\\ ' 音.mp3", "Symbols")))
        val model = visibleModel()
        for ((term, title) in listOf("title needle" to "Title Needle", "artist needle" to "Second",
            "album needle" to "Third", "file needle" to "Fourth", "%_\\ ' 音" to "Symbols")) {
            search(model, term)
            val state = awaitState(model) { !it.loading && it.page?.view?.query?.search == term }
            assertEquals(listOf(title), state.page?.tracks?.map { it.title })
            assertNull(state.issue)
        }
        search(model, "absent needle")
        val empty = awaitState(model) { !it.loading && it.page?.view?.query?.search == "absent needle" }
        assertEquals(0L, empty.page?.view?.totalCount)
        assertFalse(empty.searchIdle)
        assertNull(empty.issue)

        val before = controlled.openedSearches.size
        model.updateSearch("x".repeat(4097))
        assertEquals(4096, model.uiState.value.searchDraft.length)
        assertFalse(model.uiState.value.searchInputValid)
        assertNull(model.uiState.value.page)
        assertEquals(LibraryIssue.INVALID_INPUT, model.uiState.value.issue)
        model.submitSearch()
        model.reload()
        assertEquals(before, controlled.openedSearches.size)
        model.updateSearch("x".repeat(4096))
        assertTrue(model.uiState.value.searchInputValid)
        model.submitSearch()
        awaitState(model) { !it.loading && it.page?.view?.query?.search?.length == 4096 }
        model.clearSearch()
        model.submitSearch()
        assertTrue(model.uiState.value.searchIdle)
        assertEquals("", model.uiState.value.searchDraft)
        assertEquals("", model.uiState.value.query.search)
        assertNull(model.uiState.value.page)
        assertNull(model.uiState.value.issue)
    }

    @Test(timeout = 30_000L)
    fun backFromSearchDetailReturnsThroughResultsToTheOriginalFolder() = runBlocking {
        index(listOf(Fixture("target.mp3", "Target"), Fixture("other.mp3", "Other")))
        val folder = rootFolder()
        val model = visibleModel()
        model.openFolder(folder)
        val origin = awaitState(model) { !it.loading && it.context == LibraryListContext.FOLDER && it.folder != null }
        val anchor = origin.page?.tracks?.firstOrNull()?.trackKey
        search(model, "target")
        val results = awaitState(model) { !it.loading && it.page?.view?.query?.search == "target" }
        model.openDetail(checkNotNull(results.page).tracks.single())
        assertEquals(LibraryScreen.DETAIL, model.uiState.value.screen)
        assertTrue(model.back())
        assertEquals(LibraryScreen.SEARCH, model.uiState.value.screen)
        assertEquals("target", model.uiState.value.searchDraft)
        assertTrue(model.back())
        val returned = awaitState(model) { !it.loading && it.context == LibraryListContext.FOLDER && it.page != null }
        assertEquals(origin.query, returned.query)
        assertEquals(folder.nodeId, returned.folder?.nodeId)
        assertEquals(anchor, returned.page?.tracks?.firstOrNull()?.trackKey)
        assertEquals("", returned.searchDraft)
        assertFalse(returned.searchSubmitted)
    }

    @Test(timeout = 30_000L)
    fun visibilityKeepsAnUnsubmittedDraftButANewModelRestoresOnlyTheBrowseSource() = runBlocking {
        index(listOf(Fixture("one.mp3", "One")))
        val saved = SavedStateHandle()
        val first = visibleModel(saved)
        val artworkOwner = Any()
        first.onArtworkSettingsVisible(artworkOwner)
        first.chooseCoverRefreshScope(CoverRefreshScope.ALL)
        awaitState(first) { it.preferences.coverRefreshScope == CoverRefreshScope.ALL && it.coverRefreshScope == CoverRefreshScope.ALL }
        first.onArtworkSettingsHidden(artworkOwner)
        assertFalse("library.artwork.scope" in saved.keys())
        first.show(LibraryScreen.RECENT)
        awaitState(first) { !it.loading && it.context == LibraryListContext.RECENT && it.page != null }
        first.show(LibraryScreen.SEARCH)
        first.updateSearch("unsubmitted term")
        val before = controlled.openedSearches.size
        first.reload()
        val subscriptions = controlled.overviewSubscriptionCount
        first.onHidden()
        first.onVisible()
        awaitCondition { controlled.overviewSubscriptionCount > subscriptions }
        assertEquals("unsubmitted term", first.uiState.value.searchDraft)
        assertTrue(first.uiState.value.searchIdle)
        assertFalse(first.uiState.value.loading)
        assertEquals(before, controlled.openedSearches.size)
        assertFalse("library.search" in saved.keys())
        assertEquals(LibraryScreen.RECENT.name, saved.get<String>("library.screen"))

        first.onHidden()
        awaitCondition { controlled.activeCount == 0 }
        val restored = SavedStateHandle(saved.keys().associateWith { saved.get<Any?>(it) })
        val next = visibleModel(restored)
        assertEquals(LibraryScreen.RECENT, next.uiState.value.screen)
        assertEquals("", next.uiState.value.searchDraft)
        assertEquals("", next.uiState.value.query.search)
        assertEquals(CoverRefreshScope.ALL, next.uiState.value.coverRefreshScope)
        assertNull(next.uiState.value.artworkRefreshPreview)
        assertNull(next.uiState.value.artworkRefresh)
        val cold = model(SavedStateHandle(mapOf("library.artwork.scope" to CoverRefreshScope.CURRENT.name)))
        val coldArtworkOwner = Any()
        cold.onArtworkSettingsVisible(coldArtworkOwner)
        awaitState(cold) { it.coverRefreshScope == CoverRefreshScope.ALL }
        assertNull(cold.uiState.value.artworkRefreshPreview)
        assertNull(cold.uiState.value.artworkRefresh)
        val confirmed = app.preferences.state.value as PreferencesState.Ready
        app.preferences.reset(confirmed.preferences.revision, ResetConfirmation.CONFIRMED)
        awaitState(cold) { it.coverRefreshScope == CoverRefreshScope.CURRENT }
        assertNull(cold.uiState.value.artworkRefreshPreview)
        cold.onArtworkSettingsHidden(coldArtworkOwner)
        val legacy = SavedStateHandle(mapOf("library.screen" to LibraryScreen.SEARCH.name,
            "library.context" to LibraryListContext.SEARCH.name, "library.search" to "retired term"))
        val sanitized = model(legacy)
        assertEquals(LibraryScreen.ALL, sanitized.uiState.value.screen)
        assertEquals("", sanitized.uiState.value.searchDraft)
        assertFalse("library.search" in legacy.keys())
        assertNotNull(LibraryViewModel::class.java.getConstructor(Application::class.java, SavedStateHandle::class.java))
    }

    @Test(timeout = 30_000L)
    fun favoriteReadReusesTheSameTargetAndLateFailureCannotOverwriteANewerPageOrHiddenState() = runBlocking {
        val fixtures = (0..100).map { Fixture("song-$it.mp3", "Song $it") }
        index(fixtures)
        val fences = RoomPlaylistFences(database)
        val favorites = RoomPlaylistRepository(database, database.playlistDao(), { 1_000L }, { fixtureEpochMs },
            processId = "search-favorites", folderFenceVerifier = fences, libraryFenceVerifier = fences)
        favorites.initialize()
        val model = visibleModel()
        val initial = checkNotNull(model.uiState.value.page)
        val track = initial.tracks.first()
        suspend fun setFavorite(enabled: Boolean) {
            val current = checkNotNull(favorites.snapshot(PlaylistLimits.FAVORITES_ID))
            favorites.apply(PlaylistMutationRequest("search-favorite:${UUID.randomUUID()}", current.playlistId,
                current.revision, PlaylistMutation.SetFavorite(PlaylistReference(trackKey = track.trackKey), enabled)))
        }
        val first = controlled.blockFavorites(LibraryIssue.STORAGE_UNAVAILABLE)
        setFavorite(true)
        awaitCondition { first.entered.isCompleted }
        index(fixtures + Fixture("extra.mp3", "Extra"))
        awaitState(model) { it.hasNewData && it.overview?.revision != initial.view.revision }
        assertEquals(1, controlled.favoriteRefreshCalls)
        assertTrue(checkNotNull(first.owner).isActive)

        setFavorite(false)
        val updated = awaitState(model) { !it.loading && it.page?.favoriteSnapshot == it.overview?.favoriteSnapshot &&
            it.page?.favoriteSnapshot != initial.favoriteSnapshot }
        assertEquals(2, controlled.favoriteRefreshCalls)
        assertTrue(checkNotNull(first.owner).isCancelled)
        assertEquals(initial.view, updated.page?.view)
        assertEquals(initial.nextCursor, updated.page?.nextCursor)
        first.release.complete(Unit)
        awaitCondition { first.finished.isCompleted }
        assertNull(model.uiState.value.favoriteProjectionIssue)
        assertEquals(updated.page, model.uiState.value.page)

        val hidden = controlled.blockFavorites()
        setFavorite(true)
        awaitCondition { hidden.entered.isCompleted }
        model.onHidden()
        hidden.release.complete(Unit)
        awaitCondition { hidden.finished.isCompleted }
        assertTrue(checkNotNull(hidden.owner).isCancelled)
        assertEquals(updated.page, model.uiState.value.page)
        assertNull(model.uiState.value.favoriteProjectionIssue)
    }

    @Test(timeout = 30_000L)
    fun explicitCompletePlayAndRandomFreezeModeBeforeCommitAndReuseItOnRetry() = runBlocking {
        index((0..100).map { Fixture("song-$it.mp3", "Song $it") })
        val model = visibleModel()
        val page = checkNotNull(model.uiState.value.page)
        val committed = mutableListOf<LibraryQueueCommand>()
        val navigation = mutableListOf<() -> Boolean>()
        val dispatch: (LibraryQueueCommand) -> Unit = { command ->
            committed += command
            navigation += model.capturePlayNavigation(command)
        }
        for (action in listOf(LibraryQueueAction.REPLACE_COMPLETE_LIST, LibraryQueueAction.REPLACE_SHUFFLED_LIST)) {
            val captured = QueueMode(shuffle = action == LibraryQueueAction.REPLACE_COMPLETE_LIST,
                repeat = QueueRepeatMode.SINGLE, cycleLimit = 3)
            seedQueue(captured)
            model.cancelPlay()
            model.preparePlay(null, action, dispatch)
            val draft = checkNotNull(awaitState(model) { !it.playPreparing && it.playDraft?.submittedAction == action }.playDraft)
            assertEquals(captured.copy(shuffle = action == LibraryQueueAction.REPLACE_SHUFFLED_LIST), draft.command.mode)
            assertEquals(page.view.viewId, draft.command.viewId)
            assertEquals(101L, draft.command.viewCount)
            assertEquals(draft.command, committed.last())
            assertTrue(navigation.last().invoke())

            seedQueue(QueueMode(shuffle = !draft.command.mode.shuffle, repeat = QueueRepeatMode.LIST, cycleLimit = 7))
            model.confirmPlay(action, dispatch)
            assertEquals(draft.command, committed.last())
            assertEquals(draft.command, model.uiState.value.playDraft?.command)
            assertTrue(navigation.last().invoke())
        }
        val captured = QueueMode(shuffle = true, repeat = QueueRepeatMode.SINGLE, cycleLimit = 4)
        seedQueue(captured)
        model.cancelPlay()
        assertTrue(navigation.all { !it.invoke() })
        model.preparePlay(page.tracks.first().trackKey, onCommit = dispatch)
        val row = checkNotNull(awaitState(model) { !it.playPreparing && it.playDraft != null }.playDraft)
        assertEquals(captured, row.command.mode)
        assertFalse(model.capturePlayNavigation(row.command).invoke())
        model.confirmPlay(LibraryQueueAction.INSERT_AND_PLAY, dispatch)
        val cancelledNavigation = navigation.last()
        assertTrue(cancelledNavigation())
        model.cancelPlay()
        assertFalse(cancelledNavigation())

        val selected = page.tracks.first().trackKey
        model.preparePlay(selected, LibraryQueueAction.INSERT_AND_PLAY, dispatch)
        awaitState(model) { !it.playPreparing && it.playDraft?.submittedAction == LibraryQueueAction.INSERT_AND_PLAY }
        val hiddenNavigation = navigation.last()
        val owner = model.navigation.value
        assertTrue(hiddenNavigation())
        assertFalse(cancelledNavigation())
        model.onHidden()
        assertTrue(owner.isCurrent)
        assertFalse(hiddenNavigation())
        model.onVisible()
        awaitState(model) { !it.loading && it.page != null && it.page.view != page.view }
        assertSame(owner, model.navigation.value)
        assertFalse(hiddenNavigation())

        model.preparePlay(selected, LibraryQueueAction.INSERT_AND_PLAY, dispatch)
        awaitState(model) { !it.playPreparing && it.playDraft?.submittedAction == LibraryQueueAction.INSERT_AND_PLAY }
        assertTrue(navigation.last().invoke())
        assertFalse(hiddenNavigation())
        model.show(LibraryScreen.ALL)
        assertFalse(owner.isCurrent)
        assertFalse(navigation.last().invoke())
    }

    private suspend fun seedQueue(mode: QueueMode) {
        val previous = app.queues.snapshot()
        val view = FrozenQueueView("mode-view:${UUID.randomUUID()}", 1L, 1L)
        val entry = QueueEntry("mode-entry:${UUID.randomUUID()}", TrackKey(TrackKey.LOCAL_PROVIDER, "mode-track"), 0L, 0L)
        app.queues.replace(QueueReplacementRequest("mode-replace:${UUID.randomUUID()}", previous?.generationId,
            previous?.queueRevision ?: 0L, view, mode), QueuePageSource { offset, _ ->
            QueueInputPage(view, offset, if (offset == 0L) listOf(entry) else emptyList())
        })
    }

    private fun model(saved: SavedStateHandle = SavedStateHandle()): LibraryViewModel {
        val store = ViewModelStore().also { stores += it }
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass == LibraryViewModel::class.java)
                return LibraryViewModel(app, saved, controlled) as T
            }
        }
        return ViewModelProvider(store, factory)[LibraryViewModel::class.java].also { models += it }
    }

    private suspend fun visibleModel(saved: SavedStateHandle = SavedStateHandle()): LibraryViewModel = model(saved).also {
        if (it.uiState.value.level == LibraryLevel.ROOT) it.showLocalHome()
        it.onVisible()
        awaitState(it) { state -> !state.loading && state.page != null }
    }

    private fun search(model: LibraryViewModel, term: String) {
        model.show(LibraryScreen.SEARCH)
        model.updateSearch(term)
        model.submitSearch()
    }

    private suspend fun awaitState(model: LibraryViewModel, predicate: (LibraryUiState) -> Boolean): LibraryUiState =
        withTimeout(10_000L) {
            while (!predicate(model.uiState.value)) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(1L)
            }
            model.uiState.value
        }

    private suspend fun awaitCondition(predicate: () -> Boolean) = withTimeout(10_000L) {
        while (!predicate()) { Shadows.shadowOf(Looper.getMainLooper()).idle(); delay(1L) }
    }

    private data class Fixture(val filename: String, val title: String, val artist: String? = null, val album: String? = null,
        val albumArtist: String? = null)

    private suspend fun index(fixtures: List<Fixture>) {
        val source = library.registerSource(LocalSourceSpec("search-source", LocalSourceKind.TREE,
            "content://search-fixture.invalid/tree/root", authority = "search-fixture.invalid", rootObjectId = "root",
            providerIncarnation = "fixture-instance"), LocalGrantObservation(read = ObservedCapability.AVAILABLE,
            enumerate = ObservedCapability.AVAILABLE))
        val token = library.beginScan(source.spec.sourceId, source.authEpoch, library.rules().revision, ScanMode.FULL)
        library.commitSeen(token, listOf(ObservedCandidate(source.spec.sourceId, "root", source.spec.uri, null,
            "Fixture folder", "vnd.android.document/directory", LocalNodeKind.DIRECTORY)))
        for (batch in fixtures.withIndex().toList().chunked(LibraryLimits.PAGE_SIZE)) {
            library.commitSeen(token, batch.map { (index, fixture) -> ObservedCandidate(source.spec.sourceId, "audio-$index",
                "content://search-fixture.invalid/document/audio-$index", "root", fixture.filename, "audio/mpeg",
                LocalNodeKind.AUDIO, sizeBytes = 128L, providerContentToken = "native:audio-$index:1") })
            library.commitMetadata(token, batch.map { (index, fixture) -> MetadataOutcome("audio-$index",
                LocalAudioMetadata(title = fixture.title, artist = fixture.artist, album = fixture.album,
                    albumArtist = fixture.albumArtist, durationMs = 120_000L)) })
        }
        while (true) {
            val directory = library.nextDirectory(token) ?: break
            library.completeDirectory(token, directory.objectId, true)
        }
        val coverage = ScanCoverage(true, true, true, true, false)
        library.setCoverage(token, coverage)
        var afterAlias: String? = null
        while (true) {
            val staged = library.stageAbsence(token, afterAlias)
            if (staged.complete) break
            afterAlias = staged.nextAliasId
        }
        library.finishScan(token, ScanCounters(), coverage)
    }

    private suspend fun rootFolder(): LibraryFolder {
        val view = library.openView()
        try {
            val node = checkNotNull(database.libraryDao().node("search-source", "root"))
            return checkNotNull(library.folder(view, node.nodeId))
        } finally { library.closeView(view.viewId) }
    }

    private class Gate(val search: String, val afterOnly: Boolean = false, val failure: LibraryIssue? = null) {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var owner: Job? = null
    }

    private class ControlledLibrary(private val actual: LocalLibraryRepository) : LocalLibraryRepository by actual {
        private val lock = Any()
        private val live = linkedMapOf<String, LibraryViewToken>()
        private val opened = mutableListOf<String>()
        private val gates = mutableListOf<Gate>()
        private var pendingPage: Gate? = null
        private var pendingClose: Gate? = null
        private var pendingFavorites: Gate? = null
        private var pendingGroups: Pair<String, Gate>? = null
        private var favoriteReads = 0
        private var subscriptions = 0
        private var maximum = 0
        val activeCount: Int get() = synchronized(lock) { live.size }
        val maximumActiveCount: Int get() = synchronized(lock) { maximum }
        val openedSearches: List<String> get() = synchronized(lock) { opened.toList() }
        val overviewSubscriptionCount: Int get() = synchronized(lock) { subscriptions }
        val favoriteRefreshCalls: Int get() = synchronized(lock) { favoriteReads }

        override fun observeOverview(): Flow<LibraryOverview> = actual.observeOverview().onStart {
            synchronized(lock) { subscriptions += 1 }
        }

        override suspend fun openView(query: LibraryQuery, sort: LibrarySort, owner: LibraryViewOwner): LibraryViewToken =
            actual.openView(query, sort, owner).also { view -> synchronized(lock) {
                live[view.viewId] = view
                opened += query.search
                maximum = maxOf(maximum, live.size)
            } }

        override suspend fun page(view: LibraryViewToken, after: LibraryCursor?, limit: Int): LibraryPage {
            val gate = synchronized(lock) { pendingPage?.takeIf {
                it.search == view.query.search && (!it.afterOnly || after != null)
            }?.also { pendingPage = null } }
            val page = actual.page(view, after, limit)
            if (gate != null) {
                val owner = checkNotNull(currentCoroutineContext()[Job])
                gate.owner = owner
                owner.invokeOnCompletion { gate.finished.complete(Unit) }
                // This artificial result delivery ignores cancellation after the actual query exits.
                withContext(NonCancellable) {
                    gate.entered.complete(Unit)
                    gate.release.await()
                    gate.failure?.let { throw LibraryException(it) }
                }
            }
            return page
        }

        override suspend fun groups(view: LibraryViewToken, kind: LibraryGroupKind, afterKey: String?, limit: Int): LibraryGroupPage {
            val gate = synchronized(lock) { pendingGroups?.takeIf {
                it.first == view.query.artistKey && kind == LibraryGroupKind.ALBUM && afterKey != null
            }?.also { pendingGroups = null }?.second }
            val page = actual.groups(view, kind, afterKey, limit)
            if (gate != null) {
                val owner = checkNotNull(currentCoroutineContext()[Job])
                gate.owner = owner
                owner.invokeOnCompletion { gate.finished.complete(Unit) }
                withContext(NonCancellable) { gate.entered.complete(Unit); gate.release.await() }
            }
            return page
        }

        override suspend fun closeView(viewId: String) {
            val gate = synchronized(lock) { pendingClose?.takeIf {
                it.search == live[viewId]?.query?.search
            }?.also { pendingClose = null } }
            if (gate != null) withContext(NonCancellable) {
                gate.entered.complete(Unit)
                gate.release.await()
            }
            try { actual.closeView(viewId) }
            finally { synchronized(lock) { live.remove(viewId) } }
        }

        override suspend fun refreshFavorites(page: LibraryPage): LibraryPage {
            val gate = synchronized(lock) {
                favoriteReads += 1
                pendingFavorites.also { pendingFavorites = null }
            }
            val result = actual.refreshFavorites(page)
            if (gate != null) {
                val owner = checkNotNull(currentCoroutineContext()[Job])
                gate.owner = owner
                owner.invokeOnCompletion { gate.finished.complete(Unit) }
                withContext(NonCancellable) {
                    gate.entered.complete(Unit)
                    gate.release.await()
                    gate.failure?.let { throw LibraryException(it) }
                }
            }
            return result
        }

        fun blockPage(search: String, afterOnly: Boolean = false, failure: LibraryIssue? = null): Gate = synchronized(lock) {
            Gate(search, afterOnly, failure).also { pendingPage = it; gates += it }
        }
        fun blockGroups(artistKey: String): Gate = synchronized(lock) {
            Gate("").also { pendingGroups = artistKey to it; gates += it }
        }
        fun blockClose(search: String): Gate = synchronized(lock) {
            Gate(search).also { pendingClose = it; gates += it }
        }
        fun blockFavorites(failure: LibraryIssue? = null): Gate = synchronized(lock) {
            Gate("", failure = failure).also { pendingFavorites = it; gates += it }
        }
        fun releaseAll() = synchronized(lock) { gates.forEach { it.release.complete(Unit) } }
    }
}
