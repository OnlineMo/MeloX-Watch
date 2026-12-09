package io.github.onlinemo.meloxwatch.ui.themes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.themes.AppLanguage
import io.github.onlinemo.meloxwatch.data.themes.AppearanceIssue
import io.github.onlinemo.meloxwatch.data.themes.BuiltinTheme
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundIssue
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundLimits
import io.github.onlinemo.meloxwatch.ui.watch.WatchSettingSlider
import kotlin.math.roundToInt
import io.github.onlinemo.meloxwatch.data.themes.ThemeBackgroundMode
import io.github.onlinemo.meloxwatch.data.themes.ThemeChoice
import io.github.onlinemo.meloxwatch.data.themes.ThemeIssue
import io.github.onlinemo.meloxwatch.data.themes.ThemePreview
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchCheckRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchChoiceRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchNavigationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchSettingStepper
import io.github.onlinemo.meloxwatch.ui.watch.WatchSettingTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchSwitchRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.WatchPreferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchListRound
import io.github.onlinemo.meloxwatch.ui.watch.LocalWatchPlaybackDrawing
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchTextListItem
import io.github.onlinemo.meloxwatch.ui.fonts.WatchSystemFontControls

enum class AppearanceSection { OVERVIEW, THEMES, BACKGROUND, LAYOUT }

/** Radio choices remain individual controls while retaining their distinct selection groups. */
internal data class WatchAppearanceChoiceListItem(val groupKey: String)

private data class AppearanceRow(
    val key: String,
    val contentType: Any?,
    val content: @Composable () -> Unit,
)

/** Both hosts consume one bounded declaration; only the lazy host owns list geometry. */
private class AppearanceRows(private val prefix: String) {
    constructor(section: AppearanceSection) : this("appearance:${section.name}:")
    val entries = mutableListOf<AppearanceRow>()

    fun control(key: String, content: @Composable () -> Unit) {
        entries += AppearanceRow(prefix + key, null, content)
    }

    fun static(key: String, content: @Composable () -> Unit) {
        entries += AppearanceRow(prefix + key, WatchStaticListItem, content)
    }

    fun text(key: String, text: String, primary: Boolean = false, error: Boolean = false) {
        textContent(key) { WatchText(text, primary = primary, error = error) }
    }

    fun textContent(key: String, content: @Composable () -> Unit) {
        entries += AppearanceRow(prefix + key, WatchTextListItem, content)
    }

    fun title(key: String, text: String) {
        entries += AppearanceRow(prefix + key, WatchTextListItem) { WatchSettingTitle(text) }
    }

    fun section(key: String, text: String) {
        entries += AppearanceRow(prefix + key, WatchTextListItem) { WatchSectionTitle(text) }
    }

    fun action(key: String, label: String, enabled: Boolean = true, primary: Boolean = false, onClick: () -> Unit) {
        control(key) { WatchActionRow(label, enabled, primary, onClick = onClick) }
    }

    fun switch(key: String, label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
        control(key) { WatchSwitchRow(label, checked, enabled, onChange) }
    }

    fun check(key: String, label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
        control(key) { WatchCheckRow(label, checked, enabled, onChange) }
    }

    fun choice(key: String, group: String, label: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
        entries += AppearanceRow(prefix + key, WatchAppearanceChoiceListItem(prefix + group)) {
            WatchChoiceRow(label, selected, enabled, onSelect)
        }
    }

    fun navigation(key: String, label: String, glyph: WatchGlyph, enabled: Boolean = true,
        detail: String? = null, onClick: () -> Unit) {
        control(key) { WatchNavigationRow(label, glyph, enabled = enabled, detail = detail, onClick = onClick) }
    }

    fun stepper(key: String, title: String, value: String, enabled: Boolean,
        canDecrease: Boolean, canIncrease: Boolean, onDecrease: () -> Unit, onIncrease: () -> Unit,
        decreaseLabel: String? = null, increaseLabel: String? = null) {
        static(key) {
            WatchSettingStepper(title, value, enabled, canDecrease, canIncrease, onDecrease, onIncrease,
                decreaseLabel, increaseLabel)
        }
    }

    fun slider(key: String, title: String, text: String, value: Float,
        range: ClosedFloatingPointRange<Float>, step: Float, enabled: Boolean,
        onValueChange: (Float) -> Unit, onValueChangeFinished: () -> Unit) {
        static(key) { WatchSettingSlider(title, text, value, range, step, enabled, onValueChange, onValueChangeFinished) }
    }
}

@Composable
private fun AppearanceRowContent(row: AppearanceRow) {
    WatchSystemFontControls { row.content() }
}

/** The compatibility host retains selection semantics without creating another scroll owner. */
@Composable
fun WatchAppearanceSettings(
    state: AppearanceEditorState,
    model: AppearanceViewModel,
    visible: Boolean,
    onLaunchPicker: (AppearancePickerTicket) -> Unit,
    onOpenScreenShape: () -> Unit,
    onBack: () -> Unit,
    preview: @Composable () -> Unit,
    section: AppearanceSection,
    onSectionChange: (AppearanceSection) -> Unit,
    modifier: Modifier = Modifier,
    hostOwnsHeader: Boolean = false,
    onOpenLanguagePicker: () -> Unit = {},
) {
    val rows = rememberAppearanceRows(state, model, visible, onLaunchPicker, onOpenScreenShape, onBack,
        preview, section, onSectionChange, hostOwnsHeader, onOpenLanguagePicker)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        var index = 0
        while (index < rows.size) {
            val row = rows[index]
            val group = row.contentType as? WatchAppearanceChoiceListItem
            if (group == null) {
                key(row.key) { AppearanceRowContent(row) }
                index++
            } else {
                val end = (index until rows.size).firstOrNull { rows[it].contentType != group } ?: rows.size
                key(group.groupKey) {
                    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (member in rows.subList(index, end)) key(member.key) { AppearanceRowContent(member) }
                    }
                }
                index = end
            }
        }
    }
}

