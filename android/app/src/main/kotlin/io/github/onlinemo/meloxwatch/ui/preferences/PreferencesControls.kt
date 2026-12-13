package io.github.onlinemo.meloxwatch.ui.preferences

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesFailure
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesField
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesRecoveryReason
import io.github.onlinemo.meloxwatch.data.preferences.PreferencesState
import io.github.onlinemo.meloxwatch.model.ArtworkReadPath
import io.github.onlinemo.meloxwatch.model.LibraryLayout
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import io.github.onlinemo.meloxwatch.model.PlaybackPreferenceLimits
import io.github.onlinemo.meloxwatch.model.ProgressGestureMode
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.model.RotaryOrientation
import io.github.onlinemo.meloxwatch.model.ScreenShape
import io.github.onlinemo.meloxwatch.model.SongTapPolicy
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchContentRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchGlyph
import io.github.onlinemo.meloxwatch.ui.watch.WatchSymbol
import io.github.onlinemo.meloxwatch.ui.watch.watchIconSize
import io.github.onlinemo.meloxwatch.ui.watch.watchSpacing
import io.github.onlinemo.meloxwatch.ui.themes.LocalWatchThemeColors
import io.github.onlinemo.meloxwatch.ui.watch.WatchChoiceRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchSwitchRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchText
import io.github.onlinemo.meloxwatch.ui.watch.WatchPreferenceFoot
import io.github.onlinemo.meloxwatch.ui.watch.WatchSectionTitle
import io.github.onlinemo.meloxwatch.ui.watch.WatchSettingSlider
import io.github.onlinemo.meloxwatch.ui.watch.WatchStaticListItem
import io.github.onlinemo.meloxwatch.ui.watch.WatchTextListItem
import kotlin.math.roundToInt

internal enum class PreferencesSection { OVERVIEW, GENERAL, AUDIO, PLAYBACK, CONTROLS, APPEARANCE, LIBRARY }

