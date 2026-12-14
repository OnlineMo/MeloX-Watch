package io.github.onlinemo.meloxwatch.companion.ui

import android.os.Looper
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.companion.data.CompanionConnectionPhase
import io.github.onlinemo.meloxwatch.companion.data.CompanionConnectionState
import io.github.onlinemo.meloxwatch.companion.data.CompanionDocuments
import io.github.onlinemo.meloxwatch.companion.data.CompanionEndpoint
import io.github.onlinemo.meloxwatch.companion.data.CompanionLocalStore
import io.github.onlinemo.meloxwatch.companion.data.CompanionTarget
import io.github.onlinemo.meloxwatch.companion.transfer.CompanionTransferClient
import io.github.onlinemo.meloxwatch.companion.transfer.CompanionWireConnection
import io.github.onlinemo.meloxwatch.companion.transfer.CompanionWireFactory
import io.github.onlinemo.meloxwatch.data.transfer.TransferBearer
import io.github.onlinemo.meloxwatch.data.transfer.TransferCapability
import io.github.onlinemo.meloxwatch.data.transfer.TransferCatalogKind
import io.github.onlinemo.meloxwatch.data.transfer.TransferCatalogPage
import io.github.onlinemo.meloxwatch.data.transfer.TransferCatalogRow
import io.github.onlinemo.meloxwatch.data.transfer.TransferException
import io.github.onlinemo.meloxwatch.data.transfer.TransferDisplayKind
import io.github.onlinemo.meloxwatch.data.transfer.TransferDisplayPatch
import io.github.onlinemo.meloxwatch.data.transfer.TransferDisplayState
import io.github.onlinemo.meloxwatch.data.transfer.TransferFingerprint
import io.github.onlinemo.meloxwatch.data.transfer.TransferIssue
import io.github.onlinemo.meloxwatch.data.transfer.TransferLibraryRevision
import io.github.onlinemo.meloxwatch.data.transfer.TransferLimits
import io.github.onlinemo.meloxwatch.data.transfer.TransferPlaylistEdit
import io.github.onlinemo.meloxwatch.data.transfer.TransferRequest
import io.github.onlinemo.meloxwatch.data.transfer.TransferResponse
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

class CompanionFormInputsTest {
    private val target = TransferFingerprint.digest(byteArrayOf(1))
    private val other = TransferFingerprint.digest(byteArrayOf(2))
    private val fence = TransferLibraryRevision(7L, 3L)

    private fun state(target: TransferFingerprint = this.target, revision: Long = 11L): CompanionUiState {
        val row = TransferCatalogRow.Playlist("playlist:fixture", "Original name", false, revision, 20001L)
        return CompanionUiState(connection = CompanionConnectionState(CompanionConnectionPhase.READY,
            CompanionTarget(target, "Fixture watch"), UUID(0L, 1L).toString(), setOf(TransferCapability.WRITE_PLAYLISTS)),
            playlist = CompanionPlaylistSelection(target, row, fence, UUID(0L, 1L).toString()))
    }

    @Test fun dirtyNameSurvivesSameIdOnAnotherTargetAndRevisionUntilExplicitDiscard() {
        val original = state()
        val inputs = CompanionFormInputs().reconcile(original)
        val pending = checkNotNull(inputs[CompanionFormSlot.PLAYLIST_RENAME]).edited("Uncommitted name", 160)
        val edited = inputs.replace(CompanionFormSlot.PLAYLIST_RENAME, pending)
        for (changed in listOf(state(other), state(revision = 12L))) {
            val preserved = edited.reconcile(changed)
            assertSame(pending, preserved[CompanionFormSlot.PLAYLIST_RENAME])
            assertFalse(pending.key == companionFormKey(changed, CompanionFormSlot.PLAYLIST_RENAME))
            val discarded = preserved.replace(CompanionFormSlot.PLAYLIST_RENAME, null).reconcile(changed)
            assertEquals("Original name", discarded[CompanionFormSlot.PLAYLIST_RENAME]?.value)
            assertFalse(checkNotNull(discarded[CompanionFormSlot.PLAYLIST_RENAME]).sameBinding(pending))
        }
        assertSame(pending, edited.reconcile(original)[CompanionFormSlot.PLAYLIST_RENAME])
    }

