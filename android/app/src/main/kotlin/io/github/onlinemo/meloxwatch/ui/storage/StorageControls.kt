package io.github.onlinemo.meloxwatch.ui.storage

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
import io.github.onlinemo.meloxwatch.data.storage.StorageCategory
import io.github.onlinemo.meloxwatch.data.storage.StorageClearPhase
import io.github.onlinemo.meloxwatch.data.storage.StorageClearRecovery
import io.github.onlinemo.meloxwatch.data.storage.StorageIssue
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchInformationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchPreferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.rememberWatchViewModel
import java.util.Locale

/** One model remains authoritative; a departing layer keeps its last displayed values. */
data class StorageControlsBinding(val state: StorageUiState, val recovery: StorageClearRecovery, val model: StorageViewModel)

/** The outgoing snapshot remains drawable without observing background cleanup progress. */
private object RetiredStorageControlsLifecycle : Lifecycle() {
    override val currentState = Lifecycle.State.DESTROYED
    override fun addObserver(observer: LifecycleObserver) = Unit
    override fun removeObserver(observer: LifecycleObserver) = Unit
}

@Composable
fun rememberStorageControls(visible: Boolean,
    model: StorageViewModel = rememberWatchViewModel(StorageViewModel::class.java)): StorageControlsBinding {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(model, lifecycle, visible) {
        fun reconcile() {
            if (visible && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) model.onVisible() else model.onHidden()
        }
        val observer = LifecycleEventObserver { _, event -> when (event) {
            Lifecycle.Event.ON_START -> reconcile()
            Lifecycle.Event.ON_STOP -> model.onHidden()
            else -> Unit
        } }
        lifecycle.addObserver(observer)
        reconcile()
        onDispose { lifecycle.removeObserver(observer); model.onHidden() }
    }
    val observationLifecycle = if (visible) lifecycle else RetiredStorageControlsLifecycle
    val observed = key(model, lifecycle, visible) {
        val state by model.state.collectAsStateWithLifecycle(lifecycle = observationLifecycle)
        val recovery by model.clearRecovery.collectAsStateWithLifecycle(lifecycle = observationLifecycle)
        StorageControlsBinding(state, recovery, model)
    }
    var displayed by remember(model, lifecycle) { mutableStateOf(observed) }
    SideEffect { if (visible) displayed = observed }
    return if (visible) observed else displayed
}

/** Each reference row owns one lazy item; the screen never nests a second vertical list. */
fun LazyListScope.storageControlsContent(binding: StorageControlsBinding) {
    val state = binding.state
    val recovery = binding.recovery
    val model = binding.model
    item("storage:title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.storage_title)) }
    item("storage:measure") { WatchNavigationRow(stringResource(R.string.storage_measure), WatchGlyph.INFO,
        enabled = !state.working, disclosure = false, onClick = model::refresh) }
    if (state.working) {
        item("storage:working", contentType = WatchStaticListItem) {
            WatchText(stringResource(if (state.stopping) R.string.library_stopping else R.string.library_reading))
        }
        item("storage:cancel") { WatchActionRow(stringResource(R.string.probe_cancel), !state.stopping, onClick = model::cancel) }
    }
    state.issue?.let { issue -> item("storage:issue") { WatchText(stringResource(storageIssueText(issue)), error = true) } }
    recovery.issue?.takeIf { it != state.issue }?.let { issue ->
        item("storage:recovery-issue") { WatchText(stringResource(storageIssueText(issue)), error = true) }
    }
    recovery.phase?.takeIf { it != StorageClearPhase.SETTLED }?.let { phase ->
        item("storage:phase") { WatchText(stringResource(R.string.storage_clear_phase, stringResource(storagePhaseText(phase)))) }
    }
    if (recovery.interrupted) item("storage:interrupted") { WatchText(stringResource(R.string.storage_clear_interrupted), error = true) }
    val report = state.report
    if (report == null) item("storage:unmeasured", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(R.string.storage_unmeasured)) }
    else {
        storageCategory("originals", R.string.storage_originals, report.originalReferences)
        storageCategory("copies", R.string.storage_copies, report.audioCopies)
        storageCategory("lyrics-documents", R.string.storage_lyrics_copies, report.lyricsCopies)
        storageCategory("saved-artwork", R.string.storage_saved_artwork, report.savedArtwork)
        storageCategory("fonts", R.string.storage_fonts, report.fonts)
        storageCategory("themes", R.string.storage_themes, report.themes)
        storageCategory("backgrounds", R.string.storage_backgrounds, report.backgrounds)
        storageCategory("artwork-cache", R.string.storage_artwork, report.artworkCache)
        storageCategory("lyrics-cache", R.string.storage_lyrics, report.lyricsCache)
        storageCategory("staging", R.string.storage_recovery, report.recoveryStaging)
        item("storage:available") { WatchInformationRow(stringResource(R.string.watch_ui_available_space), bytes(report.availableBytes)) }
        item("storage:reference-scope", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(R.string.storage_reference_scope)) }
    }
    state.clear?.let { cleared ->
        item("storage:last-clear", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_ui_last_cache_clear)) }
        item("storage:artwork-result") { WatchInformationRow(stringResource(R.string.storage_artwork),
            "${observedBytes(cleared.artworkBefore)} → ${observedBytes(cleared.artworkAfter)}") }
        item("storage:lyrics-result") { WatchInformationRow(stringResource(R.string.storage_lyrics),
            "${observedBytes(cleared.lyricsBefore)} → ${observedBytes(cleared.lyricsAfter)}") }
        item("storage:available-result") { WatchInformationRow(stringResource(R.string.watch_ui_available_space),
            "${bytes(cleared.availableBefore)} → ${bytes(cleared.availableAfter)}") }
        cleared.issue?.let { issue -> item("storage:last-clear-issue") { WatchText(stringResource(storageIssueText(issue)), error = true) } }
    }
    item("storage:cleanup", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_ui_cleanup)) }
    item("storage:clear") { WatchNavigationRow(stringResource(R.string.storage_clear), WatchGlyph.CLOSE,
        enabled = !state.working, accent = true, disclosure = false, onClick = model::requestClear) }
    if (state.confirmClear) {
        item("storage:clear-scope", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(R.string.storage_clear_scope)) }
        item("storage:clear-confirm") { WatchActionRow(stringResource(R.string.storage_clear_confirm), !state.working, onClick = model::confirmClear) }
        item("storage:clear-cancel") { WatchActionRow(stringResource(R.string.probe_cancel), !state.working, onClick = model::cancelClear) }
    }
    item("storage:copy-delete-scope", contentType = WatchStaticListItem) { WatchPreferenceFoot(stringResource(R.string.storage_copy_delete_scope)) }
}

