package io.github.onlinemo.meloxwatch.companion.ui

import android.os.Looper
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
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
import io.github.onlinemo.meloxwatch.companion.data.CompanionColor
import io.github.onlinemo.meloxwatch.companion.data.CompanionDocuments
import io.github.onlinemo.meloxwatch.companion.data.CompanionEndpoint
import io.github.onlinemo.meloxwatch.companion.data.CompanionIconRole
import io.github.onlinemo.meloxwatch.companion.data.CompanionLocalStore
import io.github.onlinemo.meloxwatch.companion.data.CompanionTarget
import io.github.onlinemo.meloxwatch.companion.data.CompanionThemeDraft
import io.github.onlinemo.meloxwatch.companion.data.CompanionThemeIcon
import io.github.onlinemo.meloxwatch.companion.transfer.CompanionTransferClient
import io.github.onlinemo.meloxwatch.companion.transfer.CompanionWireConnection
import io.github.onlinemo.meloxwatch.companion.transfer.CompanionWireFactory
import io.github.onlinemo.meloxwatch.data.transfer.TransferException
import io.github.onlinemo.meloxwatch.data.transfer.TransferFingerprint
import io.github.onlinemo.meloxwatch.data.transfer.TransferHash
import io.github.onlinemo.meloxwatch.data.transfer.TransferIssue
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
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

class CompanionThemeEditorTest {
    private val target = TransferFingerprint.digest(byteArrayOf(1))

    @Test fun targetOrSavedFieldChangesCannotPublishRetainedInputs() {
        val saved = CompanionThemeDraft()
        val pending = CompanionThemeEditor.start(saved, target).edited(name = "Uncommitted name")
        val otherTarget = TransferFingerprint.digest(byteArrayOf(2))
        assertSame(pending, pending.reconcile(saved, otherTarget))
        expectIssue(TransferIssue.WRONG_TARGET) { pending.applyTo(saved, otherTarget) }
        val changed = saved.edited(name = "Independent saved edit")
        assertSame(pending, pending.reconcile(changed, target))
        expectIssue(TransferIssue.CONFLICT) { pending.applyTo(changed, target) }
        assertEquals("Uncommitted name", pending.name)
        assertEquals("MeloX", saved.name)
    }

    @Test fun iconOnlyRevisionAdvancePreservesTextAndIndependentLicenseInputs() {
        val saved = CompanionThemeDraft()
        val pending = CompanionThemeEditor.start(saved, target).edited(name = "Pending color theme")
            .editedIcon(CompanionIconRole.QUEUE, "Pending license", "Uncommitted icon notice")
        val icon = CompanionThemeIcon(CompanionIconRole.PLAY, UUID(0L, 7L).toString(),
            TransferHash.digest(byteArrayOf(4, 5)), 2L, "Committed license", "Committed icon notice")
        val withIcon = saved.edited(icons = listOf(icon))
        val rebound = pending.reconcile(withIcon, target)
        assertTrue(rebound.current(withIcon, target))
        assertEquals(withIcon.revision, rebound.revision)
        assertEquals("Pending color theme", rebound.name)
        assertEquals("Committed icon notice", rebound.iconLicenses.getValue(CompanionIconRole.PLAY).text)
        assertEquals("Uncommitted icon notice", rebound.iconLicenses.getValue(CompanionIconRole.QUEUE).text)
        val explicitSave = rebound.applyTo(withIcon, target)
        assertEquals(icon.fileId, explicitSave.icons.single().fileId)
        assertEquals(icon.sha256, explicitSave.icons.single().sha256)
        assertEquals(icon.licenseText, explicitSave.icons.single().licenseText)
    }

