package io.github.onlinemo.meloxwatch.ui.lyrics.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.style.TextOverflow
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsKind
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsLoadIssue
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsSourceOrigin
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionCapsule
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchItemInteraction
import io.github.onlinemo.meloxwatch.ui.watch.WatchContentRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceField
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceCapsuleGroup
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNote
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceNoteText
import io.github.onlinemo.meloxwatch.ui.watch.WatchReferenceValueRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchSettingSlider
import io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import java.util.Locale
import kotlin.math.roundToInt

internal fun LazyListScope.libraryTrackLyricsContent(state: LibraryTrackLyricsState, model: LibraryTrackLyricsViewModel,
    onChoose: (LibraryLyricsPickerRequest) -> Unit, onExport: (LibraryLyricsPickerRequest) -> Unit) {
    val idle = !state.busy && state.pickerRequest == null
    item(key = "library-lyrics:current", contentType = WatchStaticListItem) {
        WatchSectionTitle(stringResource(R.string.watch_library_lyrics_current))
        WatchReferenceValueRow(stringResource(R.string.watch_library_lyrics_source),
            libraryLyricsSourceText(state.summary, state.preferences?.primary != null))
        state.summary?.takeIf { it.kind != LyricsKind.EMPTY }?.let { summary ->
            WatchReferenceValueRow(stringResource(R.string.watch_library_lyrics_timeline),
                pluralStringResource(if (summary.kind == LyricsKind.PLAIN_TEXT) R.plurals.watch_library_lyrics_plain_lines
                    else if (summary.hasWordTimings) R.plurals.watch_library_lyrics_word_lines else R.plurals.watch_library_lyrics_lines,
                    summary.lineCount, summary.lineCount))
        }
        if (state.preferences?.primary != null) LibraryLyricsActionRow(stringResource(R.string.watch_library_lyrics_clear),
            stringResource(R.string.watch_library_lyrics_clear_detail), WatchGlyph.CLOSE, idle, model::clearAssociation)
    }
    item(key = "library-lyrics:choose", contentType = WatchStaticListItem) {
        WatchSectionTitle(stringResource(R.string.watch_library_lyrics_from_file))
        LibraryLyricsActionRow(stringResource(R.string.watch_library_lyrics_choose),
            stringResource(R.string.watch_library_lyrics_choose_detail), WatchGlyph.FOLDER, idle) { model.requestDocument()?.let(onChoose) }
    }
    item(key = "library-lyrics:text", contentType = WatchStaticListItem) {
        WatchSectionTitle(stringResource(R.string.watch_library_lyrics_paste))
        WatchReferenceField(stringResource(R.string.watch_library_lyrics_text_field), state.text,
            !state.working && !state.retiring && state.pickerRequest == null,
            model::editText, singleLine = false)
    }
    state.preview?.let { preview -> item(key = "library-lyrics:preview", contentType = WatchStaticListItem) {
        WatchReferenceNote(pluralStringResource(if (preview.kind == LyricsKind.PLAIN_TEXT)
            R.plurals.watch_library_lyrics_preview_plain else if (preview.hasWordTimings)
                R.plurals.watch_library_lyrics_preview_words else R.plurals.watch_library_lyrics_preview_lines,
            if (preview.kind == LyricsKind.PLAIN_TEXT) preview.lineCount else preview.timedLineCount,
            if (preview.kind == LyricsKind.PLAIN_TEXT) preview.lineCount else preview.timedLineCount)) {
            if (preview.invalidTimes > 0) WatchReferenceNoteText(pluralStringResource(R.plurals.watch_library_lyrics_invalid_times,
                preview.invalidTimes, preview.invalidTimes))
            WatchReferenceNoteText(stringResource(R.string.watch_library_lyrics_replace))
        }
    } }
    item(key = "library-lyrics:actions", contentType = WatchStaticListItem) {
        val confirm = stringResource(R.string.watch_library_lyrics_confirm)
        val export = stringResource(R.string.watch_library_lyrics_export)
        val confirmAction: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(confirm, WatchGlyph.CHECK,
            model::confirmPreview, modifier, enabled = idle && state.preview?.kind?.let { it != LyricsKind.EMPTY } == true &&
                state.issue == null && state.trackIssue == null) }
        val exportAction: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(export, WatchGlyph.DOWNLOAD,
            { model.requestExport()?.let(onExport) }, modifier,
            enabled = idle && state.summary?.let { it.kind != LyricsKind.EMPTY } == true) }
        WatchReferenceCapsuleGroup(listOf(confirm, export), listOf(confirmAction, exportAction))
        if (state.text.isNotEmpty() || state.preview != null) WatchActionRow(
            stringResource(R.string.watch_library_lyrics_discard), !state.retiring, onClick = model::cancelPreview)
    }
    if (state.working || state.analyzing || state.retiring) item(key = "library-lyrics:working", contentType = WatchStaticListItem) {
        WatchReferenceFoot(stringResource(if (state.retiring) R.string.library_stopping else R.string.watch_library_lyrics_reading))
    }
    state.issue?.takeIf { it != LyricsLoadIssue.NO_LYRICS }?.let { issue ->
        item(key = "library-lyrics:issue", contentType = WatchStaticListItem) {
            WatchReferenceNote(stringResource(libraryLyricsIssueText(issue))) {
                WatchReferenceNoteText(stringResource(R.string.watch_library_lyrics_retained))
            }
            WatchActionRow(stringResource(R.string.watch_library_lyrics_retry), idle, onClick = model::retry)
        }
    }
    state.notice?.let { notice -> item(key = "library-lyrics:notice", contentType = WatchStaticListItem) {
        WatchReferenceFoot(stringResource(when (notice) {
            LibraryLyricsNotice.SAVED -> R.string.watch_library_lyrics_saved
            LibraryLyricsNotice.CANCELLED -> R.string.watch_library_lyrics_cancelled
            LibraryLyricsNotice.CONFLICT -> R.string.watch_library_lyrics_conflict
            LibraryLyricsNotice.STALE -> R.string.watch_library_lyrics_changed
            LibraryLyricsNotice.EXPORTED -> R.string.watch_library_lyrics_exported
            LibraryLyricsNotice.READ_REQUIRED -> R.string.watch_library_lyrics_read_required
        }))
    } }
    item(key = "library-lyrics:privacy", contentType = WatchStaticListItem) {
        WatchReferenceFoot(stringResource(R.string.watch_library_lyrics_privacy))
    }
}

