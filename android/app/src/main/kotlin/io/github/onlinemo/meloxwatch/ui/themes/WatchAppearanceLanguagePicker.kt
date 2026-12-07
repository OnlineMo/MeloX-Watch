package io.github.onlinemo.meloxwatch.ui.themes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.themes.AppLanguage
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchChoiceRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchPreferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing
import kotlinx.coroutines.delay

/** A live picker ticket closes only after its actual save; hiding cancels the UI return effect. */
@Composable
internal fun WatchAppearanceLanguagePicker(
    state: AppearanceEditorState,
    model: AppearanceViewModel,
    visible: Boolean,
    token: Any,
    onClose: (Any) -> Unit,
) {
    if (!visible && !io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing.current) return
    var selected by remember(token) { mutableStateOf<AppLanguage?>(null) }
    var confirmedWithoutWrite by remember(token) { mutableStateOf(false) }
    val saved = selected != null && !state.busy && !state.requiresRead && state.appearanceIssue == null &&
        state.savedFeedback == AppearanceOperation.SAVE_APPEARANCE && state.appearance.settings?.options?.language == selected
    LaunchedEffect(token, visible, selected, saved, confirmedWithoutWrite) {
        if (!visible || selected == null || !saved && !confirmedWithoutWrite) return@LaunchedEffect
        delay(180)
        onClose(token)
    }
    Column(verticalArrangement = Arrangement.spacedBy(watchSpacing(4.dp))) {
        AppLanguage.entries.forEach { language ->
            WatchChoiceRow(stringResource(when (language) {
                AppLanguage.SYSTEM -> R.string.appearance_language_system
                AppLanguage.SIMPLIFIED_CHINESE -> R.string.appearance_language_chinese
                AppLanguage.ENGLISH -> R.string.appearance_language_english
            }), state.draftAppearance.language == language, visible && state.editable) {
                if (model.changeAppearance(model.state.value.draftAppearance.copy(language = language))) {
                    selected = language
                    val current = model.state.value
                    confirmedWithoutWrite = !current.appearanceDirty && current.appearance.canWrite &&
                        current.appearanceBaseRevision == current.appearance.settings?.revision &&
                        current.appearance.settings?.options?.language == language
                    if (!confirmedWithoutWrite) model.saveAppearance()
                }
            }
        }
        state.appearanceIssue?.let {
            WatchPreferenceFoot(stringResource(appearanceIssueMessage(it)), error = true)
            WatchActionRow(stringResource(R.string.appearance_retry_read), !state.busy && state.foreground, onClick = { model.retryRead() })
            WatchActionRow(stringResource(R.string.appearance_save_options), state.canSaveAppearance, onClick = { model.saveAppearance() })
        }
        if (state.appearance.settings != null && state.appearanceBaseRevision != state.appearance.settings.revision) {
            WatchPreferenceFoot(stringResource(R.string.appearance_options_conflict_help), error = true)
            WatchActionRow(stringResource(R.string.appearance_review_changes), state.editable, onClick = { model.reviewAppearanceDraft() })
        }
    }
}