/** The outer watch list measures every ordinary control independently. */
@Composable
internal fun rememberWatchAppearanceListContent(
    state: AppearanceEditorState,
    model: AppearanceViewModel,
    visible: Boolean,
    onLaunchPicker: (AppearancePickerTicket) -> Unit,
    onOpenScreenShape: () -> Unit,
    onBack: () -> Unit,
    preview: @Composable () -> Unit,
    section: AppearanceSection,
    onSectionChange: (AppearanceSection) -> Unit,
    hostOwnsHeader: Boolean = false,
    onOpenLanguagePicker: () -> Unit = {},
): LazyListScope.() -> Unit {
    val rows = rememberAppearanceRows(state, model, visible, onLaunchPicker, onOpenScreenShape, onBack,
        preview, section, onSectionChange, hostOwnsHeader, onOpenLanguagePicker)
    return {
        for (row in rows) item(key = row.key, contentType = row.contentType) { AppearanceRowContent(row) }
    }
}

@Composable
private fun rememberAppearanceRows(
    state: AppearanceEditorState,
    model: AppearanceViewModel,
    visible: Boolean,
    onLaunchPicker: (AppearancePickerTicket) -> Unit,
    onOpenScreenShape: () -> Unit,
    onBack: () -> Unit,
    preview: @Composable () -> Unit,
    section: AppearanceSection,
    onSectionChange: (AppearanceSection) -> Unit,
    hostOwnsHeader: Boolean,
    onOpenLanguagePicker: () -> Unit,
): List<AppearanceRow> {
    var showSavedValues by rememberSaveable { mutableStateOf(false) }
    var confirmRecovery by remember(state.appearance.recoveryToken) { mutableStateOf(false) }
    if (!visible && !LocalWatchPlaybackDrawing.current) return emptyList()
    val rows = AppearanceRows(section)
    with(rows) {
        if (!hostOwnsHeader) title("title", stringResource(R.string.appearance_title))
        if (state.busy) text("working", stringResource(R.string.appearance_working))
        if (state.pickerResultPending) text("picker-pending", stringResource(R.string.appearance_picker_pending))
        else if (state.picker != null) text("picker-open", stringResource(R.string.appearance_picker_open))
        if (state.requiresRead) text("read-required", stringResource(R.string.appearance_read_required), error = true)
        state.appearanceIssue?.let { text("appearance-issue", stringResource(appearanceIssueMessage(it)), error = true) }
        state.themeIssue?.let { text("theme-issue", stringResource(themeIssueMessage(it)), error = true) }
        state.backgroundIssue?.let { text("background-issue", stringResource(backgroundIssueMessage(it)), error = true) }
        state.pickerUnavailable?.let {
            text("picker-unavailable", stringResource(if (it == AppearancePicker.THEME) R.string.appearance_theme_picker_unavailable
                else R.string.appearance_image_picker_unavailable), error = true)
        }
        state.savedFeedback?.let { saved ->
            text("saved-feedback", stringResource(when (saved) {
                AppearanceOperation.APPLY_THEME -> R.string.appearance_theme_saved
                AppearanceOperation.SAVE_BACKGROUND -> R.string.appearance_background_saved
                else -> R.string.appearance_options_saved
            }))
        }
        val needsSavedValues = state.requiresRead || state.appearanceIssue != null || state.themeIssue != null || state.backgroundIssue != null
        if (needsSavedValues || state.appearance.issue != null || state.theme.issue != null || state.background.issue != null) {
            action("retry-read", stringResource(R.string.appearance_retry_read), !state.busy && state.foreground,
                onClick = model::retryRead)
        }
        if (state.appearance.issue == AppearanceIssue.INVALID_SETTINGS && state.appearance.recoveryToken != null) {
            if (confirmRecovery) {
                text("recovery-question", stringResource(R.string.appearance_recovery_question), primary = true)
                action("recovery-confirm", stringResource(R.string.appearance_recovery_confirm), state.editable, primary = true) {
                    confirmRecovery = false
                    model.recoverAppearanceDefaults()
                }
                action("recovery-cancel", stringResource(R.string.appearance_recovery_cancel), onClick = { confirmRecovery = false })
            } else action("recovery-open", stringResource(R.string.appearance_recovery), state.editable) { confirmRecovery = true }
        }
        if (section != AppearanceSection.OVERVIEW) {
            action("overview", stringResource(R.string.appearance_sections)) { onSectionChange(AppearanceSection.OVERVIEW) }
        }
        if (section == AppearanceSection.OVERVIEW) {
            navigation("scale-navigation", stringResource(R.string.watch_appearance_ui_scale_title), WatchGlyph.SETTINGS,
                detail = state.appearance.settings?.options?.let {
                    stringResource(R.string.watch_appearance_ui_scale_saved, it.scalePercent)
                }) { onSectionChange(AppearanceSection.LAYOUT) }
            currentThemeValue(state)
            if (state.background.settings != null) text("saved-background", stringResource(R.string.appearance_saved_background,
                stringResource(backgroundModeLabel(state.background.effective.mode))))
            else text("saved-background-unavailable", stringResource(R.string.appearance_saved_unavailable))
            action("themes", stringResource(R.string.appearance_themes)) { onSectionChange(AppearanceSection.THEMES) }
            action("background", stringResource(R.string.appearance_background)) { onSectionChange(AppearanceSection.BACKGROUND) }
            action("layout", stringResource(R.string.appearance_layout)) { onSectionChange(AppearanceSection.LAYOUT) }
        } else {
            action("saved-values-toggle", stringResource(if (showSavedValues) R.string.appearance_hide_saved else R.string.appearance_show_saved)) {
                showSavedValues = !showSavedValues
            }
            if (needsSavedValues || showSavedValues) currentValues(state)
            switch("preview-toggle", stringResource(R.string.appearance_show_preview), state.previewing, state.editable,
                onChange = { model.showPreview(it) })
            if (state.previewing) {
                text("preview-notice", stringResource(R.string.appearance_unsaved_preview))
                static("preview", preview)
            }
            when (section) {
                AppearanceSection.THEMES -> themeSettings(state, model, onLaunchPicker)
                AppearanceSection.BACKGROUND -> backgroundSettings(state, model, onLaunchPicker)
                AppearanceSection.LAYOUT -> layoutSettings(state, model, onOpenScreenShape, onOpenLanguagePicker)
                AppearanceSection.OVERVIEW -> Unit
            }
        }
        // 取消会撤销资源预览和草稿，不能由宿主的纯导航页头替代。
        action("cancel-and-back", stringResource(R.string.appearance_cancel_and_back), onClick = {
            model.cancelDraft()
            onBack()
        })
    }
    return rows.entries
}