private fun LazyListScope.storageCategory(key: String, title: Int, category: StorageCategory) {
    item("storage:category:$key") {
        val quantity = category.files.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        WatchInformationRow(stringResource(title), observedBytes(category),
            pluralStringResource(R.plurals.watch_ui_storage_files, quantity, category.files))
    }
    if (category.unknownFiles > 0L) item("storage:unknown:$key", contentType = WatchStaticListItem) {
        val quantity = category.unknownFiles.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        WatchPreferenceFoot(pluralStringResource(R.plurals.storage_unknown_files, quantity, category.unknownFiles))
    }
    category.issue?.let { issue -> item("storage:category-issue:$key") { WatchText(stringResource(storageIssueText(issue)), error = true) } }
}

@Composable
private fun observedBytes(category: StorageCategory): String = if (category.complete) bytes(category.observedBytes)
    else category.observedBytes?.let { stringResource(R.string.storage_known_subtotal, bytes(it)) }
        ?: stringResource(R.string.library_unknown)

@Composable
private fun bytes(value: Long?): String = value?.let {
    if (it < 1024L) "$it B" else String.format(Locale.ROOT, "%.1f MiB", it.toDouble() / (1024.0 * 1024.0))
} ?: stringResource(R.string.library_unknown)

private fun storageIssueText(issue: StorageIssue): Int = when (issue) {
    StorageIssue.BUSY -> R.string.library_busy
    StorageIssue.PERMISSION_REVOKED -> R.string.library_permission_revoked
    StorageIssue.SOURCE_CHANGED -> R.string.library_source_changed
    StorageIssue.INCOMPLETE -> R.string.storage_incomplete
    StorageIssue.STORAGE_FULL -> R.string.library_storage_full
    StorageIssue.CANCELLED -> R.string.library_cancelled
    StorageIssue.UNAVAILABLE -> R.string.library_storage_unavailable
    StorageIssue.CLEANUP_REQUIRED -> R.string.storage_cleanup_required
    StorageIssue.RECOVERY_REQUIRED -> R.string.storage_clear_record_unavailable
}

private fun storagePhaseText(phase: StorageClearPhase): Int = when (phase) {
    StorageClearPhase.ACCEPTED -> R.string.storage_clear_accepted
    StorageClearPhase.ARTWORK -> R.string.storage_artwork
    StorageClearPhase.LYRICS -> R.string.storage_lyrics
    StorageClearPhase.OBSERVING -> R.string.storage_clear_observing
    StorageClearPhase.SETTLED -> R.string.storage_clear_observed
}
