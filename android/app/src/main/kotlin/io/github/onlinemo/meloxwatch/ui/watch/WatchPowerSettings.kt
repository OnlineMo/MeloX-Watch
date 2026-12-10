package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceEditorState
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceViewModel
import io.github.onlinemo.meloxwatch.ui.themes.appearanceIssueMessage
import kotlin.math.roundToInt

/** Manual changes keep the preview's auto/snooze event separate from durable appearance values. */
@Composable
internal fun rememberWatchPowerSettingsListContent(state: AppearanceEditorState, model: AppearanceViewModel,
    visible: Boolean): LazyListScope.() -> Unit {
    if (!visible && !LocalWatchPlaybackDrawing.current) return {}
    val mode = LocalWatchManualPowerMode.current ?: return {}
    val current by mode.state.collectAsStateWithLifecycle()
    val options = state.draftAppearance
    val powerSnapshot = LocalWatchPowerSnapshot.current
    return {
        item(key = "power:battery-title", contentType = WatchTextListItem) { WatchSectionTitle(stringResource(R.string.watch_power_battery)) }
        item(key = "power:battery-value", contentType = WatchTextListItem) { WatchText(watchBatteryLevelText(powerSnapshot), primary = true) }
        item(key = "power:mode-title", contentType = WatchTextListItem) { WatchSectionTitle(stringResource(R.string.watch_power_mode)) }
        item(key = "power:manual") {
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
        }
        item(key = "power:effects-help", contentType = WatchTextListItem) { WatchPreferenceFoot(stringResource(R.string.watch_power_effects_help)) }
        item(key = "power:auto") {
            WatchSwitchRow(stringResource(R.string.watch_power_auto), options.autoLowPower, state.editable,
                onChange = { if (model.setAutoLowPower(it)) model.saveAppearance() })
        }
        item(key = "power:threshold", contentType = WatchStaticListItem) {
            WatchSettingSlider(stringResource(R.string.watch_power_threshold),
                stringResource(R.string.watch_power_percent, options.lowPowerThresholdPercent),
                options.lowPowerThresholdPercent.toFloat(), 5f..50f, 5f, state.editable && options.autoLowPower,
                onValueChange = { model.setLowPowerThresholdPercent(it.roundToInt()) },
                onValueChangeFinished = { model.saveAppearance() })
        }
        item(key = "power:auto-help", contentType = WatchTextListItem) { WatchPreferenceFoot(stringResource(R.string.watch_power_auto_help)) }
        if (state.requiresRead) item(key = "power:read-required", contentType = WatchTextListItem) {
            WatchPreferenceFoot(stringResource(R.string.appearance_read_required), error = true)
        }
        state.appearanceIssue?.let { issue -> item(key = "power:issue", contentType = WatchTextListItem) {
            WatchPreferenceFoot(stringResource(appearanceIssueMessage(issue)), error = true)
        } }
        if (state.requiresRead || state.appearanceIssue != null) {
            item(key = "power:retry-read") { WatchActionRow(stringResource(R.string.appearance_retry_read), !state.busy && state.foreground, onClick = { model.retryRead() }) }
            item(key = "power:save") { WatchActionRow(stringResource(R.string.appearance_save_options), state.canSaveAppearance, onClick = { model.saveAppearance() }) }
        }
        if (state.appearance.settings != null && state.appearanceBaseRevision != state.appearance.settings.revision) {
            item(key = "power:conflict-help", contentType = WatchTextListItem) { WatchPreferenceFoot(stringResource(R.string.appearance_options_conflict_help), error = true) }
            item(key = "power:review") { WatchActionRow(stringResource(R.string.appearance_review_changes), state.editable, onClick = { model.reviewAppearanceDraft() }) }
        }
    }
}
