package io.github.onlinemo.meloxwatch.data.library

import io.github.onlinemo.meloxwatch.data.queue.QueuePageSource
import io.github.onlinemo.meloxwatch.model.TrackKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val CURRENT_TRACK_LEASE_CLOSE_TIMEOUT_MS = 5_000L

/** Local database queries only. This interface never logs in, scans or fetches network metadata. */
interface LocalLibraryRepository {
    suspend fun initialize(): LibraryOverview
    suspend fun overview(): LibraryOverview
    fun observeOverview(): Flow<LibraryOverview>
    suspend fun source(sourceId: String): LibrarySource?
    suspend fun sourcesPage(afterSourceId: String? = null, limit: Int = LibraryLimits.PAGE_SIZE): LibrarySourcePage
    suspend fun openView(
        query: LibraryQuery = LibraryQuery(),
        sort: LibrarySort = LibrarySort(),
        owner: LibraryViewOwner = LibraryViewOwner.UI,
    ): LibraryViewToken
    /** Adopts the exact visible revision into a separate producer lease; never opens latest data. */
    suspend fun openQueueView(fromViewId: String): LibraryViewToken
    /** Validates and renews the exact lease without changing its frozen source. */
    suspend fun validateView(view: LibraryViewToken) { page(view, limit = 1) }
    suspend fun page(view: LibraryViewToken, after: LibraryCursor? = null, limit: Int = LibraryLimits.PAGE_SIZE): LibraryPage
    suspend fun previousPage(view: LibraryViewToken, before: LibraryCursor, limit: Int = LibraryLimits.PAGE_SIZE): LibraryPage
    /** Decorations retain the exact catalog view and cursor; no playback or file access is granted. */
    suspend fun refreshFavorites(page: LibraryPage): LibraryPage = page
    suspend fun groups(view: LibraryViewToken, kind: LibraryGroupKind, afterKey: String? = null, limit: Int = LibraryLimits.PAGE_SIZE): LibraryGroupPage
    suspend fun folders(view: LibraryViewToken, parentNodeId: String?, afterNodeId: String? = null, limit: Int = LibraryLimits.PAGE_SIZE): LibraryFolderPage
    suspend fun folder(view: LibraryViewToken, nodeId: String): LibraryFolder?
    suspend fun sections(view: LibraryViewToken): List<LibrarySection>
    suspend fun locate(view: LibraryViewToken, trackKey: TrackKey): LibraryLocation?
    /** Current-track metadata at an exact revision; Room uses a keyed projection without paging. */
    suspend fun trackAtRevision(trackKey: TrackKey, catalogRevision: Long, rulesRevision: Long): LibraryTrack? {
        val view = withContext(NonCancellable) { openView(LibraryQuery(includeHidden = true)) }
        try {
            if (view.revision != catalogRevision || view.rulesRevision != rulesRevision) {
                throw LibraryException(LibraryIssue.SOURCE_CHANGED)
            }
            return locate(view, trackKey)?.track
        } finally {
            // Legacy adapters still close the exact lease if their caller is cancelled.
            withContext(NonCancellable) { withTimeout(CURRENT_TRACK_LEASE_CLOSE_TIMEOUT_MS) { closeView(view.viewId) } }
        }
    }
    suspend fun closeView(viewId: String)
    fun queueSource(view: LibraryViewToken): QueuePageSource
    suspend fun resolveLocalRead(trackKey: TrackKey, expectedLocationId: String? = null, expectedContentRevision: Long? = null): LocalReadDescriptor
    suspend fun rules(): LibraryRules
    suspend fun exclusionPage(afterRuleId: String? = null, limit: Int = LibraryLimits.PAGE_SIZE): LibraryExclusionPage
    suspend fun setShortAudioFilter(expectedRulesRevision: Long, enabled: Boolean): LibraryRules
    suspend fun addExclusion(expectedRulesRevision: Long, sourceId: String, nodeId: String, subtree: Boolean): LibraryRules
    suspend fun removeExclusion(expectedRulesRevision: Long, ruleId: String): LibraryRules
}