    @Test fun oneMoveSlotRetiresItsBindingOnCommitAndRejectsOversizedInput() {
        val base = state()
        val key = checkNotNull(companionFormKey(base, CompanionFormSlot.PLAYLIST_MOVE)).copy(memberId = "member:fixture")
        val inputs = CompanionFormInputs().reconcile(base).replace(CompanionFormSlot.PLAYLIST_MOVE,
            CompanionTextInput.start(key, "1").edited("20001", 19))
        assertEquals(9, CompanionFormSlot.entries.size)
        assertEquals("member:fixture", inputs[CompanionFormSlot.PLAYLIST_MOVE]?.key?.memberId)
        assertEquals("20001", inputs[CompanionFormSlot.PLAYLIST_MOVE]?.value)
        val committed = checkNotNull(inputs[CompanionFormSlot.PLAYLIST_MOVE]).committed()
        assertFalse(committed.dirty)
        assertFalse(committed.sameBinding(checkNotNull(inputs[CompanionFormSlot.PLAYLIST_MOVE])))
        try { committed.edited("1".repeat(20), 19); fail("Oversized pending input must be rejected") }
        catch (_: IllegalArgumentException) { }
    }

    @Test fun aStaleSelectedObjectCannotMakeAnotherConnectedTargetEditable() {
        val base = state()
        val wrongConnection = base.copy(connection = state(other).connection)
        assertEquals(null, companionFormKey(wrongConnection, CompanionFormSlot.PLAYLIST_RENAME))
        assertEquals(null, companionFormKey(wrongConnection, CompanionFormSlot.PLAYLIST_MOVE))
        assertFalse(companionFormControlContext(base) == companionFormControlContext(wrongConnection))
    }
}

