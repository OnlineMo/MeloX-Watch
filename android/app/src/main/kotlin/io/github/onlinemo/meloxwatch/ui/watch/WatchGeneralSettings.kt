package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceEditorState
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceViewModel
import io.github.onlinemo.meloxwatch.ui.themes.appearanceIssueMessage

/** Application feedback and idle display remain independent of crown and lyrics preferences. */
internal fun LazyListScope.watchGeneralSettingsContent(state: AppearanceEditorState, model: AppearanceViewModel, visible: Boolean) {
    val options = state.draftAppearance
    item("general:haptics") {
        WatchSwitchRow(stringResource(R.string.watch_global_haptics), options.globalHapticsEnabled, visible && state.editable) {
            if (visible && model.setGlobalHapticsEnabled(it)) model.saveAppearance()
        }
    }
    item("general:haptics-help", contentType = WatchStaticListItem) {
        WatchPreferenceFoot(stringResource(R.string.watch_global_haptics_help))
    }
    item("general:display") {
        WatchSwitchRow(stringResource(R.string.watch_always_on_display), options.alwaysOnDisplay, visible && state.editable) {
            if (visible && model.setAlwaysOnDisplay(it)) model.saveAppearance()
        }
    }
    item("general:display-help", contentType = WatchStaticListItem) {
        WatchPreferenceFoot(stringResource(R.string.watch_always_on_display_scope))
    }
    item("general:theater") {
        WatchSwitchRow(stringResource(R.string.watch_theater_mode), options.theaterMode, visible && state.editable) {
            if (visible && model.setTheaterMode(it)) model.saveAppearance()
        }
    }
    item("general:theater-help", contentType = WatchStaticListItem) {
        WatchPreferenceFoot(stringResource(R.string.watch_theater_mode_help))
    }
    state.appearanceIssue?.let { issue ->
        item("general:issue", contentType = WatchStaticListItem) {
            WatchPreferenceFoot(stringResource(appearanceIssueMessage(issue)), error = true)
        }
        item("general:retry") {
            WatchActionRow(stringResource(R.string.appearance_retry_read), visible && !state.busy && state.foreground, onClick = { if (visible) model.retryRead() })
        }
        item("general:save") {
            WatchActionRow(stringResource(R.string.appearance_save_options), visible && state.canSaveAppearance, onClick = { if (visible) model.saveAppearance() })
        }
    }
    if (state.appearance.settings != null && state.appearanceBaseRevision != state.appearance.settings.revision) {
        item("general:conflict", contentType = WatchStaticListItem) {
            WatchPreferenceFoot(stringResource(R.string.appearance_options_conflict_help), error = true)
        }
        item("general:review") {
            WatchActionRow(stringResource(R.string.appearance_review_changes), visible && state.editable, onClick = { if (visible) model.reviewAppearanceDraft() })
        }
    }
}