/** Each setting is a real scrolling row; persistence and recovery keep the existing editor owner. */
internal fun LazyListScope.watchPreferencesControls(
    state: PreferencesEditorState,
    viewModel: PreferencesViewModel,
    onCancel: () -> Unit,
    section: PreferencesSection,
    onBluetoothLyrics: () -> Unit = {},
    controlsBehaviorEntries: LazyListScope.() -> Unit = {},
    appearanceProgressPresentedNow: () -> Boolean = { false },
) {
    val prefix = "preferences:${section.name}"
    val needsRecovery = state.failure != null || state.hasConflict || state.storage !is PreferencesState.Ready ||
        (state.storage as? PreferencesState.Ready)?.recovery != null
    if (needsRecovery || state.isSaving) item(key = "$prefix:status", contentType = WatchStaticListItem) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            StorageStatus(state) {
                if (section != PreferencesSection.APPEARANCE || appearanceProgressPresentedNow()) viewModel.retryRead()
            }
            EditorStatus(state) {
                if (section != PreferencesSection.APPEARANCE || appearanceProgressPresentedNow()) viewModel.reloadCurrentValues()
            }
        }
    }
    val draft = state.draft
    if (!state.isEditing || draft == null) return
    val enabled = state.canEdit
    val picker = state.picker
    if (picker != null) {
        preferencesPickerContent(state, viewModel, picker)
        return
    }
    when (section) {
        PreferencesSection.GENERAL -> Unit
        PreferencesSection.LIBRARY -> {
            preferenceSection("$prefix:display-title", R.string.native_settings_display_artwork)
            item(key = "$prefix:layout") { PreferencePickerRow(PreferencesPicker.LIBRARY_LAYOUT,
                stringResource(if (draft.libraryLayout == LibraryLayout.LIST) R.string.library_list else R.string.library_grid), enabled, viewModel) }
            item(key = "$prefix:artwork") { PreferencePickerRow(PreferencesPicker.ARTWORK_PATH,
                stringResource(if (draft.artworkReadPath == ArtworkReadPath.SYSTEM_THUMBNAIL) R.string.library_artwork_system else R.string.library_artwork_local), enabled, viewModel) }
        }
        PreferencesSection.PLAYBACK -> {
            preferenceSection("$prefix:local", R.string.watch_settings_local_files)
            item(key = "$prefix:position") { PreferenceToggle(stringResource(R.string.prefs_restore_position), draft.restorePosition, enabled) {
                viewModel.setRestorePosition(it)
                viewModel.saveDraft()
            } }
            preferenceFoot("$prefix:position-help", R.string.prefs_restore_position_scope)
            preferenceSection("$prefix:system-title", R.string.native_settings_system_control)
            item(key = "$prefix:buttons") { PreferenceToggle(stringResource(R.string.native_settings_media_buttons), draft.mediaButtonsEnabled, enabled) {
                viewModel.setMediaButtonsEnabled(it)
                viewModel.saveDraft()
            } }
            item(key = "$prefix:focus") { PreferenceToggle(stringResource(R.string.native_settings_audio_focus), draft.audioFocusManagement, enabled) {
                viewModel.setAudioFocusManagement(it)
                viewModel.saveDraft()
            } }
            item(key = "$prefix:tap") { PreferencePickerRow(PreferencesPicker.SONG_TAP, tapPolicyLabel(draft.songTapPolicy), enabled, viewModel) }
            item(key = "$prefix:sleep") { PreferenceToggle(stringResource(R.string.native_settings_timer_summary), draft.controls.sleepTimerSummary, enabled) {
                viewModel.setSleepTimerSummary(it)
                viewModel.saveDraft()
            } }
            item(key = "$prefix:bluetooth-lyrics") { PreferenceButton(stringResource(R.string.bluetooth_lyrics_title), onClick = onBluetoothLyrics) }
        }
        PreferencesSection.AUDIO -> {
            item(key = "$prefix:backend") { PreferencePickerRow(PreferencesPicker.BACKEND, backendLabel(draft.playbackBackend), enabled, viewModel) }
            preferenceFoot("$prefix:backend-help", R.string.prefs_backend_scope)
            item(key = "$prefix:speed", contentType = WatchStaticListItem) {
                WatchSettingSlider(stringResource(R.string.prefs_playback_speed), stringResource(R.string.watch_settings_speed_format, draft.playbackSpeedTenths / 10f),
                    draft.playbackSpeedTenths.toFloat(), PlaybackPreferenceLimits.MIN_SPEED_TENTHS.toFloat()..PlaybackPreferenceLimits.MAX_SPEED_TENTHS.toFloat(),
                    1f, enabled, onValueChange = { viewModel.setPlaybackSpeedTenths(it.roundToInt()) }, onValueChangeFinished = { viewModel.saveDraft() })
            }
            item(key = "$prefix:gapless") { PreferenceToggle(stringResource(R.string.prefs_gapless), draft.gaplessPlayback, enabled) {
                viewModel.setGaplessPlayback(it)
                viewModel.saveDraft()
            } }
        }
        PreferencesSection.APPEARANCE -> {
            preferenceSection("$prefix:progress-title", R.string.native_settings_progress)
            item(key = "$prefix:progress") {
                PreferenceToggle(stringResource(R.string.native_settings_show_progress), draft.controls.showMainProgress,
                    enabled && appearanceProgressPresentedNow()) {
                    if (appearanceProgressPresentedNow() && viewModel.uiState.value.canEdit) {
                        viewModel.setMainProgressVisible(it)
                        viewModel.saveDraft()
                    }
                }
            }
        }
        PreferencesSection.CONTROLS -> {
            preferenceSection("$prefix:crown-title", R.string.watch_crown_profile_title)
            item(key = "$prefix:has-crown") {
                PreferenceToggle(stringResource(R.string.watch_crown_profile_setting), draft.hasCrown == true, enabled) {
                    viewModel.setHasCrown(it)
                    viewModel.saveDraft()
                }
            }
            preferenceSection("$prefix:progress-title", R.string.native_settings_progress)
            item(key = "$prefix:gesture") { PreferencePickerRow(PreferencesPicker.PROGRESS_GESTURE, progressGestureLabel(draft.controls.progressGesture), enabled, viewModel) }
            preferenceSection("$prefix:rotary-title", R.string.native_settings_rotary)
            item(key = "$prefix:rotary") { PreferenceToggle(stringResource(R.string.native_settings_rotary_enabled), draft.controls.rotaryEnabled, enabled) {
                viewModel.setRotaryEnabled(it)
                viewModel.saveDraft()
            } }
            item(key = "$prefix:rotary-action") { PreferencePickerRow(PreferencesPicker.ROTARY_ACTION, rotaryActionLabel(draft.controls.rotaryAction), enabled && draft.controls.rotaryEnabled, viewModel) }
            item(key = "$prefix:direction") { PreferencePickerRow(PreferencesPicker.ROTARY_DIRECTION, rotaryOrientationLabel(draft.controls.rotaryOrientation), enabled && draft.controls.rotaryEnabled, viewModel) }
            item(key = "$prefix:rotary-haptics") { PreferenceToggle(stringResource(R.string.native_settings_rotary_haptics), draft.controls.rotaryHaptics, enabled && draft.controls.rotaryEnabled) {
                viewModel.setRotaryHaptics(it)
                viewModel.saveDraft()
            } }
            controlsBehaviorEntries()
        }
        PreferencesSection.OVERVIEW -> Unit
    }
    if (state.failure == PreferencesFailure.IO && state.failedOperation == PreferencesEditOperation.SAVE) {
        item(key = "$prefix:retry-save") {
            PreferenceButton(stringResource(R.string.prefs_retry_save),
                enabled && (section != PreferencesSection.APPEARANCE || appearanceProgressPresentedNow()), primary = true,
                onClick = { if (section != PreferencesSection.APPEARANCE || appearanceProgressPresentedNow()) viewModel.saveDraft() })
        }
    }
}
private fun LazyListScope.preferenceSection(key: String, title: Int) {
    item(key = key, contentType = WatchTextListItem) { WatchSectionTitle(stringResource(title)) }
}