/** 控件页读取同一份已保存外观；编辑仍进入原资源与草稿所有者。 */
@Composable
fun WatchPlaybackDisplayEntries(state: AppearanceEditorState, enabled: Boolean, model: AppearanceViewModel? = null, onOpen: () -> Unit) {
    for (row in playbackDisplayRows(state, enabled, model, onOpen)) key(row.key) { row.content() }
}

internal fun LazyListScope.watchPlaybackDisplayEntriesContent(
    state: AppearanceEditorState,
    enabled: Boolean,
    model: AppearanceViewModel? = null,
    onOpen: () -> Unit,
) {
    for (row in playbackDisplayRows(state, enabled, model, onOpen)) {
        item(key = row.key, contentType = row.contentType) { row.content() }
    }
}

private fun playbackDisplayRows(state: AppearanceEditorState, enabled: Boolean, model: AppearanceViewModel?, onOpen: () -> Unit): List<AppearanceRow> {
    val rows = AppearanceRows("playback-display:")
    if (model != null) {
        val options = state.draftAppearance
        val editable = enabled && state.editable
        rows.textContent("volume-title") { WatchSectionTitle(stringResource(R.string.watch_settings_volume)) }
        rows.control("volume-button") {
            WatchSwitchRow(stringResource(R.string.appearance_show_volume_button), options.showVolumeButton, editable) {
                if (model.changeAppearance(options.copy(showVolumeButton = it))) model.saveAppearance()
            }
        }
        rows.textContent("volume-help") {
            val round = LocalWatchListRound.current ?: LocalConfiguration.current.isScreenRound
            WatchPreferenceFoot(stringResource(if (round) R.string.watch_controls_volume_help_round else R.string.watch_controls_volume_help_square))
        }
        rows.textContent("local-list-title") { WatchSectionTitle(stringResource(R.string.watch_settings_local_list)) }
        rows.control("compact-title") {
            WatchSwitchRow(stringResource(R.string.appearance_compact_title), options.compactPlaybackTitle, editable) {
                if (model.changeAppearance(options.copy(compactPlaybackTitle = it))) model.saveAppearance()
            }
        }
        rows.control("lyrics-bright") {
            WatchSwitchRow(stringResource(R.string.appearance_lyrics_bright), options.lyricsKeepBright, editable) {
                if (model.changeAppearance(options.copy(lyricsKeepBright = it))) model.saveAppearance()
            }
        }
        rows.textContent("compact-help") { WatchPreferenceFoot(stringResource(R.string.watch_controls_compact_title_help)) }
        rows.control("dynamic-blur") {
            WatchSwitchRow(stringResource(R.string.appearance_dynamic_blur), options.dynamicBlurEnabled, editable) {
                if (model.changeAppearance(options.copy(dynamicBlurEnabled = it))) model.saveAppearance()
            }
        }
        rows.control("scale-navigation") {
            WatchNavigationRow(stringResource(R.string.watch_appearance_ui_scale_title), WatchGlyph.SETTINGS,
                enabled = enabled, detail = stringResource(R.string.watch_appearance_ui_scale_saved, options.scalePercent), onClick = onOpen)
        }
        state.appearanceIssue?.let { issue ->
            rows.textContent("issue") { WatchPreferenceFoot(stringResource(appearanceIssueMessage(issue)), error = true) }
            rows.control("retry-read") {
                WatchActionRow(stringResource(R.string.appearance_retry_read), !state.busy && state.foreground, onClick = { model.retryRead() })
            }
        }
        if (state.appearance.settings != null && state.appearanceBaseRevision != state.appearance.settings.revision) {
            rows.textContent("conflict") { WatchPreferenceFoot(stringResource(R.string.appearance_options_conflict_help), error = true) }
            rows.control("review") {
                WatchActionRow(stringResource(R.string.appearance_review_changes), state.editable, onClick = { model.reviewAppearanceDraft() })
            }
        }
        return rows.entries
    }
    val options = state.appearance.settings?.options
    rows.textContent("title") { WatchSectionTitle(stringResource(R.string.watch_settings_playback_display)) }
    rows.control("volume-navigation") {
        WatchNavigationRow(if (options == null) stringResource(R.string.appearance_show_volume_button)
            else stringResource(R.string.appearance_current_volume_button,
                stringResource(if (options.showVolumeButton) R.string.appearance_on else R.string.appearance_off)),
            WatchGlyph.VOLUME, enabled = enabled, onClick = onOpen)
    }
    rows.textContent("volume-help") { WatchText(stringResource(R.string.appearance_volume_button_help)) }
    rows.control("compact-navigation") {
        WatchNavigationRow(if (options == null) stringResource(R.string.appearance_compact_title)
            else stringResource(R.string.appearance_current_compact,
                stringResource(if (options.compactPlaybackTitle) R.string.appearance_on else R.string.appearance_off)),
            WatchGlyph.MUSIC, enabled = enabled, onClick = onOpen)
    }
    rows.textContent("compact-help") { WatchText(stringResource(R.string.appearance_compact_title_help)) }
    rows.control("lyrics-navigation") {
        WatchNavigationRow(if (options == null) stringResource(R.string.appearance_lyrics_bright)
            else stringResource(R.string.appearance_current_bright,
                stringResource(if (options.lyricsKeepBright) R.string.appearance_on else R.string.appearance_off)),
            WatchGlyph.LYRICS, enabled = enabled, onClick = onOpen)
    }
    if (options == null) rows.textContent("saved-unavailable") { WatchText(stringResource(R.string.appearance_saved_unavailable)) }
    return rows.entries
}

