package io.github.onlinemo.meloxwatch.ui

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.ui.themes.AppearanceSection
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPowerSnapshot
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.watchBatteryLevelText
import io.github.onlinemo.meloxwatch.ui.watch.watchPowerSaveStatusText

/** Live and Visit drawing share exact row keys, order, glyphs, details and visual enabled state. */
internal fun LazyListScope.probeStaticSettingsRows(page: ProbePage, enabled: Boolean,
    onNavigate: (ProbePage) -> Unit, onAppearance: (AppearanceSection) -> Unit) {
    require(page == ProbePage.SETTINGS || page == ProbePage.SETTINGS_PLAYER)
    fun section(key: String, title: Int) {
        item(key = key, contentType = io.github.onlinemo.meloxwatch.ui.watch.WatchTextListItem) {
            WatchSectionTitle(stringResource(title))
        }
    }
    fun navigation(key: String, title: Int, glyph: WatchGlyph, destination: ProbePage, detail: Int? = null) {
        item(key = key) {
            WatchNavigationRow(stringResource(title), glyph, enabled = enabled,
                detail = detail?.let { stringResource(it) }) { onNavigate(destination) }
        }
    }
    if (page == ProbePage.SETTINGS) section("settings:group:player", R.string.watch_settings_player)
    navigation("settings:audio", R.string.watch_settings_audio, WatchGlyph.VOLUME, ProbePage.SETTINGS_AUDIO)
    navigation("settings:behavior", R.string.watch_settings_behavior, WatchGlyph.REPEAT, ProbePage.SETTINGS_PLAYBACK)
    navigation("settings:controls", R.string.watch_settings_controls, WatchGlyph.TAP, ProbePage.SETTINGS_CONTROLS)
    if (page == ProbePage.SETTINGS_PLAYER) return
    section("settings:group:appearance", R.string.watch_settings_appearance)
    item(key = "settings:themes-background") {
        WatchNavigationRow(stringResource(R.string.watch_settings_themes_background), WatchGlyph.ALBUM,
            enabled = enabled, detail = stringResource(R.string.watch_settings_themes_detail)) {
            onAppearance(AppearanceSection.THEMES)
        }
    }
    item(key = "settings:player-appearance") {
        WatchNavigationRow(stringResource(R.string.watch_settings_player_appearance), WatchGlyph.EYE,
            enabled = enabled, detail = stringResource(R.string.watch_settings_appearance_detail)) {
            onAppearance(AppearanceSection.BACKGROUND)
        }
    }
    section("settings:group:lyrics", R.string.watch_settings_lyrics)
    navigation("settings:lyrics", R.string.watch_settings_lyrics_effects, WatchGlyph.LYRICS,
        ProbePage.LYRICS_SETTINGS, R.string.watch_settings_lyrics_detail)
    section("settings:group:library", R.string.watch_settings_library)
    navigation("settings:library", R.string.watch_settings_sources_scan, WatchGlyph.LIBRARY,
        ProbePage.SETTINGS_LIBRARY, R.string.watch_settings_sources_detail)
    section("settings:group:watch", R.string.watch_settings_watch)
    navigation("settings:watch", R.string.watch_settings_haptics_display, WatchGlyph.WATCH, ProbePage.SETTINGS_WATCH)
    item(key = "settings:battery") {
        val power = LocalWatchPowerSnapshot.current
        WatchNavigationRow(stringResource(R.string.watch_power_title), WatchGlyph.BATTERY, enabled = enabled,
            detail = stringResource(R.string.watch_power_summary, watchBatteryLevelText(power), watchPowerSaveStatusText(power))) {
            onNavigate(ProbePage.SETTINGS_BATTERY)
        }
    }
    section("settings:group:data", R.string.watch_settings_data_group)
    navigation("settings:storage", R.string.watch_settings_data, WatchGlyph.FOLDER, ProbePage.SETTINGS_DATA)
    navigation("settings:about", R.string.watch_settings_about, WatchGlyph.MUSIC, ProbePage.HELP)
}
