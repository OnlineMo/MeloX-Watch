package io.github.onlinemo.meloxwatch.ui

import androidx.media3.common.Player
import io.github.onlinemo.meloxwatch.data.themes.AppearanceSettings
import io.github.onlinemo.meloxwatch.data.themes.AppearanceSnapshot
import io.github.onlinemo.meloxwatch.data.themes.BackgroundViewport
import io.github.onlinemo.meloxwatch.ui.themes.PlaybackBackgroundDisplay
import io.github.onlinemo.meloxwatch.ui.watch.WatchWindowVisibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 只替换窗口/资源效果边界；所有页面和注册退休均走生产 Runtime。 */
class ProbePageRuntimeTest {
    @Test fun iconRetirementDoesNotReplaceFontOrEntryWorkAndOldDisposalCannotCloseItsSuccessor() {
        val fixture = ProbePageRuntimeTestFixture()
        try {
            val page = fixture.page()
            val events = mutableListOf<String>()
            val font = checkNotNull(page.installFont(ProbeFontSlot.PERSONAL_LYRICS,
                { events += "font-memory" }, { events += "font-cancel" }))
            val entry = checkNotNull(page.installUiWork { events += "entry" })
            val old = checkNotNull(page.installIcons({ events += "old-memory" }, { events += "old-cancel" }))
            val current = checkNotNull(page.installIcons({ events += "icon-memory" }, { events += "icon-cancel" }))
            assertEquals(listOf("old-memory", "old-cancel"), events)
            old.close()
            assertTrue(current.isCurrent)
            assertTrue(font.isCurrent)
            assertTrue(entry.isCurrent)
            fixture.selection.invalidate()
            assertFalse(current.isCurrent)
            assertFalse(font.isCurrent)
            assertFalse(entry.isCurrent)
            assertNull(page.installIcons({}, {}))
            assertEquals(listOf("old-memory", "old-cancel", "icon-memory", "font-memory", "entry", "font-cancel", "icon-cancel"), events)
            current.close(); font.close(); entry.close(); old.close()
            assertEquals(7, events.size)
        } finally { fixture.close() }
    }

    @Test
    fun overviewAndUiWorkReplaceIndependentlyAndInvalidationClosesBothEvenWhenOverviewCloseFails() {
        val fixture = ProbePageRuntimeTestFixture()
        try {
            val page = fixture.page()
            val closes = mutableListOf<String>()
            val firstOverview = checkNotNull(page.installOverviewObservers { closes += "old-overview" })
            val firstUi = checkNotNull(page.installUiWork { closes += "old-ui" })
            val nextUi = checkNotNull(page.installUiWork { closes += "ui" })
            assertFalse(firstUi.isCurrent)
            assertTrue(firstOverview.isCurrent)
            assertEquals(listOf("old-ui"), closes)
            val failure = IllegalStateException("Controlled observer retirement failure")
            val nextOverview = checkNotNull(page.installOverviewObservers {
                assertFalse(page.visibleNow)
                closes += "overview"
                throw failure
            })
            assertFalse(firstOverview.isCurrent)
            assertTrue(nextUi.isCurrent)
            assertEquals(listOf("old-ui", "old-overview"), closes)
            var caught: IllegalStateException? = null
            try { fixture.selection.invalidate() }
            catch (error: IllegalStateException) { caught = error }
            assertSame(failure, caught)
            assertFalse(page.visibleNow)
            assertFalse(nextOverview.isCurrent)
            assertFalse(nextUi.isCurrent)
            assertEquals(listOf("old-ui", "old-overview", "overview", "ui"), closes)
            firstOverview.close(); firstUi.close(); nextOverview.close(); nextUi.close(); page.close()
            assertEquals(4, closes.size)
        } finally { fixture.close() }
    }

