package io.github.onlinemo.meloxwatch.ui.fonts

import android.app.Activity
import android.content.Intent
import android.os.OperationCanceledException
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.github.onlinemo.meloxwatch.data.fonts.LyricsFontRole
import io.github.onlinemo.meloxwatch.data.fonts.LoadedLyricsFont
import io.github.onlinemo.meloxwatch.data.fonts.LyricsFontIssue
import io.github.onlinemo.meloxwatch.data.fonts.LyricsFontSelection
import io.github.onlinemo.meloxwatch.data.themes.ThemeBuiltins
import io.github.onlinemo.meloxwatch.data.themes.ThemeManifestReader
import io.github.onlinemo.meloxwatch.data.themes.ThemePreview
import io.github.onlinemo.meloxwatch.data.themes.ThemeSnapshot
import io.github.onlinemo.meloxwatch.data.themes.ThemeTestFixtures
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/** Actual return effect and host observer. Real Main/Window producers remain a separate gate. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "en-rUS-w192dp-h192dp-round-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class ProbeFontPickerReturnHostTest {
    @get:Rule val compose = createEmptyComposeRule()
    private var controller: ActivityController<ComponentActivity>? = null
    private val activity: ComponentActivity get() = checkNotNull(controller).get()

    @Before
    fun createActivityWithinTheComposeRule() {
        compose.runOnUiThread {
            controller = Robolectric.buildActivity(ComponentActivity::class.java).also { it.setup() }
        }
    }

    @After
    fun retireTheActualEffectsBeforeTheRuleFinishes() {
        compose.runOnUiThread {
            try { controller?.close() } finally { controller = null }
        }
    }

    @Test(timeout = 20_000L)
    fun hiddenPickerReturnUsesTheFreshHostAndItsOwnWorkingRecompositionDoesNotCancelImport() {
        val fixture = FontPickerFixture()
        val route = fixture.picker.enterFontsRoute(Any())
        val pageEpoch = mutableStateOf<Any>(Any())
        val shown = mutableStateOf(true)
        val last = AtomicReference<WatchFontHostValue?>()
        val pendingReadObserved = AtomicBoolean()
        val launched = AtomicReference<ProbeFontPickerTicket?>()
        val slot = FontPickerSlot()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        fixture.files.onImport = {
            entered.complete(Unit)
            release.await()
        }
        try {
            compose.runOnUiThread {
                activity.setContent {
                    if (shown.value) {
                        val events = rememberCoroutineScope()
                        WatchFontHost(fixture.runtime, fixture.owner, fixture.editor,
                            WatchFontRequest.Editor(fixture.text), pageEpoch.value,
                            visibleNow = { shown.value }, install = slot::install) { host ->
                            SideEffect { if (!host.displaySettled) pendingReadObserved.set(true); last.set(host) }
                            ProbeFontPickerReturnHost(fixture.picker, route, pageEpoch.value,
                                host, visible = true, visibleNow = { shown.value })
                            BasicText("Choose", Modifier.testTag("picker_choose").clickable {
                                events.launch {
                                    host.edit { it.begin(LyricsFontRole.ORIGINAL, fixture.text) }
                                    fixture.picker.acknowledgeLicense(route, host, true)
                                    fixture.picker.launchFontPicker(route, host) { ticket, _ -> launched.set(ticket) }
                                }
                            })
                        }
                    }
                }
            }
            compose.waitUntil(5_000L) { last.get()?.editorState?.saved != null && last.get()?.loading == false && last.get()?.displaySettled == true }
            assertTrue(pendingReadObserved.get())
            val saved = fixture.store.actual
            compose.onNodeWithTag("picker_choose").performClick()
            compose.waitUntil(5_000L) { launched.get() != null }
            val ticket = checkNotNull(launched.get())
            val oldHost = checkNotNull(last.get())
            val oldSlot = checkNotNull(slot.current)
            compose.runOnIdle {
                shown.value = false
                oldSlot.close()
            }
            compose.waitForIdle()
            assertNull(oldHost.state.original.font.typeface)
            assertSame(ticket, fixture.picker.awaitingPlatformTicket())
            compose.runOnIdle {
                fixture.picker.onPickerResult(ticket, Activity.RESULT_OK, fixture.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            assertSame(ticket, fixture.picker.state.value.pendingReturn)
            assertEquals(0, fixture.nameReads.get())
            assertEquals(0, fixture.files.imports.get())
            compose.runOnIdle {
                shown.value = true
                pageEpoch.value = Any()
            }
            // PAUSED 主循环须在可见性恢复后排空消息。waitUntil 只推进 Compose 时钟。
            compose.waitForIdle()
            compose.waitUntil(5_000L) { entered.isCompleted && last.get()?.editorState?.working == true }
            compose.waitForIdle()
            assertNotSame(oldHost, last.get())
            assertSame(ticket, fixture.picker.state.value.pendingReturn)
            assertTrue(fixture.picker.state.value.consuming)
            // WatchFontHost's actual observer has produced new host values during import.
            // Keying the return effect by host or working would have cancelled this exact child.
            assertTrue(fixture.files.importJobs.single().isActive)
            release.complete(Unit)
            compose.waitUntil(5_000L) {
                fixture.picker.state.value.pendingReturn == null &&
                    last.get()?.editorState?.draft?.selection?.asset == fixture.files.prepared.asset
            }
            assertEquals(1, fixture.nameReads.get())
            assertEquals(1, fixture.files.imports.get())
            assertEquals(saved, fixture.store.actual)
            assertEquals(0, fixture.store.writes.get())
            compose.runOnIdle { oldSlot.close() }
            assertEquals(fixture.files.prepared.asset, last.get()?.state?.original?.font?.asset)
            val font = ThemeTestFixtures.font()
            val manifest = ThemeManifestReader.read(ThemeTestFixtures.packageOf(assets = listOf(font),
                fonts = mapOf("original" to font.id, "translation" to font.id)).manifest)
            val snapshot = ThemeSnapshot(0L, ThemeBuiltins.defaultChoice, null, ThemeBuiltins.defaultChoice,
                emptyList(), effectiveManifest = manifest)
            val nativeRead = AtomicReference<Job?>()
            var onThemeRead: suspend () -> LoadedLyricsFont? = {
                throw CancellationException("Provider operation cancelled", OperationCanceledException("Bounded fixture read cancelled"))
            }
            val reader = object : LyricsFontRuntime.Loader {
                override suspend fun personal(selection: LyricsFontSelection,
                    text: String): LoadedLyricsFont = throw AssertionError("Only theme reads belong to this host")
                override suspend fun themeUi(snapshot: ThemeSnapshot, role: LyricsFontRole, text: String): LoadedLyricsFont? {
                    nativeRead.set(checkNotNull(currentCoroutineContext()[Job]))
                    return onThemeRead()
                }
                override suspend fun preview(preview: ThemePreview, role: LyricsFontRole, weight: Float?, text: String): LoadedLyricsFont =
                    throw AssertionError("No preview read belongs to this host")
                override suspend fun awaitIdle() = Unit
            }
            val failedOwner = LyricsFontPresentationOwner()
            val failedRuntime = LyricsFontRuntime(fixture.store, failedOwner, reader)
            val failedEditor = LyricsFontEditor(fixture.store, fixture.files, failedOwner)
            val failedSlot = FontPickerSlot()
            val failedEpoch = mutableStateOf<Any>(Any())
            val failedShown = mutableStateOf(true)
            val failedHost = AtomicReference<WatchFontHostValue?>()
            val failedRequest = WatchFontRequest.ThemeUi(snapshot, activity.resources, "en-US", ThemeUiFontText.capture(emptyList()))
            try {
                compose.runOnUiThread {
                    activity.setContent {
                        if (failedShown.value) WatchFontHost(failedRuntime, failedOwner, failedEditor,
                            failedRequest, failedEpoch.value, visibleNow = { failedShown.value },
                            install = failedSlot::install) { host -> SideEffect { failedHost.set(host) } }
                    }
                }
                compose.waitUntil(5_000L) {
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    failedHost.get()?.displaySettled == true
                }
                assertEquals(LyricsFontIssue.SOURCE_UNAVAILABLE, failedHost.get()?.coverageIssue)
                assertTrue(checkNotNull(nativeRead.get()).isCancelled)
                assertNull(failedHost.get()?.state?.original?.font?.typeface)
                compose.runOnIdle {
                    onThemeRead = { LoadedLyricsFont(issue = LyricsFontIssue.BUSY) }
                    failedEpoch.value = Any()
                }
                compose.waitUntil(5_000L) {
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                    failedHost.get()?.displaySettled == true && failedHost.get()?.coverageIssue == LyricsFontIssue.BUSY
                }
                assertTrue(failedHost.get()?.state?.isBusy == true)
                assertNull(failedHost.get()?.state?.original?.font?.typeface)
            } finally {
                compose.runOnIdle { failedShown.value = false; failedSlot.current?.close() }
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            reportReturnTimeout(fixture, last.get(), entered.isCompleted, shown.value, slot.current != null)
            throw timeout
        } finally {
            release.complete(Unit)
            compose.runOnIdle {
                fixture.picker.leaveFontsRouteToken(route)
                shown.value = false
                slot.current?.close()
            }
        }
    }

    /** Capture safe fixture gates before cleanup releases or retires the exact import child. */
    private fun reportReturnTimeout(
        fixture: FontPickerFixture,
        host: WatchFontHostValue?,
        entered: Boolean,
        shown: Boolean,
        slotInstalled: Boolean,
    ) {
        val metadata = host?.editorState
        val editor = fixture.editor.state.value
        val picker = fixture.picker.state.value
        val phase = when {
            picker.consuming -> "CONSUMING"
            picker.pendingReturn != null -> "RETURNED"
            picker.awaitingPlatform -> "LAUNCHED"
            else -> "NONE"
        }
        println("ProbeFontPickerReturnHostTest timeout " +
            "entered=$entered shown=$shown slotInstalled=$slotInstalled hostPresent=${host != null} " +
            "hostKind=${host?.state?.kind?.name ?: "NONE"} hostLoading=${host?.loading == true} " +
            "hostEditorPresent=${metadata != null} hostActive=${metadata?.presentationActive == true} " +
            "hostWorking=${metadata?.working == true} hostIssue=${metadata?.issue?.name ?: "NONE"} " +
            "editorActive=${editor.presentationActive} editorWorking=${editor.working} " +
            "editorIssue=${editor.issue?.name ?: "NONE"} savedPresent=${editor.saved != null} " +
            "draftPresent=${editor.draft != null} retryPresent=${editor.retry != null} " +
            "consentCurrent=${fixture.picker.licenseAcknowledgedFor(editor.draft)} " +
            "ticketPhase=$phase pickerIssue=${picker.issue?.name ?: "NONE"} " +
            "nameReads=${fixture.nameReads.get()} imports=${fixture.files.imports.get()} " +
            "activeNameJobs=${fixture.nameJobs.count { it.isActive }} " +
            "activeImportJobs=${fixture.files.importJobs.count { it.isActive }} " +
            "cancelledImportJobs=${fixture.files.importJobs.count { it.isCancelled }} " +
            "writes=${fixture.store.writes.get()}")
    }

    /** The concrete PageBinding/Window producer is covered by Root's independent integration tests. */
    private class FontPickerSlot {
        var current: Registration? = null
            private set
        fun install(kind: LyricsFontPresentationKind, memory: () -> Unit, cancel: () -> Unit): AutoCloseable {
            check(kind in setOf(LyricsFontPresentationKind.EDITOR, LyricsFontPresentationKind.THEME_UI))
            current?.close()
            return Registration(memory, cancel).also { current = it }
        }
        inner class Registration(
            private val memory: () -> Unit,
            private val cancel: () -> Unit,
        ) : AutoCloseable {
            override fun close() {
                memory()
                if (current === this) current = null
                cancel()
            }
        }
    }
}
