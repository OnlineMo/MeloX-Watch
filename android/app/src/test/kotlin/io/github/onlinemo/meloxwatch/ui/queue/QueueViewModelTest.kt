package io.github.onlinemo.meloxwatch.ui.queue

import android.os.Looper
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.MeloXApplication
import io.github.onlinemo.meloxwatch.data.queue.QueueInputPage
import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.data.queue.QueueReplacementRequest
import io.github.onlinemo.meloxwatch.model.FrozenQueueView
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.QueueMode
import io.github.onlinemo.meloxwatch.model.QueueMutation
import io.github.onlinemo.meloxwatch.model.QueueMutationRequest
import io.github.onlinemo.meloxwatch.model.QueueRepeatMode
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.ui.ProbePaneNavigationCapture
import io.github.onlinemo.meloxwatch.ui.ProbePaneVisit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode

/** 实际 Queue VM 与应用 Room 队列；定义不替代云端执行或设备验收。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE, application = MeloXApplication::class)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class QueueViewModelTest {
    @Test(timeout = 30_000L)
    fun retainedModeDraftKeepsItsCasBaseRejectsNewRevisionsAndOnlyRetiredDraftsAreDiscarded() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as MeloXApplication
        val store = ViewModelStore()
        val model = ViewModelProvider(store, viewModelFactory { initializer { QueueViewModel(app) } })[QueueViewModel::class.java]
        val modelJob = checkNotNull(model.viewModelScope.coroutineContext[Job])
        try {
            withMainPump { app.requireBackupStorageReady() }
            val original = withMainPump {
                val previous = app.queues.snapshot()
                val view = FrozenQueueView("queue-editor-view", 1L, 1L)
                app.queues.replace(QueueReplacementRequest("queue-editor-seed", previous?.generationId,
                    previous?.queueRevision ?: 0L, view), QueuePageSource { offset, _ ->
                    QueueInputPage(view, offset, listOf(QueueEntry("queue-editor-entry",
                        TrackKey(TrackKey.LOCAL_PROVIDER, "queue-editor-track"), 0L, 0L)))
                }).snapshot
            }
            model.onVisible()
            withMainPump { model.uiState.first { it.canSelect && it.snapshot?.queueRevision == original.queueRevision } }
            val capture = DeferredPaneCapture()
            val binding = model.bindBackPreviewNavigation(capture)
            val rootPane = model.backPreviewPane
            model.beginQueueControls()
            model.beginQueueControls()
            assertEquals(1, capture.calls.size)
            assertNull(model.uiState.value.editor)
            capture.calls[0].reject()
            model.beginQueueControls()
            assertEquals(2, capture.calls.size)
            capture.calls[0].resume()
            assertNull(model.uiState.value.editor)
            capture.calls[1].resume()
            assertSame(capture.calls[1].target.token, model.backPreviewPane.token)
            assertEquals(QueueEditAction.MENU, model.uiState.value.editor?.action)
            model.beginModeEdit()
            val pendingMode = capture.calls.last()
            assertEquals(rootPane.key, pendingMode.parentKey)
            model.onHidden(preserveEditor = true)
            pendingMode.resume()
            assertEquals(QueueEditAction.MENU, model.uiState.value.editor?.action)
            model.onVisible()
            withMainPump { model.uiState.first { it.canSelect } }
            val successor = DeferredPaneCapture()
            val successorBinding = model.bindBackPreviewNavigation(successor)
            binding.close()
            model.beginModeEdit()
            assertEquals(1, successor.calls.size)
            successor.calls.single().resume()
            assertEquals(QueueEditAction.MODE, model.uiState.value.editor?.action)
            val modePane = model.backPreviewPane
            model.cancelEdit()
            assertEquals(modePane to model.backPreviewPane, successor.returns.single())
            assertEquals(rootPane.key, model.backPreviewPane.key)
            successorBinding.close()
            model.beginQueueControls()
            model.beginModeEdit()
            model.setShuffle(true)
            val draft = checkNotNull(model.uiState.value.editor)
            assertEquals(QueueEditAction.MODE, draft.action)
            assertEquals(original, draft.base)
            val requests = mutableListOf<QueueMutationRequest>()
            model.onHidden(preserveEditor = true)
            assertSame(draft, model.uiState.value.editor)
            model.submitEdit { requests += it }
            assertTrue(requests.isEmpty())
            val changed = withMainPump {
                app.queues.mutate(QueueMutationRequest("queue-editor-new-revision", original.generationId,
                    original.queueRevision, original.currentEntryId,
                    QueueMutation.SetMode(QueueMode(repeat = QueueRepeatMode.SINGLE)))).snapshot
            }
            assertEquals(original.queueRevision + 1L, changed.queueRevision)
            model.onVisible()
            assertFalse(model.uiState.value.canSelect)
            model.submitEdit { requests += it }
            withMainPump { model.uiState.first { it.canSelect && it.snapshot?.queueRevision == changed.queueRevision } }
            val retained = checkNotNull(model.uiState.value.editor)
            assertEquals(draft.operationId, retained.operationId)
            assertSame(draft.base, retained.base)
            assertTrue(model.uiState.value.editorConflict)
            model.submitEdit { requests += it }
            model.submitEdit { requests += it }
            assertTrue(requests.isEmpty())
            assertFalse(checkNotNull(model.uiState.value.editor).submitted)
            assertEquals(changed, withMainPump { app.queues.snapshot() })
            model.onHidden()
            assertNull(model.uiState.value.editor)

            model.onVisible()
            withMainPump { model.uiState.first { it.canSelect } }
            model.beginQueueControls()
            model.beginModeEdit()
            model.onHidden(preserveEditor = true)
            assertTrue(model.uiState.value.editor != null)
            model.discardRetiredEditor()
            assertNull(model.uiState.value.editor)
            model.onVisible()
            withMainPump { model.uiState.first { it.canSelect } }
            model.beginQueueControls()
            model.beginModeEdit()
            model.onHidden(preserveEditor = true)
            model.onVisible(readRows = false)
            assertNull(model.uiState.value.editor)
            withMainPump { model.uiState.first { it.canSelect && it.entries.isEmpty() } }
            model.beginQueueControls()
            model.beginModeEdit()
            val menuDraft = checkNotNull(model.uiState.value.editor)
            model.discardRetiredEditor()
            assertSame(menuDraft, model.uiState.value.editor)
            assertFalse(model.uiState.value.editorConflict)
            assertTrue(requests.isEmpty())
            model.onHidden()
            val drawingRead = model.acquireDrawingRead()
            try {
                withMainPump { model.uiState.first { it.hasLoaded && it.entries.isNotEmpty() && !it.loading } }
                val rows = model.uiState.value.rowsIdentity
                model.beginQueueControls()
                model.beginModeEdit()
                model.locateCurrent()
                model.retry()
                model.setVisibleItemKeys(rows, listOf("queue:entry:${model.uiState.value.entries.first().queueEntryId}"))
                assertNull(model.uiState.value.editor)
                assertSame(rows, model.uiState.value.rowsIdentity)
                assertTrue(requests.isEmpty())
                assertTrue(model.uiState.value.visibleEntryIds.isEmpty())
            } finally { drawingRead.close() }
            assertNull(model.uiState.value.rowsIdentity)
        } finally {
            model.onHidden()
            store.clear()
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            try {
                withMainPump { modelJob.join() }
                withMainPump { app.backups.closeForOwner() }
            }
            finally { app.library.database.close() }
        }
    }

    private class DeferredPaneCapture : ProbePaneNavigationCapture {
        class Call(val target: ProbePaneVisit, val parentKey: Any, val reject: () -> Unit, val resume: () -> Unit)
        val calls = mutableListOf<Call>()
        val returns = mutableListOf<Pair<ProbePaneVisit, ProbePaneVisit>>()
        override fun beforeEnter(from: ProbePaneVisit, target: ProbePaneVisit, parentKey: Any,
            onRejected: () -> Unit, resume: () -> Unit): Boolean {
            calls.add(Call(target, parentKey, onRejected, resume))
            return true
        }
        override fun returned(from: ProbePaneVisit, target: ProbePaneVisit) { returns.add(from to target) }
    }

    /** 只泵动真实主线程回执；数据读取和状态发布仍由生产调用者完成。 */
    private suspend fun <T> withMainPump(action: suspend () -> T): T = withTimeout(5_000L) {
        coroutineScope {
            val pending = async(Dispatchers.IO) { action() }
            while (!pending.isCompleted) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                yield()
            }
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            pending.await()
        }
    }
}
