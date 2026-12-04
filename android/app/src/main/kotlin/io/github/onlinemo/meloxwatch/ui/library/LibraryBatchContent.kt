package io.github.onlinemo.meloxwatch.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistIssue
import io.github.onlinemo.meloxwatch.data.playlists.PlaylistKind
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsUiState
import io.github.onlinemo.meloxwatch.ui.fileoperations.FileOperationsViewModel
import io.github.onlinemo.meloxwatch.ui.fileoperations.fileIssueText
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionCapsule
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchContentRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchListRound
import io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing

/** The selection, target and execution remain on one Library surface and one frozen scope. */
internal fun LazyListScope.libraryBatchAddContent(
    files: FileOperationsUiState,
    model: FileOperationsViewModel,
) {
    val batch = files.batch ?: return
    val editable = !files.busy && batch.intent == null && !batch.closeRequired
    val page = batch.tracks
    val sameScope = page != null && page.view.viewId == batch.draft.view.viewId && page.view.revision == batch.draft.view.revision &&
        page.view.totalCount == batch.draft.view.totalCount
    item(key = "library:batch:actions", contentType = WatchStaticListItem) {
        val all = batch.draft.selectedCount == batch.draft.view.totalCount && batch.draft.selectedCount > 0L
        BatchSelectionCapsules(
            stringResource(if (all) R.string.watch_batch_clear_all else R.string.watch_batch_select_all),
            if (all) WatchGlyph.CLOSE else WatchGlyph.CHECK,
            pluralStringResource(R.plurals.watch_batch_selected_count, batchQuantity(batch.draft.selectedCount), batch.draft.selectedCount),
            editable && sameScope,
        ) { model.selectAll(!all) }
    }
    if (files.issue != null || batch.issue != null || files.busy || page != null && !sameScope) {
        item(key = "library:batch:status", contentType = WatchStaticListItem) {
            files.issue?.let { WatchText(stringResource(fileIssueText(it)), error = true) }
            batch.issue?.let { WatchText(stringResource(batchPlaylistIssueText(it)), error = true) }
            if (files.busy) WatchText(stringResource(if (files.stopping || files.selectionCleanup) R.string.library_stopping else R.string.library_reading))
            else if (page != null && !sameScope) WatchText(stringResource(R.string.playlist_error_changed), error = true)
        }
    }
    item(key = "library:batch:target-title", contentType = WatchStaticListItem) {
        WatchSectionTitle(stringResource(R.string.watch_batch_targets))
    }
    val targets = batch.targets
    if (targets?.playlists?.isEmpty() == true && targets.nextCursor == null) {
        item(key = "library:batch:no-target", contentType = WatchStaticListItem) { BatchFoot(stringResource(R.string.watch_batch_no_targets)) }
    }
    items(targets?.playlists.orEmpty(), key = { "library:batch:target:${it.playlistId}" }) { target ->
        BatchChoiceRow(target.name,
            if (target.kind == PlaylistKind.ORDINARY) pluralStringResource(R.plurals.watch_batch_target_count,
                batchQuantity(target.memberCount), target.memberCount) else stringResource(R.string.playlist_error_automatic),
            selected = batch.target?.playlistId == target.playlistId,
            enabled = editable && target.kind == PlaylistKind.ORDINARY,
            checkbox = false,
        ) { model.chooseBatchTarget(target) }
    }
    if (targets?.nextCursor != null || !batch.targetsFirstPage) {
        item(key = "library:batch:target-pages", contentType = WatchStaticListItem) {
            if (!batch.targetsFirstPage) WatchActionRow(stringResource(R.string.watch_batch_first_targets), editable, onClick = model::firstBatchTargets)
            if (targets?.nextCursor != null) WatchActionRow(stringResource(R.string.watch_batch_more_targets), editable, onClick = model::nextBatchTargets)
        }
    }
    if (batch.issue != null && batch.intent == null) {
        item(key = "library:batch:retry-targets", contentType = WatchStaticListItem) {
            WatchActionRow(stringResource(R.string.watch_batch_retry), editable, onClick = model::firstBatchTargets)
        }
    }
    item(key = "library:batch:tracks-title", contentType = WatchStaticListItem) { WatchSectionTitle(stringResource(R.string.watch_batch_tracks)) }
    val selectedPage = page?.takeIf { sameScope }
    if (selectedPage != null) {
        items(selectedPage.tracks, key = { "library:batch:track:${it.trackKey.providerId}:${it.trackKey.trackId}" }) { track ->
            BatchChoiceRow(track.title,
                "${track.displayArtist ?: stringResource(R.string.library_unknown_artist)} · ${track.displayAlbum ?: stringResource(R.string.library_unknown_album)}",
                selected = track.trackKey in files.visibleSelected,
                enabled = editable && sameScope,
                checkbox = true,
            ) { model.toggle(track.trackKey) }
        }
        if (selectedPage.previousCursor != null || selectedPage.nextCursor != null) item(key = "library:batch:track-pages", contentType = WatchStaticListItem) {
            WatchText(stringResource(R.string.library_page_range, batch.pageStart + 1L,
                batch.pageStart + selectedPage.tracks.size, batch.origin.totalCount))
            if (selectedPage.previousCursor != null) WatchActionRow(stringResource(R.string.library_previous_page), editable, onClick = model::previousBatchTracks)
            if (selectedPage.nextCursor != null) WatchActionRow(stringResource(R.string.library_next_page), editable, onClick = model::nextBatchTracks)
        }
    }
    item(key = "library:batch:order", contentType = WatchStaticListItem) { BatchFoot(stringResource(R.string.watch_batch_order)) }
    item(key = "library:batch:execute", contentType = WatchStaticListItem) {
        val label = stringResource(when {
                batch.closeRequired -> R.string.watch_batch_close
                batch.intent != null -> R.string.watch_batch_retry
                else -> R.string.watch_batch_execute
            })
        BatchExecuteCapsule(label, enabled = !files.busy && (batch.closeRequired || sameScope),
            onExecute = if (batch.closeRequired) model::closeBatchAdd else model::executeBatchAdd)
    }
}

