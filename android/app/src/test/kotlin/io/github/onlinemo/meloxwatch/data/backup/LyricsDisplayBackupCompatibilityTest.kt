package io.github.onlinemo.meloxwatch.data.backup

import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayAlignment
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayEffects
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayPreferences
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsFocusCoordinateMode
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsWordAnimationQuality
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsDisplayBackupCompatibilityTest {
    @Test(timeout = 15_000L)
    fun aLegacyEightFieldRecordKeepsItsContentBytesAndInactiveEffects() {
        val original = legacyLyricsDisplayBackupRecord()
        val originalBytes = BackupJsonCodec.record(original)
        val decoded = BackupPreferencesCodec.display(BackupJsonCodec.readRecord(originalBytes))
        assertEquals(LyricsDisplayPreferences(textSizeSp = 21f, blockSpacingDp = 14f,
            alignment = LyricsDisplayAlignment.START, anchorFraction = 0.6f, horizontalMarginDp = 6f,
            showTranslation = false, emphasizeWords = true, legacyKeepScreenOn = true), decoded)
        assertTrue(decoded.hasLegacyEffects)
        assertEquals(0L, decoded.revision)
        val canonical = canonicalConfigPreference(original)
        assertTrue(original.sameContent(canonical))
        assertArrayEquals(originalBytes, BackupJsonCodec.record(canonical))
        assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(originalBytes),
            MessageDigest.getInstance("SHA-256").digest(BackupJsonCodec.record(canonical)))
        assertEquals(8, canonical.values.size)
        assertFalse("displayVersion" in canonical.values)
    }

    @Test(timeout = 15_000L)
    fun referenceAndEditedEffectsRoundTripEveryPortableValueWithoutAStorageRevision() {
        val reference = LyricsDisplayPreferences.referenceDefaults(revision = 37L)
        assertFalse(reference.hasLegacyEffects)
        val referenceRecord = BackupPreferencesCodec.display(reference)
        assertEquals(BackupCell.Integer(2L), referenceRecord.values["displayVersion"])
        assertEquals(reference.copy(revision = 0L), BackupPreferencesCodec.display(referenceRecord))
        val edited = reference.copy(textSizeSp = 23f, blockSpacingDp = 16f,
            alignment = LyricsDisplayAlignment.START, anchorFraction = 0.7f, horizontalMarginDp = 4f,
            showTranslation = false, legacyKeepScreenOn = true,
            effects = LyricsDisplayEffects(showRomanization = true, romanizationScale = 0.8f,
                romanizationOpacity = 0.6f, wordAnimationQuality = LyricsWordAnimationQuality.POWER_SAVING,
                glowEnabled = true, glowIntensity = 1.4f, baseBlurIntensity = 0.3f,
                distanceBlurIntensity = 1.2f, nonFocusedDim = 0.6f, uniformBrowseDim = true,
                advanceMs = -250, currentLineScale = 1.12f, longToneThresholdMs = 1400,
                longToneExpansion = 0.12f), focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW,
            windowFocusFraction = 0.45f)
        val record = BackupPreferencesCodec.display(edited)
        val roundTrip = BackupJsonCodec.readRecord(BackupJsonCodec.record(record))
        assertEquals(25, roundTrip.values.size)
        assertEquals(edited.copy(revision = 0L), BackupPreferencesCodec.display(roundTrip))
        assertTrue(record.sameContent(canonicalConfigPreference(roundTrip)))
        assertFalse(roundTrip.values.keys.any { it in setOf("revision", "userDelayMs", "userOffset", "primaryUri") })
    }

    @Test(timeout = 15_000L)
    fun dormantNondefaultChoicesRemainInTheVersionedRecord() {
        val preferences = LyricsDisplayPreferences(effects = LyricsDisplayEffects.LEGACY.copy(
            romanizationScale = 0.8f, glowIntensity = 0.5f), windowFocusFraction = 0.35f)
        assertFalse(preferences.effects.showRomanization)
        assertFalse(preferences.effects.glowEnabled)
        assertEquals(LyricsFocusCoordinateMode.CONTENT_AREA, preferences.focusCoordinateMode)
        assertFalse(preferences.hasLegacyEffects)
        val record = BackupPreferencesCodec.display(preferences)
        assertEquals(BackupCell.Integer(2L), record.values["displayVersion"])
        assertEquals(preferences, BackupPreferencesCodec.display(BackupJsonCodec.readRecord(BackupJsonCodec.record(record))))
    }

    @Test(timeout = 15_000L)
    fun partialUnknownWrongTypedAndOutOfRangeEffectsNeverBecomeSafeDefaults() {
        val record = BackupPreferencesCodec.display(LyricsDisplayPreferences.referenceDefaults())
        expectBackupIssue(BackupIssue.UNSUPPORTED_VERSION) {
            BackupPreferencesCodec.validate(BackupRecord(record.kind, record.key,
                record.values + ("displayVersion" to BackupCell.Integer(3L))))
        }
        val invalidValues = listOf(
            record.values - "displayVersion",
            record.values - "glowIntensity",
            record.values + ("displayVersion" to BackupCell.Text("2")),
            record.values + ("wordAnimationQuality" to BackupCell.Text("UNMEASURED_FPS")),
            record.values + ("focusCoordinateMode" to BackupCell.Text("RETIRED_COORDINATES")),
            record.values + ("romanizationScale" to BackupCell.Integer(1L)),
            record.values + ("romanizationOpacity" to BackupCell.Decimal(Double.MAX_VALUE)),
            record.values + ("advanceMs" to BackupCell.Integer(Long.MAX_VALUE)),
            record.values + ("advanceMs" to BackupCell.Integer(801L)),
            record.values + ("longToneThresholdMs" to BackupCell.Integer(1501L)),
            record.values + ("windowFocusFraction" to BackupCell.Decimal(0.51)),
            record.values + ("userDelayMs" to BackupCell.Integer(200L)),
        )
        for (values in invalidValues) {
            expectBackupIssue(BackupIssue.INVALID_INPUT) {
                BackupPreferencesCodec.validate(BackupRecord(record.kind, record.key, values))
            }
        }
        val legacy = legacyLyricsDisplayBackupRecord()
        expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.validate(BackupRecord(legacy.kind, legacy.key,
                legacy.values + ("advanceMs" to BackupCell.Integer(200L))))
        }
    }
}

/** 原格式固定样本独立于新编码器，保留前像中的 Float 精确转换值。 */
internal fun legacyLyricsDisplayBackupRecord(textSizeSp: Float = 21f): BackupRecord = BackupRecord(
    BackupRecordKind.PREFERENCE, "lyrics-display", mapOf(
        "textSizeSp" to BackupCell.Decimal(textSizeSp.toDouble()),
        "blockSpacingDp" to BackupCell.Decimal(14.0),
        "alignment" to BackupCell.Text("START"),
        "anchorFraction" to BackupCell.Decimal(0.6f.toDouble()),
        "horizontalMarginDp" to BackupCell.Decimal(6.0),
        "showTranslation" to BackupCell.Flag(false),
        "emphasizeWords" to BackupCell.Flag(true),
        "legacyKeepScreenOn" to BackupCell.Flag(true),
    ))
