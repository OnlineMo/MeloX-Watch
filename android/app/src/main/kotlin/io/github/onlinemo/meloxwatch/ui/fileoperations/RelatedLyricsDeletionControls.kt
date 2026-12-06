package io.github.onlinemo.meloxwatch.ui.fileoperations

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationKind
import io.github.onlinemo.meloxwatch.data.fileoperations.FileOperationPhase
import io.github.onlinemo.meloxwatch.data.fileoperations.FileRelatedLyricsArtifact
import io.github.onlinemo.meloxwatch.data.fileoperations.FileRelatedLyricsPhase
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNote
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNoteText
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceValueRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchSwitchRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchText

@Composable
internal fun RelatedLyricsConfirmation(state: FileOperationsUiState, model: FileOperationsViewModel) {
    val related = state.items.singleOrNull()?.artifacts?.relatedLyrics ?: return
    WatchSwitchRow(stringResource(R.string.file_related_lyrics_toggle), state.relatedLyricsAccepted,
        !state.busy && !state.retrying, model::acceptRelatedLyrics)
    WatchReferenceValueRow(stringResource(R.string.file_related_lyrics), stringResource(R.string.file_related_lyrics_identity,
        related.candidate.document.proof.displayName, related.candidate.document.proof.bytes))
    WatchReferenceFoot(stringResource(if (relatedLyricsOnlyRetry(state)) R.string.file_related_lyrics_retry_scope
        else if (state.relatedLyricsAccepted) R.string.file_related_lyrics_selected_scope else R.string.file_related_lyrics_keep_scope))
}

internal fun relatedLyricsOnlyRetry(state: FileOperationsUiState): Boolean =
    state.retrying && state.items.singleOrNull()?.artifacts?.originalDeleted == true && state.relatedLyricsAccepted

internal fun deletionConfirmationText(state: FileOperationsUiState, kind: FileOperationKind): Int =
    if (relatedLyricsOnlyRetry(state)) R.string.file_related_lyrics_retry_confirm else confirmText(kind)

@Composable
internal fun previewCountText(state: FileOperationsUiState): String {
    val preview = state.preview ?: return ""
    return if (relatedLyricsOnlyRetry(state)) stringResource(R.string.file_related_lyrics_retry_count, 1L)
    else stringResource(R.string.file_preview_count, preview.selectedCount, preview.physicalCount + if (state.relatedLyricsAccepted) 1L else 0L)
}

@Composable
internal fun RelatedLyricsResult(related: FileRelatedLyricsArtifact) {
    WatchReferenceValueRow(related.candidate.document.proof.displayName, stringResource(when (related.phase) {
        FileRelatedLyricsPhase.OFFERED, FileRelatedLyricsPhase.KEPT -> R.string.file_related_lyrics_kept
        FileRelatedLyricsPhase.PENDING -> R.string.file_related_lyrics_pending
        FileRelatedLyricsPhase.DELETE_STARTED, FileRelatedLyricsPhase.NEEDS_OBSERVATION -> R.string.file_related_lyrics_observe
        FileRelatedLyricsPhase.DELETED -> R.string.file_related_lyrics_deleted
        FileRelatedLyricsPhase.FAILED -> R.string.file_related_lyrics_failed
    }))
    related.issue?.let { WatchText(stringResource(fileIssueText(it)), error = true) }
}

internal fun canConfirmInlineDeletion(state: FileOperationsUiState): Boolean {
    val single = state.single ?: return false
    val preview = state.preview ?: return false
    val shared = preview.affectedAliases > 1L || preview.affectedCueSegments > 0L || preview.affectedTracks > preview.selectedCount
    return !state.busy && !single.closeRequired && single.operationId == preview.operationId && preview.kind == FileOperationKind.DELETE_ORIGINAL &&
        (!preview.mayPauseAndClosePlayback || single.playbackClosedAccepted && (!shared || single.wholeFileAccepted))
}

/** 删除确认留在原 More 表面，冻结身份、暂停/共享确认和真实结果使用各自可见阶段。 */
internal fun LazyListScope.inlineTrackDeletionContent(state: FileOperationsUiState, model: FileOperationsViewModel) {
    val single = state.single ?: return
    val idle = !state.busy && !single.closeRequired
    state.issue?.let { issue -> item(key = "inline-delete:issue", contentType = WatchStaticListItem) {
        WatchText(stringResource(fileIssueText(issue)), error = true)
    } }
    val preview = state.preview?.takeIf { it.operationId == single.operationId }
    if (preview != null) {
        if (state.items.singleOrNull()?.artifacts?.relatedLyrics != null)
            item(key = "inline-delete:related", contentType = WatchStaticListItem) { RelatedLyricsConfirmation(state, model) }
        item(key = "inline-delete:scope", contentType = WatchStaticListItem) {
            WatchReferenceNote(stringResource(deletionConfirmationText(state, preview.kind))) {
                WatchReferenceNoteText(previewCountText(state))
                if (!relatedLyricsOnlyRetry(state)) {
                    WatchReferenceNoteText(stringResource(R.string.file_preview_impact, preview.affectedTracks, preview.affectedAliases, preview.affectedCueSegments))
                    WatchReferenceNoteText(stringResource(R.string.file_delete_scope))
                }
            }
        }
        if (preview.mayPauseAndClosePlayback) item(key = "inline-delete:pause") {
            WatchSwitchRow(stringResource(R.string.file_accept_playback_close), single.playbackClosedAccepted, idle, model::acceptTrackPlaybackClose)
        }
        if (preview.affectedAliases > 1L || preview.affectedCueSegments > 0L || preview.affectedTracks > preview.selectedCount) item(key = "inline-delete:whole") {
            WatchSwitchRow(stringResource(R.string.file_accept_whole_file), single.wholeFileAccepted, idle, model::acceptTrackWholeFile)
        }
        item(key = "inline-delete:cancel", contentType = WatchStaticListItem) {
            WatchActionRow(stringResource(R.string.probe_cancel), idle, onClick = model::cancelPreview)
        }
    } else state.progress?.takeIf { it.operationId == single.operationId }?.let { progress ->
        item(key = "inline-delete:progress", contentType = WatchStaticListItem) {
            WatchReferenceNote(stringResource(phaseText(progress.phase))) {
                WatchReferenceNoteText(stringResource(R.string.file_result_counts, progress.completed, progress.failed, progress.notExecuted, progress.needsRecovery))
            }
            state.items.singleOrNull()?.let { item ->
                if (item.artifacts.originalDeleted) WatchReferenceFoot(stringResource(R.string.file_related_audio_deleted))
                item.issue?.let { WatchText(stringResource(fileIssueText(it)), error = true) }
                item.artifacts.relatedLyrics?.let { RelatedLyricsResult(it) }
            }
            if (progress.phase in setOf(FileOperationPhase.FAILED, FileOperationPhase.PARTIAL))
                WatchActionRow(stringResource(R.string.file_retry_review), idle, onClick = model::retryPreview)
            if (progress.needsRecovery > 0L || progress.phase in setOf(FileOperationPhase.CONFIRMED, FileOperationPhase.RUNNING))
                WatchActionRow(stringResource(R.string.file_observe_recovery), idle, onClick = model::recover)
        }
    }
    if (state.busy) item(key = "inline-delete:busy", contentType = WatchStaticListItem) {
        WatchReferenceFoot(stringResource(if (state.stopping || state.selectionCleanup) R.string.library_stopping else R.string.library_reading))
    }
}
