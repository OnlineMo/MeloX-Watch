package io.github.onlinemo.meloxwatch.ui.preferences

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R

enum class PreferencesPicker { SONG_TAP, BACKEND, ROTARY_ACTION, ROTARY_DIRECTION, PROGRESS_GESTURE, LIBRARY_LAYOUT, ARTWORK_PATH, SCREEN_SHAPE }

class PreferencesPickerTicket internal constructor(val kind: PreferencesPicker)

@Composable
internal fun preferencesPickerTitle(kind: PreferencesPicker): String = stringResource(when (kind) {
    PreferencesPicker.SONG_TAP -> R.string.native_settings_song_tap
    PreferencesPicker.BACKEND -> R.string.native_settings_backend
    PreferencesPicker.ROTARY_ACTION -> R.string.native_settings_rotary_action
    PreferencesPicker.ROTARY_DIRECTION -> R.string.native_settings_rotary_direction
    PreferencesPicker.PROGRESS_GESTURE -> R.string.native_settings_progress_gesture
    PreferencesPicker.LIBRARY_LAYOUT -> R.string.native_settings_library_layout
    PreferencesPicker.ARTWORK_PATH -> R.string.native_settings_artwork_path
    PreferencesPicker.SCREEN_SHAPE -> R.string.native_settings_screen_shape
})