private fun LazyListScope.preferenceFoot(key: String, text: Int) {
    item(key = key, contentType = WatchTextListItem) { WatchPreferenceFoot(stringResource(text)) }
}

@Composable
private fun PreferencePickerRow(kind: PreferencesPicker, value: String, enabled: Boolean, model: PreferencesViewModel) {
    WatchContentRow(enabled = enabled, onClick = { model.openPicker(kind) }) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(watchSpacing(9.dp))) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(watchSpacing(1.dp))) {
                WatchText(preferencesPickerTitle(kind), primary = true, enabled = enabled)
                WatchText(value, enabled = enabled)
            }
            WatchSymbol(WatchGlyph.CHEVRON, LocalWatchThemeColors.current.secondary, Modifier.size(watchIconSize(12.dp)))
        }
    }
}

private fun LazyListScope.preferencesPickerContent(state: PreferencesEditorState, model: PreferencesViewModel, ticket: PreferencesPickerTicket) {
    val draft = state.draft ?: return
    fun option(key: String, selected: Boolean, title: @Composable () -> String, change: () -> Unit) {
        item(key = "picker:${ticket.kind}:$key") { PreferenceChoice(title(), selected, state.canEdit) { model.confirmPicker(ticket, change) } }
    }
    when (ticket.kind) {
        PreferencesPicker.SONG_TAP -> SongTapPolicy.entries.forEach { value -> option(value.name, draft.songTapPolicy == value,
            { tapPolicyLabel(value) }) { model.setSongTapPolicy(value) } }
        PreferencesPicker.BACKEND -> PlaybackBackendKind.entries.forEach { value -> option(value.name, draft.playbackBackend == value,
            { backendLabel(value) }) { model.setPlaybackBackend(value) } }
        PreferencesPicker.ROTARY_ACTION -> RotaryAction.entries.forEach { value -> option(value.name, draft.controls.rotaryAction == value,
            { rotaryActionLabel(value) }) { model.setRotaryAction(value) } }
        PreferencesPicker.ROTARY_DIRECTION -> RotaryOrientation.entries.forEach { value -> option(value.name, draft.controls.rotaryOrientation == value,
            { rotaryOrientationLabel(value) }) { model.setRotaryOrientation(value) } }
        PreferencesPicker.PROGRESS_GESTURE -> ProgressGestureMode.entries.forEach { value -> option(value.name, draft.controls.progressGesture == value,
            { progressGestureLabel(value) }) { model.setProgressGesture(value) } }
        PreferencesPicker.LIBRARY_LAYOUT -> LibraryLayout.entries.forEach { value -> option(value.name, draft.libraryLayout == value,
            { stringResource(if (value == LibraryLayout.LIST) R.string.library_list else R.string.library_grid) }) { model.setLibraryLayout(value) } }
        PreferencesPicker.ARTWORK_PATH -> ArtworkReadPath.entries.forEach { value -> option(value.name, draft.artworkReadPath == value,
            { stringResource(if (value == ArtworkReadPath.SYSTEM_THUMBNAIL) R.string.library_artwork_system else R.string.library_artwork_local) }) { model.setArtworkReadPath(value) } }
        PreferencesPicker.SCREEN_SHAPE -> ScreenShape.entries.forEach { value -> option(value.name, draft.screenShape == value,
            { shapeLabel(value) }) { model.setScreenShape(value) } }
    }
    if (state.failure == PreferencesFailure.IO && state.failedOperation == PreferencesEditOperation.SAVE) {
        item(key = "picker:retry-save") { PreferenceButton(stringResource(R.string.prefs_retry_save), state.canEdit, primary = true, onClick = model::saveDraft) }
    }
}

