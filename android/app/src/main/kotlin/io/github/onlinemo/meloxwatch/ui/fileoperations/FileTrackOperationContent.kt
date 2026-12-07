package io.github.onlinemo.meloxwatch.ui.fileoperations

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.fileoperations.AudioTagField
import io.github.onlinemo.meloxwatch.data.fileoperations.FileItemPhase
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationPhase
import io.github.onlinemo.meloxwatch.data.fileoperations.FileRecoveryAction
import io.github.onlinemo.meloxwatch.data.library.LibrarySourceState
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionCapsule
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchChoiceRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceField
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNote
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNoteText
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceValueRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceCapsuleGroup
import androidx.compose.runtime.Composable
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchSwitchRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchText

/** The issuing track, confirmation and result remain one pane until its physical work is retired. */
internal fun LazyListScope.fileTrackOperationContent(state: FileOperationsUiState, model: FileOperationsViewModel,
    hostOwnsHeader: Boolean = false) {
    val single = state.single ?: return
    val idle = !state.busy && !single.closeRequired
    state.issue?.let { issue -> item(key = "file-single:issue", contentType = WatchStaticListItem) { WatchText(stringResource(fileIssueText(issue)), error = true) } }
    val editor = state.editor?.takeIf { state.preview == null && state.progress == null && state.recovery == null }
    if (editor != null) {
        when (editor.kind) {
            FileEditorKind.TAGS -> {
                item(key = "file-single:tag-note", contentType = WatchStaticListItem) {
                    WatchReferenceNote(stringResource(if (state.tagWritable == false) R.string.watch_track_tag_read_only else R.string.watch_track_write_original)) {
                        WatchReferenceNoteText(stringResource(if (state.tagWritable == false) R.string.watch_track_tag_read_only_note else R.string.watch_track_tag_write_note))
                    }
                }
                val fields = listOf(AudioTagField.TITLE, AudioTagField.ARTISTS, AudioTagField.ALBUM, AudioTagField.ALBUM_ARTIST,
                    AudioTagField.TRACK_NUMBER, AudioTagField.YEAR, AudioTagField.GENRE)
                for (field in fields) item(key = "file-single:field:${field.name}", contentType = WatchStaticListItem) {
                    WatchReferenceField(stringResource(tagFieldText(field)), editor.tags[field].orEmpty(), idle,
                        { model.editTag(field, it) }, singleLine = field !in setOf(AudioTagField.ARTISTS, AudioTagField.YEAR, AudioTagField.GENRE))
                }
                item(key = "file-single:tag-actions", contentType = WatchStaticListItem) {
                    val writeLabel = stringResource(R.string.watch_track_write)
                    val readLabel = stringResource(R.string.watch_track_read_tags)
                    val write: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(writeLabel, WatchGlyph.CHECK,
                        model::prepareEditor, modifier, idle && state.tagWritable == true) }
                    val read: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(readLabel, WatchGlyph.EYE,
                        model::readTags, modifier, idle) }
                    WatchReferenceCapsuleGroup(listOf(writeLabel, readLabel), listOf(write, read))
                }
                item(key = "file-single:extra-tags") {
                    WatchActionRow(stringResource(if (state.tagDiscExpanded) R.string.watch_track_hide_disc else R.string.watch_track_edit_disc),
                        idle, onClick = model::toggleDiscField)
                }
                if (state.tagDiscExpanded) item(key = "file-single:disc", contentType = WatchStaticListItem) {
                    WatchReferenceField(stringResource(tagFieldText(AudioTagField.DISC_NUMBER)),
                        editor.tags[AudioTagField.DISC_NUMBER].orEmpty(), idle, { model.editTag(AudioTagField.DISC_NUMBER, it) })
                }
                item(key = "file-single:tag-scope", contentType = WatchStaticListItem) {
                    WatchReferenceFoot(stringResource(R.string.watch_track_tag_single_scope))
                }
            }
            FileEditorKind.RENAME -> {
                item(key = "file-single:old-name", contentType = WatchStaticListItem) { WatchReferenceValueRow(stringResource(R.string.watch_track_actual_name), editor.oldName) }
                item(key = "file-single:name", contentType = WatchStaticListItem) { WatchReferenceField(stringResource(R.string.file_new_name), editor.name, idle, model::editName) }
                item(key = "file-single:prepare", contentType = WatchStaticListItem) { WatchActionCapsule(stringResource(R.string.file_prepare_changes), WatchGlyph.CHECK,
                    model::prepareEditor, Modifier.fillMaxWidth(), idle && editor.name.isNotBlank()) }
            }
            FileEditorKind.MOVE -> {
                item(key = "file-single:destination-note", contentType = WatchStaticListItem) { WatchReferenceFoot(stringResource(R.string.file_choose_destination)) }
                items(state.destinations?.sources.orEmpty().filter { it.spec.kind == LocalSourceKind.TREE && it.state == LibrarySourceState.ACTIVE },
                    key = { "file-single:destination:${it.spec.sourceId}" }) { source ->
                    WatchChoiceRow(source.displayName ?: stringResource(R.string.library_unnamed_folder),
                        editor.destination?.spec?.sourceId == source.spec.sourceId, idle, { model.destination(source) })
                }
                item(key = "file-single:destination-pages", contentType = WatchStaticListItem) {
                    WatchActionRow(stringResource(R.string.watch_track_first_destinations), idle, onClick = model::firstDestinations)
                    if (state.destinations?.nextSourceId != null) WatchActionRow(stringResource(R.string.file_more_destinations), idle, onClick = model::moreDestinations)
                    WatchReferenceFoot(stringResource(R.string.file_destination_scope))
                    WatchActionCapsule(stringResource(R.string.file_prepare_changes), WatchGlyph.CHECK, model::prepareEditor,
                        Modifier.fillMaxWidth(), idle && editor.destination != null)
                }
            }
        }
    }
    val preview = state.preview?.takeIf { it.operationId == single.operationId }
    if (preview != null) {
        item(key = "file-single:preview", contentType = WatchStaticListItem) {
            WatchReferenceNote(stringResource(deletionConfirmationText(state, preview.kind))) {
                WatchReferenceNoteText(previewCountText(state))
                if (!relatedLyricsOnlyRetry(state)) {
                    WatchReferenceNoteText(stringResource(R.string.file_preview_impact, preview.affectedTracks, preview.affectedAliases, preview.affectedCueSegments))
                    WatchReferenceNoteText(stringResource(when (preview.kind) {
                        FileOperationKind.REMOVE_FROM_INDEX -> R.string.file_index_scope
                        FileOperationKind.DELETE_ORIGINAL, FileOperationKind.DELETE_COMPLETED_MOVE_SOURCE -> R.string.file_delete_scope
                        FileOperationKind.DELETE_APP_COPY -> R.string.file_copy_delete_scope
                        FileOperationKind.WRITE_TAGS -> R.string.file_tag_scope
                        FileOperationKind.RENAME, FileOperationKind.MOVE -> R.string.file_move_scope
                        FileOperationKind.REMOVE_SOURCE -> R.string.file_source_scope
                    }))
                }
            }
        }
        if (state.items.singleOrNull()?.artifacts?.relatedLyrics != null)
            item(key = "file-single:related-lyrics", contentType = WatchStaticListItem) { RelatedLyricsConfirmation(state, model) }
        for (difference in state.tagDifferences) item(key = "file-single:difference:${difference.field.name}", contentType = WatchStaticListItem) {
            WatchReferenceValueRow(stringResource(tagFieldText(difference.field)),
                "${difference.before?.joinToString(" · ") ?: "—"} → ${difference.after?.joinToString(" · ") ?: "—"}")
        }
        val wholeRequired = preview.mayPauseAndClosePlayback && (preview.affectedAliases > 1L || preview.affectedCueSegments > 0L || preview.affectedTracks > preview.selectedCount)
        if (preview.mayPauseAndClosePlayback) item(key = "file-single:accept-playback") { WatchSwitchRow(stringResource(R.string.file_accept_playback_close),
            single.playbackClosedAccepted, idle, model::acceptTrackPlaybackClose) }
        if (wholeRequired) item(key = "file-single:accept-whole") { WatchSwitchRow(stringResource(R.string.file_accept_whole_file),
            single.wholeFileAccepted, idle, model::acceptTrackWholeFile) }
        item(key = "file-single:confirm", contentType = WatchStaticListItem) {
            WatchActionCapsule(stringResource(deletionConfirmationText(state, preview.kind)), WatchGlyph.CHECK,
                { model.confirm(single.wholeFileAccepted, single.playbackClosedAccepted) }, Modifier.fillMaxWidth(),
                idle && (!preview.mayPauseAndClosePlayback || single.playbackClosedAccepted && (!wholeRequired || single.wholeFileAccepted)))
            WatchActionRow(stringResource(R.string.probe_cancel), idle, onClick = model::cancelPreview)
        }
    }
    val progress = state.progress?.takeIf { it.operationId == single.operationId }
    if (preview == null && progress != null) item(key = "file-single:progress", contentType = WatchStaticListItem) {
        WatchReferenceNote(stringResource(phaseText(progress.phase))) {
            WatchReferenceNoteText(pluralStringResource(R.plurals.watch_batch_file_result_counts,
                progress.completed.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), progress.completed, progress.failed,
                progress.notExecuted, progress.needsRecovery))
        }
        if (progress.phase == FileOperationPhase.WAITING_SOURCE_CONFIRMATION || progress.copiedWithSourceRetained > 0L) {
            WatchActionRow(stringResource(R.string.file_review_source_delete), idle, onClick = model::sourceDeletionPreview)
            WatchActionRow(stringResource(R.string.file_keep_source), idle, onClick = model::keepCompletedCopies)
        }
        if (progress.phase in setOf(FileOperationPhase.FAILED, FileOperationPhase.PARTIAL) && !single.closeRequired) {
            WatchActionRow(stringResource(R.string.file_retry_review), idle, onClick = model::retryPreview)
        }
        if (progress.needsRecovery > 0L || progress.phase in setOf(FileOperationPhase.CONFIRMED, FileOperationPhase.RUNNING)) {
            WatchActionRow(stringResource(R.string.file_observe_recovery), idle, onClick = model::recover)
        }
    }
    if (preview != null || progress != null) {
        items(state.items.filter { it.operationId == single.operationId }, key = { "file-single:item:${it.target.unitKey}" }) { item ->
            Column(Modifier.fillMaxWidth()) {
                WatchReferenceValueRow(item.target.proof?.displayName ?: item.target.displayName ?: stringResource(R.string.library_unnamed_file), stringResource(itemPhaseText(item.phase)))
                item.issue?.let { WatchText(stringResource(fileIssueText(it)), error = true) }
                if (preview == null) item.artifacts.relatedLyrics?.let { RelatedLyricsResult(it) }
                if (item.phase == FileItemPhase.NEEDS_RECOVERY) {
                    if (item.artifacts.originalBackup != null && item.artifacts.published == null) WatchActionRow(stringResource(R.string.file_review_restore_original), idle,
                        onClick = { model.recovery(item, FileRecoveryAction.RESTORE_RETAINED_ORIGINAL) })
                    if (item.artifacts.staged != null && item.artifacts.originalBackup == null && (item.artifacts.published == null || item.artifacts.restoredOriginal)) {
                        WatchActionRow(stringResource(R.string.file_review_discard_staging), idle, onClick = { model.recovery(item, FileRecoveryAction.DISCARD_STAGING) })
                    }
                }
            }
        }
        item(key = "file-single:item-pages", contentType = WatchStaticListItem) {
            if (state.items.isNotEmpty()) WatchActionRow(stringResource(R.string.file_first_results), idle, onClick = model::firstItems)
            if (state.items.size >= 10) WatchActionRow(stringResource(R.string.file_more_results), idle, onClick = model::nextItems)
        }
    }
    state.recovery?.let { recovery -> item(key = "file-single:recovery", contentType = WatchStaticListItem) {
        WatchReferenceNote(stringResource(R.string.file_observe_recovery)) { WatchReferenceNoteText(stringResource(
            if (recovery.action == FileRecoveryAction.RESTORE_RETAINED_ORIGINAL) R.string.file_restore_original_scope else R.string.file_discard_staging_scope)) }
        WatchActionCapsule(stringResource(R.string.file_confirm_recovery_close), WatchGlyph.CHECK, model::confirmRecovery, Modifier.fillMaxWidth(), idle)
        WatchActionRow(stringResource(R.string.probe_cancel), idle, onClick = model::cancelRecovery)
    } }
    item(key = "file-single:close", contentType = WatchStaticListItem) {
        if (state.busy) WatchReferenceFoot(stringResource(if (state.stopping || state.selectionCleanup) R.string.library_stopping else R.string.library_reading))
        if (single.kind == FileOperationKind.WRITE_TAGS && editor == null && single.operationId == null) {
            WatchActionRow(stringResource(R.string.watch_track_read_tags), idle, onClick = model::readTags)
        }
        if (!hostOwnsHeader || state.working) {
            WatchActionRow(stringResource(if (state.working) R.string.probe_cancel else R.string.probe_back), !state.selectionCleanup, onClick = model::closeTrackOperation)
        }
    }
}
