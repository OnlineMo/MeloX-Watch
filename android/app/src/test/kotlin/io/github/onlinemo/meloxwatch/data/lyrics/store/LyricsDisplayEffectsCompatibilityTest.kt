package io.github.onlinemo.meloxwatch.data.lyrics.store

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

internal class LyricsDisplayEffectsCompatibilityTest : LyricsDisplayFileFixture() {
    @Test(timeout = 30000L)
    fun schemaOneKeepsItsBytesAndRevisionUntilAnExplicitEffectCas() = runBlocking {
        val original = LyricsDisplayPreferences(revision = 41L, textSizeSp = 26f, blockSpacingDp = 20f,
            alignment = LyricsDisplayAlignment.START, anchorFraction = 0.75f, horizontalMarginDp = 18f,
            showTranslation = false, emphasizeWords = true, legacyKeepScreenOn = true)
        val file = preferencesFile()
        writeDisplayFixture(file, legacyFixture(original))
        val before = file.readBytes()
        assertTrue(file.setLastModified(123456789000L))
        val modified = file.lastModified()
        val session = openDisplay(file)
        assertEquals(LyricsDisplayState.Ready(original, persisted = true), session.ready())
        assertEquals(LyricsDisplayEffects.LEGACY, session.ready().preferences.effects)
        assertEquals(LyricsDisplayWriteResult.Unchanged(original), session.store.save(41L, original))
        assertArrayEquals(before, file.readBytes())
        assertEquals(modified, file.lastModified())

        val requested = original.copy(effects = LyricsDisplayEffects.REFERENCE,
            focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW, windowFocusFraction = 0.25f)
        val committed = requested.copy(revision = 42L)
        assertEquals(LyricsDisplayWriteResult.Saved(committed), session.store.save(41L, requested))
        val savedBytes = file.readBytes()
        assertEquals(LyricsDisplayWriteResult.Conflict(committed),
            session.store.save(41L, requested.copy(effects = requested.effects.copy(advanceMs = 800))))
        assertEquals(LyricsDisplayWriteResult.Unchanged(committed), session.store.save(42L, committed))
        assertArrayEquals(savedBytes, file.readBytes())
        session.close()
        val reopened = openDisplay(file)
        assertEquals(LyricsDisplayState.Ready(committed, persisted = true), reopened.ready())
        assertEquals(2, reopened.backingDataStore.data.first()[intPreferencesKey("schema_version")])
    }

    @Test(timeout = 30000L)
    fun effectAndFocusEndpointsRoundTripWithoutDroppingInactiveRequests() {
        val minimum = LyricsDisplayEffects(showRomanization = false, romanizationScale = 0.45f,
            romanizationOpacity = 0.4f, wordAnimationQuality = LyricsWordAnimationQuality.STATIC,
            glowEnabled = false, glowIntensity = 0f, baseBlurIntensity = 0f, distanceBlurIntensity = 0f,
            nonFocusedDim = 0f, uniformBrowseDim = false, advanceMs = -500, currentLineScale = 1f,
            longToneThresholdMs = 300, longToneExpansion = 0f)
        val maximum = LyricsDisplayEffects(showRomanization = true, romanizationScale = 0.85f,
            romanizationOpacity = 1f, wordAnimationQuality = LyricsWordAnimationQuality.POWER_SAVING,
            glowEnabled = true, glowIntensity = 1.5f, baseBlurIntensity = 1.5f, distanceBlurIntensity = 1.5f,
            nonFocusedDim = 1f, uniformBrowseDim = true, advanceMs = 800, currentLineScale = 1.15f,
            longToneThresholdMs = 1500, longToneExpansion = 0.15f)
        for ((effects, focus) in listOf(minimum to 0.12f, maximum to 0.5f,
            LyricsDisplayEffects.REFERENCE to 0.25f)) {
            val requested = LyricsDisplayPreferences(revision = 17L, anchorFraction = 0.75f,
                legacyKeepScreenOn = true, effects = effects,
                focusCoordinateMode = if (effects == minimum) LyricsFocusCoordinateMode.CONTENT_AREA else LyricsFocusCoordinateMode.WINDOW,
                windowFocusFraction = focus)
            val encoded = LyricsDisplayCodec.encode(requested)
            assertEquals(26, encoded.asMap().size)
            assertEquals(DecodedLyricsDisplay(requested, persisted = true), LyricsDisplayCodec.decode(encoded))
        }
        assertTrue(LyricsDisplayPreferences().hasLegacyEffects)
        assertFalse(LyricsDisplayPreferences.referenceDefaults().hasLegacyEffects)
        assertFalse(LyricsDisplayPreferences(windowFocusFraction = 0.5f).hasLegacyEffects)
        assertFalse(LyricsDisplayPreferences(effects = LyricsDisplayEffects.LEGACY.copy(advanceMs = 1)).hasLegacyEffects)
    }