/** Real ViewModel, document owner and runtime Composition; the wire fixture replaces sockets only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CompanionFormInputLifecycleTest {
    @get:Rule val temporary = TemporaryFolder()
    private val fixtures = ArrayList<Fixture>()
    private val slot = CompanionFormSlot.PLAYLIST_CREATE

    @After fun retire() {
        fixtures.forEach { fixture ->
            fixture.model.stop()
            awaitUi { !fixture.model.state.value.stopping && !fixture.model.state.value.busy && !fixture.documents.working.value }
            fixture.models.clear()
            awaitUi {
                val field = CompanionViewModel::class.java.getDeclaredField("controlScope").apply { isAccessible = true }
                (field.get(fixture.model) as CoroutineScope).coroutineContext[Job]?.isActive != true
            }
        }
    }

    @Test(timeout = 20_000L) fun openingAuthorizedCatalogPagesLoadsTheSelectedDeviceWithoutAnotherRefresh() {
        val f = fixture(connected = true)
        val destinations = listOf(
            CompanionScreen.LIBRARY to TransferCatalogKind.TRACKS,
            CompanionScreen.PLAYLIST to TransferCatalogKind.PLAYLISTS,
            CompanionScreen.DISPLAY to TransferCatalogKind.ALBUMS,
        )
        for ((screen, kind) in destinations) {
            f.model.openScreen(screen)
            awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current != null }
            val cached = checkNotNull(f.model.state.value.pageWindow.current)
            assertEquals(screen, f.model.state.value.screen)
            assertEquals(kind, cached.page.kind)
            assertEquals(f.target, cached.target)
            assertEquals(f.model.state.value.connection.sessionId, cached.sessionId)
        }
        assertEquals(destinations.map { it.second }, f.factory.pageRequests)
        f.model.openScreen(CompanionScreen.DISPLAY)
        assertEquals(3, f.factory.pageRequests.size)
        assertEquals(0, f.factory.edits)
    }

    @Test(timeout = 20_000L) fun openingCatalogWithoutAuthorizationOrInBackgroundMakesNoReadRequest() {
        val offline = fixture()
        offline.model.openScreen(CompanionScreen.LIBRARY)
        assertEquals(CompanionScreen.LIBRARY, offline.model.state.value.screen)
        assertEquals(null, offline.model.state.value.pageWindow.current)
        assertEquals(0, offline.factory.opens)
        val denied = fixture(connected = true, granted = setOf(TransferCapability.WRITE_PLAYLISTS))
        val opened = denied.factory.opens
        denied.model.openScreen(CompanionScreen.LIBRARY)
        assertEquals(CompanionScreen.LIBRARY, denied.model.state.value.screen)
        assertEquals(null, denied.model.state.value.pageWindow.current)
        assertEquals(opened, denied.factory.opens)
        assertTrue(denied.factory.pageRequests.isEmpty())
        val hidden = fixture(connected = true)
        hidden.model.background()
        awaitUi { !hidden.model.state.value.stopping && !hidden.model.state.value.busy }
        val previous = hidden.model.state.value.screen
        hidden.model.openScreen(CompanionScreen.LIBRARY)
        assertEquals(previous, hidden.model.state.value.screen)
        assertTrue(hidden.factory.pageRequests.isEmpty())
    }

    @Test(timeout = 20_000L) fun cancellingTrackSelectionRestoresTheSamePlaylistMembersWithoutSubmittingAnEdit() {
        val f = fixture(connected = true)
        f.model.refresh(TransferCatalogKind.PLAYLISTS)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current != null }
        val playlist = checkNotNull(f.model.state.value.pageWindow.current).page.rows.single() as TransferCatalogRow.Playlist
        f.model.selectPlaylist(playlist)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.PLAYLIST_MEMBERS }
        val parent = checkNotNull(f.model.state.value.pageWindow.current)
        val members = parent.page.rows.map { (it as TransferCatalogRow.Member).memberId }
        f.model.choosePlaylistTracks()
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.TRACKS }
        assertEquals(CompanionTrackSelection.PLAYLIST_ADD, f.model.state.value.trackSelection)
        val record = f.record.readBytes()
        f.model.cancelTrackSelection()
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.PLAYLIST_MEMBERS }
        val restored = checkNotNull(f.model.state.value.pageWindow.current)
        assertEquals(CompanionScreen.PLAYLIST, f.model.state.value.screen)
        assertEquals(CompanionTrackSelection.NONE, f.model.state.value.trackSelection)
        assertTrue(f.model.state.value.selectedTracks.isEmpty())
        assertEquals(playlist.playlistId, f.model.state.value.pageWindow.parentId)
        assertEquals(parent.target, restored.target)
        assertEquals(parent.sessionId, restored.sessionId)
        assertEquals(members, restored.page.rows.map { (it as TransferCatalogRow.Member).memberId })
        assertArrayEquals(record, f.record.readBytes())
        assertEquals(listOf(TransferCatalogKind.PLAYLISTS, TransferCatalogKind.PLAYLIST_MEMBERS,
            TransferCatalogKind.TRACKS, TransferCatalogKind.PLAYLIST_MEMBERS), f.factory.pageRequests)
        f.model.cancelTrackSelection()
        assertSame(restored, f.model.state.value.pageWindow.current)
        assertEquals(4, f.factory.pageRequests.size)
        f.model.choosePlaylistTracks()
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.TRACKS }
        f.model.background()
        awaitUi { !f.model.state.value.stopping && !f.model.state.value.busy }
        val requests = f.factory.pageRequests.size
        f.model.cancelTrackSelection()
        assertEquals(requests, f.factory.pageRequests.size)
        assertEquals(0, f.factory.edits)
    }

    @Test(timeout = 15_000L) fun rawNameSurvivesNavigationAndRetainedViewModelWhileOldCallbacksRetire() {
        val f = fixture()
        val oldUi = f.mount()
        f.model.editForm(slot, f.model.state.value.formInputs[slot], oldUi, "Pending name")
        val input = checkNotNull(f.model.state.value.formInputs[slot])
        val bytes = f.record.readBytes()
        f.model.navigate(CompanionScreen.LIBRARY)
        f.model.navigate(CompanionScreen.PLAYLIST)
        val replacement = ViewModelProvider(f.models, viewModelFactory {
            initializer { CompanionViewModel(f.documents, f.transfer) }
        })[CompanionViewModel::class.java]
        assertSame(f.model, replacement)
        val currentUi = f.mount()
        f.model.editForm(slot, input, oldUi, "Stale callback")
        f.model.prepareFormPlaylist(slot, input, oldUi)
        f.model.discardForm(slot, input, oldUi)
        assertSame(input, f.model.state.value.formInputs[slot])
        assertArrayEquals(bytes, f.record.readBytes())
        f.model.editForm(slot, input, currentUi, "Continued name")
        assertEquals("Continued name", f.model.state.value.formInputs[slot]?.value)
        assertEquals(0, f.factory.opens)
    }

    @Test(timeout = 15_000L) fun savedDraftRequiresAnExplicitValidSaveAndNeverSubmitsToTheWatch() {
        val f = fixture(connected = true)
        val ui = f.mount()
        f.model.editForm(slot, f.model.state.value.formInputs[slot], ui, " ")
        val invalid = checkNotNull(f.model.state.value.formInputs[slot])
        val bytes = f.record.readBytes()
        f.model.prepareFormPlaylist(slot, invalid, ui)
        awaitUi { !f.model.state.value.busy && f.model.state.value.issue == TransferIssue.INVALID_INPUT }
        assertSame(invalid, f.model.state.value.formInputs[slot])
        assertArrayEquals(bytes, f.record.readBytes())
        f.model.editForm(slot, invalid, ui, "Saved draft")
        val valid = checkNotNull(f.model.state.value.formInputs[slot])
        f.model.prepareFormPlaylist(slot, valid, ui)
        awaitUi { !f.model.state.value.busy && f.model.state.value.local?.playlist?.playlistName == "Saved draft" }
        val draft = checkNotNull(CompanionLocalStore(f.directory).read().playlist)
        assertEquals("Saved draft", (draft.edit as TransferPlaylistEdit.Create).name)
        assertEquals(f.target, draft.target)
        assertFalse(checkNotNull(f.model.state.value.formInputs[slot]).dirty)
        assertFalse(checkNotNull(f.model.state.value.formInputs[slot]).sameBinding(valid))
        assertEquals(0, f.factory.edits)
    }

    @Test(timeout = 15_000L) fun aRealRecordTargetChangePreservesInputAndNeedsExplicitDiscard() {
        val f = fixture()
        val ui = f.mount()
        f.model.editForm(slot, f.model.state.value.formInputs[slot], ui, "Old target input")
        val input = checkNotNull(f.model.state.value.formInputs[slot])
        val other = TransferFingerprint.digest(byteArrayOf(8))
        f.store.update { it.copy(target = CompanionTarget(other, "Other fixture watch")) }
        f.model.reloadLocal()
        awaitUi { !f.model.state.value.busy && f.model.state.value.local?.target?.fingerprint == other }
        val replacement = f.mount()
        assertSame(input, f.model.state.value.formInputs[slot])
        f.model.editForm(slot, input, replacement, "Wrong target input")
        f.model.prepareFormPlaylist(slot, input, replacement)
        assertSame(input, f.model.state.value.formInputs[slot])
        f.model.discardForm(slot, input, replacement)
        val current = checkNotNull(f.model.state.value.formInputs[slot])
        assertEquals(other, current.key.target)
        assertEquals("", current.value)
        f.model.editForm(slot, input, replacement, "Retired form callback")
        assertSame(current, f.model.state.value.formInputs[slot])
        assertEquals(0, f.factory.opens)
    }

    @Test(timeout = 15_000L) fun recyclableContentKeepsInputAndRealPageDisposalRetiresItsLease() {
        val f = fixture()
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        val runner = scope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(InputApplier(), recomposer)
        var page by mutableStateOf(true)
        var item by mutableStateOf(true)
        var captured: CompanionFormUiLease? = null
        var rendered: String? = null
        var itemMounted = false
        try {
            composition.setContent {
                val snapshot by f.model.state.collectAsState()
                if (page) {
                    val ui = rememberCompanionFormUiLease(snapshot, f.model)
                    SideEffect { captured = ui }
                    if (item) {
                        DisposableEffect(Unit) {
                            itemMounted = true
                            onDispose { itemMounted = false }
                        }
                        SideEffect { rendered = snapshot.formInputs[slot]?.value }
                    }
                }
            }
            awaitComposition(clock) { captured != null }
            val originalUi = checkNotNull(captured)
            f.model.editForm(slot, f.model.state.value.formInputs[slot], originalUi, "Recycled name")
            awaitComposition(clock) { rendered == "Recycled name" }
            val input = checkNotNull(f.model.state.value.formInputs[slot])
            item = false
            awaitComposition(clock) { !itemMounted }
            item = true
            awaitComposition(clock) { itemMounted && rendered == "Recycled name" }
            page = false
            val generation = f.model.state.value.formUiGeneration
            awaitComposition(clock) { f.model.state.value.formUiGeneration > generation }
            f.model.editForm(slot, input, originalUi, "Disposed callback")
            assertSame(input, f.model.state.value.formInputs[slot])
            page = true
            awaitComposition(clock) { captured != null && captured !== originalUi }
            f.model.editForm(slot, input, checkNotNull(captured), "Remounted name")
            awaitComposition(clock) { rendered == "Remounted name" }
            assertEquals(0, f.factory.opens)
        } finally {
            composition.dispose(); recomposer.cancel(); runner.cancel(); scope.cancel()
            awaitUi { runner.isCompleted }
        }
    }

    @Test(timeout = 15_000L) fun backgroundRoundTripKeepsInputsButCannotReviveOldControls() {
        val f = fixture()
        val old = f.mount()
        f.model.editForm(slot, f.model.state.value.formInputs[slot], old, "Background input")
        val input = checkNotNull(f.model.state.value.formInputs[slot])
        val bytes = f.record.readBytes()
        f.model.background()
        awaitUi { !f.model.state.value.stopping && !f.model.state.value.busy }
        f.model.foreground()
        awaitUi { !f.model.state.value.busy }
        val current = f.mount()
        f.model.editForm(slot, input, old, "Old foreground callback")
        f.model.prepareFormPlaylist(slot, input, old)
        assertSame(input, f.model.state.value.formInputs[slot])
        f.model.editForm(slot, input, current, "New foreground input")
        assertEquals("New foreground input", f.model.state.value.formInputs[slot]?.value)
        assertArrayEquals(bytes, f.record.readBytes())
        assertEquals(0, f.factory.opens)
    }

    @Test(timeout = 15_000L) fun freshSameValueFencesKeepRenameAndOneMoveInputWithTheExactMember() {
        val f = fixture(connected = true)
        f.model.refresh(TransferCatalogKind.PLAYLISTS, "", null)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.rows?.isNotEmpty() == true }
        val playlist = checkNotNull(f.model.state.value.pageWindow.current).page.rows.single() as TransferCatalogRow.Playlist
        f.model.selectPlaylist(playlist)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.PLAYLIST_MEMBERS }
        val rows = checkNotNull(f.model.state.value.pageWindow.current).page.rows.map { it as TransferCatalogRow.Member }
        val ui = f.mount()
        val move = CompanionFormSlot.PLAYLIST_MOVE
        val rename = CompanionFormSlot.PLAYLIST_RENAME
        f.model.editForm(rename, f.model.state.value.formInputs[rename], ui, "Pending rename")
        val pendingName = checkNotNull(f.model.state.value.formInputs[rename])
        val oldFence = checkNotNull(f.model.state.value.playlist).libraryRevision
        f.model.editMoveForm(rows[0], ui, "2")
        val input = checkNotNull(f.model.state.value.formInputs[move])
        f.model.editMoveForm(rows[1], ui, "1")
        assertSame(input, f.model.state.value.formInputs[move])
        assertEquals(TransferIssue.CONFLICT, f.model.state.value.issue)
        // Real client reads create new fence objects with the same catalog/rules values.
        f.model.refresh(TransferCatalogKind.PLAYLISTS, "", null)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.PLAYLISTS }
        val reread = checkNotNull(f.model.state.value.pageWindow.current).page.rows.single() as TransferCatalogRow.Playlist
        f.model.selectPlaylist(reread)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.PLAYLIST_MEMBERS }
        val freshFence = checkNotNull(f.model.state.value.playlist).libraryRevision
        assertNotSame(oldFence, freshFence)
        assertTrue(oldFence.sameAs(freshFence))
        assertSame(pendingName, f.model.state.value.formInputs[rename])
        assertSame(input, f.model.state.value.formInputs[move])
        val freshUi = f.mount()
        f.model.editForm(rename, pendingName, freshUi, "Restored pending rename")
        assertEquals("Restored pending rename", f.model.state.value.formInputs[rename]?.value)
        f.model.prepareFormPlaylist(move, input, ui)
        assertEquals(null, f.model.state.value.local?.playlist)
        val freshFirst = checkNotNull(f.model.state.value.pageWindow.current).page.rows.first() as TransferCatalogRow.Member
        f.model.editMoveForm(freshFirst, freshUi, "2")
        val restoredMove = checkNotNull(f.model.state.value.formInputs[move])
        assertTrue(restoredMove.sameBinding(input))
        f.model.prepareFormPlaylist(move, restoredMove, freshUi)
        awaitUi { !f.model.state.value.busy && f.model.state.value.local?.playlist?.edit is TransferPlaylistEdit.Move }
        val draft = checkNotNull(CompanionLocalStore(f.directory).read().playlist)
        val edit = draft.edit as TransferPlaylistEdit.Move
        assertEquals(rows[0].memberId, edit.memberId)
        assertEquals(1L, edit.destinationOrdinal)
        assertEquals(playlist.revision, draft.expectedRevision)
        assertEquals(f.target, draft.target)
        assertEquals(0, f.factory.edits)
    }

    @Test(timeout = 15_000L) fun longDisplayNamesBrowseAndReloadWithFreshFencesBeforeExplicitDraftSave() {
        val f = fixture(connected = true)
        val fullName = "A".repeat(TransferLimits.FIELD_CHARACTERS)
        val proposed = "B".repeat(TransferLimits.FIELD_CHARACTERS)
        f.factory.displayName = fullName
        f.model.navigate(CompanionScreen.LIBRARY)
        f.model.refresh(TransferCatalogKind.ALBUMS, "", null)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.rows?.isNotEmpty() == true }
        f.model.browseGroup(checkNotNull(f.model.state.value.pageWindow.current).page.rows.single() as TransferCatalogRow.Group)
        awaitUi { !f.model.state.value.busy && f.model.state.value.group != null }
        f.model.back()
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.ALBUMS }
        assertEquals(CompanionScreen.LIBRARY, f.model.state.value.screen)
        assertEquals(null, f.model.state.value.group)
        assertEquals(0, f.factory.edits)
        f.model.navigate(CompanionScreen.DISPLAY)
        f.model.refresh(TransferCatalogKind.ALBUMS, "", null)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.rows?.isNotEmpty() == true }
        val group = checkNotNull(f.model.state.value.pageWindow.current).page.rows.single() as TransferCatalogRow.Group
        f.model.browseGroup(group)
        awaitUi { !f.model.state.value.busy && f.model.state.value.screen == CompanionScreen.LIBRARY && f.model.state.value.group != null }
        assertEquals(fullName, f.model.state.value.group?.state?.currentName)
        val display = CompanionFormSlot.DISPLAY_RENAME
        assertEquals(fullName, f.model.state.value.formInputs[display]?.value)
        f.model.showGroups(TransferDisplayKind.ALBUM)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.ALBUMS }
        assertEquals(CompanionScreen.DISPLAY, f.model.state.value.screen)
        f.model.selectGroup(checkNotNull(f.model.state.value.pageWindow.current).page.rows.single() as TransferCatalogRow.Group)
        awaitUi { !f.model.state.value.busy && f.model.state.value.screen == CompanionScreen.DISPLAY && f.model.state.value.group != null }
        val oldUi = f.mount()
        f.model.editForm(display, f.model.state.value.formInputs[display], oldUi, proposed)
        val pending = checkNotNull(f.model.state.value.formInputs[display])
        val oldFence = checkNotNull(f.model.state.value.group).state.libraryRevision
        f.model.showGroups(TransferDisplayKind.ALBUM)
        awaitUi { !f.model.state.value.busy && f.model.state.value.pageWindow.current?.page?.kind == TransferCatalogKind.ALBUMS }
        f.model.selectGroup(checkNotNull(f.model.state.value.pageWindow.current).page.rows.single() as TransferCatalogRow.Group)
        awaitUi { !f.model.state.value.busy && f.model.state.value.group != null }
        val freshFence = checkNotNull(f.model.state.value.group).state.libraryRevision
        assertNotSame(oldFence, freshFence)
        assertTrue(oldFence.sameAs(freshFence))
        assertSame(pending, f.model.state.value.formInputs[display])
        val freshUi = f.mount()
        f.model.prepareFormDisplay(pending, oldUi)
        assertEquals(null, f.model.state.value.local?.display)
        f.model.editForm(display, pending, freshUi, proposed)
        f.model.prepareFormDisplay(f.model.state.value.formInputs[display], freshUi)
        awaitUi { !f.model.state.value.busy && f.model.state.value.local?.display != null }
        val draft = checkNotNull(CompanionLocalStore(f.directory).read().display)
        assertEquals(fullName, draft.currentName)
        assertEquals(proposed, (draft.patch as TransferDisplayPatch.Rename).displayName)
        assertEquals(7L, draft.expectedRevision)
        assertTrue(draft.libraryRevision.sameAs(freshFence))
        assertEquals(f.target, draft.target)
        assertEquals(0, f.factory.edits)
    }

    private fun fixture(connected: Boolean = false, granted: Set<TransferCapability> = WireFactory.permissions): Fixture {
        val directory = temporary.newFolder()
        val target = TransferFingerprint.digest(byteArrayOf(1))
        val store = CompanionLocalStore(directory)
        store.update { it.copy(target = CompanionTarget(target, "Fixture watch")) }
        val documents = CompanionDocuments(RuntimeEnvironment.getApplication().contentResolver, store)
        val factory = WireFactory(granted)
        val transfer = CompanionTransferClient(factory)
        val models = ViewModelStore()
        val model = ViewModelProvider(models, viewModelFactory { initializer { CompanionViewModel(documents, transfer) } })[CompanionViewModel::class.java]
        val fixture = Fixture(directory, target, store, documents, factory, transfer, models, model)
        fixtures += fixture
        model.foreground()
        awaitUi { model.state.value.local != null && !model.state.value.busy }
        if (connected) {
            model.editConnection { it.edited(address = "127.0.0.1", port = "8443", label = "Fixture watch",
                fingerprint = target.forLocalDisplay(), code = "12345678", requested = granted) }
            model.pair()
            awaitUi { !model.state.value.busy && model.state.value.connection.phase == CompanionConnectionPhase.WAITING_FOR_WATCH }
            model.authenticate()
            awaitUi { !model.state.value.busy && model.state.value.connection.phase == CompanionConnectionPhase.READY }
        }
        model.navigate(CompanionScreen.PLAYLIST)
        return fixture
    }

    private class Fixture(val directory: File, val target: TransferFingerprint, val store: CompanionLocalStore,
        val documents: CompanionDocuments, val factory: WireFactory, val transfer: CompanionTransferClient,
        val models: ViewModelStore, val model: CompanionViewModel) {
        val record: File get() = File(directory, "state.v2")
        fun mount(): CompanionFormUiLease = CompanionFormUiLease(model.state.value.formUiGeneration).also {
            check(model.activateFormUi(it))
        }
    }

    private class WireFactory(private val granted: Set<TransferCapability>) : CompanionWireFactory {
        var opens = 0
        var edits = 0
        val pageRequests = ArrayList<TransferCatalogKind>()
        var displayName = "Original display"
        private var current: CompanionWireConnection? = null
        override val retirementRequired: Boolean = false
        override suspend fun open(endpoint: CompanionEndpoint, target: TransferFingerprint, expectedSession: String?): CompanionWireConnection {
            opens++
            return object : CompanionWireConnection {
                override val greetingObservedAtMs = System.nanoTime() / 1_000_000L
                override val greeting = TransferResponse.Greeting(UUID(0L, 0L).toString(), target, UUID(0L, 1L).toString(), TransferLimits.SESSION_MS)
                override val peer = TransferFingerprint.digest(byteArrayOf(2))
                override var retired = false
                override val accepting: Boolean get() = !retired
                override suspend fun exchange(request: TransferRequest): TransferResponse = when (request) {
                    is TransferRequest.Pair -> TransferResponse.PairPending(request.requestId)
                    is TransferRequest.Authenticate -> TransferResponse.Authenticated(request.requestId,
                        TransferBearer.fromWire(ByteArray(32) { 9 }), granted, TransferLimits.TOKEN_MS)
                    is TransferRequest.CloseCatalogView -> TransferResponse.Cancelled(request.requestId)
                    is TransferRequest.ReadDisplay -> TransferResponse.DisplayState(request.requestId,
                        TransferDisplayState(request.kind, request.entityId, 7L, TransferLibraryRevision(7L, 3L), displayName, 2L))
                    else -> { edits++; throw TransferException(TransferIssue.INVALID_INPUT) }
                }
                override suspend fun page(request: TransferRequest.ReadPage): TransferCatalogPage {
                    pageRequests += request.kind
                    val rows = when (request.kind) {
                        TransferCatalogKind.PLAYLISTS -> listOf(TransferCatalogRow.Playlist("playlist:fixture", "Original playlist", false, 11L, 2L))
                        TransferCatalogKind.PLAYLIST_MEMBERS -> listOf(
                            TransferCatalogRow.Member("member:first", 0L, null, "First", "", false),
                            TransferCatalogRow.Member("member:second", 1L, null, "Second", "", false),
                        )
                        TransferCatalogKind.ALBUMS, TransferCatalogKind.ARTISTS -> listOf(
                            TransferCatalogRow.Group("album:fixture", displayName, "", 2L, 7L))
                        else -> emptyList()
                    }
                    return TransferCatalogPage(request.kind, UUID(0L, 4L).toString(), 11L,
                        TransferLibraryRevision(7L, 3L), rows.size.toLong(), 0L, rows, null)
                }
                override fun close(): Deferred<Unit> { retired = true; return CompletableDeferred(Unit) }
                override suspend fun retryRetirement() { retired = true }
            }.also { current = it }
        }
        override fun stop(): Deferred<Unit> = current?.close() ?: CompletableDeferred(Unit)
        override suspend fun retryRetirement() { current?.retryRetirement() }
        companion object {
            val permissions = setOf(TransferCapability.READ_LIBRARY, TransferCapability.WRITE_PLAYLISTS, TransferCapability.WRITE_DISPLAY_METADATA)
        }
    }

    private class InputApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private fun awaitComposition(clock: BroadcastFrameClock, condition: () -> Boolean) = awaitUi {
        Snapshot.sendApplyNotifications(); clock.sendFrame(System.nanoTime())
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun awaitUi(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            assertTrue("The controlled operation did not finish within its deadline", System.nanoTime() < deadline)
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L))
        }
    }
}
