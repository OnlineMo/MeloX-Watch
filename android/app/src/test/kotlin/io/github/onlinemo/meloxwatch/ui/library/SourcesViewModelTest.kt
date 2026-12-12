package io.github.onlinemo.meloxwatch.ui.library

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.ViewModelStore
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.backup.BackupStartupState
import io.github.onlinemo.meloxwatch.data.artwork.embeddedPng
import io.github.onlinemo.meloxwatch.data.artwork.png
import io.github.onlinemo.meloxwatch.data.lyrics.load.LocalLyricsLoadResult
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadBinding
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadRequest
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadSelection
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.data.local.FixtureAudioProvider
import io.github.onlinemo.meloxwatch.data.local.LocalInputLimits
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.local.ObservedCapability
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.local.fixtureAudioProvider
import io.github.onlinemo.meloxwatch.data.local.fixtureDescriptor
import io.github.onlinemo.meloxwatch.data.local.fixtureMediaProvider
import io.github.onlinemo.meloxwatch.data.scan.ScanPhase
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.playback.LocalQueueCommand
import io.github.onlinemo.meloxwatch.playback.PlaybackCommands
import io.github.onlinemo.meloxwatch.ui.ProbePage
import io.github.onlinemo.meloxwatch.ui.ProbeViewModel
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource

/** Real document reads and main-Looper cancellation; native audio decoding remains device evidence. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = MeloXApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
class SourcesViewModelTest {
    private lateinit var app: MeloXApplication
    private lateinit var store: ViewModelStore
    private lateinit var savedState: SavedStateHandle
    private lateinit var viewModel: SourcesViewModel
    private var beforeMetadata: (() -> Unit)? = null
    private val releases = mutableListOf<CountDownLatch>()

    @Before
    fun createViewModel() = runBlocking {
        app = RuntimeEnvironment.getApplication() as MeloXApplication
        // 正常预览用例须先等真实恢复退出共享IO通道，不能把启动占用当成选择结果。
        withTimeout(10_000L) {
            while (app.backups.startup.value is BackupStartupState.Loading) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                delay(1L)
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
        }
        assertTrue(app.backups.startup.value is BackupStartupState.Ready)
        store = ViewModelStore()
        savedState = SavedStateHandle()
        viewModel = createSourcesModel()
        // Only the platform decoder is controlled; source identity, file bytes and proof use production code.
        DataSource.setFileDescriptorTransform { _, _ -> beforeMetadata?.invoke(); METADATA_SOURCE }
        ShadowMediaMetadataRetriever.addMetadata(METADATA_SOURCE, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO, "yes")
        ShadowMediaMetadataRetriever.addMetadata(METADATA_SOURCE, MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO, "no")
        ShadowMediaMetadataRetriever.addMetadata(METADATA_SOURCE, MediaMetadataRetriever.METADATA_KEY_DURATION, "60000")
        ShadowMediaMetadataRetriever.addMetadata(METADATA_SOURCE, MediaMetadataRetriever.METADATA_KEY_MIMETYPE, "audio/mpeg")
    }

    @After
    fun releaseViewModel() = runBlocking {
        releases.forEach { it.countDown() }
        store.clear()
        awaitState { !it.working }
        withTimeout(10_000L) { app.localProviderIo.awaitIdle() }
        beforeMetadata = null
        ShadowMediaMetadataRetriever.reset()
    }

    @Test
    fun scanFilterDefaultsStayInTheDraftUntilSaveAndCancelPreservesTheSavedRule() = runBlocking {
        app.library.setShortAudioFilter(app.library.rules().revision, true)
        viewModel.onVisible()
        awaitState { !it.working && it.rules?.shortAudioFilter == true }
        val trackCount = app.library.overview().totalTracks
        viewModel.restoreFilterDefaults()
        assertEquals(false, viewModel.uiState.value.filterDraft)
        assertTrue(app.library.rules().shortAudioFilter)
        viewModel.cancelFilter()
        assertNull(viewModel.uiState.value.filterDraft)
        assertTrue(app.library.rules().shortAudioFilter)
        viewModel.restoreFilterDefaults()
        viewModel.saveFilter()
        awaitState { !it.working && it.filterDraft == null && it.rules?.shortAudioFilter == false }
        assertFalse(app.library.rules().shortAudioFilter)
        assertEquals(trackCount, app.library.overview().totalTracks)
    }

    @Test(timeout = 30_000L)
    fun aFilterProposalSurvivesAFreshOwnerButCannotWriteUntilExplicitReview(): Unit = runBlocking {
        val original = app.library.rules()
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
        val scan = app.scans.state.value
        viewModel.editFilter()
        val draft = requireNotNull(viewModel.uiState.value.filterDraft)
        recreateFilterEditor()
        val restored = viewModel.uiState.value
        assertEquals(draft, restored.filterDraft)
        assertEquals(original.revision, restored.filterBaseRevision)
        assertTrue(restored.filterRequiresReview)
        assertFalse(restored.canSaveFilter)
        viewModel.saveFilter()
        assertEquals(original, app.library.rules())
        assertEquals(scan, app.scans.state.value)

        viewModel.reviewFilter()
        awaitState { !it.working && it.canSaveFilter }
        assertEquals(original, app.library.rules())
        viewModel.saveFilter()
        awaitState { !it.working && it.filterDraft == null }
        assertEquals(draft, app.library.rules().shortAudioFilter)
        assertEquals(scan, app.scans.state.value)
        assertTrue(savedState.keys().isEmpty())
    }

    @Test(timeout = 30_000L)
    fun leavingOrBackgroundingThePageRetiresReadinessButKeepsTheFilterDraft(): Unit = runBlocking {
        val original = app.library.rules()
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
        viewModel.restoreFilterDefaults()
        val draft = viewModel.uiState.value.filterDraft
        assertNotNull(draft)
        viewModel.onBackground()
        viewModel.saveFilter()
        assertEquals(original, app.library.rules())
        assertTrue(viewModel.uiState.value.filterRequiresReview)
        viewModel.onHidden()
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
        assertEquals(draft, viewModel.uiState.value.filterDraft)
        assertFalse(viewModel.uiState.value.canSaveFilter)
        viewModel.reviewFilter()
        awaitState { !it.working && it.canSaveFilter }
        assertEquals(original, app.library.rules())
    }

    @Test(timeout = 30_000L)
    fun aRulesChangeAfterReviewKeepsTheDraftAndRequiresANewExplicitRead(): Unit = runBlocking {
        val original = app.library.rules()
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
        viewModel.editFilter()
        val draft = requireNotNull(viewModel.uiState.value.filterDraft)
        recreateFilterEditor()
        val changed = app.library.setShortAudioFilter(original.revision, draft)
        viewModel.reload()
        awaitState { !it.working && it.rules?.revision == changed.revision }
        assertEquals(original.revision, viewModel.uiState.value.filterBaseRevision)
        assertTrue(viewModel.uiState.value.filterRequiresReview)
        viewModel.saveFilter()
        assertEquals(changed, app.library.rules())
        viewModel.reviewFilter()
        awaitState { !it.working && it.canSaveFilter }

        val newer = app.library.setShortAudioFilter(changed.revision, !draft)
        viewModel.saveFilter()
        val conflicted = awaitState { !it.working && it.notice == SourcesNotice.RULES_CONFLICT }
        assertEquals(draft, conflicted.filterDraft)
        assertTrue(conflicted.filterRequiresReview)
        assertFalse(conflicted.canSaveFilter)
        assertEquals(newer, app.library.rules())
        viewModel.reviewFilter()
        awaitState { !it.working && it.canSaveFilter && it.filterBaseRevision == newer.revision }
        viewModel.saveFilter()
        awaitState { !it.working && it.filterDraft == null }
        assertEquals(draft, app.library.rules().shortAudioFilter)
    }

    @Test(timeout = 30_000L)
    fun reviewingThenBackgroundingTheDraftDoesNotDrainAnUnrelatedProviderRead(): Unit = runBlocking {
        val original = app.library.rules()
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
        viewModel.restoreFilterDefaults()
        viewModel.onBackground()
        viewModel.onVisible()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val shared = sharedReader(scope, "filter-review-provider-reader")
        try {
            assertTrue(shared.entered.await(5L, TimeUnit.SECONDS))
            viewModel.reviewFilter()
            awaitState { !it.working && it.canSaveFilter }
            assertFalse(shared.job.isCompleted)
            assertFalse(shared.closed.get())
            assertEquals(original, app.library.rules())
            viewModel.onBackground()
            viewModel.saveFilter()
            assertNotNull(viewModel.uiState.value.filterDraft)
            assertTrue(viewModel.uiState.value.filterRequiresReview)
            assertEquals(original, app.library.rules())
            assertFalse(shared.job.isCompleted)
        } finally {
            shared.release.countDown()
            shared.job.await()
            scope.cancel()
        }
    }

    @Test(timeout = 30_000L)
    fun cancellingAndRejectingCorruptRestorationLeaveTheSavedRulesUntouched(): Unit = runBlocking {
        val original = app.library.rules()
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
        viewModel.editFilter()
        val key = savedState.keys().single()
        viewModel.cancelFilter()
        recreateFilterEditor()
        assertNull(viewModel.uiState.value.filterDraft)
        assertTrue(savedState.keys().isEmpty())
        assertEquals(original, app.library.rules())

        savedState[key] = arrayListOf<Any>(1, -1L, true)
        recreateFilterEditor()
        assertTrue(viewModel.uiState.value.filterDraftRejected)
        assertNull(viewModel.uiState.value.filterDraft)
        assertFalse(viewModel.uiState.value.canSaveFilter)
        assertTrue(savedState.keys().isEmpty())
        assertEquals(original, app.library.rules())
    }

    @Test
    fun anUnownedPermissionReturnAndAnUnavailablePrimaryVolumeDoNotRegisterAMediaSource() = runBlocking {
        viewModel.onVisible()
        awaitState { !it.working && it.page != null }
        val sources = app.library.overview().sourceCount
        assertFalse(viewModel.prepareMediaStore(primary = true))
        viewModel.addMediaStore()
        awaitState { !it.working }
        assertEquals(sources, app.library.overview().sourceCount)
        assertNull(viewModel.uiState.value.sourceIssue)
    }

    @Test
    fun latestSelectionWaitsForAnIgnoringReaderAndDiscardsTheIntermediateRequest() = runBlocking {
        val old = fixture("old")
        val intermediate = fixture("intermediate")
        val latest = fixture("latest")
        val gate = blockQuery(old.provider)
        select(old)
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS))

        select(intermediate)
        select(latest)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.uiState.value.stopping)
        assertNull(viewModel.uiState.value.selected)
        assertEquals(0, intermediate.provider.queryReads)
        assertEquals(0, latest.provider.queryReads)

        gate.release.countDown()
        val state = awaitState { !it.working && it.selected?.observation?.source?.uri == latest.uri.toString() }
        assertEquals(0, intermediate.provider.queryReads)
        assertNull(state.sourceIssue)
        assertFalse(state.stopping)
        assertEquals(latest.file.name, state.selected?.entry?.displayName)
        assertNotNull(state.selected?.verifiedContentToken)
    }

    @Test
    fun hidingInvalidatesBothTheRunningPreviewAndItsPendingReplacement() = runBlocking {
        val old = fixture("hidden-old")
        val next = fixture("hidden-next")
        val gate = blockQuery(old.provider)
        select(old)
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS))
        select(next)

        viewModel.onHidden()
        gate.release.countDown()
        val state = awaitState { !it.working }
        assertNull(state.selected)
        assertEquals(0, next.provider.queryReads)
    }

    @Test
    fun beginningReauthorizationCannotLetTheOldPreviewOverwriteTheNewSource() = runBlocking {
        val old = fixture("reauth-old")
        val replacement = fixture("reauth-original")
        val original = fixtureDescriptor(replacement.authority, replacement.file.length()).source
        val gate = blockQuery(old.provider)
        select(old)
        assertTrue(gate.entered.await(5, TimeUnit.SECONDS))

        viewModel.beginReauthorization(original)
        gate.release.countDown()
        val cancelled = awaitState { !it.working }
        assertNull(cancelled.selected)
        assertEquals(original, cancelled.reauthorization)

        select(replacement)
        val state = awaitState { !it.working && it.selected != null }
        val selection = requireNotNull(state.selected)
        assertEquals(original, selection.original)
        assertEquals(original.spec.sourceId, selection.observation.source.sourceId)
        assertEquals(original.spec.sourceId, selection.observation.root.sourceId)
        assertNull(state.sourceIssue)
    }

    @Test
    fun aStableWeakPreviewNeedsAnExplicitPlayAndRetainsItsQueueIdentityOnRefresh() = runBlocking {
        val selectedFile = fixture("explicit-play")
        selectedFile.file.writeBytes(directPlaybackTags())
        val sourceCount = app.library.overview().sourceCount
        val trackCount = app.library.overview().totalTracks
        val played = mutableListOf<QueueEntry>()
        select(selectedFile)
        val preview = requireNotNull(awaitState { !it.working && it.selected != null }.selected)
        assertTrue(requireNotNull(preview.verifiedContentToken).matches(Regex("sha256:[0-9a-f]{64}")))
        assertEquals(ObservedCapability.UNAVAILABLE, preview.observation.access.persistedRead)
        assertTrue(played.isEmpty())

        viewModel.playSelected { played += it }
        val state = awaitState { !it.working && played.size == 1 }
        val current = requireNotNull(state.selected)
        assertEquals(preview.entry?.queueEntryId, played.single().queueEntryId)
        assertEquals(preview.entry?.trackKey, played.single().trackKey)
        assertEquals(preview.verifiedContentToken, current.verifiedContentToken)
        assertNull(state.sourceIssue)
        app.queues.initialize()
        assertNull(app.directPlaybackReads.metadata(played.single()))
        val command = PlaybackCommands.readLocal(PlaybackCommands.localArguments(played.single(), app.queues.snapshot(), "direct-read"))
        app.queues.replace(command.request, command.source)
        // Delayed first resource use must not expire a still-current direct playback selection.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(61_000L, TimeUnit.MILLISECONDS)
        val metadata = requireNotNull(app.directPlaybackReads.metadata(played.single()))
        assertEquals(current.metadata, metadata.metadata)
        val context = app.lyricsContexts.resolve(played.single())
        assertTrue(context.directPlayback)
        assertNull(context.siblingScope)
        assertEquals(metadata.read, context.audio)
        app.artworks.acquire(context.audio, ArtworkReadPath.LOCAL_EXTRACT)!!.use { image ->
            assertEquals(10, image.bitmap.width)
            assertEquals(5, image.bitmap.height)
        }
        val read = context.audio
        val request = LyricsLoadRequest(LyricsLoadBinding(read.trackKey, read.location.locationId,
            read.location.contentRevision, read.source.spec.sourceId, read.source.revision, read.source.authEpoch, 1L, 1L),
            LyricsLoadSelection.Automatic())
        app.lyricsAuthority.install(request)
        try { assertTrue(app.lyricsLoader.load(request) is LocalLyricsLoadResult.Loaded) }
        finally { app.lyricsAuthority.retire(request) }
        assertEquals(sourceCount, app.library.overview().sourceCount)
        assertEquals(trackCount, app.library.overview().totalTracks)
        val replacement = played.single().copy(queueEntryId = java.util.UUID.randomUUID().toString())
        val other = PlaybackCommands.readLocal(PlaybackCommands.localArguments(replacement, app.queues.snapshot(), "direct-retire"))
        app.queues.replace(other.request, other.source)
        assertNull(app.directPlaybackReads.metadata(played.single()))
        assertFalse(app.lyricsContexts.isCurrent(context))
        // A second direct play of the same file selects its new entry rather than an older matching slot.
        app.directPlaybackReads.register(replacement, current.observation, requireNotNull(current.metadata), current.verifiedContentToken)
        val replacedMetadata = requireNotNull(app.directPlaybackReads.metadata(replacement))
        val replacedContext = app.lyricsContexts.resolve(replacement)
        assertTrue(replacedContext.directPlayback)
        assertEquals(replacedMetadata.read, replacedContext.audio)
        assertEquals("direct-v1:${replacement.queueEntryId}", replacedMetadata.read.aliasId)
        assertNull(app.directPlaybackReads.metadata(played.single()))
        assertFalse(app.lyricsContexts.isCurrent(context))
        assertEquals(sourceCount, app.library.overview().sourceCount)
        assertEquals(trackCount, app.library.overview().totalTracks)
    }

    @Test
    fun aFullLengthMetadataTitleSurvivesPreviewAndExplicitPlayUsesABoundedCommandSummary() = runBlocking {
        val title = "音".repeat(4096)
        ShadowMediaMetadataRetriever.addMetadata(METADATA_SOURCE, MediaMetadataRetriever.METADATA_KEY_TITLE, title)
        val selectedFile = fixture("long-title")
        select(selectedFile)
        val preview = requireNotNull(awaitState { !it.working && it.selected != null }.selected)
        assertEquals(title, preview.metadata?.title)
        assertEquals(title, preview.entry?.displayName)
        var command: LocalQueueCommand? = null

        viewModel.playSelected { current ->
            command = PlaybackCommands.readLocal(PlaybackCommands.localArguments(current, null, "long-title-play"))
        }
        val state = awaitState { !it.working && command != null }
        val transmitted = requireNotNull(command).source.read(0L, 1).entries.single()
        assertEquals(title, state.selected?.metadata?.title)
        assertEquals(title, state.selected?.entry?.displayName)
        assertEquals(title.take(2048), transmitted.displayName)
        assertEquals(preview.entry?.queueEntryId, transmitted.queueEntryId)
        assertEquals(preview.entry?.trackKey, transmitted.trackKey)
        assertEquals(preview.entry?.location?.uri, transmitted.location?.uri)
        assertEquals(preview.verifiedContentToken, state.selected?.verifiedContentToken)
        assertNull(state.sourceIssue)
    }

    @Test
    fun sameNameAndSizeReplacementAfterPreviewCannotBePlayed() = runBlocking {
        val selectedFile = fixture("replaced-after-preview")
        val played = mutableListOf<QueueEntry>()
        select(selectedFile)
        awaitState { !it.working && it.selected != null }
        val previousSize = selectedFile.file.length()
        selectedFile.file.writeBytes(ByteArray(previousSize.toInt()) { 7 })
        assertEquals(previousSize, selectedFile.file.length())

        viewModel.playSelected { played += it }
        val state = awaitState { !it.working && it.sourceIssue != null }
        assertEquals(SourceReadIssue.SOURCE_CHANGED, state.sourceIssue)
        assertNull(state.selected)
        assertTrue(played.isEmpty())
    }

    @Test
    fun sameSizeReplacementDuringMetadataExtractionCannotPublishAPreviewProof() = runBlocking {
        val selectedFile = fixture("replaced-during-metadata")
        var replaced = false
        beforeMetadata = {
            if (!replaced) {
                replaced = true
                selectedFile.file.writeBytes(ByteArray(selectedFile.file.length().toInt()) { 9 })
            }
        }
        select(selectedFile)

        val state = awaitState { !it.working && it.sourceIssue != null }
        assertTrue(replaced)
        assertEquals(SourceReadIssue.SOURCE_CHANGED, state.sourceIssue)
        assertNull(state.selected)
    }

    @Test
    fun aLargeWeakAudioCanBePreviewedWithoutInventingACompleteContentProof() = runBlocking {
        val selectedFile = fixture("large-weak")
        RandomAccessFile(selectedFile.file, "rw").use { it.setLength(LocalInputLimits.READ_PROOF_BYTES + 1L) }
        select(selectedFile)

        val state = awaitState { !it.working && it.selected != null }
        assertNotNull(state.selected?.metadata)
        assertNotNull(state.selected?.entry)
        assertNull(state.selected?.verifiedContentToken)
        assertNull(state.sourceIssue)
    }

    @Test
    fun openOnlyPermissionLossAfterPreviewCannotReachThePlayCallback() = runBlocking {
        val selectedFile = fixture("open-denied")
        val played = mutableListOf<QueueEntry>()
        select(selectedFile)
        awaitState { !it.working && it.selected != null }
        selectedFile.provider.openDenied = true

        viewModel.playSelected { played += it }
        val state = awaitState { !it.working && it.sourceIssue != null }
        assertEquals(SourceReadIssue.PERMISSION_DENIED, state.sourceIssue)
        assertTrue(played.isEmpty())
    }

    @Test
    fun retainingAccessWithoutReturnedGrantFlagsCannotFabricatePersistence() = runBlocking {
        val selectedFile = fixture("missing-grant")
        select(selectedFile)
        val preview = requireNotNull(awaitState { !it.working && it.selected != null }.selected)

        viewModel.persistSelectedAccess()
        val state = awaitState { !it.working && it.selected?.observation?.access?.persistenceAttempted == true }
        val retained = requireNotNull(state.selected)
        assertEquals(ObservedCapability.UNAVAILABLE, retained.observation.access.persistedRead)
        assertTrue(retained.observation.access.persistenceRejected)
        assertEquals(preview.entry?.queueEntryId, retained.entry?.queueEntryId)
        assertEquals(preview.verifiedContentToken, retained.verifiedContentToken)
    }

    @Test
    fun aSharedApplicationReaderDelaysOnlyTheLatestSelectionAndHidingRetiresItsUnadmittedWait() = runBlocking {
        val first = fixture("shared-first")
        val intermediate = fixture("shared-intermediate")
        val latest = fixture("shared-latest")
        // Complete the real startup owner before the reader blocks subsequent selection reads.
        visibleSources()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val shared = sharedReader(scope, "foreground-journal")
        try {
            assertTrue(shared.entered.await(5L, TimeUnit.SECONDS))
            select(first)
            val waiting = awaitState { it.waitingForFileOperation }
            assertTrue(waiting.working)
            assertNull(waiting.sourceIssue)
            assertNull(waiting.selected)
            assertEquals(0, first.provider.queryReads)

            // 只推进主Looper的虚拟时间，不让外部真实文件读提前关闭。
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(4_000L, TimeUnit.MILLISECONDS)
            assertTrue(viewModel.uiState.value.working)
            assertTrue(viewModel.uiState.value.waitingForFileOperation)
            assertFalse(shared.closed.get())
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(4_000L, TimeUnit.MILLISECONDS)
            val expired = awaitState { !it.working && it.sourceIssue == SourceReadIssue.BUSY }
            assertFalse(expired.waitingForFileOperation)
            assertNull(expired.selected)
            assertEquals(0, first.provider.queryReads)
            assertFalse(shared.job.isCompleted)
            assertFalse(shared.closed.get())

            select(first)
            awaitState { it.waitingForFileOperation }
            viewModel.onHidden()
            val hidden = awaitState { !it.working }
            assertFalse(hidden.waitingForFileOperation)
            assertNull(hidden.selected)
            assertFalse(shared.job.isCompleted)
            assertFalse(shared.closed.get())

            // 前台恢复会继续未完成的输入；先替换它，不能等外部读解除后才提交新选择。
            viewModel.onVisible()
            select(intermediate)
            awaitState { it.waitingForFileOperation }
            select(latest)
            awaitState { it.waitingForFileOperation }
            assertEquals(0, intermediate.provider.queryReads)
            assertEquals(0, latest.provider.queryReads)

            shared.release.countDown()
            shared.job.await()
            val selected = awaitState { !it.working && it.selected != null }
            assertEquals(latest.uri.toString(), selected.selected?.observation?.source?.uri)
            assertEquals(0, first.provider.queryReads)
            assertEquals(0, intermediate.provider.queryReads)
            assertTrue(latest.provider.queryReads > 0)
            assertNull(selected.sourceIssue)
            assertFalse(selected.waitingForFileOperation)
            assertNotNull(selected.selected?.verifiedContentToken)
            assertTrue(shared.closed.get())
        } finally {
            shared.release.countDown()
            shared.job.await()
            scope.cancel()
        }
    }

    @Test
    fun aReaderInsertedAfterMetadataCannotConsumeTheSelectionOrReplaceItsCompleteProof() = runBlocking {
        val selectedFile = fixture("shared-after-metadata")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val shared = sharedReader(scope, "resumed-journal", startImmediately = false)
        val enteredMetadata = CountDownLatch(1)
        val releaseMetadata = CountDownLatch(1)
        releases += releaseMetadata
        val injected = AtomicBoolean(false)
        beforeMetadata = {
            if (injected.compareAndSet(false, true)) {
                shared.job.start()
                enteredMetadata.countDown()
                check(releaseMetadata.await(5L, TimeUnit.SECONDS)) { "METADATA_RELEASE_DEADLINE" }
            }
        }
        try {
            select(selectedFile)
            awaitState { enteredMetadata.count == 0L }
            assertTrue(enteredMetadata.await(1L, TimeUnit.SECONDS))
            // 暂停 main Looper 后释放 metadata，确定另一真实文件读先占槽，再继续后置核验。
            releaseMetadata.countDown()
            assertTrue(shared.entered.await(5L, TimeUnit.SECONDS))
            val waiting = awaitState { it.waitingForFileOperation }
            assertTrue(waiting.working)
            assertNull(waiting.selected)
            assertNull(waiting.sourceIssue)
            assertFalse(shared.closed.get())

            shared.release.countDown()
            shared.job.await()
            val ready = awaitState { !it.working && it.selected != null }
            assertEquals(selectedFile.uri.toString(), ready.selected?.observation?.source?.uri)
            assertEquals(selectedFile.file.name, ready.selected?.entry?.displayName)
            assertNotNull(ready.selected?.verifiedContentToken)
            assertNull(ready.sourceIssue)
            assertFalse(ready.waitingForFileOperation)
            assertTrue(injected.get())
            assertTrue(shared.closed.get())
        } finally {
            releaseMetadata.countDown()
            shared.release.countDown()
            shared.job.start()
            shared.job.await()
            scope.cancel()
        }
    }

    @Test
    fun hidingAfterMetadataHasDrainedDoesNotWaitForTheForeignReaderBeforeTheNextRead() = runBlocking {
        val selectedFile = fixture("shared-after-metadata-hidden")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val shared = sharedReader(scope, "resumed-journal-hidden", startImmediately = false)
        val enteredMetadata = CountDownLatch(1)
        val releaseMetadata = CountDownLatch(1)
        releases += releaseMetadata
        val injected = AtomicBoolean(false)
        beforeMetadata = {
            if (injected.compareAndSet(false, true)) {
                shared.job.start()
                enteredMetadata.countDown()
                check(releaseMetadata.await(5L, TimeUnit.SECONDS)) { "METADATA_RELEASE_DEADLINE" }
            }
        }
        try {
            select(selectedFile)
            awaitState { enteredMetadata.count == 0L }
            releaseMetadata.countDown()
            // Main仍暂停：本次metadata已正常drain，另一读先占槽，选择尚未进入下一读。
            assertTrue(shared.entered.await(5L, TimeUnit.SECONDS))
            viewModel.onHidden()
            val hidden = awaitState { !it.working }
            assertNull(hidden.selected)
            assertFalse(hidden.stopping)
            assertFalse(hidden.waitingForFileOperation)
            assertFalse(shared.job.isCompleted)
            assertFalse(shared.closed.get())
            assertTrue(injected.get())
        } finally {
            releaseMetadata.countDown()
            shared.release.countDown()
            shared.job.start()
            shared.job.await()
            scope.cancel()
        }
    }

    @Test
    fun onlyARejectionBeforeAdmissionCanRetryAndNestedBusyRetainsItsOriginalException() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val shared = sharedReader(scope, "busy-origin")
        try {
            assertTrue(shared.entered.await(5L, TimeUnit.SECONDS))
            val unadmitted = runCatching { app.localProviderIo.read { error("UNADMITTED_ACTION_RAN") } }.exceptionOrNull()
            assertTrue(unadmitted is SourceReadException)
            assertTrue(app.localProviderIo.isAdmissionBusy(unadmitted as SourceReadException))
            assertFalse(shared.closed.get())
            shared.release.countDown()
            shared.job.await()

            val domain = SourceReadException(SourceReadIssue.BUSY)
            val returnedDomain = runCatching { app.localProviderIo.read<Unit> { throw domain } }.exceptionOrNull()
            assertSame(domain, returnedDomain)
            assertFalse(app.localProviderIo.isAdmissionBusy(domain))

            var nested: SourceReadException? = null
            val returnedNested = runCatching {
                app.localProviderIo.read {
                    runBlocking {
                        try { app.localProviderIo.read { Unit } }
                        catch (failure: SourceReadException) { nested = failure; throw failure }
                    }
                }
            }.exceptionOrNull()
            assertNotNull(nested)
            assertSame(nested, returnedNested)
            assertFalse(app.localProviderIo.isAdmissionBusy(requireNotNull(nested)))

            var callback: SourceReadException? = null
            val returnedCallback = runCatching {
                app.localProviderIo.read(admitted = {
                    runBlocking {
                        try { app.localProviderIo.read { Unit } }
                        catch (failure: SourceReadException) { callback = failure; throw failure }
                    }
                }) { Unit }
            }.exceptionOrNull()
            assertNotNull(callback)
            assertSame(callback, returnedCallback)
            assertFalse(app.localProviderIo.isAdmissionBusy(requireNotNull(callback)))
        } finally {
            shared.release.countDown()
            shared.job.await()
            scope.cancel()
        }
    }

    @Test(timeout = 30_000L)
    fun aLegalPickerReturnBeforeForegroundWaitsForTheRealPageAndDoesNotRegisterThePreview(): Unit = runBlocking {
        visibleSources()
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val file = fixture("picker-before-foreground")
        val sources = app.library.overview().sourceCount
        val ticket = requireNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        viewModel.onBackground()
        viewModel.pickerResult(ticket, Activity.RESULT_OK, file.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.uiState.value.awaitingPickerForeground)
        assertEquals(0, file.provider.queryReads)
        assertNull(viewModel.uiState.value.selected)
        assertEquals(sources, app.library.overview().sourceCount)

        viewModel.onVisible()
        val returned = awaitState { !it.working && it.selected?.observation?.source?.uri == file.uri.toString() }
        assertTrue(file.provider.queryReads > 0)
        assertNotNull(returned.selected?.verifiedContentToken)
        assertEquals(ObservedCapability.UNAVAILABLE, returned.selected?.observation?.access?.persistedRead)
        assertEquals(sources, app.library.overview().sourceCount)
        assertFalse(returned.awaitingPickerForeground)
    }

    @Test(timeout = 30_000L)
    fun rapidRealLibraryNavigationRetiresTheOwnerBeforeAnyStateCollectorCanCoalesceIt(): Unit = runBlocking {
        visibleSources()
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val library = libraryModel()
        library.show(LibraryScreen.SOURCES)
        val oldOwner = library.navigation.value
        viewModel.onVisible(oldOwner)
        val file = fixture("picker-library-round-trip")
        val ticket = requireNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        library.show(LibraryScreen.ALL)
        library.show(LibraryScreen.SOURCES)
        assertFalse(oldOwner.isCurrent)
        viewModel.pickerResult(ticket, Activity.RESULT_OK, file.uri, 0)
        viewModel.notePageSelected(true, library.navigation.value)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, file.provider.queryReads)
        assertNull(viewModel.uiState.value.selected)
        assertFalse(viewModel.uiState.value.awaitingPicker)
        assertNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
    }

    @Test(timeout = 30_000L)
    fun synchronousOuterPageNavigationDrainsAnOldPickerEvenWhenTheLibraryScreenStaysSources(): Unit = runBlocking {
        visibleSources()
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val library = libraryModel()
        val probe = ViewModelProvider(store, viewModelFactory {
            initializer { ProbeViewModel(app, SavedStateHandle()) }
        })[ProbeViewModel::class.java]
        val binding = probe.bindUiPresentation(update = { state ->
            viewModel.notePageSelected(state.page == ProbePage.LIBRARY &&
                library.uiState.value.screen == LibraryScreen.SOURCES, library.navigation.value)
        }, retire = {})
        try {
            library.show(LibraryScreen.SOURCES)
            probe.showPage(ProbePage.LIBRARY)
            viewModel.onVisible(library.navigation.value)
            val owner = library.navigation.value
            val file = fixture("picker-outer-round-trip")
            val ticket = requireNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
            probe.showPage(ProbePage.PLAYBACK)
            assertTrue(viewModel.uiState.value.drainingPicker)
            probe.showPage(ProbePage.LIBRARY)
            assertSame(owner, library.navigation.value)
            assertEquals(LibraryScreen.SOURCES, library.uiState.value.screen)
            viewModel.pickerResult(ticket, Activity.RESULT_OK, file.uri, 0)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, file.provider.queryReads)
            assertNull(viewModel.uiState.value.selected)
            assertNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        } finally { binding.close() }
    }

    @Test(timeout = 30_000L)
    fun aFreshExternalInputWinsOverTheOldPickerAndTheOldCallbackCannotReplaceItsPreview(): Unit = runBlocking {
        visibleSources()
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val old = fixture("picker-old-external")
        val fresh = fixture("picker-fresh-external")
        val ticket = requireNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        viewModel.selected(LocalSourceKind.DOCUMENT, fresh.uri, 0)
        val preview = awaitState { !it.working && it.selected?.observation?.source?.uri == fresh.uri.toString() }
        assertTrue(preview.drainingPicker)
        viewModel.pickerResult(ticket, Activity.RESULT_OK, old.uri, 0)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(fresh.uri.toString(), viewModel.uiState.value.selected?.observation?.source?.uri)
        assertEquals(0, old.provider.queryReads)
        assertFalse(viewModel.uiState.value.awaitingPicker)
        assertNull(viewModel.uiState.value.sourceIssue)
    }

    @Test(timeout = 30_000L)
    fun anInvalidExternalInputStillRetiresTheOldPickerAndItsLateResultCannotClearTheError(): Unit = runBlocking {
        visibleSources()
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val file = fixture("picker-invalid-external")
        val ticket = requireNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        viewModel.selected(LocalSourceKind.DOCUMENT, null, 0)
        assertEquals(SourceReadIssue.INVALID_SOURCE, viewModel.uiState.value.sourceIssue)
        viewModel.pickerResult(ticket, Activity.RESULT_OK, file.uri, 0)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(SourceReadIssue.INVALID_SOURCE, viewModel.uiState.value.sourceIssue)
        assertEquals(0, file.provider.queryReads)
        assertNull(viewModel.uiState.value.selected)

        val gate = blockQuery(file.provider)
        val reading = requireNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        viewModel.pickerResult(reading, Activity.RESULT_OK, file.uri, 0)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(gate.entered.await(5L, TimeUnit.SECONDS))
        viewModel.selected(LocalSourceKind.DOCUMENT, null, 0)
        file.provider.denied = true
        gate.release.countDown()
        val retired = awaitState { !it.working }
        assertEquals(SourceReadIssue.INVALID_SOURCE, retired.sourceIssue)
        assertNull(retired.selected)
    }

    @Test(timeout = 30_000L)
    fun aPickerRemovedAfterTheVisibleProbeIsCheckedAgainBeforeTheClickCanLaunch(): Unit = runBlocking {
        installSourcesPicker(app, SourcesPickerKind.FILE)
        visibleSources()
        assertEquals(SourcesEntryAvailability.AVAILABLE, viewModel.uiState.value.entryCapabilities.file)
        removeSourcesPicker(app, SourcesPickerKind.FILE)
        assertNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        assertEquals(SourcesEntryAvailability.UNAVAILABLE, viewModel.uiState.value.entryCapabilities.file)
        assertEquals(SourcesNotice.NO_FILE_PICKER, viewModel.uiState.value.notice)
        assertFalse(viewModel.uiState.value.awaitingPicker)
    }

    @Test(timeout = 30_000L)
    fun readableMediaStoreWorksWithoutEitherPickerAndAHiddenGrantCannotRegisterBeforeForeground(): Unit = runBlocking {
        val emptyMedia = File(app.cacheDir, "sources-empty-media.mp3")
        assertFalse(emptyMedia.exists())
        fixtureMediaProvider(emptyMedia)
        installSourcesMediaPresence(app)
        visibleSources()
        val before = app.library.overview().sourceCount
        assertEquals(SourcesEntryAvailability.UNAVAILABLE, viewModel.uiState.value.entryCapabilities.file)
        assertEquals(SourcesEntryAvailability.UNAVAILABLE, viewModel.uiState.value.entryCapabilities.tree)
        assertEquals(SourcesEntryAvailability.AVAILABLE, viewModel.uiState.value.entryCapabilities.media)
        assertEquals(SourcesMediaPermission.REQUESTABLE, viewModel.uiState.value.mediaPermission)
        val ticket = requireNotNull(viewModel.beginPicker(SourcesPickerKind.MEDIA_ALL))
        viewModel.onBackground()
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        viewModel.mediaPermissionResult(ticket, granted = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.uiState.value.awaitingPickerForeground)
        assertEquals(before, app.library.overview().sourceCount)

        viewModel.onVisible()
        val added = awaitState { !it.working && it.notice == SourcesNotice.ADDED && it.scan?.phase == ScanPhase.COMPLETED }
        assertEquals(before + 1L, app.library.overview().sourceCount)
        assertEquals(LocalSourceKind.MEDIA_STORE, added.page?.sources?.single()?.spec?.kind)
        assertEquals("external", added.page?.sources?.single()?.spec?.mediaVolume)
        assertEquals(SourcesMediaPermission.GRANTED, added.mediaPermission)
        assertNull(added.sourceIssue)
        viewModel.mediaPermissionResult(ticket, granted = true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before + 1L, app.library.overview().sourceCount)
    }

    @Test(timeout = 30_000L)
    fun permanentMediaDenialKeepsTheSettingsPathAndANewRealGrantChangesOnlyPermissionState(): Unit = runBlocking {
        installSourcesMediaPresence(app)
        visibleSources()
        val before = app.library.overview().sourceCount
        val ticket = requireNotNull(viewModel.beginPicker(SourcesPickerKind.MEDIA_ALL))
        viewModel.onBackground()
        viewModel.mediaPermissionResult(ticket, granted = false, permanentlyDenied = true)
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
        assertEquals(SourcesEntryAvailability.AVAILABLE, viewModel.uiState.value.entryCapabilities.media)
        assertEquals(SourcesMediaPermission.SETTINGS_ONLY, viewModel.uiState.value.mediaPermission)
        assertNull(viewModel.beginPicker(SourcesPickerKind.MEDIA_ALL))
        assertEquals(before, app.library.overview().sourceCount)
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.READ_EXTERNAL_STORAGE)
        viewModel.refreshEntryCapabilities()
        assertEquals(SourcesMediaPermission.GRANTED, viewModel.uiState.value.mediaPermission)
        assertNull(viewModel.uiState.value.mediaReadIssue)
        assertEquals(before, app.library.overview().sourceCount)
    }

    @Test(timeout = 30_000L)
    fun aFreshProcessOwnerDrainsTheSavedPlatformSlotWithoutReadingTheReturnedFile(): Unit = runBlocking {
        visibleSources()
        installSourcesPicker(app, SourcesPickerKind.FILE)
        val file = fixture("picker-new-process")
        val old = requireNotNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        recreateFilterEditor()
        assertTrue(viewModel.uiState.value.drainingPicker)
        assertNull(viewModel.beginPicker(SourcesPickerKind.FILE))
        val drain = requireNotNull(viewModel.awaitingPicker(SourcesPickerKind.FILE))
        assertEquals(old.id, drain.id)
        viewModel.pickerResult(drain, Activity.RESULT_OK, file.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, file.provider.queryReads)
        assertNull(viewModel.uiState.value.selected)
        assertFalse(viewModel.uiState.value.awaitingPicker)
        assertTrue(savedState.keys().isEmpty())
    }

    private suspend fun visibleSources() {
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
    }

    private fun libraryModel(): LibraryViewModel = ViewModelProvider(store, viewModelFactory {
        initializer { LibraryViewModel(app, SavedStateHandle()) }
    })[LibraryViewModel::class.java]

    private fun createSourcesModel(): SourcesViewModel = ViewModelProvider(store, viewModelFactory {
        initializer { SourcesViewModel(app, savedState) }
    })[SourcesViewModel::class.java]

    private suspend fun recreateFilterEditor() {
        val restored = SavedStateHandle(savedState.keys().associateWith { savedState.get<Any?>(it) })
        store.clear()
        awaitState { !it.working }
        withTimeout(10_000L) { app.localProviderIo.awaitIdle() }
        savedState = restored
        store = ViewModelStore()
        viewModel = createSourcesModel()
        viewModel.onVisible()
        awaitState { !it.working && it.rules != null }
    }

    private fun sharedReader(scope: CoroutineScope, name: String, startImmediately: Boolean = true): SharedRead {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = AtomicBoolean(false)
        releases += release
        val file = File(app.cacheDir, "$name.bin").apply { writeBytes(byteArrayOf(37)) }
        val job = scope.async(start = CoroutineStart.LAZY) {
            app.localProviderIo.awaitIdle()
            app.localProviderIo.read { signal ->
                FileInputStream(file).use { input ->
                    assertEquals(37, input.read())
                    entered.countDown()
                    check(release.await(10L, TimeUnit.SECONDS)) { "SHARED_READ_RELEASE_DEADLINE" }
                    signal.throwIfCanceled()
                }
                // close 已正常返回，才报告这份实际文件读取退休。
                closed.set(true)
            }
        }
        if (startImmediately) job.start()
        return SharedRead(entered, release, closed, job)
    }

    private data class SharedRead(
        val entered: CountDownLatch,
        val release: CountDownLatch,
        val closed: AtomicBoolean,
        val job: Deferred<Unit>,
    )

    private suspend fun select(fixture: AudioFixture) {
        if (!viewModel.uiState.value.filterForeground) visibleSources()
        viewModel.selected(LocalSourceKind.DOCUMENT, fixture.uri, 0)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun awaitState(predicate: (SourcesUiState) -> Boolean): SourcesUiState = withTimeout(10_000L) {
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        var state = viewModel.uiState.value
        while (!predicate(state)) {
            delay(1L)
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            state = viewModel.uiState.value
        }
        state
    }

    private fun directPlaybackTags(): ByteArray {
        fun syncSafe(size: Int) = ByteArray(4) { ((size shr ((3 - it) * 7)) and 127).toByte() }
        val pictureTag = embeddedPng(png(10, 5))
        val picture = pictureTag.copyOfRange(10, pictureTag.size)
        val text = byteArrayOf(3) + "eng\u0000First line\nSecond line".toByteArray(Charsets.UTF_8)
        val lyrics = "USLT".toByteArray(Charsets.US_ASCII) + syncSafe(text.size) + byteArrayOf(0, 0) + text
        val frames = picture + lyrics
        return "ID3".toByteArray(Charsets.US_ASCII) + byteArrayOf(4, 0, 0) + syncSafe(frames.size) + frames + ByteArray(64) { 3 }
    }

    private fun fixture(name: String): AudioFixture {
        val directory = File(app.cacheDir, "preview-$name").apply { mkdirs() }
        val file = File(directory, "$name.mp3").apply { writeBytes(ByteArray(64) { 3 }) }
        val authority = "preview.$name"
        return AudioFixture(authority, file, fixtureAudioProvider(authority, file))
    }

    private fun blockQuery(provider: FixtureAudioProvider): QueryGate {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        releases += release
        provider.beforeQuery = {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "Fixture query gate timed out" }
        }
        return QueryGate(entered, release)
    }

    private data class AudioFixture(val authority: String, val file: File, val provider: FixtureAudioProvider) {
        val uri: Uri get() = Uri.parse("content://$authority/audio")
    }
    private data class QueryGate(val entered: CountDownLatch, val release: CountDownLatch)

    private companion object {
        const val METADATA_SOURCE = "document-preview-metadata"
    }
}