    @Test(timeout = 30000L)
    fun schemaTwoRejectsPartialMixedAndMalformedEffectRequests() {
        val encoded = LyricsDisplayCodec.encode(LyricsDisplayPreferences.referenceDefaults(revision = 19L))
        val faults = ArrayList<Pair<String, MutablePreferences.() -> Unit>>()
        for ((name, minimum, maximum) in listOf(
            Triple("romanization_scale", 0.45f, 0.85f),
            Triple("romanization_opacity", 0.4f, 1f),
            Triple("glow_intensity", 0f, 1.5f),
            Triple("base_blur_intensity", 0f, 1.5f),
            Triple("distance_blur_intensity", 0f, 1.5f),
            Triple("non_focused_dim", 0f, 1f),
            Triple("current_line_scale", 1f, 1.15f),
            Triple("long_tone_expansion", 0f, 0.15f),
            Triple("window_focus_fraction", 0.12f, 0.5f),
        )) {
            for (value in listOf(minimum - 0.01f, maximum + 0.01f, Float.NaN,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
                val damage: MutablePreferences.() -> Unit = { this[floatPreferencesKey(name)] = value }
                faults.add("$name:$value" to damage)
            }
        }
        val envelopeFaults: List<Pair<String, MutablePreferences.() -> Unit>> = listOf(
            "missing-new-field" to { remove(intPreferencesKey("advance_ms")) },
            "schema-one-with-new-fields" to { this[intPreferencesKey("schema_version")] = 1 },
            "unexpected-field" to { this[booleanPreferencesKey("unrecognized_effect")] = true },
            "wrong-new-bool" to { this[stringPreferencesKey("show_romanization")] = "true" },
            "wrong-new-float" to { this[intPreferencesKey("romanization_scale")] = 1 },
            "wrong-advance-type" to { this[longPreferencesKey("advance_ms")] = 200L },
            "small-advance" to { this[intPreferencesKey("advance_ms")] = -501 },
            "large-advance" to { this[intPreferencesKey("advance_ms")] = 801 },
            "small-long-tone" to { this[intPreferencesKey("long_tone_threshold_ms")] = 299 },
            "large-long-tone" to { this[intPreferencesKey("long_tone_threshold_ms")] = 1501 },
            "unknown-word-quality" to { this[stringPreferencesKey("word_animation_quality")] = "FAST" },
            "giant-word-quality" to { this[stringPreferencesKey("word_animation_quality")] = "X".repeat(8193) },
            "unknown-focus-mode" to { this[stringPreferencesKey("focus_coordinate_mode")] = "SCREEN" },
        )
        faults.addAll(envelopeFaults)
        for ((name, damage) in faults) {
            val rejected = LyricsDisplayCodec.decode(encoded.toMutablePreferences().apply(damage))
            assertEquals(name, LyricsDisplayIssue.INVALID_FIELDS, rejected.issue)
            assertNull(name, rejected.preferences)
            assertTrue(name, rejected.persisted)
        }
    }

    @Test(timeout = 30000L)
    fun anEmptyStoreUsesReferenceWithoutClaimingADurableDefault() = runBlocking {
        val file = preferencesFile()
        val session = openDisplay(file)
        val defaults = LyricsDisplayPreferences.referenceDefaults()
        assertEquals(LyricsDisplayState.Ready(defaults, persisted = false), session.ready())
        assertFalse(file.exists())
        assertEquals(LyricsDisplayWriteResult.Saved(defaults.copy(revision = 1L)), session.store.save(0L, defaults))
        session.close()
        assertEquals(LyricsDisplayState.Ready(defaults.copy(revision = 1L), persisted = true), openDisplay(file).ready())
        assertEquals(LyricsDisplayEffects.LEGACY, LyricsDisplayPreferences().effects)
        assertEquals(LyricsFocusCoordinateMode.CONTENT_AREA, LyricsDisplayPreferences().focusCoordinateMode)
        assertFalse(LyricsDisplayPreferences().emphasizeWords)
    }

    @Test(timeout = 30000L)
    fun aPhysicalEmptyReceiptMaterializesOnlyLegacyOneAfterLostAcknowledgment() = runBlocking {
        val file = preferencesFile()
        val session = openDisplay(file, ::DisplayPostCommitErrorDataStore)
        session.ready()
        val store = session.store as DataStoreLyricsDisplayStore
        assertEquals(LyricsDisplayState.Ready(LyricsDisplayPreferences.referenceDefaults(), persisted = false),
            store.readForBackupSnapshot())
        assertFalse(file.exists())
        val materialized = LyricsDisplayPreferences(revision = 1L)
        assertEquals(LyricsDisplayWriteResult.Saved(materialized), store.materializeLegacyEmptyForBackup())
        assertEquals(LyricsDisplayState.Ready(materialized, persisted = true), store.readForBackupSnapshot())
        assertEquals(materialized, store.readForBackup())
        val before = file.readBytes()
        assertEquals(LyricsDisplayWriteResult.Conflict(materialized), store.materializeLegacyEmptyForBackup())
        assertArrayEquals(before, file.readBytes())
        session.close()
        assertEquals(LyricsDisplayState.Ready(materialized, persisted = true), openDisplay(file).ready())
    }

    @Test(timeout = 30000L)
    fun anEmptyReceiptCannotMaterializeRevisionZeroDataBehindAStaleObservation() = runBlocking {
        for ((record, expected) in listOf(
            legacyFixture(LyricsDisplayPreferences()) to LyricsDisplayPreferences(),
            LyricsDisplayCodec.encode(LyricsDisplayPreferences()) to LyricsDisplayPreferences(),
            LyricsDisplayCodec.encode(LyricsDisplayPreferences.referenceDefaults()) to LyricsDisplayPreferences.referenceDefaults(),
        )) {
            val file = preferencesFile()
            val gate = DisplayObservationGate()
            val session = openDisplay(file) { HeldDisplayObservationDataStore(it, gate) }
            try {
                withTimeout(10000L) { gate.captured.await() }
                val store = session.store as DataStoreLyricsDisplayStore
                val empty = store.readForBackupSnapshot()
                assertFalse(empty.persisted)
                session.backingDataStore.updateData { record }
                assertEquals(empty, session.store.state.value)
                val before = file.readBytes()
                assertEquals(LyricsDisplayWriteResult.Conflict(expected), store.materializeLegacyEmptyForBackup())
                assertArrayEquals(before, file.readBytes())
                assertEquals(LyricsDisplayState.Ready(expected, persisted = true), store.readForBackupSnapshot())
            } finally {
                gate.release.complete(Unit)
                gate.continueReads.complete(Unit)
                session.close()
            }
        }
    }

    /** The exact schema1 envelope is independent of the current encoder. */
    private fun legacyFixture(preferences: LyricsDisplayPreferences): Preferences = mutablePreferencesOf(
        intPreferencesKey("schema_version") to 1,
        longPreferencesKey("revision") to preferences.revision,
        floatPreferencesKey("text_size_sp") to preferences.textSizeSp,
        floatPreferencesKey("block_spacing_dp") to preferences.blockSpacingDp,
        stringPreferencesKey("alignment") to preferences.alignment.name,
        floatPreferencesKey("anchor_fraction") to preferences.anchorFraction,
        floatPreferencesKey("horizontal_margin_dp") to preferences.horizontalMarginDp,
        booleanPreferencesKey("show_translation") to preferences.showTranslation,
        booleanPreferencesKey("emphasize_words") to preferences.emphasizeWords,
        booleanPreferencesKey("keep_screen_on") to preferences.legacyKeepScreenOn,
    )
}
