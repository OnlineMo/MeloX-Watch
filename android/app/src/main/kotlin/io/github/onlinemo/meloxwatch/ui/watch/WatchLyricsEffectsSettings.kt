package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayEffects
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayPreferences
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsFocusCoordinateMode
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsWordAnimationQuality
import io.github.onlinemo.meloxwatch.ui.fonts.WatchSystemFontControls
import kotlin.math.roundToInt

/** Shared original/translation choices and source-provided pronunciation use one display draft. */
internal fun LazyListScope.watchLyricsEffectsSettings(preferences: LyricsDisplayPreferences, enabled: Boolean,
    onPreview: (LyricsDisplayPreferences) -> Unit, onCommit: () -> Unit) {
    val effects = preferences.effects
    val previewEffect: (LyricsDisplayEffects) -> Unit = { onPreview(preferences.copy(effects = it)) }
    val commitEffect: (LyricsDisplayEffects) -> Unit = { previewEffect(it); onCommit() }
    lyricsSettingsSection("content", R.string.lyrics_fx_content)
    lyricsSettingsRow("words") { WatchSwitchRow(stringResource(R.string.lyrics_emphasize_words),
        preferences.emphasizeWords, enabled) { onPreview(preferences.copy(emphasizeWords = it)); onCommit() } }
    lyricsSettingsRow("translation") { WatchSwitchRow(stringResource(R.string.lyrics_show_translation),
        preferences.showTranslation, enabled) { onPreview(preferences.copy(showTranslation = it)); onCommit() } }
    lyricsSettingsRow("roma") { WatchSwitchRow(stringResource(R.string.lyrics_fx_romanization),
        effects.showRomanization, enabled) { commitEffect(effects.copy(showRomanization = it)) } }
    lyricsPercentSlider("roma-scale", R.string.lyrics_fx_romanization_scale, effects.romanizationScale,
        0.45f..0.85f, enabled && effects.showRomanization, { previewEffect(effects.copy(romanizationScale = it)) }, onCommit)
    lyricsPercentSlider("roma-opacity", R.string.lyrics_fx_romanization_opacity, effects.romanizationOpacity,
        0.4f..1f, enabled && effects.showRomanization, { previewEffect(effects.copy(romanizationOpacity = it)) }, onCommit)
    lyricsSettingsFoot("roma-note", R.string.lyrics_fx_romanization_note)

    lyricsSettingsSection("quality", R.string.lyrics_fx_quality)
    for ((quality, label) in listOf(LyricsWordAnimationQuality.SMOOTH to R.string.lyrics_fx_smooth,
        LyricsWordAnimationQuality.POWER_SAVING to R.string.lyrics_fx_power_saving,
        LyricsWordAnimationQuality.STATIC to R.string.lyrics_fx_static)) {
        lyricsSettingsRow("quality:$quality") { WatchChoiceRow(stringResource(label),
            effects.wordAnimationQuality == quality, enabled) { commitEffect(effects.copy(wordAnimationQuality = quality)) } }
    }
    lyricsSettingsFoot("quality-note", R.string.lyrics_fx_quality_note)

    lyricsSettingsSection("glow", R.string.lyrics_fx_glow)
    lyricsSettingsRow("glow-enabled") { WatchSwitchRow(stringResource(R.string.lyrics_fx_glow_enabled),
        effects.glowEnabled, enabled) { commitEffect(effects.copy(glowEnabled = it)) } }
    lyricsPercentSlider("glow-intensity", R.string.lyrics_fx_glow_intensity, effects.glowIntensity,
        0f..1.5f, enabled && effects.glowEnabled, { previewEffect(effects.copy(glowIntensity = it)) }, onCommit)
    lyricsSettingsFoot("glow-note", R.string.lyrics_fx_glow_note)

    lyricsSettingsSection("blur", R.string.lyrics_fx_progressive_blur)
    lyricsPercentSlider("blur-base", R.string.lyrics_fx_base_blur, effects.baseBlurIntensity,
        0f..1.5f, enabled, { previewEffect(effects.copy(baseBlurIntensity = it)) }, onCommit)
    lyricsPercentSlider("blur-distance", R.string.lyrics_fx_distance_blur, effects.distanceBlurIntensity,
        0f..1.5f, enabled, { previewEffect(effects.copy(distanceBlurIntensity = it)) }, onCommit)
    lyricsPercentSlider("dim", R.string.lyrics_fx_non_focused_dim, effects.nonFocusedDim,
        0f..1f, enabled, { previewEffect(effects.copy(nonFocusedDim = it)) }, onCommit)
    lyricsSettingsRow("browse-dim") { WatchSwitchRow(stringResource(R.string.lyrics_fx_uniform_browse),
        effects.uniformBrowseDim, enabled) { commitEffect(effects.copy(uniformBrowseDim = it)) } }

    lyricsSettingsSection("focus", R.string.lyrics_fx_timing_focus)
    watchSettingSliderItems("lyrics-settings:advance", R.string.lyrics_fx_advance,
        { stringResource(R.string.lyrics_fx_seconds, effects.advanceMs / 1000f) },
        effects.advanceMs.toFloat(), -500f..800f, 50f, enabled,
        { previewEffect(effects.copy(advanceMs = it.roundToInt())) }, onCommit)
    watchSettingSliderItems("lyrics-settings:current-scale", R.string.lyrics_fx_current_scale,
        { stringResource(R.string.lyrics_fx_scale_value, effects.currentLineScale) },
        effects.currentLineScale, 1f..1.15f, 0.01f, enabled,
        { previewEffect(effects.copy(currentLineScale = it)) }, onCommit)
    lyricsSettingsRow("focus-window") { WatchChoiceRow(stringResource(R.string.lyrics_fx_window_focus),
        preferences.focusCoordinateMode == LyricsFocusCoordinateMode.WINDOW, enabled) {
        onPreview(preferences.copy(focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW)); onCommit() } }
    lyricsSettingsRow("focus-content") { WatchChoiceRow(stringResource(R.string.lyrics_fx_content_focus),
        preferences.focusCoordinateMode == LyricsFocusCoordinateMode.CONTENT_AREA, enabled) {
        onPreview(preferences.copy(focusCoordinateMode = LyricsFocusCoordinateMode.CONTENT_AREA)); onCommit() } }
    lyricsPercentSlider("focus-position", R.string.lyrics_fx_focus_position, preferences.windowFocusFraction,
        0.12f..0.5f, enabled && preferences.focusCoordinateMode == LyricsFocusCoordinateMode.WINDOW,
        { onPreview(preferences.copy(windowFocusFraction = it)) }, onCommit)

    lyricsSettingsSection("word-effects", R.string.lyrics_fx_word_effects)
    watchSettingSliderItems("lyrics-settings:long-tone", R.string.lyrics_fx_long_tone,
        { stringResource(R.string.lyrics_fx_seconds, effects.longToneThresholdMs / 1000f) },
        effects.longToneThresholdMs.toFloat(), 300f..1500f, 50f, enabled,
        { previewEffect(effects.copy(longToneThresholdMs = it.roundToInt())) }, onCommit)
    lyricsPercentSlider("long-expansion", R.string.lyrics_fx_long_expansion, effects.longToneExpansion,
        0f..0.15f, enabled, { previewEffect(effects.copy(longToneExpansion = it)) }, onCommit)
}

internal fun LazyListScope.lyricsSettingsRow(key: String, contentType: Any? = null, content: @Composable () -> Unit) {
    item(key = "lyrics-settings:$key", contentType = contentType) { WatchSystemFontControls { content() } }
}

internal fun LazyListScope.lyricsSettingsSection(key: String, title: Int) {
    lyricsSettingsRow("section:$key", WatchTextListItem) { WatchSectionTitle(stringResource(title)) }
}

internal fun LazyListScope.lyricsSettingsFoot(key: String, title: Int) {
    lyricsSettingsRow(key, WatchTextListItem) { WatchPreferenceFoot(stringResource(title)) }
}

private fun LazyListScope.lyricsPercentSlider(key: String, title: Int, value: Float,
    range: ClosedFloatingPointRange<Float>, enabled: Boolean, onChange: (Float) -> Unit, onCommit: () -> Unit) {
    watchSettingSliderItems("lyrics-settings:$key", title,
        { stringResource(R.string.lyrics_value_percent, (value * 100f).roundToInt()) },
        value, range, 0.01f, enabled, onChange, onCommit)
}