@Composable
private fun AppearanceRows.currentValues(state: AppearanceEditorState) {
    text("current-values-title", stringResource(R.string.appearance_current_values), primary = true)
    currentThemeValue(state)
    val appearance = state.appearance.settings?.options
    if (appearance == null) text("current-appearance-unavailable", stringResource(R.string.appearance_saved_unavailable))
    else {
        text("current-layout", stringResource(R.string.appearance_current_layout, appearance.scalePercent,
            appearance.horizontalMarginDp, appearance.verticalMarginDp))
        text("current-compact", stringResource(R.string.appearance_current_compact,
            stringResource(if (appearance.compactPlaybackTitle) R.string.appearance_on else R.string.appearance_off)))
        text("current-bright", stringResource(R.string.appearance_current_bright,
            stringResource(if (appearance.lyricsKeepBright) R.string.appearance_on else R.string.appearance_off)))
        text("current-volume", stringResource(R.string.appearance_current_volume_button,
            stringResource(if (appearance.showVolumeButton) R.string.appearance_on else R.string.appearance_off)))
        text("current-language", stringResource(R.string.appearance_current_language, stringResource(languageLabel(appearance.language))))
    }
    val background = state.background.settings?.options
    if (background == null) text("current-background-unavailable", stringResource(R.string.appearance_saved_unavailable))
    else text("current-background", stringResource(R.string.appearance_current_background, stringResource(backgroundModeLabel(background.mode)),
        background.blurLevel, background.darkMaskPercent))
}

@Composable
private fun AppearanceRows.currentThemeValue(state: AppearanceEditorState) {
    val selected = state.theme.selected
    if (selected != null && state.theme.revision != null) {
        val name = when (selected) {
            is ThemeChoice.Builtin -> stringResource(if (selected.theme == BuiltinTheme.DARK)
                R.string.appearance_theme_dark else R.string.appearance_theme_light)
            is ThemeChoice.Installed -> state.theme.installed.firstOrNull { it.ref == selected.ref }?.displayName
                ?: stringResource(R.string.appearance_theme_missing)
        }
        text("saved-theme", stringResource(R.string.appearance_saved_theme, name))
    }
    if (selected == null || state.theme.revision == null || selected != state.theme.effective)
        text("fallback-theme", stringResource(R.string.appearance_fallback_theme, state.theme.effectiveManifest.displayName))
}

