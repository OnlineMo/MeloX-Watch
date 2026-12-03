package io.github.onlinemo.meloxwatch.ui.dsp

import android.app.Application
import android.os.Bundle
import android.os.Parcel
import androidx.activity.ComponentActivity
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.onlinemo.meloxwatch.data.backup.BackupMutationBarrier
import io.github.onlinemo.meloxwatch.data.backup.BackupAccessState
import io.github.onlinemo.meloxwatch.playback.dsp.DataStoreDspSettingsStore
import io.github.onlinemo.meloxwatch.playback.dsp.DspPreset
import io.github.onlinemo.meloxwatch.playback.dsp.DspRuntime
import io.github.onlinemo.meloxwatch.playback.dsp.DspSaveResult
import io.github.onlinemo.meloxwatch.playback.dsp.DspSettings
import io.github.onlinemo.meloxwatch.playback.dsp.DspSettingsStore
import io.github.onlinemo.meloxwatch.playback.dsp.DspSnapshot
import io.github.onlinemo.meloxwatch.playback.dsp.DspStored
import io.github.onlinemo.meloxwatch.playback.dsp.ReplayGainMode
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** 实际 registry/Parcel 与关闭重开的 DataStore 区分未保存内容、明确确认和已提交后像。 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class DspDraftRestoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val hosts = ArrayList<ActivityController<DspDraftRestoreActivity>>()
    private val editors = ArrayList<DspViewModel>()
    private val jobs = ArrayList<Job>()
    private val sessions = ArrayList<Session>()
    private val gates = ArrayList<ReadGate>()

    @Before fun bindMain() { Dispatchers.setMain(Dispatchers.Unconfined) }

    @After fun closeOwners() = runBlocking {
        try {
            gates.forEach { it.release.complete(Unit) }
            editors.forEach { it.setVisible(false) }
            hosts.filter { it.get().lifecycle.currentState != Lifecycle.State.DESTROYED }
                .forEach { it.pause().stop().destroy() }
            withTimeout(5_000) { jobs.forEach { it.join() } }
            for (session in sessions.asReversed()) session.close()
        } finally { Dispatchers.resetMain() }
    }

    @Test(timeout = 30_000)
    fun maximumNamedDraftAndInputNeedFreshReadAndExplicitReviewWithoutRestoringPreviewOrWrites() = runBlocking {
        val file = File(temporary.root, "draft.preferences_pb")
        val first = open(file)
        val presets = List(32) { index -> DspPreset("custom_$index", "Curve $index", List(10) { 0 }) }
        val baseline = (first.store.compareAndSet(0, DspSettings(equalizerEnabled = true,
            selectedPresetId = presets.first().id), presets) as DspSaveResult.Saved).snapshot.saved!!
        val originalBytes = file.readBytes()
        val firstHost = host()
        val original = model(firstHost, first.store, DspRuntime(), first.barrier)
        original.setVisible(true)
        ready(original)
        val changed = DspSettings(equalizerEnabled = true, bandGainTenthsDb = List(10) { it * 10 - 50 },
            replayGainMode = ReplayGainMode.ALBUM, preampTenthsDb = 25, preventClipping = false,
            leftPercent = 45, rightPercent = 85, limiterEnabled = true, limiterThresholdTenthsDb = -35,
            limiterAttackMicros = 700, limiterReleaseMillis = 260, limiterLookaheadMillis = 8)
        original.change(changed)
        original.renamePreset("custom_1", "草稿曲线 😊")
        original.beginPresetRename("custom_2")
        original.updatePresetName("未提交名称 😊")
        val proposed = DspStored(baseline.revision, changed, original.state.value.presets)
        val savedState = checkpoint(firstHost, original)
        first.close()

        val second = open(file)
        val gate = ReadGate().also(gates::add)
        val calls = Calls(second.store, gate)
        val runtime = DspRuntime()
        val secondHost = host(savedState)
        val restored = model(secondHost, calls, runtime, second.barrier)
        assertEquals(baseline, restored.state.value.recoveredDraft?.baseline)
        assertEquals(proposed, restored.state.value.recoveredDraft?.proposed)
        assertEquals("未提交名称 😊", restored.state.value.presetName)
        assertEquals("custom_2", restored.state.value.renamePresetId)
        assertFalse(restored.state.value.previewEnabled)
        assertFalse(restored.state.value.editable)
        restored.setVisible(true)
        withTimeout(5_000) { gate.entered.await() }
        restored.reviewRecoveredDraft()
        restored.enablePreview(true)
        restored.save()
        assertEquals(0, calls.writes)
        assertEquals(baseline.settings, runtime.currentSettings())
        assertArrayEquals(originalBytes, file.readBytes())
        gate.release.complete(Unit)
        reviewReady(restored)
        assertEquals(1, calls.reads)
        assertFalse(restored.state.value.editable)
        restored.reviewRecoveredDraft()
        assertNull(restored.state.value.recoveredDraft)
        assertTrue(restored.state.value.editable)
        assertEquals(proposed.settings, restored.state.value.draft)
        assertEquals(proposed.presets, restored.state.value.presets)
        assertEquals(baseline, restored.state.value.draftBaseline)
        assertEquals(baseline.settings, runtime.currentSettings())
        assertEquals(0, calls.writes)
        restored.save()
        withTimeout(5_000) { restored.state.first { !it.working && it.saved.saved?.revision == baseline.revision + 1L } }
        assertEquals(1, calls.writes)
        assertEquals(proposed.copy(revision = baseline.revision + 1L), second.store.read().saved)
        assertEquals("未提交名称 😊", restored.state.value.presetName)
        restored.setVisible(false)
        checkpoint(secondHost, restored)
        second.close()

        // 旧状态可能早于真实提交；再次恢复只能确认同一完整后像，不能重复发出保存。
        val third = open(file)
        val afterCommit = file.readBytes()
        val repeated = Calls(third.store)
        val acknowledged = model(host(savedState), repeated, DspRuntime(), third.barrier)
        acknowledged.setVisible(true)
        reviewReady(acknowledged)
        assertNotNull(acknowledged.state.value.recoveredDraft)
        assertFalse(acknowledged.state.value.previewEnabled)
        acknowledged.reviewRecoveredDraft()
        assertNull(acknowledged.state.value.recoveredDraft)
        assertTrue(acknowledged.state.value.savedFeedback)
        assertFalse(acknowledged.state.value.dirty)
        assertEquals(0, repeated.writes)
        assertArrayEquals(afterCommit, file.readBytes())
    }

    @Test(timeout = 30_000)
    fun aDifferentSavedRevisionKeepsTheOriginalProposalAndCannotPreviewOrSaveUntilExplicitDiscard() = runBlocking {
        val file = File(temporary.root, "conflict.preferences_pb")
        val first = open(file)
        val firstHost = host()
        val original = model(firstHost, first.store, DspRuntime(), first.barrier)
        original.setVisible(true)
        ready(original)
        original.change(DspSettings(leftPercent = 50))
        original.updatePresetName("Earlier name")
        val savedState = checkpoint(firstHost, original)
        first.close()

        val second = open(file)
        val current = (second.store.compareAndSet(0, DspSettings(rightPercent = 25), emptyList()) as DspSaveResult.Saved).snapshot.saved!!
        val currentBytes = file.readBytes()
        val calls = Calls(second.store)
        val runtime = DspRuntime()
        val secondHost = host(savedState)
        val restored = model(secondHost, calls, runtime, second.barrier)
        restored.setVisible(true)
        reviewReady(restored)
        restored.reviewRecoveredDraft()
        assertEquals(DspEditorIssue.DRAFT_CONFLICT, restored.state.value.editorIssue)
        assertEquals(DspStored(), restored.state.value.recoveredDraft?.baseline)
        assertEquals(DspSettings(leftPercent = 50), restored.state.value.draft)
        assertEquals("Earlier name", restored.state.value.presetName)
        assertFalse(restored.state.value.editable)
        restored.enablePreview(true)
        restored.save()
        assertEquals(0, calls.writes)
        assertEquals(current.settings, runtime.currentSettings())
        assertArrayEquals(currentBytes, file.readBytes())
        restored.cancel()
        assertNull(restored.state.value.recoveredDraft)
        assertEquals(current, restored.state.value.draftBaseline)
        assertEquals(current.settings, restored.state.value.draft)
        assertTrue(restored.state.value.editable)
        assertEquals("", restored.state.value.presetName)
        assertEquals(0, calls.writes)
        val cleared = checkpoint(secondHost, restored)
        val recreated = model(host(cleared), calls, DspRuntime(), second.barrier)
        assertNull(recreated.state.value.recoveredDraft)
        assertEquals("", recreated.state.value.presetName)
        assertArrayEquals(currentBytes, file.readBytes())
    }

    @Test(timeout = 30_000)
    fun aRealReadReplyCrossingACompletedExclusiveGenerationRequiresAnotherFreshRead() = runBlocking {
        val file = File(temporary.root, "read-epoch.preferences_pb")
        val first = open(file)
        val baseline = (first.store.compareAndSet(0, DspSettings(leftPercent = 95), emptyList()) as DspSaveResult.Saved).snapshot.saved!!
        val firstHost = host()
        val original = model(firstHost, first.store, DspRuntime(), first.barrier)
        original.setVisible(true)
        ready(original)
        original.change(baseline.settings.copy(leftPercent = 25))
        original.updatePresetName("Pending name")
        val savedState = checkpoint(firstHost, original)
        first.close()

        val second = open(file)
        val originalBytes = file.readBytes()
        val epoch = checkNotNull(second.barrier.captureReadyEpoch())
        val response = ReadGate().also(gates::add)
        val calls = Calls(second.store, responseGate = response)
        val runtime = DspRuntime()
        val restored = model(host(savedState), calls, runtime, second.barrier)
        restored.setVisible(true)
        // 只延后真正 read() 退出后的应答，原 DataStore 读准入已实际退休。
        withTimeout(5_000) { response.entered.await() }
        assertTrue(second.barrier.matchesReadyEpoch(epoch))
        second.barrier.exclusively {
            assertNull(second.barrier.captureReadyEpoch())
            assertFalse(second.barrier.matchesReadyEpoch(epoch))
            assertEquals(baseline, second.store.read().saved)
        }
        assertEquals(BackupAccessState.READY, second.barrier.state.value)
        assertFalse(second.barrier.matchesReadyEpoch(epoch))
        assertEquals(baseline, second.store.state.value.saved)
        response.release.complete(Unit)
        withTimeout(5_000) { restored.state.first { !it.working } }
        assertTrue(restored.state.value.requiresRead)
        assertFalse(restored.state.value.recoveredReadReady)
        assertEquals(baseline, restored.state.value.recoveredDraft?.baseline)
        assertEquals("Pending name", restored.state.value.presetName)
        restored.reviewRecoveredDraft()
        restored.enablePreview(true)
        restored.save()
        assertNotNull(restored.state.value.recoveredDraft)
        assertEquals(0, calls.writes)
        assertEquals(baseline.settings, runtime.currentSettings())
        assertArrayEquals(originalBytes, file.readBytes())

        restored.retryRead()
        reviewReady(restored)
        assertEquals(2, calls.reads)
        restored.reviewRecoveredDraft()
        assertNull(restored.state.value.recoveredDraft)
        assertTrue(restored.state.value.editable)
        assertEquals(baseline.settings.copy(leftPercent = 25), restored.state.value.draft)
        assertEquals(0, calls.writes)
        assertArrayEquals(originalBytes, file.readBytes())
    }

    private suspend fun ready(model: DspViewModel) = withTimeout(5_000) { model.state.first { it.editable } }
    private suspend fun reviewReady(model: DspViewModel) = withTimeout(5_000) {
        model.state.first { it.recoveredReadReady && !it.working }
    }

    private fun host(state: Bundle? = null): ActivityController<DspDraftRestoreActivity> =
        Robolectric.buildActivity(DspDraftRestoreActivity::class.java).create(state?.let(::parcelledState)).start().resume().also(hosts::add)

    private fun model(host: ActivityController<DspDraftRestoreActivity>, store: DspSettingsStore,
        runtime: DspRuntime, barrier: BackupMutationBarrier): DspViewModel =
        ViewModelProvider(host.get(), viewModelFactory {
            initializer { DspViewModel(store, runtime, barrier, createSavedStateHandle()) }
        })[DspViewModel::class.java].also {
            editors.add(it)
            jobs.add(checkNotNull(it.viewModelScope.coroutineContext[Job]))
        }

    private suspend fun checkpoint(host: ActivityController<DspDraftRestoreActivity>, model: DspViewModel): Bundle {
        model.setVisible(false)
        val saved = Bundle()
        host.pause().saveInstanceState(saved).stop().destroy()
        withTimeout(5_000) { checkNotNull(model.viewModelScope.coroutineContext[Job]).join() }
        return parcelledState(saved)
    }

    private fun parcelledState(saved: Bundle): Bundle {
        val encoded = Parcel.obtain()
        val decoded = Parcel.obtain()
        try {
            encoded.writeBundle(saved)
            val bytes = encoded.marshall()
            decoded.unmarshall(bytes, 0, bytes.size)
            decoded.setDataPosition(0)
            return checkNotNull(decoded.readBundle(DspDraftRestoreActivity::class.java.classLoader))
        } finally { encoded.recycle(); decoded.recycle() }
    }

    private suspend fun open(file: File): Session {
        val job = SupervisorJob()
        val raw = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO), produceFile = { file })
        val barrier = BackupMutationBarrier()
        val store = DataStoreDspSettingsStore(raw, barrier)
        val session = Session(job, store, barrier).also(sessions::add)
        barrier.initializeStorage {
            val snapshot = store.read()
            check(snapshot.saved != null && snapshot.issue == null)
        }
        return session
    }

    private class Session(val job: Job, val store: DspSettingsStore, val barrier: BackupMutationBarrier) {
        suspend fun close() = job.cancelAndJoin()
    }

    private class ReadGate {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    private class Calls(private val delegate: DspSettingsStore, private val gate: ReadGate? = null,
        private val responseGate: ReadGate? = null) : DspSettingsStore by delegate {
        var reads = 0
        var writes = 0
        override suspend fun read(): DspSnapshot {
            reads++
            gate?.entered?.complete(Unit)
            gate?.release?.await()
            val actual = delegate.read()
            responseGate?.entered?.complete(Unit)
            responseGate?.release?.await()
            return actual
        }
        override suspend fun compareAndSet(expectedRevision: Long, settings: DspSettings, presets: List<DspPreset>): DspSaveResult {
            writes++
            return delegate.compareAndSet(expectedRevision, settings, presets)
        }
    }
}

class DspDraftRestoreActivity : ComponentActivity()
