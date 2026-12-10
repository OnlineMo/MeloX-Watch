package io.github.onlinemo.meloxwatch.ui.radio

import io.github.onlinemo.meloxwatch.ui.watch.watchHeaderBackdropChanges

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeFonts
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchItemInteraction
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing

internal fun LazyListScope.localRadioContent(
    state: LocalRadioState,
    model: LocalRadioViewModel,
    enabled: Boolean,
    visibleNow: () -> Boolean,
    onLibrary: () -> Unit,
) {
    if (state.cleanupPending) item(key = "radio:cleanup") {
        WatchText(stringResource(R.string.local_radio_cleanup_failed), error = true)
        if (state.working) {
            WatchText(stringResource(R.string.local_radio_cleaning))
            WatchActionRow(stringResource(if (state.submitting) R.string.local_radio_cancel_pause else R.string.probe_cancel)) {
                if (visibleNow()) model.cancel()
            }
        } else WatchActionRow(stringResource(R.string.local_radio_retry_cleanup)) {
            if (visibleNow()) model.retryCleanup()
        }
    }
    else if (state.working) item(key = "radio:working") {
        WatchText(stringResource(R.string.local_radio_preparing))
        WatchActionRow(stringResource(if (state.submitting) R.string.local_radio_cancel_pause else R.string.probe_cancel)) {
            if (visibleNow()) model.cancel()
        }
        if (state.submitting) WatchText(stringResource(R.string.local_radio_submitting))
    }
    if (!state.cleanupPending) state.confirmation?.let { draft ->
        item(key = "radio:confirmation:${draft.command.operationId}") {
            // Only the plural category uses a small quantity; the formatted count stays Long.
            WatchText(pluralStringResource(R.plurals.local_radio_confirm, if (draft.command.viewCount == 1L) 1 else 2,
                stringResource(poolTitle(draft.pool)), draft.command.viewCount), primary = true)
            if (!state.working) {
                WatchText(stringResource(R.string.queue_order_shuffle) + " · " + stringResource(R.string.queue_repeat_list))
                WatchActionRow(stringResource(R.string.local_radio_confirm_play), enabled, primary = true) {
                    if (visibleNow()) model.confirm(draft.command.operationId)
                }
                WatchActionRow(stringResource(R.string.probe_cancel)) { if (visibleNow()) model.cancel() }
            }
            WatchText(stringResource(R.string.local_radio_replace_scope))
        }
    }
    if (state.confirmation == null && !state.working && !state.cleanupPending) {
        LocalRadioPool.entries.forEach { pool ->
            item(key = "radio:pool:$pool") {
                LocalStationCard(pool, enabled) { if (visibleNow()) model.prepare(pool) }
            }
        }
        item(key = "radio:scope") { WatchText(stringResource(R.string.local_radio_scope)) }
    }
    state.emptyPool?.let { pool -> item(key = "radio:empty") {
        WatchText(stringResource(R.string.local_radio_empty, stringResource(poolTitle(pool))))
    } }
    state.issue?.let { issue -> item(key = "radio:issue") { WatchText(stringResource(radioIssueText(issue)), error = true) } }
    if (state.cancelled) item(key = "radio:cancelled") { WatchText(stringResource(R.string.local_radio_cancelled)) }
    item(key = "radio:library") {
        WatchActionRow(stringResource(R.string.library_title), !state.working && state.confirmation == null && !state.cleanupPending) {
            if (visibleNow()) onLibrary()
        }
    }
}

/** 深色静态渐变只区分真实池；完整文字及焦点边框随圆/矩形列表的实际可用宽度排布。 */
@Composable
private fun LocalStationCard(pool: LocalRadioPool, enabled: Boolean, onClick: () -> Unit) {
    val itemInteraction = LocalWatchItemInteraction.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val fonts = LocalWatchThemeFonts.current
    val colors = LocalWatchThemeColors.current
    val shape = RoundedCornerShape(watchSpacing(20.dp))
    val gradient = remember(pool) { Brush.linearGradient(if (pool == LocalRadioPool.ALL)
        listOf(Color(0xff762f43), Color(0xff39244d)) else listOf(Color(0xff15595c), Color(0xff1b344d))) }
    val title = stringResource(poolTitle(pool))
    val detail = stringResource(if (pool == LocalRadioPool.ALL) R.string.local_radio_all_detail else R.string.local_radio_recent_detail)
    Box(Modifier.fillMaxWidth().heightIn(min = maxOf(80.dp, watchSpacing(80.dp))).clip(shape).watchHeaderBackdropChanges().background(gradient)
        .then(if (focused) Modifier.border(2.dp, colors.focus, shape) else Modifier)
        .clickable(interactionSource = interaction, indication = null,
            enabled = enabled && itemInteraction?.enabled != false, role = Role.Button,
            onClick = { if (enabled && itemInteraction?.allowsInput() != false) onClick() })
        .background(if (pressed) Color.White.copy(alpha = 0.08f) else Color.Transparent)
        .padding(horizontal = watchSpacing(13.dp), vertical = watchSpacing(11.dp)), contentAlignment = Alignment.BottomStart) {
        Column(verticalArrangement = Arrangement.spacedBy(watchSpacing(3.dp))) {
            val textColor = if (enabled) Color.White else Color.White.copy(alpha = 0.62f)
            BasicText(title, style = TextStyle(color = textColor, fontFamily = fonts.originalFamily,
                fontWeight = fonts.originalWeight, fontSynthesis = FontSynthesis.None, fontSize = 16.sp, lineHeight = 20.sp))
            BasicText(detail, style = TextStyle(color = textColor, fontFamily = fonts.originalFamily,
                fontSynthesis = FontSynthesis.None, fontSize = 13.sp, lineHeight = 17.sp))
        }
    }
}

private fun poolTitle(pool: LocalRadioPool): Int = if (pool == LocalRadioPool.ALL) R.string.local_radio_all else R.string.local_radio_recent

private fun radioIssueText(issue: QueuePlaybackIssue): Int = when (issue) {
    QueuePlaybackIssue.BUSY -> R.string.local_radio_busy
    QueuePlaybackIssue.CONFLICT, QueuePlaybackIssue.SOURCE_CHANGED -> R.string.local_radio_changed
    QueuePlaybackIssue.STORAGE_FULL -> R.string.local_radio_storage_full
    QueuePlaybackIssue.RECOVERY_REQUIRED -> R.string.local_radio_recovery
    QueuePlaybackIssue.PERMISSION_DENIED -> R.string.local_radio_permission
    QueuePlaybackIssue.FILE_MISSING -> R.string.local_radio_missing
    QueuePlaybackIssue.SOURCE_UNSUPPORTED -> R.string.local_radio_unsupported
    QueuePlaybackIssue.FORMAT_CONTAINER_UNSUPPORTED -> R.string.formats_error_container
    QueuePlaybackIssue.FORMAT_ENCODING_UNSUPPORTED -> R.string.formats_error_encoding
    QueuePlaybackIssue.FORMAT_CAPABILITY_EXCEEDED -> R.string.formats_error_parameters
    QueuePlaybackIssue.FORMAT_ENCRYPTED -> R.string.formats_error_encrypted
    QueuePlaybackIssue.FORMAT_INPUT_LIMIT -> R.string.formats_error_input_limit
    QueuePlaybackIssue.FORMAT_POWER_RESTRICTED -> R.string.formats_error_low_power
    else -> R.string.local_radio_failed
}