@Composable
private fun AppearanceRows.themeSettings(state: AppearanceEditorState, model: AppearanceViewModel, onLaunchPicker: (AppearancePickerTicket) -> Unit) {
    title("themes-title", stringResource(R.string.appearance_themes))
    text("theme-preview-help", stringResource(R.string.appearance_theme_preview_help))
    if (state.needsThemeSelection && !state.busy) text("theme-reselect", stringResource(R.string.appearance_theme_reselect), error = true)
    val chosen = state.themePreview?.installedChoice ?: state.theme.selected
    choice("theme-dark", "theme-selection", stringResource(R.string.appearance_theme_dark),
        chosen == ThemeChoice.Builtin(BuiltinTheme.DARK), state.editable) {
        model.previewTheme(ThemeChoice.Builtin(BuiltinTheme.DARK))
    }
    choice("theme-light", "theme-selection", stringResource(R.string.appearance_theme_light),
        chosen == ThemeChoice.Builtin(BuiltinTheme.LIGHT), state.editable) {
        model.previewTheme(ThemeChoice.Builtin(BuiltinTheme.LIGHT))
    }
    state.theme.installed.forEach { installed ->
        val selection = ThemeChoice.Installed(installed.ref)
        choice("theme:${installed.ref.installationId}", "theme-selection", installed.displayName,
            chosen == selection, state.editable) { model.previewTheme(selection) }
    }
    action("import-theme", stringResource(R.string.appearance_import_theme), state.editable) {
        model.requestPicker(AppearancePicker.THEME)?.let(onLaunchPicker)
    }
    state.theme.previous?.let { previous ->
        action("previous-theme", stringResource(R.string.appearance_previous_theme), state.editable) { model.previewTheme(previous) }
    }
    state.themePreview?.let { candidate ->
        text("candidate-theme", stringResource(R.string.appearance_candidate_theme, candidate.manifest.displayName), primary = true)
        text("theme-author", stringResource(R.string.appearance_theme_author, candidate.manifest.author))
        themeLicenses(candidate)
        if (candidate.sameIdInstallations.isNotEmpty()) {
            text("replacement-help", stringResource(R.string.appearance_replacement_help), primary = true)
            candidate.sameIdInstallations.forEach { ref ->
                val name = state.theme.installed.firstOrNull { it.ref == ref }?.displayName ?: ref.themeId
                choice("replacement:${ref.installationId}", "theme-replacement",
                    stringResource(R.string.appearance_replace_theme, name), state.replacement == ref, state.editable) {
                    model.chooseReplacement(ref)
                }
            }
        }
        if (candidate.manifest.fonts.isNotEmpty()) {
            text("font-help", stringResource(R.string.appearance_theme_font_help))
            check("font-license", stringResource(R.string.lyrics_font_license_acknowledgment), state.fontLicenseAccepted, state.editable,
                onChange = { model.acknowledgeFontLicense(it) })
        }
        if (candidate.expectedRevision != state.theme.revision) text("theme-changed", stringResource(R.string.appearance_theme_changed), error = true)
        action("apply-theme", stringResource(R.string.appearance_apply_theme), state.canApplyTheme, primary = true) { model.applyTheme() }
    }
}

/** Only one resource notice is laid out at a time; a package cannot compose 64 long licenses. */
@Composable
private fun AppearanceRows.themeLicenses(preview: ThemePreview) {
    var expanded by remember(preview.token) { mutableStateOf(false) }
    var index by remember(preview.token) { mutableIntStateOf(-1) }
    action("licenses-toggle", stringResource(if (expanded) R.string.appearance_hide_licenses else R.string.appearance_show_licenses)) { expanded = !expanded }
    if (!expanded) return
    val resources = preview.manifest.resources
    val resource = resources.getOrNull(index)
    stepper("license-selection", stringResource(R.string.appearance_license),
        resource?.id ?: stringResource(R.string.appearance_package_license), enabled = true,
        canDecrease = index >= 0, canIncrease = index < resources.lastIndex,
        onDecrease = { index = (index - 1).coerceAtLeast(-1) },
        onIncrease = { index = (index + 1).coerceAtMost(resources.lastIndex) },
        decreaseLabel = stringResource(R.string.appearance_previous_notice), increaseLabel = stringResource(R.string.appearance_next_notice))
    val notice = resource?.license ?: preview.manifest.license
    text("license-name", notice.name, primary = true)
    text("license-text", notice.text)
}

