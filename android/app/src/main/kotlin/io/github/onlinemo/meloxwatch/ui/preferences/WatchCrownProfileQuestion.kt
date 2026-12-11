package io.github.onlinemo.meloxwatch.ui.preferences

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesFailure
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.data.themes.BackgroundRoundClip
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.ui.ProbePageContent
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchPreferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.WatchTextListItem
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing

/** 首问只分派明确点击；当前值、存储确认和失败由偏好所有者提供。 */
@Composable
internal fun WatchCrownProfileQuestion(
    state: PreferencesEditorState,
    screenShape: ScreenShape,
    physicalCircle: BackgroundRoundClip?,
    ownerKey: Any,
    visible: Boolean,
    isPresentedNow: () -> Boolean,
    onAnswer: (Boolean) -> Unit,
    onReload: () -> Unit,
    onRetryRead: () -> Unit,
) {
    val visit = remember(ownerKey) { CrownProfileQuestionVisit() }
    val currentState by rememberUpdatedState(state)
    val currentPresentation by rememberUpdatedState(isPresentedNow)
    val answer by rememberUpdatedState(onAnswer)
    val reload by rememberUpdatedState(onReload)
    val retryRead by rememberUpdatedState(onRetryRead)
    DisposableEffect(visit) { onDispose { visit.close() } }
    val mayUse = { visit.isCurrent && currentPresentation() }
    ProbePageContent(screenShape, resetScroll = null, visible = visible, ownerKey = visit,
        physicalCircle = physicalCircle, compactRows = true, headerMayUse = mayUse) {
        item(key = "crown-profile:question", contentType = WatchTextListItem) {
            WatchText(stringResource(R.string.watch_crown_profile_question), primary = true)
        }
        item(key = "crown-profile:scope", contentType = WatchTextListItem) {
            WatchPreferenceFoot(stringResource(R.string.watch_crown_profile_scope))
        }
        fun choice(key: String, hasCrown: Boolean, label: Int) {
            item(key = key) {
                WatchActionRow(stringResource(label), enabled = visible && state.canAnswerHasCrown) {
                    if (mayUse() && currentState.canAnswerHasCrown) answer(hasCrown)
                }
            }
        }
        choice("crown-profile:present", true, R.string.watch_crown_profile_present)
        choice("crown-profile:absent", false, R.string.watch_crown_profile_absent)
        crownProfileStatus(state, visible, onReload = {
            if (mayUse() && !currentState.isSaving && currentState.storage is PreferencesState.Ready) reload()
        }, onRetryRead = {
            if (mayUse() && !currentState.isSaving) retryRead()
        })
    }
}

private fun LazyListScope.crownProfileStatus(
    state: PreferencesEditorState,
    visible: Boolean,
    onReload: () -> Unit,
    onRetryRead: () -> Unit,
) {
    val storage = state.storage
    if (storage !is PreferencesState.Ready || storage.recovery != null) {
        item(key = "crown-profile:storage", contentType = WatchStaticListItem) {
            Column(verticalArrangement = Arrangement.spacedBy(watchSpacing(4.dp))) {
                StorageStatus(state, onRetryRead)
            }
        }
    }
    if (state.isSaving) item(key = "crown-profile:saving", contentType = WatchTextListItem) {
        WatchText(stringResource(R.string.watch_crown_profile_saving))
    }
    if (state.crownProfileConflict != null) item(key = "crown-profile:conflict", contentType = WatchTextListItem) {
        WatchText(stringResource(R.string.watch_crown_profile_conflict), error = true)
    }
    state.crownProfileFailure?.let { failure ->
        item(key = "crown-profile:failure", contentType = WatchTextListItem) {
            WatchText(stringResource(when (failure) {
                PreferencesFailure.IO -> R.string.watch_crown_profile_save_failure
                PreferencesFailure.BUSY -> R.string.backup_storage_busy
                PreferencesFailure.UNSUPPORTED_SCHEMA -> R.string.prefs_write_unsupported
                PreferencesFailure.INVALID_REVISION -> R.string.watch_crown_profile_conflict
                PreferencesFailure.REVISION_EXHAUSTED -> R.string.watch_crown_profile_history_limit
            }), error = true)
        }
    }
    if (state.crownProfileConflict != null || state.crownProfileFailure == PreferencesFailure.INVALID_REVISION) {
        item(key = "crown-profile:reload") {
            WatchActionRow(stringResource(R.string.prefs_reload_current),
                enabled = visible && !state.isSaving && storage is PreferencesState.Ready, onClick = onReload)
        }
    }
}

/** 已退休画面不能借后续首问的新准入重新分派旧行回调。 */
private class CrownProfileQuestionVisit {
    var isCurrent = true
        private set

    fun close() { isCurrent = false }
}
