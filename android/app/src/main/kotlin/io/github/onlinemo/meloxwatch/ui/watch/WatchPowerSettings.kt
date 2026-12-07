package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceEditorState
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceViewModel
import io.github.onlinemo.meloxwatch.ui.themes.appearanceIssueMessage
import kotlin.math.roundToInt

/** Manual changes keep the preview's auto/snooze event separate from durable appearance values. */
@Composable
internal fun WatchPowerSettings(state: AppearanceEditorState, model: AppearanceViewModel, visible: Boolean) {
    if (!visible) return
    val mode = LocalWatchManualPowerMode.current ?: return
    val current by mode.state.collectAsStateWithLifecycle()
    val options = state.draftAppearance
    val powerSnapshot = LocalWatchPowerSnapshot.current
    Column(verticalArrangement = Arrangement.spacedBy(watchSpacing(4.dp))) {
        WatchSectionTitle(stringResource(R.string.watch_power_battery))
        WatchText(watchBatteryLevelText(powerSnapshot), primary = true)
        WatchSectionTitle(stringResource(R.string.watch_power_mode))
        WatchPreferenceRow(stringResource(R.string.watch_power_mode), current.enabled, state.editable, switch = true,
            detail = stringResource(R.string.watch_power_auto_active).takeIf { current.enabled && current.automaticallyEnabled },
            onChange = { on ->
                if (model.setLowPowerMode(on)) {
                    val edited = model.state.value
                    mode.selectManual(on, edited.appearanceBaseRevision)
                    val saved = edited.appearance.settings
                    if (!edited.appearanceDirty && edited.appearance.canWrite && saved != null &&
                        edited.appearanceBaseRevision == saved.revision && saved.options.lowPowerMode == on) {
                        mode.acknowledgeManual()
                    } else if (!model.saveAppearance()) {
                        mode.cancelManual(edited.appearance.effective, powerSnapshot.batteryPercent)
                    }
                }
            })
        WatchPreferenceFoot(stringResource(R.string.watch_power_effects_help))
        WatchSwitchRow(stringResource(R.string.watch_power_auto), options.autoLowPower, state.editable,
            onChange = { if (model.setAutoLowPower(it)) model.saveAppearance() })
        WatchSettingSlider(stringResource(R.string.watch_power_threshold),
            stringResource(R.string.watch_power_percent, options.lowPowerThresholdPercent),
            options.lowPowerThresholdPercent.toFloat(), 5f..50f, 5f, state.editable && options.autoLowPower,
            onValueChange = { model.setLowPowerThresholdPercent(it.roundToInt()) },
            onValueChangeFinished = { model.saveAppearance() })
        WatchPreferenceFoot(stringResource(R.string.watch_power_auto_help))
        if (state.requiresRead) WatchPreferenceFoot(stringResource(R.string.appearance_read_required), error = true)
        state.appearanceIssue?.let { WatchPreferenceFoot(stringResource(appearanceIssueMessage(it)), error = true) }
        if (state.requiresRead || state.appearanceIssue != null) {
            WatchActionRow(stringResource(R.string.appearance_retry_read), !state.busy && state.foreground, onClick = { model.retryRead() })
            WatchActionRow(stringResource(R.string.appearance_save_options), state.canSaveAppearance, onClick = { model.saveAppearance() })
        }
        if (state.appearance.settings != null && state.appearanceBaseRevision != state.appearance.settings.revision) {
            WatchPreferenceFoot(stringResource(R.string.appearance_options_conflict_help), error = true)
            WatchActionRow(stringResource(R.string.appearance_review_changes), state.editable, onClick = { model.reviewAppearanceDraft() })
        }
    }
}