@Composable
private fun AppearanceRows.backgroundSettings(state: AppearanceEditorState, model: AppearanceViewModel, onLaunchPicker: (AppearancePickerTicket) -> Unit) {
    title("background-title", stringResource(R.string.appearance_background))
    text("background-help", stringResource(R.string.appearance_background_help))
    if (state.needsImageSelection && !state.busy) text("image-reselect", stringResource(R.string.appearance_image_reselect), error = true)
    val options = state.draftBackground
    backgroundParameters(state, model)
    ThemeBackgroundMode.entries.forEach { mode ->
        choice("background-mode:${mode.name}", "background-mode", stringResource(backgroundModeLabel(mode)),
            options.mode == mode, state.editable) {
            model.changeBackground(options.copy(mode = mode))
        }
    }
    if (options.mode == ThemeBackgroundMode.CUSTOM_IMAGE) {
        action("select-image", stringResource(R.string.appearance_select_image), state.editable) {
            model.requestPicker(AppearancePicker.IMAGE)?.let(onLaunchPicker)
        }
        if (options.customImage == null) text("image-required", stringResource(R.string.appearance_image_required))
        else {
            state.imagePreview?.let { text("image-preview-name", stringResource(R.string.appearance_image_preview_name, it.displayName)) }
            text("crop-help", stringResource(R.string.appearance_crop_help))
            stepper("crop-zoom", stringResource(R.string.appearance_crop_zoom),
                stringResource(R.string.appearance_percent, (options.crop.zoom * 100).roundToInt()), state.editable,
                options.crop.zoom > 1f, options.crop.zoom < 4f,
                onDecrease = { model.changeCrop(options.crop.copy(zoom = (options.crop.zoom - 0.25f).coerceAtLeast(1f))) },
                onIncrease = { model.changeCrop(options.crop.copy(zoom = (options.crop.zoom + 0.25f).coerceAtMost(4f))) })
            stepper("crop-horizontal", stringResource(R.string.appearance_crop_horizontal),
                stringResource(R.string.appearance_percent, (options.crop.horizontal * 100).roundToInt()), state.editable,
                options.crop.horizontal > 0f, options.crop.horizontal < 1f,
                onDecrease = { model.changeCrop(options.crop.copy(horizontal = (options.crop.horizontal - 0.1f).coerceAtLeast(0f))) },
                onIncrease = { model.changeCrop(options.crop.copy(horizontal = (options.crop.horizontal + 0.1f).coerceAtMost(1f))) })
            stepper("crop-vertical", stringResource(R.string.appearance_crop_vertical),
                stringResource(R.string.appearance_percent, (options.crop.vertical * 100).roundToInt()), state.editable,
                options.crop.vertical > 0f, options.crop.vertical < 1f,
                onDecrease = { model.changeCrop(options.crop.copy(vertical = (options.crop.vertical - 0.1f).coerceAtLeast(0f))) },
                onIncrease = { model.changeCrop(options.crop.copy(vertical = (options.crop.vertical + 0.1f).coerceAtMost(1f))) })
        }
    }
    if (state.background.settings != null && state.backgroundBaseRevision != state.background.settings.revision) {
        text("background-conflict", stringResource(R.string.appearance_background_conflict_help), error = true)
        action("background-review", stringResource(R.string.appearance_review_changes), state.editable) { model.reviewBackgroundDraft() }
    }
    action("background-defaults", stringResource(R.string.appearance_background_defaults), state.editable) { model.resetBackgroundDraft() }
    action("save-background", stringResource(R.string.appearance_save_background), state.canSaveBackground, primary = true) { model.saveBackground() }
    section("cover-information", stringResource(R.string.appearance_cover_information))
    val appearance = state.draftAppearance
    switch("shrink-paused", stringResource(R.string.appearance_shrink_paused), appearance.shrinkPaused, state.editable,
        onChange = { if (model.changeAppearance(appearance.copy(shrinkPaused = it))) model.saveAppearance() })
    switch("show-artist", stringResource(R.string.appearance_show_artist), appearance.showArtist, state.editable,
        onChange = { if (model.changeAppearance(appearance.copy(showArtist = it))) model.saveAppearance() })
    switch("queue-after-lyrics", stringResource(R.string.appearance_queue_after_lyrics), appearance.queueAfterLyrics, state.editable,
        onChange = { if (model.changeAppearance(appearance.copy(queueAfterLyrics = it))) model.saveAppearance() })
    text("cover-information-help", stringResource(R.string.appearance_cover_information_help))
    if (state.appearance.settings != null && state.appearanceBaseRevision != state.appearance.settings.revision) {
        text("appearance-conflict", stringResource(R.string.appearance_options_conflict_help), error = true)
        action("appearance-review", stringResource(R.string.appearance_review_changes), state.editable) { model.reviewAppearanceDraft() }
    }
    action("save-options", stringResource(R.string.appearance_save_options), state.canSaveAppearance, primary = true) { model.saveAppearance() }
}

@Composable
private fun AppearanceRows.backgroundParameters(state: AppearanceEditorState, model: AppearanceViewModel) {
    val options = state.draftBackground
    if (options.supportsBlur) {
        stepper("background-blur", stringResource(R.string.appearance_blur),
            stringResource(R.string.appearance_blur_level, options.blurLevel, PlaybackBackgroundLimits.BLUR_MAX), state.editable,
            options.blurLevel > 0, options.blurLevel < PlaybackBackgroundLimits.BLUR_MAX,
            onDecrease = { model.changeBackground(options.copy(blurLevel = options.blurLevel - 1)) },
            onIncrease = { model.changeBackground(options.copy(blurLevel = options.blurLevel + 1)) })
    } else text("blur-unavailable", stringResource(R.string.appearance_blur_unavailable))
    stepper("dark-mask", stringResource(R.string.appearance_dark_mask),
        stringResource(R.string.appearance_percent, options.darkMaskPercent), state.editable,
        options.darkMaskPercent > 0, options.darkMaskPercent < 100,
        onDecrease = { model.changeBackground(options.copy(darkMaskPercent = (options.darkMaskPercent - 5).coerceAtLeast(0))) },
        onIncrease = { model.changeBackground(options.copy(darkMaskPercent = (options.darkMaskPercent + 5).coerceAtMost(100))) })
    text("mask-help", stringResource(R.string.appearance_mask_help))
    slider("saturation", stringResource(R.string.appearance_saturation),
        stringResource(R.string.appearance_percent, options.saturationPercent), options.saturationPercent.toFloat(),
        50f..150f, 1f, state.editable && options.supportsSaturation,
        onValueChange = { model.changeBackground(options.copy(saturationPercent = it.roundToInt().coerceIn(50, 150))) },
        // 统一保存确认整份草稿；结束滑动不顺带提交未确认的图片。
        onValueChangeFinished = {})
    if (!options.supportsSaturation) text("saturation-unavailable", stringResource(R.string.appearance_saturation_unavailable))
}

