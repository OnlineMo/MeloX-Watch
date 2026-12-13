package io.github.onlinemo.meloxwatch.data.preferences

import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.onlinemo.meloxwatch.model.PlaybackControlsPreferences
import io.github.onlinemo.meloxwatch.model.RotaryAction
import io.github.onlinemo.meloxwatch.model.UserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPreferencesCodecTest {
    @Test fun completeSchemaSevenRetainsAllFieldsAndItsCanonicalNoChangeSaveShape() {
        val original = UserPreferences(revision = 12L, bluetoothLyricsEnabled = true, metadataLookupEnabled = true,
            controls = PlaybackControlsPreferences(rotaryEnabled = true, rotaryAction = RotaryAction.SEEK))
        val stored = PreferencesCodec.encode(original).toMutablePreferences().apply {
            this[intPreferencesKey("schema_version")] = 7
            remove(stringPreferencesKey("cover_refresh_scope"))
        }
        val decoded = PreferencesCodec.decode(stored)
        assertEquals(original, decoded.preferences)
        assertNull(decoded.recovery)
        assertTrue(decoded.canWrite)
        assertTrue(decoded.isCanonical)
        val disabled = stored.toMutablePreferences().apply {
            this[booleanPreferencesKey("rotary_enabled")] = false
        }
        assertEquals(false, PreferencesCodec.decode(disabled).preferences.controls.rotaryEnabled)
        assertEquals(disabled.asMap(), PreferencesCodec.encode(PreferencesCodec.decode(disabled).preferences)
            .toMutablePreferences().apply {
                this[intPreferencesKey("schema_version")] = 7
                remove(stringPreferencesKey("cover_refresh_scope"))
            }.asMap())
    }

    @Test fun oldNativeSchemasRecoverAPrematureTrackValueWithoutDiscardingOtherValidFields() {
        val original = UserPreferences(revision = 12L, bluetoothLyricsEnabled = true, metadataLookupEnabled = true,
            controls = PlaybackControlsPreferences(rotaryEnabled = true, rotaryAction = RotaryAction.SEEK))
        for (schema in 1..7) {
            val valid = PreferencesCodec.encode(original).toMutablePreferences().apply { this[intPreferencesKey("schema_version")] = schema }
            val baseline = PreferencesCodec.decode(valid)
            val malformed = valid.toMutablePreferences().apply {
                this[androidx.datastore.preferences.core.stringPreferencesKey("rotary_action")] = RotaryAction.TRACK.name
            }
            val storedFields = malformed.asMap().toMap()
            val decoded = PreferencesCodec.decode(malformed)
            assertEquals(baseline.preferences.copy(controls = baseline.preferences.controls.copy(rotaryAction = RotaryAction.MEDIA_VOLUME)), decoded.preferences)
            assertEquals(PreferencesRecoveryReason.INVALID_FIELDS, decoded.recovery?.reason)
            assertEquals(setOf(PreferencesField.ROTARY_TARGET), decoded.recovery?.fields)
            assertEquals(schema, decoded.recovery?.originalSchemaVersion)
            assertEquals(false, decoded.isCanonical)
            assertTrue(decoded.canWrite)
            assertEquals(storedFields, malformed.asMap())
        }
    }

    @Test fun trackWritesCurrentNativeSchemaUsingTheOriginalFieldSet() {
        val original = UserPreferences()
        assertTrue(original.controls.rotaryEnabled)
        val track = original.copy(controls = original.controls.copy(rotaryAction = RotaryAction.TRACK))
        val stored = PreferencesCodec.encode(track)
        assertEquals(UserPreferences.CURRENT_SCHEMA_VERSION, stored[intPreferencesKey("schema_version")])
        assertEquals(PreferencesCodec.encode(original).asMap().keys, stored.asMap().keys)
        assertEquals(track, PreferencesCodec.decode(stored).preferences)
    }
}
