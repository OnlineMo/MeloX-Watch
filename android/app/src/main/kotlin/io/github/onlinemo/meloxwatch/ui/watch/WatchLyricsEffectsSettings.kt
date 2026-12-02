package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayEffects
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayPreferences
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsFocusCoordinateMode
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsWordAnimationQuality
import kotlin.math.roundToInt

/** Shared original/translation choices and source-provided pronunciation use one display draft. */
@Composable
internal fun WatchLyricsEffectsSettings(
    preferences: LyricsDisplayPreferences,
    enabled: Boolean,
    onPreview: (LyricsDisplayPreferences) -> Unit,
    onCommit: () -> Unit,
) {
    val effects = preferences.effects
    val previewEffect: (LyricsDisplayEffects) -> Unit = { onPreview(preferences.copy(effects = it)) }
    val commitEffect: (LyricsDisplayEffects) -> Unit = { previewEffect(it); onCommit() }
    WatchSectionTitle(stringResource(R.string.lyrics_fx_content))
    WatchSwitchRow(stringResource(R.string.lyrics_emphasize_words), preferences.emphasizeWords, enabled) {
        onPreview(preferences.copy(emphasizeWords = it)); onCommit()
    }
    WatchSwitchRow(stringResource(R.string.lyrics_show_translation), preferences.showTranslation, enabled) {
        onPreview(preferences.copy(showTranslation = it)); onCommit()
    }
    WatchSwitchRow(stringResource(R.string.lyrics_fx_romanization), effects.showRomanization, enabled) {
        commitEffect(effects.copy(showRomanization = it))
    }
    LyricsPercentSlider(R.string.lyrics_fx_romanization_scale, effects.romanizationScale, 0.45f..0.85f, 0.01f,
        enabled && effects.showRomanization, { previewEffect(effects.copy(romanizationScale = it)) }, onCommit)
    LyricsPercentSlider(R.string.lyrics_fx_romanization_opacity, effects.romanizationOpacity, 0.4f..1f, 0.01f,
        enabled && effects.showRomanization, { previewEffect(effects.copy(romanizationOpacity = it)) }, onCommit)
    WatchText(stringResource(R.string.lyrics_fx_romanization_note))

    WatchSectionTitle(stringResource(R.string.lyrics_fx_quality))
    for ((quality, label) in listOf(
        LyricsWordAnimationQuality.SMOOTH to R.string.lyrics_fx_smooth,
        LyricsWordAnimationQuality.POWER_SAVING to R.string.lyrics_fx_power_saving,
        LyricsWordAnimationQuality.STATIC to R.string.lyrics_fx_static,
    )) {
        WatchChoiceRow(stringResource(label), effects.wordAnimationQuality == quality, enabled) {
            commitEffect(effects.copy(wordAnimationQuality = quality))
        }
    }
    WatchText(stringResource(R.string.lyrics_fx_quality_note))

    WatchSectionTitle(stringResource(R.string.lyrics_fx_glow))
    WatchSwitchRow(stringResource(R.string.lyrics_fx_glow_enabled), effects.glowEnabled, enabled) {
        commitEffect(effects.copy(glowEnabled = it))
    }
    LyricsPercentSlider(R.string.lyrics_fx_glow_intensity, effects.glowIntensity, 0f..1.5f, 0.01f,
        enabled && effects.glowEnabled, { previewEffect(effects.copy(glowIntensity = it)) }, onCommit)
    WatchText(stringResource(R.string.lyrics_fx_glow_note))

    WatchSectionTitle(stringResource(R.string.lyrics_fx_progressive_blur))
    LyricsPercentSlider(R.string.lyrics_fx_base_blur, effects.baseBlurIntensity, 0f..1.5f, 0.01f,
        enabled, { previewEffect(effects.copy(baseBlurIntensity = it)) }, onCommit)
    LyricsPercentSlider(R.string.lyrics_fx_distance_blur, effects.distanceBlurIntensity, 0f..1.5f, 0.01f,
        enabled, { previewEffect(effects.copy(distanceBlurIntensity = it)) }, onCommit)
    LyricsPercentSlider(R.string.lyrics_fx_non_focused_dim, effects.nonFocusedDim, 0f..1f, 0.01f,
        enabled, { previewEffect(effects.copy(nonFocusedDim = it)) }, onCommit)
    WatchSwitchRow(stringResource(R.string.lyrics_fx_uniform_browse), effects.uniformBrowseDim, enabled) {
        commitEffect(effects.copy(uniformBrowseDim = it))
    }

    WatchSectionTitle(stringResource(R.string.lyrics_fx_timing_focus))
    WatchSettingSlider(stringResource(R.string.lyrics_fx_advance),
        stringResource(R.string.lyrics_fx_seconds, effects.advanceMs / 1000f),
        effects.advanceMs.toFloat(), -500f..800f, 50f, enabled,
        { previewEffect(effects.copy(advanceMs = it.roundToInt())) }, onCommit)
    WatchSettingSlider(stringResource(R.string.lyrics_fx_current_scale),
        stringResource(R.string.lyrics_fx_scale_value, effects.currentLineScale),
        effects.currentLineScale, 1f..1.15f, 0.01f, enabled,
        { previewEffect(effects.copy(currentLineScale = it)) }, onCommit)
    WatchChoiceRow(stringResource(R.string.lyrics_fx_window_focus),
        preferences.focusCoordinateMode == LyricsFocusCoordinateMode.WINDOW, enabled) {
        onPreview(preferences.copy(focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW)); onCommit()
    }
    WatchChoiceRow(stringResource(R.string.lyrics_fx_content_focus),
        preferences.focusCoordinateMode == LyricsFocusCoordinateMode.CONTENT_AREA, enabled) {
        onPreview(preferences.copy(focusCoordinateMode = LyricsFocusCoordinateMode.CONTENT_AREA)); onCommit()
    }
    LyricsPercentSlider(R.string.lyrics_fx_focus_position, preferences.windowFocusFraction, 0.12f..0.5f, 0.01f,
        enabled && preferences.focusCoordinateMode == LyricsFocusCoordinateMode.WINDOW,
        { onPreview(preferences.copy(windowFocusFraction = it)) }, onCommit)

    WatchSectionTitle(stringResource(R.string.lyrics_fx_word_effects))
    WatchSettingSlider(stringResource(R.string.lyrics_fx_long_tone),
        stringResource(R.string.lyrics_fx_seconds, effects.longToneThresholdMs / 1000f),
        effects.longToneThresholdMs.toFloat(), 300f..1500f, 50f, enabled,
        { previewEffect(effects.copy(longToneThresholdMs = it.roundToInt())) }, onCommit)
    LyricsPercentSlider(R.string.lyrics_fx_long_expansion, effects.longToneExpansion, 0f..0.15f, 0.01f,
        enabled, { previewEffect(effects.copy(longToneExpansion = it)) }, onCommit)
}

@Composable
private fun LyricsPercentSlider(
    title: Int,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    enabled: Boolean,
    onChange: (Float) -> Unit,
    onCommit: () -> Unit,
) {
    WatchSettingSlider(stringResource(title), stringResource(R.string.lyrics_value_percent, (value * 100f).roundToInt()),
        value, range, step, enabled, onChange, onCommit)
}