@Composable
private fun BatchFoot(text: String) {
    val round = LocalWatchListRound.current ?: LocalConfiguration.current.isScreenRound
    val fonts = LocalWatchThemeFonts.current
    Text(text, Modifier.fillMaxWidth().padding(horizontal = watchSpacing(12.dp))
        .padding(top = watchSpacing(4.dp), bottom = watchSpacing(10.dp)),
        color = LocalWatchThemeColors.current.secondary,
        style = TextStyle(fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
            fontSynthesis = FontSynthesis.None, fontSize = 13.5.sp, lineHeight = 17.sp),
        textAlign = if (round) TextAlign.Center else TextAlign.Start)
}

@Composable
private fun BatchSelectionCapsules(label: String, glyph: WatchGlyph, count: String, enabled: Boolean, onAll: () -> Unit) {
    val fonts = LocalWatchThemeFonts.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = TextStyle(fontFamily = fonts.originalFamily, fontWeight = FontWeight.SemiBold,
        fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 16.8.sp, letterSpacing = 0.1.sp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
        val gap = watchSpacing(6.dp)
        val layouts = listOf(label, count).map { measurer.measure(AnnotatedString(it), style, maxLines = 1) }
        val required = with(density) { layouts.maxOf { it.size.width }.toDp() } + watchSpacing(22.dp)
        val fitsHeight = layouts.all { with(density) { it.size.height.toDp() } <= watchSpacing(36.dp) }
        if (!fitsHeight) Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            WatchActionRow(label, enabled, onClick = onAll)
            WatchText(count)
        } else if (required > (maxWidth - gap) / 2) Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            WatchActionCapsule(label, glyph, onAll, Modifier.fillMaxWidth(), enabled)
            WatchActionCapsule(count, WatchGlyph.QUEUE, null, Modifier.fillMaxWidth())
        } else Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            WatchActionCapsule(label, glyph, onAll, Modifier.weight(1f), enabled)
            WatchActionCapsule(count, WatchGlyph.QUEUE, null, Modifier.weight(1f))
        }
    }
}

