package io.github.onlinemo.meloxwatch.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeUiPresentationTest {
    @Test fun replacementRetiresThePreviousActivityBeforeDeliveringItsSuccessorsState() {
        val owner = ProbeUiPresentation()
        val events = mutableListOf<String>()
        val first = owner.bind(ProbeUiState(page = ProbePage.PLAYBACK),
            { events += "first:${it.page}" }, { events += "retire:first" })
        val second = owner.bind(ProbeUiState(page = ProbePage.QUEUE),
            { events += "second:${it.page}" }, { events += "retire:second" })
        assertEquals(listOf("first:PLAYBACK", "retire:first", "second:QUEUE"), events)
        assertFalse(first.isCurrent)
        assertTrue(second.isCurrent)
        first.close()
        owner.update(ProbeUiState(page = ProbePage.HOME))
        assertEquals("second:HOME", events.last())
        assertTrue(second.isCurrent)
        second.close()
    }

    @Test fun leavingAndReturningAreBothDeliveredEvenWhenCompositionHasNotObservedEitherChange() {
        val owner = ProbeUiPresentation()
        val pages = mutableListOf<ProbePage>()
        val binding = owner.bind(ProbeUiState(page = ProbePage.PLAYBACK), { pages += it.page }, {})
        owner.update(ProbeUiState(page = ProbePage.HOME))
        owner.update(ProbeUiState(page = ProbePage.PLAYBACK))
        assertEquals(listOf(ProbePage.PLAYBACK, ProbePage.HOME, ProbePage.PLAYBACK), pages)
        binding.close()
    }

    @Test fun mediaInvalidationIsDeliveredBeforeTheProducerReturns() {
        val owner = ProbeUiPresentation()
        var observed: ProbePlaybackState? = null
        val initial = ProbeUiState(playback = ProbePlaybackState(isConnected = true, hasMedia = true, mediaId = "one"))
        val binding = owner.bind(initial, { observed = it.playback }, {})
        val disconnected = initial.copy(playback = initial.playback.copy(isConnected = false))
        owner.update(disconnected)
        assertEquals(disconnected.playback, observed)
        val failed = initial.copy(playback = initial.playback.copy(hasError = true))
        owner.update(failed)
        assertEquals(failed.playback, observed)
        binding.close()
    }

    @Test fun closingTheOwnerRetiresOnceAndRejectsFurtherUpdatesUntilANewActivityBinds() {
        val owner = ProbeUiPresentation()
        var updates = 0
        var retirements = 0
        val binding = owner.bind(ProbeUiState(), { updates++ }, { retirements++ })
        owner.close()
        owner.close()
        binding.close()
        owner.update(ProbeUiState(page = ProbePage.QUEUE))
        assertEquals(1, updates)
        assertEquals(1, retirements)
        assertFalse(binding.isCurrent)
        val successor = owner.bind(ProbeUiState(page = ProbePage.QUEUE), { updates++ }, { retirements++ })
        assertEquals(2, updates)
        assertTrue(successor.isCurrent)
        successor.close()
        assertEquals(2, retirements)
    }

    @Test fun coldStartAndDamagedRoutesUsePlaybackWhileValidRestorationWins(): Unit {
        assertEquals(ProbePage.PLAYBACK, restoredProbePage(null))
        assertEquals(ProbePage.PLAYBACK, restoredProbePage("retired-route"))
        for (route in ProbePage.entries) assertEquals(route, restoredProbePage(route.name))
    }

    @Test fun repeatedMenuOpenAndRestorationKeepEachListeningPageAsTheReturnTarget(): Unit {
        for (route in listOf(ProbePage.QUEUE, ProbePage.PLAYBACK, ProbePage.LYRICS)) {
            val bookmarks = ProbeNavigationBookmarks().openMenu(route).openMenu(ProbePage.HOME)
            val restored = ProbeNavigationBookmarks.restore(bookmarks.menuReturn.name,
                bookmarks.controlReturn.name, bookmarks.lyricsReturn.name, bookmarks.settingsReturn.name, bookmarks.detailsReturn.name)
            assertEquals(route, restored.parentOf(ProbePage.HOME))
            assertEquals(route, restored.entering(ProbePage.HOME, route).parentOf(ProbePage.HOME))
        }
        val menuTimer = ProbeNavigationBookmarks().openMenu(ProbePage.QUEUE).entering(ProbePage.HOME, ProbePage.SLEEP_TIMER)
        val restoredTimer = ProbeNavigationBookmarks.restore(menuTimer.menuReturn.name, menuTimer.controlReturn.name,
            menuTimer.lyricsReturn.name, menuTimer.settingsReturn.name, menuTimer.detailsReturn.name)
        assertEquals(ProbePage.HOME, restoredTimer.parentOf(ProbePage.SLEEP_TIMER))
        assertEquals(ProbePage.QUEUE, restoredTimer.parentOf(ProbePage.HOME))
        val corrupt = ProbeNavigationBookmarks.restore("HOME", "retired-route", "retired-route", "LYRICS_OPTIONS")
        assertEquals(ProbeNavigationBookmarks(), corrupt)
    }

    @Test fun standardAndShortcutControlPagesPreserveTheirParentsAcrossNestedReturns(): Unit {
        for (parent in listOf(ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS, ProbePage.SETTINGS)) {
            val timer = ProbeNavigationBookmarks().entering(parent, ProbePage.SLEEP_TIMER)
            val summary = timer.entering(ProbePage.SLEEP_TIMER, ProbePage.SLEEP_TIMER_NOTIFICATIONS)
                .entering(ProbePage.SLEEP_TIMER_NOTIFICATIONS, ProbePage.SLEEP_TIMER)
            assertEquals(parent, summary.parentOf(ProbePage.SLEEP_TIMER))
            assertEquals(parent, summary.entering(ProbePage.SLEEP_TIMER, ProbePage.SLEEP_TIMER).parentOf(ProbePage.SLEEP_TIMER))
            val lyrics = summary.entering(parent, ProbePage.LYRICS_OPTIONS)
                .entering(ProbePage.LYRICS_OPTIONS, ProbePage.LYRICS_FONTS)
                .entering(ProbePage.LYRICS_FONTS, ProbePage.LYRICS_OPTIONS)
            assertEquals(parent, lyrics.parentOf(ProbePage.LYRICS_OPTIONS))
            val lookup = lyrics.entering(ProbePage.LYRICS_OPTIONS, ProbePage.LOCAL_LYRICS_LOOKUP)
            assertEquals(ProbePage.LYRICS_OPTIONS, lookup.parentOf(ProbePage.LOCAL_LYRICS_LOOKUP))
            assertEquals(parent, lookup.parentOf(ProbePage.LYRICS_OPTIONS))
        }
        for (parent in listOf(ProbePage.PLAYBACK, ProbePage.PLAYBACK_ACTIONS)) {
            val details = ProbeNavigationBookmarks().entering(parent, ProbePage.PLAYBACK_DETAILS)
                .entering(ProbePage.PLAYBACK_DETAILS, ProbePage.LOCAL_ARTWORK_LOOKUP)
                .entering(ProbePage.LOCAL_ARTWORK_LOOKUP, ProbePage.PLAYBACK_DETAILS)
            assertEquals(ProbePage.PLAYBACK_DETAILS, details.parentOf(ProbePage.LOCAL_ARTWORK_LOOKUP))
            assertEquals(parent, details.parentOf(ProbePage.PLAYBACK_DETAILS))
        }
        assertEquals(ProbePage.TRANSFER, ProbeNavigationBookmarks().entering(ProbePage.TRANSFER, ProbePage.APPEARANCE)
            .parentOf(ProbePage.APPEARANCE))
    }

}