@Composable
private fun AppearanceRows.layoutSettings(state: AppearanceEditorState, model: AppearanceViewModel, onOpenScreenShape: () -> Unit, onOpenLanguagePicker: () -> Unit) {
    title("layout-title", stringResource(R.string.appearance_layout))
    val options = state.draftAppearance
    static("interface-scale-slider") { WatchInterfaceScaleSlider(state, model) }
    control("interface-scale-reset") { WatchInterfaceScaleReset(state, model) }
    switch("edge-scaling", stringResource(R.string.appearance_edge_scaling), options.edgeScalingEnabled, state.editable,
        onChange = { if (model.changeAppearance(options.copy(edgeScalingEnabled = it))) model.saveAppearance() })
    playbackDisplaySettings(state, model)
    slider("margin-horizontal", stringResource(R.string.appearance_margin_horizontal), stringResource(R.string.appearance_dp, options.horizontalMarginDp),
        options.horizontalMarginDp.toFloat(), 0f..24f, 2f, state.editable,
        onValueChange = { model.changeAppearance(model.state.value.draftAppearance.copy(horizontalMarginDp = it.roundToInt())) },
        onValueChangeFinished = { model.saveAppearance() })
    slider("margin-vertical", stringResource(R.string.appearance_margin_vertical), stringResource(R.string.appearance_dp, options.verticalMarginDp),
        options.verticalMarginDp.toFloat(), 0f..24f, 2f, state.editable,
        onValueChange = { model.changeAppearance(model.state.value.draftAppearance.copy(verticalMarginDp = it.roundToInt())) },
        onValueChangeFinished = { model.saveAppearance() })
    text("margin-help", stringResource(R.string.appearance_margin_help))
    navigation("language", stringResource(R.string.appearance_language), WatchGlyph.INFO,
        enabled = state.editable, detail = stringResource(languageLabel(options.language)), onClick = onOpenLanguagePicker)
    if (state.appearance.settings != null && state.appearanceBaseRevision != state.appearance.settings.revision) {
        text("appearance-conflict", stringResource(R.string.appearance_options_conflict_help), error = true)
        action("appearance-review", stringResource(R.string.appearance_review_changes), state.editable) { model.reviewAppearanceDraft() }
    }
    action("appearance-defaults", stringResource(R.string.appearance_options_defaults), state.editable) { model.resetAppearanceDraft() }
    action("save-options", stringResource(R.string.appearance_save_options), state.canSaveAppearance, primary = true) { model.saveAppearance() }
    action("screen-shape", stringResource(R.string.appearance_screen_shape), !state.busy && state.picker == null, onClick = onOpenScreenShape)
    text("shape-help", stringResource(R.string.appearance_shape_help))
}

@Composable
private fun AppearanceRows.playbackDisplaySettings(state: AppearanceEditorState, model: AppearanceViewModel) {
    val options = state.draftAppearance
    switch("dynamic-blur", stringResource(R.string.appearance_dynamic_blur), options.dynamicBlurEnabled, state.editable,
        onChange = { if (model.changeAppearance(options.copy(dynamicBlurEnabled = it))) model.saveAppearance() })
    switch("show-volume-button", stringResource(R.string.appearance_show_volume_button), options.showVolumeButton, state.editable,
        onChange = { if (model.changeAppearance(options.copy(showVolumeButton = it))) model.saveAppearance() })
    text("volume-button-help", stringResource(R.string.appearance_volume_button_help))
    switch("compact-title", stringResource(R.string.appearance_compact_title), options.compactPlaybackTitle, state.editable,
        onChange = { if (model.changeAppearance(options.copy(compactPlaybackTitle = it))) model.saveAppearance() })
    text("compact-title-help", stringResource(R.string.appearance_compact_title_help))
    switch("lyrics-bright", stringResource(R.string.appearance_lyrics_bright), options.lyricsKeepBright, state.editable,
        onChange = { if (model.changeAppearance(options.copy(lyricsKeepBright = it))) model.saveAppearance() })
    text("lyrics-bright-help", stringResource(R.string.appearance_lyrics_bright_help))
}

private fun backgroundModeLabel(mode: ThemeBackgroundMode): Int = when (mode) {
    ThemeBackgroundMode.DEFAULT -> R.string.appearance_background_default
    ThemeBackgroundMode.BLACK -> R.string.appearance_background_black
    ThemeBackgroundMode.COVER_BLUR -> R.string.appearance_background_cover
    ThemeBackgroundMode.FLUID -> R.string.appearance_background_fluid
    ThemeBackgroundMode.CUSTOM_IMAGE -> R.string.appearance_background_image
}

private fun languageLabel(language: AppLanguage): Int = when (language) {
    AppLanguage.SYSTEM -> R.string.appearance_language_system
    AppLanguage.SIMPLIFIED_CHINESE -> R.string.appearance_language_chinese
    AppLanguage.ENGLISH -> R.string.appearance_language_english
}

internal fun appearanceIssueMessage(issue: AppearanceIssue): Int = when (issue) {
    AppearanceIssue.BUSY -> R.string.backup_storage_busy
    AppearanceIssue.INVALID_SETTINGS -> R.string.appearance_invalid_settings
    AppearanceIssue.NEWER_SCHEMA -> R.string.appearance_newer_schema
    AppearanceIssue.SETTINGS_TOO_LARGE -> R.string.appearance_settings_too_large
    AppearanceIssue.UNRECOVERABLE_SETTINGS -> R.string.appearance_unrecoverable_settings
    AppearanceIssue.STORAGE_UNAVAILABLE -> R.string.appearance_storage_failed
    AppearanceIssue.REVISION_EXHAUSTED -> R.string.appearance_revision_exhausted
    AppearanceIssue.CONFLICT -> R.string.appearance_options_conflict_help
}

