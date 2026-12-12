package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayAlignment
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayIssue
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayLimits
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayPreferences
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayState
import io.github.onlinemo.meloxwatch.ui.lyrics.options.LyricsDisplayEditorState
import io.github.onlinemo.meloxwatch.ui.lyrics.options.LyricsDisplayNotice
import kotlin.math.roundToInt

/** The caller owns the round-safe scroller, actual preview renderer and cancellable save coroutine. */
internal fun LazyListScope.watchLyricsDisplaySettings(state: LyricsDisplayEditorState, settings: LyricsDisplayState,
    visible: Boolean, onBegin: () -> Unit, onPreview: (LyricsDisplayPreferences) -> Unit, onDefaults: () -> Unit,
    onSave: () -> Unit, onReviewRetry: () -> Unit, onRetryRead: () -> Unit, onCancel: () -> Unit,
    onFonts: () -> Unit, preview: @Composable (LyricsDisplayPreferences) -> Unit, hostOwnsHeader: Boolean = false) {
    if (!visible) return
    val saved = when (settings) {
        is LyricsDisplayState.Ready -> settings.preferences
        is LyricsDisplayState.Unavailable -> settings.lastKnown
        LyricsDisplayState.Loading -> null
    }
    val shown = state.draft ?: saved
    if (!hostOwnsHeader) lyricsSettingsRow("title", WatchTextListItem) {
        WatchSettingTitle(stringResource(R.string.lyrics_display_title))
    }
    if (state.working) lyricsSettingsFoot("working", R.string.lyrics_settings_working)
    state.notice?.let { notice -> lyricsSettingsFoot("notice", when (notice) {
        LyricsDisplayNotice.SAVED -> R.string.lyrics_settings_saved
        LyricsDisplayNotice.CANCELLED -> R.string.lyrics_settings_cancelled
        LyricsDisplayNotice.CONFLICT -> R.string.lyrics_settings_conflict
        LyricsDisplayNotice.READ_REQUIRED -> R.string.lyrics_settings_read_required
    }) }
    val issue = state.issue ?: (settings as? LyricsDisplayState.Unavailable)?.issue
    if (issue != null) lyricsSettingsRow("issue", WatchTextListItem) {
        WatchPreferenceFoot(stringResource(displayIssueMessage(issue)), error = true)
    }
    if (shown != null) {
        watchLyricsEffectsSettings(shown,
            enabled = !state.working && state.retry == null && settings is LyricsDisplayState.Ready,
            onPreview = onPreview, onCommit = onSave)
        lyricsSettingsRow("preview") {
            var showPreview by rememberSaveable { mutableStateOf(false) }
            Column(verticalArrangement = Arrangement.spacedBy(watchSpacing(4.dp))) {
                WatchActionRow(stringResource(if (state.draft == null) R.string.lyrics_saved_preview
                    else R.string.lyrics_unsaved_preview), enabled = !state.working) { showPreview = !showPreview }
                if (showPreview) preview(shown)
            }
        }
    }
    val draft = state.draft
    if (draft == null) {
        if (state.retry != null) lyricsSettingsRow("review") {
            WatchActionRow(stringResource(R.string.lyrics_settings_review_retry),
                enabled = !state.working && settings is LyricsDisplayState.Ready, onClick = onReviewRetry)
        } else lyricsSettingsRow("edit") {
            WatchActionRow(stringResource(R.string.lyrics_settings_edit),
                enabled = !state.working && settings is LyricsDisplayState.Ready, onClick = onBegin)
        }
        if (settings !is LyricsDisplayState.Ready) lyricsSettingsRow("read") {
            WatchActionRow(stringResource(R.string.lyrics_settings_retry_read), enabled = !state.working, onClick = onRetryRead)
        }
    } else {
        val enabled = !state.working
        lyricsSettingsRow("text-size") { WatchSettingStepper(stringResource(R.string.lyrics_text_size),
            stringResource(R.string.lyrics_value_sp, draft.textSizeSp), enabled,
            draft.textSizeSp > LyricsDisplayLimits.MIN_TEXT_SP, draft.textSizeSp < LyricsDisplayLimits.MAX_TEXT_SP,
            onDecrease = { onPreview(draft.copy(textSizeSp = (draft.textSizeSp - 1f).coerceAtLeast(LyricsDisplayLimits.MIN_TEXT_SP))) },
            onIncrease = { onPreview(draft.copy(textSizeSp = (draft.textSizeSp + 1f).coerceAtMost(LyricsDisplayLimits.MAX_TEXT_SP))) }) }
        lyricsSettingsRow("block-spacing") { WatchSettingStepper(stringResource(R.string.lyrics_block_spacing),
            stringResource(R.string.lyrics_value_dp, draft.blockSpacingDp), enabled,
            draft.blockSpacingDp > LyricsDisplayLimits.MIN_BLOCK_DP, draft.blockSpacingDp < LyricsDisplayLimits.MAX_BLOCK_DP,
            onDecrease = { onPreview(draft.copy(blockSpacingDp = (draft.blockSpacingDp - 2f).coerceAtLeast(LyricsDisplayLimits.MIN_BLOCK_DP))) },
            onIncrease = { onPreview(draft.copy(blockSpacingDp = (draft.blockSpacingDp + 2f).coerceAtMost(LyricsDisplayLimits.MAX_BLOCK_DP))) }) }
        lyricsSettingsSection("alignment", R.string.lyrics_alignment)
        lyricsSettingsRow("align-start") { WatchChoiceRow(stringResource(R.string.lyrics_align_start),
            draft.alignment == LyricsDisplayAlignment.START, enabled) { onPreview(draft.copy(alignment = LyricsDisplayAlignment.START)) } }
        lyricsSettingsRow("align-center") { WatchChoiceRow(stringResource(R.string.lyrics_align_center),
            draft.alignment == LyricsDisplayAlignment.CENTER, enabled) { onPreview(draft.copy(alignment = LyricsDisplayAlignment.CENTER)) } }
        lyricsSettingsRow("anchor") { WatchSettingStepper(stringResource(R.string.lyrics_anchor),
            stringResource(R.string.lyrics_value_percent, (draft.anchorFraction * 100f).roundToInt()), enabled,
            draft.anchorFraction > LyricsDisplayLimits.MIN_ANCHOR_FRACTION, draft.anchorFraction < LyricsDisplayLimits.MAX_ANCHOR_FRACTION,
            onDecrease = { onPreview(draft.copy(anchorFraction = (draft.anchorFraction - 0.05f).coerceAtLeast(LyricsDisplayLimits.MIN_ANCHOR_FRACTION))) },
            onIncrease = { onPreview(draft.copy(anchorFraction = (draft.anchorFraction + 0.05f).coerceAtMost(LyricsDisplayLimits.MAX_ANCHOR_FRACTION))) }) }
        lyricsSettingsRow("margin") { WatchSettingStepper(stringResource(R.string.lyrics_horizontal_margin),
            stringResource(R.string.lyrics_value_dp, draft.horizontalMarginDp), enabled,
            draft.horizontalMarginDp > LyricsDisplayLimits.MIN_MARGIN_DP, draft.horizontalMarginDp < LyricsDisplayLimits.MAX_MARGIN_DP,
            onDecrease = { onPreview(draft.copy(horizontalMarginDp = (draft.horizontalMarginDp - 2f).coerceAtLeast(LyricsDisplayLimits.MIN_MARGIN_DP))) },
            onIncrease = { onPreview(draft.copy(horizontalMarginDp = (draft.horizontalMarginDp + 2f).coerceAtMost(LyricsDisplayLimits.MAX_MARGIN_DP))) }) }
        lyricsSettingsFoot("timing-note", R.string.lyrics_real_word_timing)
        lyricsSettingsRow("defaults") { WatchActionRow(stringResource(R.string.lyrics_settings_defaults_preview), enabled, onClick = onDefaults) }
        lyricsSettingsRow("save") { WatchActionRow(stringResource(R.string.lyrics_settings_save), enabled, primary = true, onClick = onSave) }
    }
    lyricsSettingsRow("fonts") { WatchNavigationRow(stringResource(R.string.lyrics_fonts_title), WatchGlyph.LYRICS,
        enabled = !state.working, onClick = onFonts) }
    if (!hostOwnsHeader || draft != null || state.retry != null) lyricsSettingsRow("cancel") {
        WatchActionRow(stringResource(if (draft == null && state.retry == null) R.string.lyrics_back
            else R.string.lyrics_settings_cancel), enabled = !state.working, onClick = onCancel)
    }
}

private fun displayIssueMessage(issue: LyricsDisplayIssue): Int = when (issue) {
    LyricsDisplayIssue.BUSY -> R.string.lyrics_settings_working
    LyricsDisplayIssue.LOW_MEMORY -> R.string.lyrics_settings_low_memory
    LyricsDisplayIssue.IO -> R.string.lyrics_settings_save_failed
    LyricsDisplayIssue.CORRUPT_FILE, LyricsDisplayIssue.UNSUPPORTED_SCHEMA, LyricsDisplayIssue.INVALID_FIELDS,
    LyricsDisplayIssue.INVALID_REVISION, LyricsDisplayIssue.REVISION_EXHAUSTED -> R.string.lyrics_settings_read_required
}