    @Test fun explicitSaveKeepsPendingIconNoticeAndDiscardRetiresOldInputCallbacks() {
        val saved = CompanionThemeDraft()
        val pending = CompanionThemeEditor.start(saved, target).edited(name = "Saved name")
            .editedIcon(CompanionIconRole.FAVORITE, "Pending license", "Pending notice")
        val committed = pending.applyTo(saved, target)
        val afterSave = pending.saved(committed, target)
        assertTrue(afterSave.current(committed, target))
        assertEquals("Saved name", afterSave.name)
        assertEquals("Pending notice", afterSave.iconLicenses.getValue(CompanionIconRole.FAVORITE).text)
        assertTrue(afterSave.dirty)
        assertFalse(afterSave.sameBinding(pending))
        val discarded = CompanionThemeEditor.start(committed, target)
        assertFalse(discarded.sameBinding(afterSave))
        assertFalse(discarded.dirty)
        assertEquals(saved.licenseText, discarded.iconLicenses.getValue(CompanionIconRole.FAVORITE).text)
    }

    @Test fun rawInputBoundsAndOwnershipDoNotTurnPartialEditsIntoSavedValues() {
        val saved = CompanionThemeDraft()
        val external = saved.colors.toMutableMap()
        val pending = CompanionThemeEditor.start(saved, target).edited(name = "", colors = external, blur = "")
        external[CompanionColor.ACCENT] = "#"
        assertEquals(saved.colors[CompanionColor.ACCENT], pending.colors[CompanionColor.ACCENT])
        assertTrue(pending.dirty)
        expectIssue(TransferIssue.INVALID_INPUT) { pending.applyTo(saved, target) }
        try {
            pending.edited(licenseText = "x".repeat(16 * 1024 + 1))
            fail("Oversized pending input must be rejected")
        } catch (_: IllegalArgumentException) { }
        assertEquals("", pending.name)
        assertEquals(0L, saved.revision)
    }

    private fun expectIssue(issue: TransferIssue, action: () -> Unit) {
        try { action(); fail("The stale or invalid input must not be published") }
        catch (error: TransferException) { assertEquals(issue, error.issue) }
    }
}