@Composable
private fun LibraryLyricsActionRow(title: String, detail: String, glyph: WatchGlyph, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalWatchThemeColors.current
    val fonts = LocalWatchThemeFonts.current
    val large = LocalDensity.current.fontScale > 1f
    WatchContentRow(enabled = enabled, onClick = onClick) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(watchSpacing(9.dp)),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(watchSpacing(24.dp)), contentAlignment = Alignment.Center) {
                WatchSymbol(glyph, if (enabled) colors.accent else colors.disabled, Modifier.size(watchSpacing(20.dp)))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(watchSpacing(1.dp))) {
                BasicText(title, style = TextStyle(color = if (enabled) colors.text else colors.disabled,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None,
                    fontSize = 16.sp, lineHeight = 20.sp), maxLines = if (large) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis)
                BasicText(detail, style = TextStyle(color = if (enabled) colors.secondary else colors.disabled,
                    fontFamily = fonts.originalFamily, fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None,
                    fontSize = 14.sp, lineHeight = 17.sp), maxLines = if (large) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun LibraryTrackLyricsOffsetControls(state: LibraryTrackLyricsState, model: LibraryTrackLyricsViewModel) {
    if (!state.canAdjustOffset) return
    val offset = state.offsetDraftMs ?: state.preferences?.userDelayMs ?: 0
    val interaction = LocalWatchItemInteraction.current
    WatchSectionTitle(stringResource(R.string.watch_library_lyrics_offset))
    WatchSettingSlider(stringResource(R.string.watch_library_lyrics_offset_control),
        stringResource(R.string.watch_library_lyrics_offset_value, String.format(Locale.ROOT, "%+.1f", offset / 1000.0)),
        offset / 1000f, -10f..10f, 0.1f, !state.busy && state.pickerRequest == null && interaction?.enabled != false,
        onValueChange = { if (interaction?.allowsInput() != false) model.editOffset((it * 1000f).roundToInt()) },
        onValueChangeFinished = {})
    val save = stringResource(R.string.watch_library_lyrics_offset_save)
    val cancel = stringResource(R.string.watch_library_lyrics_offset_cancel)
    val zero = stringResource(R.string.watch_library_lyrics_offset_zero)
    val idle = !state.busy && state.pickerRequest == null
    val saveAction: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(save, WatchGlyph.CHECK,
        model::confirmOffset, modifier, enabled = idle && state.offsetDraftMs != null) }
    val cancelAction: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(cancel, WatchGlyph.CLOSE,
        model::cancelOffset, modifier, enabled = idle && state.offsetDraftMs != null) }
    val zeroAction: @Composable (Modifier) -> Unit = { modifier -> WatchActionCapsule(zero, WatchGlyph.REPEAT,
        model::resetOffset, modifier, enabled = idle && offset != 0) }
    WatchReferenceCapsuleGroup(listOf(save, cancel, zero), listOf(saveAction, cancelAction, zeroAction))
    WatchReferenceFoot(stringResource(R.string.watch_library_lyrics_offset_detail))
}

