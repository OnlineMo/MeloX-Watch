package io.github.onlinemo.meloxwatch.ui.themes

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSettingSlider
import kotlin.math.roundToInt

/** The approved scale slider preserves the existing scale-only restoration and CAS owner. */
@Composable
internal fun WatchInterfaceScaleControls(state: AppearanceEditorState, model: AppearanceViewModel) {
    WatchInterfaceScaleSlider(state, model)
    WatchInterfaceScaleReset(state, model)
}

@Composable
internal fun WatchInterfaceScaleSlider(state: AppearanceEditorState, model: AppearanceViewModel) {
    val percent = state.draftAppearance.scalePercent
    WatchSettingSlider(stringResource(R.string.watch_appearance_ui_scale_title),
        stringResource(R.string.appearance_percent, percent), percent.toFloat(), 85f..120f, 5f, state.editable,
        onValueChange = { value -> model.changeAppearance(model.state.value.draftAppearance.copy(scalePercent = value.roundToInt())) },
        onValueChangeFinished = { model.saveAppearance() })
}

@Composable
internal fun WatchInterfaceScaleReset(state: AppearanceEditorState, model: AppearanceViewModel) {
    val percent = state.draftAppearance.scalePercent
    WatchActionRow(stringResource(R.string.watch_appearance_ui_scale_defaults), state.editable && percent != 100) {
        if (model.resetInterfaceScaleDraft()) model.saveAppearance()
    }
}
