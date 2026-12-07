package io.github.onlinemo.meloxwatch.ui.library

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkIssue
import io.github.onlinemo.meloxwatch.data.artwork.ArtworkRefreshPhase
import io.github.onlinemo.meloxwatch.model.CoverRefreshScope
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchChoiceRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchPreferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchText

internal data class LibraryArtworkSettingsBinding(val state: LibraryUiState, val model: LibraryViewModel)

/** A retiring layer may seed the cached snapshot, but cannot start a source collector. */
private object RetiredArtworkSettingsLifecycle : Lifecycle() {
    override val currentState = Lifecycle.State.DESTROYED
    override fun addObserver(observer: LifecycleObserver) = Unit
    override fun removeObserver(observer: LifecycleObserver) = Unit
}

/** Settings observes only refresh; opening this pane never scans or reloads the browsing window. */
@Composable
internal fun rememberLibraryArtworkSettings(visible: Boolean, model: LibraryViewModel): LibraryArtworkSettingsBinding {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val owner = remember(model, lifecycle) { Any() }
    DisposableEffect(model, lifecycle, visible, owner) {
        fun reconcile() {
            if (visible && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) model.onArtworkSettingsVisible(owner)
            else model.onArtworkSettingsHidden(owner)
        }
        val observer = LifecycleEventObserver { _, _ -> reconcile() }
        lifecycle.addObserver(observer)
        reconcile()
        onDispose { lifecycle.removeObserver(observer); model.onArtworkSettingsHidden(owner) }
    }
    val observationLifecycle = if (visible) lifecycle else RetiredArtworkSettingsLifecycle
    val observed by key(model, lifecycle, visible) {
        model.uiState.collectAsStateWithLifecycle(lifecycle = observationLifecycle)
    }
    var displayed by remember(model, lifecycle) { mutableStateOf(observed) }
    SideEffect { if (visible) displayed = observed }
    return LibraryArtworkSettingsBinding(if (visible) observed else displayed, model)
}

internal fun LazyListScope.libraryArtworkSettingsContent(binding: LibraryArtworkSettingsBinding) {
    val state = binding.state
    val model = binding.model
    val running = state.artworkRefresh?.phase in setOf(ArtworkRefreshPhase.RUNNING, ArtworkRefreshPhase.STOPPING)
    val editable = !state.artworkPreparing && state.artworkRefreshPreview == null && !running
    item("artwork-settings:scope-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_cover_refresh_scope)) }
    item("artwork-settings:scope-current") { WatchChoiceRow(stringResource(R.string.watch_cover_refresh_current),
        state.coverRefreshScope == CoverRefreshScope.CURRENT, editable) { model.chooseCoverRefreshScope(CoverRefreshScope.CURRENT) } }
    item("artwork-settings:scope-all") { WatchChoiceRow(stringResource(R.string.watch_cover_refresh_all),
        state.coverRefreshScope == CoverRefreshScope.ALL, editable) { model.chooseCoverRefreshScope(CoverRefreshScope.ALL) } }
    item("artwork-settings:prepare") { WatchNavigationRow(stringResource(R.string.watch_cover_refresh_action), WatchGlyph.ALBUM,
        enabled = editable, disclosure = false, onClick = model::prepareArtworkRange) }
    if (state.artworkPreparing) {
        item("artwork-settings:preparing", contentType = WatchStaticListItem) { WatchText(stringResource(R.string.library_reading)) }
        item("artwork-settings:cancel-prepare") { WatchActionRow(stringResource(R.string.probe_cancel), onClick = model::cancelArtworkPreview) }
    }
    state.issue?.let { issue -> item("artwork-settings:issue", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(libraryIssueText(issue)), error = true) } }
    state.artworkSourceIssue?.let { issue -> item("artwork-settings:source-issue", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(sourceIssueText(issue)), error = true) } }
    state.artworkRefreshPreview?.let { preview ->
        item("artwork-settings:confirmation", contentType = WatchStaticListItem) {
            WatchPreferenceFoot(stringResource(if (preview.scope == CoverRefreshScope.ALL) R.string.watch_cover_refresh_all else R.string.watch_cover_refresh_current))
            WatchPreferenceFoot(pluralStringResource(R.plurals.library_artwork_refresh_confirmation,
                libraryPluralQuantity(preview.total), preview.total))
        }
        item("artwork-settings:confirm") { WatchActionRow(stringResource(R.string.library_artwork_refresh_confirm),
            !state.artworkPreparing, primary = true, onClick = model::confirmArtworkRefresh) }
        item("artwork-settings:cancel-preview") { WatchActionRow(stringResource(R.string.probe_cancel), onClick = model::cancelArtworkPreview) }
    }
    state.artworkRefresh?.let { refresh ->
        val label = when (refresh.phase) {
            ArtworkRefreshPhase.RUNNING -> R.string.library_artwork_refresh_running
            ArtworkRefreshPhase.STOPPING -> R.string.library_stopping
            ArtworkRefreshPhase.COMPLETED -> R.string.library_artwork_refresh_completed
            ArtworkRefreshPhase.CANCELLED -> R.string.library_cancelled
            ArtworkRefreshPhase.PAUSED_BACKGROUND -> R.string.library_artwork_refresh_background
            ArtworkRefreshPhase.FAILED -> R.string.library_artwork_refresh_failed
        }
        item("artwork-settings:phase", contentType = WatchStaticListItem) { WatchText(stringResource(label)) }
        item("artwork-settings:counts", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(
            R.string.library_artwork_refresh_counts, refresh.processed, refresh.total, refresh.updated, refresh.missing, refresh.failed)) }
        refresh.issue?.let { issue -> item("artwork-settings:refresh-issue", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(
            when (issue) {
                ArtworkIssue.BUSY -> R.string.library_busy
                ArtworkIssue.PERMISSION_DENIED -> R.string.library_permission_revoked
                ArtworkIssue.CACHE_UNAVAILABLE -> R.string.library_storage_unavailable
                else -> R.string.library_artwork_refresh_failed
            }), error = true) } }
        if (refresh.phase == ArtworkRefreshPhase.RUNNING) item("artwork-settings:cancel-refresh") {
            WatchActionRow(stringResource(R.string.probe_cancel), onClick = model::cancelArtworkRefresh)
        }
    }
}