/** 通过真实文档写入与保留的 ViewModel 验证输入丢失边界，不打开 socket。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
class CompanionThemeEditorLifecycleTest {
    @get:Rule val temporary = TemporaryFolder()
    private val fixtures = ArrayList<Fixture>()

    @After fun retire() {
        fixtures.forEach { fixture ->
            fixture.model.stop()
            awaitUi { !fixture.model.state.value.stopping && !fixture.model.state.value.busy && !fixture.documents.working.value }
            fixture.models.clear()
            awaitUi {
                val field = CompanionViewModel::class.java.getDeclaredField("controlScope").apply { isAccessible = true }
                (field.get(fixture.model) as CoroutineScope).coroutineContext[Job]?.isActive != true && !fixture.documents.working.value
            }
        }
    }

    @Test(timeout = 15_000L) fun inputSurvivesHiddenContentAndAReplacedViewModelOwnerWithoutWriting() {
        val fixture = fixture()
        val model = fixture.model
        val bytes = File(fixture.directory, "state.v2").readBytes()
        val original = checkNotNull(model.state.value.themeEditor)
        model.editTheme(original, fixture.ui) { it.edited(name = "Unsaved name", licenseText = "Pending theme notice") }
        val first = checkNotNull(model.state.value.themeEditor)
        model.editTheme(first, fixture.ui) { it.editedIcon(CompanionIconRole.PLAY, "Pending icon license", "Pending icon notice") }
        model.navigate(CompanionScreen.LIBRARY)
        model.navigate(CompanionScreen.THEME)
        val replaced = ViewModelProvider(fixture.models, viewModelFactory {
            initializer { CompanionViewModel(fixture.documents, CompanionTransferClient(fixture.factory)) }
        })[CompanionViewModel::class.java]
        assertSame(model, replaced)
        assertEquals("Unsaved name", replaced.state.value.themeEditor?.name)
        assertEquals("Pending icon notice", replaced.state.value.themeEditor?.iconLicenses?.get(CompanionIconRole.PLAY)?.text)
        assertArrayEquals(bytes, File(fixture.directory, "state.v2").readBytes())
        assertEquals(0, fixture.factory.opens.get())
    }

    @Test(timeout = 15_000L) fun invalidSaveRetainsTheInputUntilAnExplicitCorrectedSave() {
        val fixture = fixture()
        val model = fixture.model
        val saved = fixture.store.read().theme
        val bytes = File(fixture.directory, "state.v2").readBytes()
        model.editTheme(checkNotNull(model.state.value.themeEditor), fixture.ui) { it.edited(name = "New name", blur = "21") }
        model.saveTheme(checkNotNull(model.state.value.themeEditor), fixture.ui)
        awaitUi { !model.state.value.busy && model.state.value.issue == TransferIssue.INVALID_INPUT }
        assertEquals("New name", model.state.value.themeEditor?.name)
        assertEquals("21", model.state.value.themeEditor?.blur)
        assertArrayEquals(bytes, File(fixture.directory, "state.v2").readBytes())
        model.editTheme(checkNotNull(model.state.value.themeEditor), fixture.ui) { it.edited(blur = "1") }
        model.saveTheme(checkNotNull(model.state.value.themeEditor), fixture.ui)
        awaitUi { !model.state.value.busy && model.state.value.local?.theme?.name == "New name" }
        assertEquals(saved.revision + 1L, fixture.store.read().theme.revision)
        assertEquals(1, fixture.store.read().theme.blurLevel)
        assertFalse(checkNotNull(model.state.value.themeEditor).dirty)
        assertEquals(0, fixture.factory.opens.get())
    }

    @Test(timeout = 15_000L) fun unavailableRecordDestinationRetainsInputsThroughRecoveryAndExplicitRetry() {
        val fixture = fixture()
        val model = fixture.model
        val destination = File(fixture.directory, "state.v2")
        val held = File(fixture.directory, "held-state.fixture")
        val bytes = destination.readBytes()
        val savedRevision = fixture.store.read().theme.revision
        model.editTheme(checkNotNull(model.state.value.themeEditor), fixture.ui) { it.edited(name = "Retry name") }
        assertTrue(destination.renameTo(held))
        assertTrue(destination.mkdir())
        try {
            model.saveTheme(checkNotNull(model.state.value.themeEditor), fixture.ui)
            awaitUi { !model.state.value.busy && model.state.value.documentIssue == TransferIssue.RECOVERY_REQUIRED }
            assertEquals("Retry name", model.state.value.themeEditor?.name)
            assertArrayEquals(bytes, held.readBytes())
        } finally {
            assertTrue(destination.delete())
            assertTrue(held.renameTo(destination))
        }
        model.retryRecovery()
        awaitUi { !model.state.value.recovering && model.state.value.documentIssue == null && model.state.value.available }
        assertEquals("Retry name", model.state.value.themeEditor?.name)
        assertArrayEquals(bytes, destination.readBytes())
        model.saveTheme(checkNotNull(model.state.value.themeEditor), fixture.ui)
        awaitUi { !model.state.value.busy && model.state.value.local?.theme?.name == "Retry name" }
        assertEquals(savedRevision + 1L, fixture.store.read().theme.revision)
        assertEquals(0, fixture.factory.opens.get())
    }

    @Test(timeout = 15_000L) fun forgettingTheTargetRequiresDiscardBeforeOldInputsCanAffectTheFreshForm() {
        val fixture = fixture(paired = true)
        val model = fixture.model
        model.editTheme(checkNotNull(model.state.value.themeEditor), fixture.ui) { it.edited(name = "Old target input") }
        val pending = checkNotNull(model.state.value.themeEditor)
        model.stop(forget = true)
        awaitUi { !model.state.value.stopping && model.state.value.local?.target == null }
        assertSame(pending, model.state.value.themeEditor)
        assertFalse(pending.current(fixture.store.read().theme, companionThemeTarget(model.state.value)))
        model.saveTheme(pending, fixture.ui)
        assertEquals("MeloX", fixture.store.read().theme.name)
        model.discardThemeInputs(pending, fixture.ui)
        awaitUi { !model.state.value.busy && model.state.value.themeEditor !== pending }
        val fresh = checkNotNull(model.state.value.themeEditor)
        assertNotSame(pending, fresh)
        assertFalse(fresh.sameBinding(pending))
        model.editTheme(pending, fixture.ui) { it.edited(name = "Stale callback") }
        assertSame(fresh, model.state.value.themeEditor)
        assertEquals("MeloX", fresh.name)
        assertEquals(0, fixture.factory.opens.get())
    }

    @Test(timeout = 15_000L) fun aDepartedUiCannotEditSaveDiscardOrChooseIconsAfterReturning() {
        val fixture = fixture()
        val model = fixture.model
        val oldUi = fixture.ui
        model.editTheme(checkNotNull(model.state.value.themeEditor), oldUi) { it.edited(name = "Retained input") }
        val pending = checkNotNull(model.state.value.themeEditor)
        val bytes = File(fixture.directory, "state.v2").readBytes()
        model.navigate(CompanionScreen.LIBRARY)
        model.navigate(CompanionScreen.THEME)
        val activeUi = fixture.mount()
        model.editTheme(pending, oldUi) { it.edited(name = "Retired callback") }
        model.saveTheme(pending, oldUi)
        model.discardThemeInputs(pending, oldUi)
        model.removeIcon(CompanionIconRole.PLAY, pending, oldUi)
        assertEquals(null, model.requestIconPicker(CompanionIconRole.PLAY, "Fixture license", "Fixture notice", pending, oldUi))
        assertSame(pending, model.state.value.themeEditor)
        assertFalse(model.state.value.busy)
        assertFalse(fixture.documents.working.value)
        assertArrayEquals(bytes, File(fixture.directory, "state.v2").readBytes())
        model.editTheme(pending, activeUi) { it.edited(author = "Active editor") }
        assertEquals("Retained input", model.state.value.themeEditor?.name)
        assertEquals("Active editor", model.state.value.themeEditor?.author)
        assertEquals(0, fixture.factory.opens.get())
    }

    @Test(timeout = 15_000L) fun aBackgroundSaveCannotStartAndTheForegroundLeaseRetainsInputs() {
        val fixture = fixture()
        val model = fixture.model
        val oldUi = fixture.ui
        model.editTheme(checkNotNull(model.state.value.themeEditor), oldUi) { it.edited(name = "Foreground save") }
        val pending = checkNotNull(model.state.value.themeEditor)
        val bytes = File(fixture.directory, "state.v2").readBytes()
        model.background()
        awaitUi { !model.state.value.stopping && !fixture.documents.working.value && !model.state.value.busy }
        model.saveTheme(pending, oldUi)
        model.discardThemeInputs(pending, oldUi)
        assertSame(pending, model.state.value.themeEditor)
        assertFalse(model.state.value.busy)
        assertFalse(fixture.documents.working.value)
        assertArrayEquals(bytes, File(fixture.directory, "state.v2").readBytes())
        model.foreground()
        awaitUi { !model.state.value.busy && !fixture.documents.working.value }
        val activeUi = fixture.mount()
        model.saveTheme(pending, oldUi)
        assertSame(pending, model.state.value.themeEditor)
        assertArrayEquals(bytes, File(fixture.directory, "state.v2").readBytes())
        model.saveTheme(pending, activeUi)
        awaitUi { !model.state.value.busy && model.state.value.local?.theme?.name == "Foreground save" }
        assertEquals("Foreground save", CompanionLocalStore(fixture.directory).read().theme.name)
        assertEquals(0, fixture.factory.opens.get())
    }

    @Test(timeout = 15_000L) fun anIndependentSavedRevisionIsRefreshedWithoutReplayingThePendingEdit() {
        val first = fixture()
        val model = first.model
        model.editTheme(checkNotNull(model.state.value.themeEditor), first.ui) { it.edited(name = "Pending first form") }
        val pending = checkNotNull(model.state.value.themeEditor)
        val peer = peer(first)
        peer.model.editTheme(checkNotNull(peer.model.state.value.themeEditor), peer.ui) { it.edited(name = "Saved by another owner") }
        peer.model.saveTheme(checkNotNull(peer.model.state.value.themeEditor), peer.ui)
        awaitUi { !peer.model.state.value.busy && peer.model.state.value.local?.theme?.name == "Saved by another owner" }
        val installed = CompanionLocalStore(first.directory).read().theme
        assertEquals(1L, installed.revision)
        assertEquals(0L, model.state.value.local?.theme?.revision)
        model.saveTheme(pending, first.ui)
        awaitUi { !model.state.value.busy && model.state.value.issue == TransferIssue.CONFLICT &&
            model.state.value.local?.theme?.revision == installed.revision }
        assertSame(pending, model.state.value.themeEditor)
        assertEquals("Pending first form", model.state.value.themeEditor?.name)
        assertEquals("Saved by another owner", model.state.value.local?.theme?.name)
        assertEquals(installed.revision, CompanionLocalStore(first.directory).read().theme.revision)
        model.discardThemeInputs(pending, first.ui)
        awaitUi { !model.state.value.busy && model.state.value.themeEditor !== pending }
        val current = checkNotNull(model.state.value.themeEditor)
        assertEquals(installed.revision, current.revision)
        assertEquals("Saved by another owner", current.name)
        assertFalse(current.dirty)
        model.editTheme(current, first.ui) { it.edited(author = "Explicit revised author") }
        model.saveTheme(checkNotNull(model.state.value.themeEditor), first.ui)
        awaitUi { !model.state.value.busy && model.state.value.local?.theme?.revision == installed.revision + 1L }
        assertEquals("Explicit revised author", CompanionLocalStore(first.directory).read().theme.author)
        assertEquals(0, first.factory.opens.get())
    }

    @Test(timeout = 15_000L) fun aCommittedSaveWhoseCallerWasCancelledRereadsTheInstalledRevision() {
        listOf(false, true).forEach { background ->
            val barrier = CommitReturnBarrier()
            val fixture = fixture(barrier = barrier)
            val model = fixture.model
            model.editTheme(checkNotNull(model.state.value.themeEditor), fixture.ui) { it.edited(name = "Installed before return") }
            val pending = checkNotNull(model.state.value.themeEditor)
            val originalRevision = pending.revision
            barrier.hold.set(true)
            try {
                model.saveTheme(pending, fixture.ui)
                awaitUi { barrier.entered.count == 0L }
                val installed = CompanionLocalStore(fixture.directory).read().theme
                assertEquals(originalRevision + 1L, installed.revision)
                assertEquals("Installed before return", installed.name)
                assertEquals(originalRevision, model.state.value.local?.theme?.revision)
                barrier.release.countDown()
                // 让已安装结果留在 PAUSED Main 队列中，直到明确取消。
                awaitDocumentExitWithoutMain(fixture.documents)
                barrier.holdStart.set(true)
                if (background) model.background() else model.stop()
            } finally {
                barrier.release.countDown()
                barrier.releaseStart.countDown()
            }
            awaitUi { !model.state.value.busy && !model.state.value.stopping && !fixture.documents.working.value }
            assertSame(pending, model.state.value.themeEditor)
            if (background) model.foreground()
            awaitUi { !model.state.value.busy && model.state.value.local?.theme?.revision == originalRevision + 1L }
            val activeUi = if (background) fixture.mount() else fixture.ui
            assertSame(pending, model.state.value.themeEditor)
            assertEquals("Installed before return", model.state.value.local?.theme?.name)
            assertEquals(originalRevision + 1L, CompanionLocalStore(fixture.directory).read().theme.revision)
            model.discardThemeInputs(pending, activeUi)
            awaitUi { !model.state.value.busy && model.state.value.themeEditor !== pending }
            val current = checkNotNull(model.state.value.themeEditor)
            assertEquals(originalRevision + 1L, current.revision)
            assertFalse(current.dirty)
            model.editTheme(current, activeUi) { it.edited(author = "Next explicit save") }
            model.saveTheme(checkNotNull(model.state.value.themeEditor), activeUi)
            awaitUi { !model.state.value.busy && model.state.value.local?.theme?.revision == originalRevision + 2L }
            assertEquals("Next explicit save", CompanionLocalStore(fixture.directory).read().theme.author)
            assertEquals(0, fixture.factory.opens.get())
        }
    }

    @Test(timeout = 15_000L) fun actualCompositionDisposalRetiresCallbacksWithoutLosingTheRawForm() {
        val fixture = fixture()
        val model = fixture.model
        model.disposeThemeUi(fixture.ui)
        val clock = BroadcastFrameClock()
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(uiScope.coroutineContext)
        val runner = uiScope.launch { recomposer.runRecomposeAndApplyChanges() }
        val composition = Composition(ThemeUiApplier(), recomposer)
        var displayed by mutableStateOf(true)
        var captured: CompanionThemeUiLease? = null
        try {
            composition.setContent {
                val snapshot by model.state.collectAsState()
                if (displayed) {
                    val ui = rememberCompanionThemeUiLease(snapshot, model)
                    SideEffect { captured = ui }
                }
            }
            awaitComposition(clock) { captured != null }
            val oldUi = checkNotNull(captured)
            model.editTheme(checkNotNull(model.state.value.themeEditor), oldUi) { it.edited(name = "Composition input") }
            val pending = checkNotNull(model.state.value.themeEditor)
            val bytes = File(fixture.directory, "state.v2").readBytes()
            displayed = false
            awaitComposition(clock) { !model.acceptThemeEditor(pending, oldUi) }
            model.editTheme(pending, oldUi) { it.edited(name = "Disposed callback") }
            model.saveTheme(pending, oldUi)
            model.discardThemeInputs(pending, oldUi)
            model.removeIcon(CompanionIconRole.PLAY, pending, oldUi)
            assertEquals(null, model.requestIconPicker(CompanionIconRole.PLAY, "Fixture license", "Fixture notice", pending, oldUi))
            assertSame(pending, model.state.value.themeEditor)
            assertFalse(fixture.documents.working.value)
            assertArrayEquals(bytes, File(fixture.directory, "state.v2").readBytes())
            displayed = true
            awaitComposition(clock) { captured !== oldUi && captured != null &&
                model.acceptThemeEditor(pending, checkNotNull(captured)) }
            val activeUi = checkNotNull(captured)
            model.saveTheme(pending, oldUi)
            assertSame(pending, model.state.value.themeEditor)
            model.editTheme(pending, activeUi) { it.edited(author = "Remounted editor") }
            assertEquals("Composition input", model.state.value.themeEditor?.name)
            assertEquals("Remounted editor", model.state.value.themeEditor?.author)
            assertArrayEquals(bytes, File(fixture.directory, "state.v2").readBytes())
            assertEquals(0, fixture.factory.opens.get())
        } finally {
            composition.dispose()
            recomposer.cancel()
            runner.cancel()
            uiScope.cancel()
            awaitUi { runner.isCompleted }
        }
    }

    private fun peer(original: Fixture): Fixture {
        val models = ViewModelStore()
        val model = ViewModelProvider(models, viewModelFactory {
            initializer { CompanionViewModel(original.documents, CompanionTransferClient(original.factory)) }
        })[CompanionViewModel::class.java]
        return Fixture(original.directory, original.store, original.documents, original.factory, models, model).also {
            fixtures += it
            model.foreground()
            awaitUi { model.state.value.local != null && !model.state.value.busy }
            model.navigate(CompanionScreen.THEME)
            it.mount()
        }
    }

    /** 真实记录原子安装后，暂缓文档 owner 返回结果。 */
    private class CommitReturnBarrier {
        val hold = AtomicBoolean(false)
        val holdStart = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val releaseStart = CountDownLatch(1)
        fun executor(): ScheduledThreadPoolExecutor = object : ScheduledThreadPoolExecutor(1) {
            override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): java.util.concurrent.ScheduledFuture<*> {
                // 既有停止控制发送取消之前，后继 worker 不能完成。
                if (holdStart.compareAndSet(true, false)) check(releaseStart.await(5L, TimeUnit.SECONDS))
                return super.schedule(command, delay, unit)
            }
            override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean {
                if (hold.compareAndSet(true, false)) {
                    entered.countDown()
                    if (!release.await(timeout, unit)) return false
                }
                return super.awaitTermination(timeout, unit)
            }
        }
    }

    private fun awaitDocumentExitWithoutMain(documents: CompanionDocuments) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L)
        while (documents.working.value) {
            assertTrue("The physical document worker did not finish within its deadline", System.nanoTime() < deadline)
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L))
        }
    }

    private class ThemeUiApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private fun awaitComposition(clock: BroadcastFrameClock, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            // 纯 runtime Composition 没有 Android 宿主，需明确发布全局 snapshot 写入通知。
            Snapshot.sendApplyNotifications()
            clock.sendFrame(System.nanoTime())
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            assertTrue("The real composition did not settle within its deadline", System.nanoTime() < deadline)
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1L))
        }
    }

    private fun fixture(paired: Boolean = false, barrier: CommitReturnBarrier? = null): Fixture {
        val directory = temporary.newFolder()
        val store = CompanionLocalStore(directory)
        if (paired) store.update { it.copy(target = CompanionTarget(TransferFingerprint.digest(byteArrayOf(1)), "Fixture watch")) }
        val documents = if (barrier == null) CompanionDocuments(RuntimeEnvironment.getApplication().contentResolver, store)
        else CompanionDocuments(RuntimeEnvironment.getApplication().contentResolver, store, deadlineFactory = barrier::executor)
        val factory = NoSocketFactory()
        val models = ViewModelStore()
        val model = ViewModelProvider(models, viewModelFactory {
            initializer { CompanionViewModel(documents, CompanionTransferClient(factory)) }
        })[CompanionViewModel::class.java]
        return Fixture(directory, store, documents, factory, models, model).also {
            fixtures += it
            model.foreground()
            awaitUi { model.state.value.local != null && !model.state.value.busy }
            model.navigate(CompanionScreen.THEME)
            it.mount()
        }
    }

    private class Fixture(val directory: File, val store: CompanionLocalStore, val documents: CompanionDocuments,
        val factory: NoSocketFactory, val models: ViewModelStore, val model: CompanionViewModel) {
        lateinit var ui: CompanionThemeUiLease
        fun mount(): CompanionThemeUiLease = CompanionThemeUiLease(model.state.value.themeUiGeneration).also {
            check(model.activateThemeUi(it))
            ui = it
        }
    }

    private class NoSocketFactory : CompanionWireFactory {
        val opens = AtomicInteger()
        override val retirementRequired: Boolean = false
        override suspend fun open(endpoint: CompanionEndpoint, target: TransferFingerprint, expectedSession: String?): CompanionWireConnection {
            opens.incrementAndGet()
            throw TransferException(TransferIssue.TRANSPORT_FAILED)
        }
        override fun stop(): Deferred<Unit> = CompletableDeferred(Unit)
        override suspend fun retryRetirement() = Unit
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