internal fun LazyListScope.watchPreferencesResetControls(state: PreferencesEditorState, model: PreferencesViewModel) {
    preferenceSection("settings:reset-section", R.string.native_settings_section)
    item(key = "settings:reset") { PreferenceButton(stringResource(if (state.confirmReset)
        R.string.native_settings_reset_confirm else R.string.native_settings_reset),
        if (state.confirmReset) state.canConfirmReset else state.canEdit, primary = state.confirmReset,
        onClick = if (state.confirmReset) model::confirmReset else model::requestReset) }
    if (state.confirmReset) {
        preferenceFoot("settings:reset-question", R.string.prefs_reset_question)
        item(key = "settings:reset-cancel") { PreferenceButton(stringResource(R.string.lyrics_settings_cancel), onClick = model::cancelReset) }
    }
}

@Composable
private fun PreferenceChoice(label: String, selected: Boolean, enabled: Boolean, onSelected: () -> Unit) {
    WatchChoiceRow(label, selected, enabled, onSelected)
}

@Composable
private fun PreferenceToggle(label: String, checked: Boolean, enabled: Boolean, onChanged: (Boolean) -> Unit) {
    WatchSwitchRow(label, checked, enabled, onChanged)
}

@Composable
private fun tapPolicyLabel(policy: SongTapPolicy): String = stringResource(when (policy) {
    SongTapPolicy.ASK -> R.string.prefs_song_tap_ask
    SongTapPolicy.INSERT_AND_PLAY -> R.string.prefs_song_tap_insert
    SongTapPolicy.REPLACE_COMPLETE_LIST -> R.string.prefs_song_tap_replace
})

@Composable
private fun backendLabel(backend: PlaybackBackendKind): String = stringResource(when (backend) {
    PlaybackBackendKind.MEDIA3 -> R.string.native_settings_backend_media3
    PlaybackBackendKind.SYSTEM_MEDIA_PLAYER -> R.string.native_settings_backend_system
})

@Composable
private fun rotaryActionLabel(action: RotaryAction): String = stringResource(when (action) {
    RotaryAction.MEDIA_VOLUME -> R.string.native_settings_rotary_volume
    RotaryAction.SEEK -> R.string.native_settings_rotary_seek
    RotaryAction.TRACK -> R.string.native_settings_rotary_track
})