@Composable
internal fun libraryLyricsSourceText(summary: LibraryLyricsSummary?, hasAssociation: Boolean = false): String = stringResource(when (summary?.origin) {
    LyricsSourceOrigin.EXPLICIT_DOCUMENT -> R.string.watch_library_lyrics_source_manual
    LyricsSourceOrigin.SAME_NAME_LRC -> R.string.watch_library_lyrics_source_lrc
    LyricsSourceOrigin.EMBEDDED_SYNCHRONIZED, LyricsSourceOrigin.EMBEDDED_PLAIN_TEXT -> R.string.watch_library_lyrics_source_embedded
    null -> if (summary?.hasAssociation == true || hasAssociation) R.string.watch_library_lyrics_source_unread else R.string.watch_library_lyrics_none
})

private fun libraryLyricsIssueText(issue: LyricsLoadIssue): Int = when (issue) {
    LyricsLoadIssue.BUSY -> R.string.watch_library_lyrics_busy
    LyricsLoadIssue.PERMISSION_DENIED, LyricsLoadIssue.PERMISSION_REVOKED -> R.string.watch_library_lyrics_permission
    LyricsLoadIssue.STALE_REQUEST, LyricsLoadIssue.DOCUMENT_MISMATCH, LyricsLoadIssue.SOURCE_CHANGED -> R.string.watch_library_lyrics_changed
    LyricsLoadIssue.INPUT_TOO_LARGE, LyricsLoadIssue.READ_LIMIT, LyricsLoadIssue.MEMORY_LIMIT -> R.string.watch_library_lyrics_limit
    LyricsLoadIssue.PARSE_FAILED, LyricsLoadIssue.EMBEDDED_FAILED, LyricsLoadIssue.INVALID_INPUT,
    LyricsLoadIssue.INVALID_READ -> R.string.watch_library_lyrics_invalid
    LyricsLoadIssue.CONTENT_UNKNOWN, LyricsLoadIssue.SOURCE_UNAVAILABLE, LyricsLoadIssue.FILE_MISSING,
    LyricsLoadIssue.IO_FAILURE, LyricsLoadIssue.NO_LYRICS -> R.string.watch_library_lyrics_unreadable
}