@Composable
private fun BatchExecuteCapsule(label: String, enabled: Boolean, onExecute: () -> Unit) {
    val fonts = LocalWatchThemeFonts.current
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = TextStyle(fontFamily = fonts.originalFamily, fontWeight = FontWeight.SemiBold,
        fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 16.8.sp, letterSpacing = 0.1.sp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
        val layout = measurer.measure(AnnotatedString(label), style, maxLines = 1)
        val fits = with(density) { layout.size.height.toDp() } <= watchSpacing(36.dp) &&
            with(density) { layout.size.width.toDp() } + watchSpacing(22.dp) <= maxWidth
        if (fits) WatchActionCapsule(label, WatchGlyph.CHECK, onExecute, Modifier.fillMaxWidth(), enabled)
        else WatchActionRow(label, enabled, onClick = onExecute)
    }
}

@Composable
private fun BatchChoiceRow(label: String, subtitle: String, selected: Boolean, enabled: Boolean, checkbox: Boolean, onClick: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val action = stringResource(if (selected && checkbox) R.string.watch_batch_unselect_track else R.string.watch_batch_select_track, label)
    WatchContentRow(Modifier.semantics {
        if (checkbox) toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
        else this.selected = selected
    }, enabled = enabled,
        controlRole = if (checkbox) Role.Checkbox else Role.RadioButton, onClickLabel = action, onClick = onClick) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(watchSpacing(10.dp)), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(watchSpacing(1.dp))) {
                Text(label, color = if (enabled) colors.text else colors.disabled,
                    style = TextStyle(fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                        fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = if (enabled) colors.secondary else colors.disabled,
                    style = TextStyle(fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight,
                        fontSynthesis = FontSynthesis.None, fontSize = 14.sp, lineHeight = 17.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Box(Modifier.size(watchSpacing(17.dp)), contentAlignment = Alignment.Center) {
                if (selected) WatchSymbol(WatchGlyph.CHECK, colors.accent, Modifier.size(watchSpacing(16.dp)))
                else if (checkbox) Canvas(Modifier.size(watchSpacing(17.dp))) {
                    val stroke = 1.6.dp.toPx()
                    drawCircle(colors.text.copy(alpha = 0.4f), radius = (size.minDimension - stroke) / 2, style = Stroke(stroke))
                } else Spacer(Modifier.size(watchSpacing(17.dp)))
            }
        }
    }
}

private fun batchQuantity(count: Long): Int = count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

private fun batchPlaylistIssueText(issue: PlaylistIssue): Int = when (issue) {
    PlaylistIssue.BUSY -> R.string.playlist_error_busy
    PlaylistIssue.CONFLICT, PlaylistIssue.DUPLICATE_REFERENCE -> R.string.playlist_error_conflict
    PlaylistIssue.INVALID_INPUT -> R.string.playlist_error_input
    PlaylistIssue.NOT_FOUND -> R.string.playlist_error_not_found
    PlaylistIssue.AUTOMATIC_MEMBERS -> R.string.playlist_error_automatic
    PlaylistIssue.VIEW_EXPIRED -> R.string.playlist_error_expired
    PlaylistIssue.SOURCE_CHANGED -> R.string.playlist_error_changed
    PlaylistIssue.SOURCE_UNAVAILABLE -> R.string.playlist_error_source
    PlaylistIssue.INCOMPLETE -> R.string.playlist_error_incomplete
    PlaylistIssue.STORAGE_FULL -> R.string.playlist_error_storage_full
    PlaylistIssue.STORAGE_UNAVAILABLE -> R.string.playlist_error_storage
    PlaylistIssue.RECOVERY_REQUIRED, PlaylistIssue.REVISION_EXHAUSTED -> R.string.playlist_error_recovery
}