@Composable
private fun rotaryOrientationLabel(orientation: RotaryOrientation): String = stringResource(when (orientation) {
    RotaryOrientation.NORMAL -> R.string.native_settings_rotary_normal
    RotaryOrientation.REVERSED -> R.string.prefs_rotary_reversed
})

@Composable
private fun progressGestureLabel(mode: ProgressGestureMode): String = stringResource(when (mode) {
    ProgressGestureMode.DRAG_TO_COMMIT -> R.string.native_settings_progress_drag
    ProgressGestureMode.TAP_TO_SEEK -> R.string.native_settings_progress_tap
})

@Composable
internal fun StorageStatus(state: PreferencesEditorState, onRetryRead: () -> Unit) {
    when (val storage = state.storage) {
        PreferencesState.Loading -> Explanation(stringResource(R.string.prefs_loading))
        is PreferencesState.Unavailable -> {
            ErrorText(stringResource(R.string.prefs_read_failure))
            PreferenceButton(
                stringResource(R.string.prefs_retry_read),
                enabled = !state.isSaving,
                onClick = onRetryRead,
            )
        }
        is PreferencesState.Ready -> {
            val recovery = storage.recovery
            if (recovery != null) {
                val fields = recoveryFields(recovery.fields)
                val message = when (recovery.reason) {
                    PreferencesRecoveryReason.CORRUPT_FILE -> stringResource(R.string.prefs_recovery_corrupt, fields)
                    PreferencesRecoveryReason.UNRECOGNIZED_SCHEMA -> stringResource(R.string.prefs_recovery_old, fields)
                    PreferencesRecoveryReason.INVALID_FIELDS -> stringResource(R.string.prefs_recovery_fields, fields)
                    PreferencesRecoveryReason.NEWER_SCHEMA -> stringResource(R.string.prefs_recovery_newer, fields)
                }
                if (storage.canWrite) Explanation(message) else ErrorText(message)
            }
        }
    }
}

@Composable
private fun EditorStatus(state: PreferencesEditorState, onReload: () -> Unit) {
    if (state.isSaving) Explanation(stringResource(R.string.prefs_saving))
    if (state.hasConflict) {
        ErrorText(stringResource(R.string.prefs_conflict))
        Explanation(stringResource(R.string.prefs_reload_scope))
    }
    val failure = state.failure
    if (failure != null) {
        val label = when (failure) {
            PreferencesFailure.IO -> if (state.failedOperation == PreferencesEditOperation.RESET) {
                R.string.prefs_reset_failure
            } else {
                R.string.prefs_save_failure
            }
            PreferencesFailure.BUSY -> R.string.backup_storage_busy
            PreferencesFailure.UNSUPPORTED_SCHEMA -> R.string.prefs_write_unsupported
            PreferencesFailure.INVALID_REVISION -> R.string.prefs_invalid_edit
            PreferencesFailure.REVISION_EXHAUSTED -> R.string.prefs_revision_exhausted
        }
        ErrorText(stringResource(label))
    }
    if (state.hasConflict || failure == PreferencesFailure.INVALID_REVISION) {
        PreferenceButton(
            stringResource(R.string.prefs_reload_current),
            enabled = state.canReload,
            onClick = onReload,
        )
    }
    val feedback = state.feedback
    if (feedback != null) {
        val label = when (feedback) {
            PreferencesEditFeedback.SAVED -> R.string.prefs_saved
            PreferencesEditFeedback.UNCHANGED -> R.string.prefs_unchanged
            PreferencesEditFeedback.DEFAULTS_RESTORED -> R.string.prefs_defaults_restored
            PreferencesEditFeedback.DEFAULTS_ALREADY_SET -> R.string.prefs_defaults_already_set
            PreferencesEditFeedback.RESET_CANCELLED -> R.string.prefs_defaults_cancelled
        }
        Explanation(stringResource(label))
    }
}