    @Test
    fun aRetiredOverviewRegistrationCannotCloseTheSuccessorPageOrItsUiWork() {
        val fixture = ProbePageRuntimeTestFixture()
        try {
            val oldPage = fixture.page()
            var oldCloses = 0
            var nextCloses = 0
            var uiCloses = 0
            val old = checkNotNull(oldPage.installOverviewObservers { oldCloses += 1 })
            fixture.selection.invalidate()
            assertEquals(1, oldCloses)
            assertFalse(old.isCurrent)
            val nextPage = fixture.page()
            val next = checkNotNull(nextPage.installOverviewObservers { nextCloses += 1 })
            val ui = checkNotNull(nextPage.installUiWork { uiCloses += 1 })
            old.close()
            oldPage.close()
            assertTrue(nextPage.visibleNow)
            assertTrue(next.isCurrent)
            assertTrue(ui.isCurrent)
            assertEquals(0, nextCloses)
            assertEquals(0, uiCloses)
            nextPage.close()
            assertEquals(1, nextCloses)
            assertEquals(1, uiCloses)
            assertEquals(1, oldCloses)
        } finally { fixture.close() }
    }

    @Test
    fun aHiddenNeighborOrRetiredPageCannotStealTheCurrentOverviewRegistration() {
        val fixture = ProbePageRuntimeTestFixture()
        try {
            val retiredPage = fixture.page()
            fixture.selection.invalidate()
            val page = fixture.page()
            var closes = 0
            var rejectedCloses = 0
            val overview = checkNotNull(page.installOverviewObservers { closes += 1 })
            assertNull(fixture.runtime.bindPage(ProbePresentedPageKind.PLAYBACK, fixture.selection))
            assertNull(retiredPage.installOverviewObservers { rejectedCloses += 1 })
            assertTrue(page.visibleNow)
            assertTrue(overview.isCurrent)
            assertEquals(0, closes)
            assertEquals(0, rejectedCloses)
            fixture.selection.invalidate()
            assertEquals(1, closes)
            assertFalse(overview.isCurrent)
        } finally { fixture.close() }
    }
}

/** 当前页与 Activity 选择器使用真实所有者；替身不实现退休逻辑或启动任何 I/O。 */
internal class ProbePageRuntimeTestFixture(private val externalMotion: () -> Boolean = { false }) : AutoCloseable {
    val state = ProbeUiState(page = ProbePage.LYRICS, playback = ProbePlaybackState(
        isConnected = true, hasMedia = true, mediaId = "current", playbackState = Player.STATE_READY))
    private val visibility = WatchWindowVisibility(resumed = true, focused = true, interactive = true, unlocked = true)
    private val registry = ProbeUiPresentation()
    private var binding: ProbeUiPresentation.Binding? = null
    val runtime = ProbePageRuntime({ state }, { visibility }, { binding }, Effects())
    val selection: ProbePageRuntime.SelectionBinding

    init {
        binding = registry.bind(state, { runtime.onUiStateChanged() }, runtime::close)
        runtime.attachActivity(checkNotNull(binding))
        selection = checkNotNull(runtime.bindSelection {
            ProbePageSelectionSnapshot(state.page, current = true, settled = true, scrolling = externalMotion())
        })
    }

    fun page(): ProbePageRuntime.PageBinding = checkNotNull(runtime.bindPage(ProbePresentedPageKind.LYRICS, selection))

    override fun close() {
        try { runtime.close() }
        finally { registry.close() }
    }

    private class Effects : ProbePageRuntime.Resources {
        override val savedAppearance = AppearanceSnapshot(AppearanceSettings())
        override fun setForeground(value: Boolean) = Unit
        override fun setEditorVisible(value: Boolean) = Unit
        override fun cancelRetiredFonts() = Unit
        override fun acquireLyricsLease(): ProbePageRuntime.LyricsLease = object : ProbePageRuntime.LyricsLease {
            override fun update(requested: Boolean) = Unit
            override fun close() = Unit
        }
        override fun setBackgroundVisible(owner: Any, value: Boolean): Boolean = false
        override fun updateBackground(owner: Any, scene: ProbePageRuntime.BackgroundScene): Boolean = false
        override fun isBackgroundPresented(owner: Any, display: PlaybackBackgroundDisplay, viewport: BackgroundViewport?): Boolean = false
    }
}
