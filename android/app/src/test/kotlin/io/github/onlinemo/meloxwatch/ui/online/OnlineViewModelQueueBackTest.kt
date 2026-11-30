package io.github.onlinemo.meloxwatch.ui.online

import android.app.Application
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.SessionResult
import androidx.room.Room
import io.github.onlinemo.meloxwatch.data.database.MeloXDatabase
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.data.queue.RoomQueueStore
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.LocalLocationReference
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueSnapshot
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.playback.OnlineQueueAction
import io.github.onlinemo.meloxwatch.playback.OnlineQueueCommand
import io.github.onlinemo.meloxwatch.playback.PlaybackCommands
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

/** Actual VM, EAPI/native Room, directory cancellation and receipt parser.
 * The submission port controls ACK timing; these tests do not claim a MediaController,
 * service commit, decoder, sound or device result. Existing service tests remain required. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], application = Application::class, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class OnlineViewModelQueueBackTest {
    @get:Rule val temporary = TemporaryFolder()
    private lateinit var fixture: OnlineSearchFixture
    private lateinit var database: MeloXDatabase
    private lateinit var queues: RoomQueueStore
    private lateinit var prior: QueueSnapshot
    private val gates = ArrayList<Gate>()

    @Before fun open() = runBlocking {
        fixture = OnlineSearchFixture(temporary.root)
        fixture.signIn()
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), MeloXDatabase::class.java).build()
        queues = RoomQueueStore(database)
        val view = FrozenQueueView("prior-local-view", 1L, 2L)
        val rows = List(2) { index -> QueueEntry("seed-$index", TrackKey("local", "track-$index"), index.toLong(), index.toLong(),
            "Original local $index", 10_000L, LocalLocationReference("location-$index", "content://fixture/local-$index")) }
        prior = queues.replace(QueueReplacementRequest("prior-local-operation", null, 0L, view, initialPositionMs = 2700L),
            QueuePageSource { offset, limit -> QueueInputPage(view, offset, rows.drop(offset.toInt()).take(limit)) }).snapshot
    }

    @After fun close() = runBlocking {
        val ownedGates = gates.toList()
        ownedGates.forEach { it.release.complete(Unit) }
        try {
            // Unused gates have no exit receipt; entered owners need the paused Main continuation.
            awaitOnlineCondition { ownedGates.all { !it.entered.isCompleted || it.exited.isCompleted } }
        } finally {
            try { if (::fixture.isInitialized) fixture.close() }
            finally { if (::database.isInitialized) database.close() }
        }
    }

    @Test(timeout = 30_000L) fun currentReceiptsPreserveAllThreeActionsAndAcknowledgeEachExactlyOnce() = runBlocking {
        val commands = ArrayList<OnlineQueueCommand>()
        val accepted = ArrayList<OnlineQueueAction>()
        val model = fixture.visibleModel(queues = { queues.snapshot() }, submit = { command ->
            commands += command
            val claimed = fixture.queueDirectory.claim(command) {}
            try { receipt(command) } finally { claimed.close() }
        }, onAccepted = { accepted += it })
        val catalog = loadCatalog(model)
        for (action in OnlineQueueAction.entries) {
            model.choose(catalog.rows.single())
            val index = commands.size
            model.playSelected(action)
            awaitOnlineState(model) { !it.busy && it.submission?.accepted == true && commands.size == index + 1 }
            assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
            assertNull(model.state.value.selected)
            assertEquals(action, commands.last().action)
            assertEquals(prior.generationId, commands.last().expectedGenerationId)
            assertEquals(prior.queueRevision, commands.last().expectedQueueRevision)
            assertEquals(action, accepted.last())
        }
        assertEquals(3, accepted.size)
        assertEquals(3, commands.map { it.operationId }.distinct().size)
        assertEquals(prior, queues.snapshot())
    }

    @Test(timeout = 30_000L) fun backBeforePublicationCancelsPreparationAndRetainsCatalogAndOriginalLocalRows() = runBlocking {
        val gate = Gate().also(::track)
        var block = true
        var submissions = 0
        var accepted = 0
        val model = fixture.visibleModel(queues = {
            if (block) gate.hold()
            queues.snapshot()
        }, submit = { command ->
            submissions++
            receipt(command)
        }, onAccepted = { accepted++ })
        val catalog = loadCatalog(model)
        val originalRows = queues.page(prior.generationId, 0L)
        model.choose(catalog.rows.single())
        model.playSelected(OnlineQueueAction.REPLACE_COMPLETE_LIST)
        awaitOnlineCondition { gate.entered.isCompleted }
        assertTrue(model.back())
        assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
        assertSame(catalog.snapshot, model.state.value.snapshot)
        assertEquals(catalog.pageStart, model.state.value.pageStart)
        assertEquals(catalog.rows, model.state.value.rows)
        gate.release.complete(Unit)
        awaitOnlineState(model) { !it.busy }
        assertEquals(0, submissions)
        assertEquals(0, accepted)
        assertNull(model.state.value.submission)
        assertEquals(prior, queues.snapshot())
        assertEquals(originalRows, queues.page(prior.generationId, 0L))
        block = false
        model.choose(model.state.value.rows.single())
        model.playSelected(OnlineQueueAction.REPLACE_COMPLETE_LIST)
        awaitOnlineState(model) { !it.busy && it.submission?.accepted == true }
        assertEquals(1, submissions)
        assertEquals(1, accepted)
    }

    @Test(timeout = 30_000L) fun claimedCancellationKeepsAdmissionUntilActualCloseAndCannotPublishItsLateReceipt() = runBlocking {
        val gate = Gate().also(::track)
        val cancelled = CompletableDeferred<Unit>()
        val owner = Job()
        var accepted = 0
        var returned = false
        var command: OnlineQueueCommand? = null
        val model = fixture.visibleModel(queues = { queues.snapshot() }, submit = { sent ->
            command = sent
            val claimed = fixture.queueDirectory.claim(sent) { owner.cancel(); cancelled.complete(Unit) }
            try {
                gate.hold()
                returned = true
                receipt(sent)
            } finally { claimed.close() }
        }, onAccepted = { accepted++ })
        val catalog = loadCatalog(model)
        model.choose(catalog.rows.single())
        model.playSelected(OnlineQueueAction.INSERT_AND_PLAY)
        awaitOnlineCondition { gate.entered.isCompleted }
        assertTrue(model.back())
        awaitOnlineCondition { cancelled.isCompleted }
        assertTrue(owner.isCancelled)
        assertFalse(fixture.queueDirectory.wasAccepted(checkNotNull(command)))
        assertTrue(model.state.value.busy)
        val requests = fixture.calls.size
        model.refresh()
        assertEquals(requests, fixture.calls.size)
        gate.release.complete(Unit)
        awaitOnlineState(model) { !it.busy }
        assertTrue(returned)
        assertEquals(requests + 1, fixture.calls.size)
        assertEquals(OnlineScreen.CATALOG, model.state.value.screen)
        assertNull(model.state.value.submission)
        assertEquals(0, accepted)
        assertEquals(prior, queues.snapshot())
        owner.cancel()
    }

    @Test(timeout = 30_000L) fun aLateReceiptCannotReviveBackReentryAndTheNextExplicitActionGetsANewOperation() = runBlocking {
        val gate = Gate().also(::track)
        val commands = ArrayList<OnlineQueueCommand>()
        var accepted = 0
        var first = true
        val model = fixture.visibleModel(queues = { queues.snapshot() }, submit = { command ->
            commands += command
            if (first) {
                first = false
                val claimed = fixture.queueDirectory.claim(command) {}
                try { gate.hold(); receipt(command) } finally { claimed.close() }
            } else receipt(command)
        }, onAccepted = { accepted++ })
        val catalog = loadCatalog(model)
        model.choose(catalog.rows.single())
        model.playSelected(OnlineQueueAction.REPLACE_COMPLETE_LIST)
        awaitOnlineCondition { gate.entered.isCompleted }
        assertTrue(model.back())
        model.showSearch()
        assertTrue(model.back())
        model.showSearch()
        gate.release.complete(Unit)
        awaitOnlineState(model) { !it.busy && it.screen == OnlineScreen.SEARCH }
        assertNull(model.state.value.submission)
        assertEquals(0, accepted)
        assertEquals(prior, queues.snapshot())
        val next = loadCatalog(model)
        model.choose(next.rows.single())
        model.playSelected(OnlineQueueAction.REPLACE_COMPLETE_LIST)
        awaitOnlineState(model) { !it.busy && it.submission?.accepted == true }
        assertEquals(2, commands.size)
        assertFalse(commands[0].operationId == commands[1].operationId)
        assertEquals(1, accepted)
    }

    private suspend fun loadCatalog(model: OnlineViewModel): OnlineUiState {
        model.showSearch()
        awaitOnlineState(model) { !it.busy && it.screen == OnlineScreen.SEARCH }
        model.editSearch("Controlled queue source")
        model.search()
        return awaitOnlineState(model) { !it.busy && it.screen == OnlineScreen.CATALOG && it.snapshot != null }
    }

    private fun receipt(command: OnlineQueueCommand): OnlineQueueSubmission = onlineQueueSubmission(
        SessionResult(SessionResult.RESULT_SUCCESS, PlaybackCommands.operationReceiptArguments(command.operationId)), command.operationId)

    private fun track(gate: Gate) { gates += gate }

    private class Gate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()
        suspend fun hold() = withContext(NonCancellable) {
            entered.complete(Unit)
            try { release.await() } finally { exited.complete(Unit) }
        }
    }
}
