package io.github.onlinemo.meloxwatch.ui.radio

import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.data.library.FolderPlaylistMaintenanceRoomFixture
import io.github.onlinemo.meloxwatch.data.library.LibraryQuery
import io.github.onlinemo.meloxwatch.data.library.LibrarySort
import io.github.onlinemo.meloxwatch.data.library.LibraryViewOwner
import io.github.onlinemo.meloxwatch.data.library.LibraryViewToken
import io.github.onlinemo.meloxwatch.data.library.LocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.data.queue.RoomQueueStore
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.playback.LibraryQueueCommand
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

/** 真实Room库/队列与页面所有者；明确受控提交/迟到回调仅检验UI竞态，不声称服务或声音验收。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class LocalRadioViewModelTest : FolderPlaylistMaintenanceRoomFixture() {
    private val taskScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val models = ArrayList<LocalRadioViewModel>()
    private val stores = ArrayList<ViewModelStore>()
    private val gates = ArrayList<CompletableDeferred<Unit>>()
    private var submitted = 0
    private var paused = 0
    private var accepted = 0

    @After fun closePageOwners() {
        gates.forEach { it.complete(Unit) }
        try {
            onMain {
                models.forEach { it.setVisible(false) }
                while (models.any { it.state.value.working }) kotlinx.coroutines.delay(1L)
                stores.forEach(ViewModelStore::clear)
                while (models.any { it.state.value.working }) kotlinx.coroutines.delay(1L)
            }
        } finally { taskScope.cancel() }
    }

    @Test(timeout = 45_000L)
    fun realPoolsUseFirstAdmissionTimeAndPreviewCancellationNeverSubmitsOrChangesTheQueue() = onMain {
        val queues = RoomQueueStore(database)
        val before = seedQueue(queues)
        epoch += 31L * 24L * 60L * 60L * 1000L
        refresh(originalCandidates() + audio("fresh-object", "Fresh.mp3"))
        val model = model(queues)
        model.prepare(LocalRadioPool.ALL)
        awaitSettled(model)
        assertEquals(3L, model.state.value.confirmation?.command?.viewCount)
        assertEquals(before, queues.snapshot())
        model.cancel()
        awaitSettled(model)
        assertNull(model.state.value.confirmation)
        assertTrue(database.libraryDao().views().isEmpty())
        model.prepare(LocalRadioPool.RECENT)
        awaitSettled(model)
        assertEquals(1L, model.state.value.confirmation?.command?.viewCount)
        assertEquals(0, submitted)
        assertEquals(0, paused)
        assertEquals(before, queues.snapshot())
        model.cancel()
        awaitSettled(model)
    }

    @Test(timeout = 45_000L)
    fun anUncooperativeLateViewDeliveryKeepsTheOriginalOwnerUntilCleanupAndCannotShowANewConfirmation() = onMain {
        val queues = RoomQueueStore(database)
        queues.initialize()
        val entered = CompletableDeferred<Unit>()
        val gate = gate()
        var opened = 0
        val index = object : LocalLibraryRepository by library {
            override suspend fun openView(query: LibraryQuery, sort: LibrarySort, owner: LibraryViewOwner): LibraryViewToken {
                opened++
                val actual = library.openView(query, sort, owner)
                entered.complete(Unit)
                withContext(NonCancellable) { gate.await() }
                return actual
            }
        }
        val model = model(queues, index = index)
        model.prepare(LocalRadioPool.ALL)
        entered.await()
        model.setVisible(false)
        model.setVisible(true)
        model.prepare(LocalRadioPool.RECENT)
        assertEquals(1, opened)
        assertTrue(model.state.value.working)
        gate.complete(Unit)
        awaitSettled(model)
        assertNull(model.state.value.confirmation)
        assertEquals(0, submitted)
        assertEquals(0, paused)
        assertTrue(database.libraryDao().views().isEmpty())
    }

    @Test(timeout = 45_000L)
    fun cancellingASubmittedPoolPausesOnceAndRejectsAnUncooperativeLateSuccess() = onMain {
        val queues = RoomQueueStore(database)
        val before = seedQueue(queues)
        val entered = CompletableDeferred<Unit>()
        val gate = gate()
        val model = model(queues, send = {
            submitted++
            entered.complete(Unit)
            withContext(NonCancellable) { gate.await() }
            null
        })
        model.prepare(LocalRadioPool.ALL)
        awaitSettled(model)
        val operation = model.state.value.confirmation!!.command.operationId
        model.confirm(operation)
        entered.await()
        model.confirm(operation)
        model.cancel()
        model.cancel()
        assertEquals(1, paused)
        assertTrue(model.state.value.working)
        gate.complete(Unit)
        awaitSettled(model)
        assertEquals(1, submitted)
        assertEquals(0, accepted)
        assertNull(model.state.value.confirmation)
        assertEquals(before, queues.snapshot())
        assertTrue(database.libraryDao().views().isEmpty())
    }

    @Test(timeout = 45_000L)
    fun successWaitsForOriginalCleanupAndHidingTheAcceptedPageCannotPauseItsOwnPlayback() = onMain {
        val queues = RoomQueueStore(database)
        queues.initialize()
        val entered = CompletableDeferred<Unit>()
        val gate = gate()
        lateinit var model: LocalRadioViewModel
        model = model(queues, close = { id ->
            entered.complete(Unit)
            gate.await()
            library.closePlaylistView(id, 2_500L)
        }, accept = { accepted++; model.setVisible(false) })
        model.prepare(LocalRadioPool.ALL)
        awaitSettled(model)
        model.confirm(model.state.value.confirmation!!.command.operationId)
        entered.await()
        assertEquals(0, accepted)
        assertTrue(model.state.value.working)
        assertTrue(model.state.value.submitting)
        gate.complete(Unit)
        awaitSettled(model)
        assertEquals(1, accepted)
        assertEquals(0, paused)
        assertTrue(database.libraryDao().views().isEmpty())

        val hiddenEntered = CompletableDeferred<Unit>()
        val hiddenGate = gate()
        val hiddenModel = model(queues, close = { id ->
            hiddenEntered.complete(Unit)
            hiddenGate.await()
            library.closePlaylistView(id, 2_500L)
        })
        hiddenModel.prepare(LocalRadioPool.ALL)
        awaitSettled(hiddenModel)
        hiddenModel.confirm(hiddenModel.state.value.confirmation!!.command.operationId)
        hiddenEntered.await()
        hiddenModel.setVisible(false)
        hiddenModel.setVisible(true)
        hiddenGate.complete(Unit)
        awaitSettled(hiddenModel)
        assertEquals(1, accepted)
        assertEquals(1, paused)
        assertTrue(database.libraryDao().views().isEmpty())
    }

    @Test(timeout = 45_000L)
    fun nativeLeaseCloseFailureRetainsTheExactTokenAndBlocksAnotherPoolUntilRetry() = onMain {
        val queues = RoomQueueStore(database)
        queues.initialize()
        val model = model(queues)
        model.prepare(LocalRadioPool.ALL)
        awaitSettled(model)
        val draft = model.state.value.confirmation!!.command
        val viewId = draft.viewId
        execute("CREATE TRIGGER reject_radio_close BEFORE DELETE ON library_views BEGIN SELECT RAISE(ABORT, 'fixture radio close failure'); END")
        model.confirm(draft.operationId)
        awaitSettled(model)
        assertTrue(model.state.value.cleanupPending)
        assertEquals(1, submitted)
        assertEquals(0, accepted)
        assertEquals(viewId, database.libraryDao().views().single().viewId)
        model.confirm(draft.operationId)
        model.prepare(LocalRadioPool.RECENT)
        assertNull(model.state.value.confirmation)
        assertEquals(viewId, database.libraryDao().views().single().viewId)
        model.retryCleanup()
        awaitSettled(model)
        assertTrue(model.state.value.cleanupPending)
        assertEquals(1, submitted)
        assertEquals(0, accepted)
        execute("DROP TRIGGER reject_radio_close")
        model.retryCleanup()
        awaitSettled(model)
        assertFalse(model.state.value.cleanupPending)
        assertTrue(database.libraryDao().views().isEmpty())
        model.retryCleanup()
        model.confirm(draft.operationId)
        assertEquals(1, submitted)
        assertEquals(1, accepted)
        assertEquals(0, paused)

        model.prepare(LocalRadioPool.ALL)
        awaitSettled(model)
        val cancelledDraft = model.state.value.confirmation!!.command
        execute("CREATE TRIGGER reject_radio_close BEFORE DELETE ON library_views BEGIN SELECT RAISE(ABORT, 'fixture radio close failure'); END")
        model.confirm(cancelledDraft.operationId)
        awaitSettled(model)
        assertTrue(model.state.value.cleanupPending)
        assertEquals(2, submitted)
        assertEquals(1, accepted)
        model.cancel()
        awaitSettled(model)
        execute("DROP TRIGGER reject_radio_close")
        model.retryCleanup()
        awaitSettled(model)
        assertFalse(model.state.value.cleanupPending)
        assertTrue(database.libraryDao().views().isEmpty())
        assertEquals(2, submitted)
        assertEquals(1, accepted)
    }

    private fun model(queues: RoomQueueStore, index: LocalLibraryRepository = library,
        send: suspend (LibraryQueueCommand) -> QueuePlaybackIssue? = { submitted++; null },
        close: suspend (String) -> Unit = { library.closePlaylistView(it, 2_500L) },
        accept: () -> Unit = { accepted++ }): LocalRadioViewModel {
        val store = ViewModelStore().also { stores.add(it) }
        return ViewModelProvider(store, viewModelFactory { initializer {
            LocalRadioViewModel(index, queues, awaitStorage = {}, closeView = close, mayAct = { true },
                submit = send, cancelSubmitted = { paused++ }, onAccepted = accept, clock = { epoch })
        } })[LocalRadioViewModel::class.java].also { models.add(it); it.setVisible(true) }
    }

    private suspend fun seedQueue(queues: RoomQueueStore): io.github.onlinemo.meloxwatch.model.QueueSnapshot {
        queues.initialize()
        val view = FrozenQueueView("prior-radio-queue", 1L, 2L)
        val rows = listOf(replacement, sameNamedDecoy).mapIndexed { index, key ->
            QueueEntry("prior-$index", key, index.toLong(), index.toLong(), displayName = "Prior fixture $index")
        }
        return queues.replace(QueueReplacementRequest("prior-radio-op", null, 0L, view,
            mode = QueueMode(true, QueueRepeatMode.SINGLE, 2)),
            QueuePageSource { offset, limit -> QueueInputPage(view, offset, rows.drop(offset.toInt()).take(limit)) }).snapshot
    }

    private suspend fun awaitSettled(model: LocalRadioViewModel) {
        while (model.state.value.working) kotlinx.coroutines.delay(1L)
    }

    private fun gate() = CompletableDeferred<Unit>().also { gates.add(it) }

    private fun <T> onMain(block: suspend () -> T): T {
        val task = taskScope.async { block() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30L)
        while (!task.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idleFor(1L, TimeUnit.MILLISECONDS)
            if (!task.isCompleted) Thread.sleep(1L)
        }
        if (!task.isCompleted) { task.cancel(); throw AssertionError("Radio Main/Room operation exceeded its deadline") }
        return runBlocking { task.await() }
    }
}