@Composable
private fun recoveryFields(fields: Set<PreferencesField>): String {
    val format = stringResource(R.string.prefs_field_format)
    val history = stringResource(R.string.prefs_field_history)
    val position = stringResource(R.string.prefs_restore_position)
    val shape = stringResource(R.string.prefs_screen_shape)
    val layout = stringResource(R.string.library_layout)
    val artwork = stringResource(R.string.library_artwork_path)
    val artworkScope = stringResource(R.string.watch_cover_refresh_scope)
    val sorts = stringResource(R.string.library_sort)
    val tapPolicy = stringResource(R.string.prefs_song_tap)
    val mediaButtons = stringResource(R.string.prefs_media_buttons)
    val audioFocus = stringResource(R.string.prefs_audio_focus)
    val backend = stringResource(R.string.prefs_playback_backend)
    val speed = stringResource(R.string.prefs_playback_speed)
    val gapless = stringResource(R.string.prefs_gapless)
    val rotary = stringResource(R.string.prefs_rotary)
    val rotaryTarget = stringResource(R.string.prefs_rotary_target)
    val rotaryDirection = stringResource(R.string.prefs_rotary_direction)
    val rotaryHaptics = stringResource(R.string.prefs_rotary_haptics)
    val mainProgress = stringResource(R.string.prefs_main_progress)
    val seekGesture = stringResource(R.string.prefs_progress_gesture)
    val sleepSummary = stringResource(R.string.prefs_sleep_summary)
    val help = stringResource(R.string.help_title)
    val bluetoothLyrics = stringResource(R.string.bluetooth_lyrics_title)
    val metadataLookup = stringResource(R.string.metadata_lookup_enabled)
    val crown = stringResource(R.string.watch_crown_profile_title)
    val separator = stringResource(R.string.prefs_field_separator)
    return PreferencesField.entries.filter { field -> field in fields }.joinToString(separator) { field ->
        when (field) {
            PreferencesField.SCHEMA_VERSION -> format
            PreferencesField.REVISION -> history
            PreferencesField.RESTORE_POSITION -> position
            PreferencesField.SCREEN_SHAPE -> shape
            PreferencesField.LIBRARY_LAYOUT -> layout
            PreferencesField.ARTWORK_READ_PATH -> artwork
            PreferencesField.COVER_REFRESH_SCOPE -> artworkScope
            PreferencesField.LIBRARY_SORTS -> sorts
            PreferencesField.SONG_TAP_POLICY -> tapPolicy
            PreferencesField.MEDIA_BUTTONS -> mediaButtons
            PreferencesField.AUDIO_FOCUS -> audioFocus
            PreferencesField.PLAYBACK_BACKEND -> backend
            PreferencesField.PLAYBACK_SPEED -> speed
            PreferencesField.GAPLESS -> gapless
            PreferencesField.ROTARY_CONTROL -> rotary
            PreferencesField.ROTARY_TARGET -> rotaryTarget
            PreferencesField.ROTARY_DIRECTION -> rotaryDirection
            PreferencesField.ROTARY_HAPTICS -> rotaryHaptics
            PreferencesField.MAIN_PROGRESS -> mainProgress
            PreferencesField.SEEK_GESTURE -> seekGesture
            PreferencesField.SLEEP_SUMMARY -> sleepSummary
            PreferencesField.HELP -> help
            PreferencesField.BLUETOOTH_LYRICS -> bluetoothLyrics
            PreferencesField.METADATA_LOOKUP -> metadataLookup
            PreferencesField.HAS_CROWN -> crown
        }
    }
}

@Composable
private fun shapeLabel(shape: ScreenShape): String = stringResource(
    when (shape) {
        ScreenShape.AUTO -> R.string.prefs_shape_auto
        ScreenShape.ROUND -> R.string.native_settings_shape_round
        ScreenShape.RECTANGULAR -> R.string.native_settings_shape_rectangular
    },
)

@Composable
private fun Explanation(text: String) {
    WatchText(text)
}

@Composable
private fun ErrorText(text: String) {
    WatchText(text, error = true)
}

@Composable
private fun PreferenceButton(
    label: String,
    enabled: Boolean = true,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    WatchActionRow(label, enabled = enabled, primary = primary, onClick = onClick)
}