private fun backgroundIssueMessage(issue: PlaybackBackgroundIssue): Int = when (issue) {
    PlaybackBackgroundIssue.BUSY -> R.string.appearance_resource_busy
    PlaybackBackgroundIssue.INVALID_INPUT, PlaybackBackgroundIssue.INVALID_IMAGE -> R.string.appearance_invalid_image
    PlaybackBackgroundIssue.NO_IMAGE -> R.string.appearance_image_required
    PlaybackBackgroundIssue.PERMISSION_DENIED -> R.string.appearance_permission_denied
    PlaybackBackgroundIssue.SOURCE_UNAVAILABLE -> R.string.appearance_source_unavailable
    PlaybackBackgroundIssue.IMAGE_TOO_LARGE -> R.string.appearance_image_too_large
    PlaybackBackgroundIssue.LOW_MEMORY -> R.string.appearance_low_memory
    PlaybackBackgroundIssue.INPUT_CLOSE_FAILED -> R.string.appearance_input_close_failed
    PlaybackBackgroundIssue.STORAGE_FULL -> R.string.appearance_storage_full
    PlaybackBackgroundIssue.STORAGE_UNAVAILABLE, PlaybackBackgroundIssue.SAVE_FAILED -> R.string.appearance_storage_failed
    PlaybackBackgroundIssue.INTEGRITY_FAILED -> R.string.appearance_integrity_failed
    PlaybackBackgroundIssue.PREVIEW_NOT_FOUND -> R.string.appearance_preview_expired
    PlaybackBackgroundIssue.SETTINGS_CONFLICT, PlaybackBackgroundIssue.OPERATION_CONFLICT -> R.string.appearance_background_conflict_help
    PlaybackBackgroundIssue.RECOVERY_REQUIRED, PlaybackBackgroundIssue.CLEANUP_REQUIRED -> R.string.appearance_cleanup_required
}

internal fun themeIssueMessage(issue: ThemeIssue): Int = when (issue) {
    ThemeIssue.BUSY -> R.string.appearance_resource_busy
    ThemeIssue.PERMISSION_DENIED -> R.string.appearance_permission_denied
    ThemeIssue.SOURCE_UNAVAILABLE -> R.string.appearance_source_unavailable
    ThemeIssue.INPUT_CLOSE_FAILED -> R.string.appearance_input_close_failed
    ThemeIssue.PACKAGE_TOO_LARGE, ThemeIssue.EXPANDED_TOO_LARGE, ThemeIssue.EXPANSION_RATIO, ThemeIssue.TOO_MANY_RESOURCES,
    ThemeIssue.IMAGE_TOO_LARGE, ThemeIssue.STORAGE_QUOTA_EXCEEDED -> R.string.appearance_theme_too_large
    ThemeIssue.UNSUPPORTED_ARCHIVE, ThemeIssue.UNSUPPORTED_SCHEMA, ThemeIssue.UNSUPPORTED_FIELD, ThemeIssue.UNSUPPORTED_RESOURCE -> R.string.appearance_theme_unsupported
    ThemeIssue.INVALID_INPUT, ThemeIssue.INVALID_ARCHIVE, ThemeIssue.INVALID_PATH, ThemeIssue.DUPLICATE_PATH,
    ThemeIssue.LINK_OR_SPECIAL_FILE, ThemeIssue.MALFORMED_MANIFEST, ThemeIssue.MISSING_RESOURCE, ThemeIssue.UNDECLARED_RESOURCE,
    ThemeIssue.INVALID_IMAGE, ThemeIssue.INVALID_ICON, ThemeIssue.INVALID_FONT -> R.string.appearance_theme_invalid
    ThemeIssue.INTEGRITY_FAILED -> R.string.appearance_integrity_failed
    ThemeIssue.FONT_BUDGET_UNAVAILABLE -> R.string.appearance_font_budget_unavailable
    ThemeIssue.FONT_QUOTA_EXCEEDED -> R.string.appearance_font_quota
    ThemeIssue.FONT_LICENSE_ACKNOWLEDGMENT_REQUIRED -> R.string.lyrics_font_license_required
    ThemeIssue.UNREADABLE_PALETTE -> R.string.appearance_palette_unreadable
    ThemeIssue.LOW_MEMORY -> R.string.appearance_low_memory
    ThemeIssue.STORAGE_FULL -> R.string.appearance_storage_full
    ThemeIssue.STORAGE_UNAVAILABLE, ThemeIssue.SAVE_FAILED -> R.string.appearance_storage_failed
    ThemeIssue.CORRUPT_STORAGE, ThemeIssue.RECOVERY_REQUIRED, ThemeIssue.CLEANUP_REQUIRED -> R.string.appearance_cleanup_required
    ThemeIssue.PREVIEW_NOT_FOUND -> R.string.appearance_preview_expired
    ThemeIssue.THEME_NOT_FOUND -> R.string.appearance_theme_missing
    ThemeIssue.THEME_ID_CONFLICT -> R.string.appearance_replacement_help
    ThemeIssue.REVISION_CONFLICT, ThemeIssue.OPERATION_CONFLICT -> R.string.appearance_theme_changed
    ThemeIssue.IN_USE -> R.string.appearance_theme_in_use
}
