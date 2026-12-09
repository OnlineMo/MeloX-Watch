package io.github.onlinemo.meloxwatch.data.backup

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.onlinemo.meloxwatch.data.themes.AppLanguage
import io.github.onlinemo.meloxwatch.data.themes.AppearanceIssue
import io.github.onlinemo.meloxwatch.data.themes.AppearanceOptions
import io.github.onlinemo.meloxwatch.data.themes.AppearancePreferencesCodec
import io.github.onlinemo.meloxwatch.data.themes.AppearanceSettings
import io.github.onlinemo.meloxwatch.data.themes.BackgroundCrop
import io.github.onlinemo.meloxwatch.data.themes.BackgroundSettingsRecords
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundException
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundIssue
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundOptions
import io.github.onlinemo.meloxwatch.data.themes.PlaybackBackgroundSettings
import io.github.onlinemo.meloxwatch.data.themes.ThemeBackgroundMode
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exact synthetic v1 envelopes remain independent of the extended encoder. */
class AppearanceBackgroundCodecCompatibilityTest {
    @Test fun legacyNativeAndPortableBytesKeepTheirOriginalShapeAndDefaults(): Unit = runBlocking {
        val nativeAppearance = nativeBytes(AppearanceBackgroundLegacyFixtures.appearancePreferences())
        val restoredAppearance = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(nativeAppearance)))
        assertNull(restoredAppearance.issue)
        assertEquals(AppearanceBackgroundLegacyFixtures.appearance, restoredAppearance.settings)
        assertTrue(restoredAppearance.effective.dynamicBlurEnabled)
        assertArrayEquals(nativeAppearance, nativeBytes(AppearancePreferencesCodec.encode(checkNotNull(restoredAppearance.settings))))

        val nativeBackground = AppearanceBackgroundLegacyFixtures.backgroundNative()
        val restoredBackground = BackgroundSettingsRecords.decode(nativeBackground)
        assertEquals(AppearanceBackgroundLegacyFixtures.background, restoredBackground)
        assertArrayEquals(nativeBackground, BackgroundSettingsRecords.encode(restoredBackground))

        val appearanceBytes = AppearanceBackgroundLegacyFixtures.appearancePortable()
        val appearance = BackupPreferencesCodec.appearance(BackupJsonCodec.readRecord(appearanceBytes))
        assertEquals(AppearanceBackgroundLegacyFixtures.appearance.options, appearance)
        assertArrayEquals(appearanceBytes, BackupJsonCodec.record(BackupPreferencesCodec.appearance(appearance)))
        val backgroundBytes = AppearanceBackgroundLegacyFixtures.backgroundPortable()
        val background = BackupPreferencesCodec.background(BackupJsonCodec.readRecord(backgroundBytes))
        assertEquals(AppearanceBackgroundLegacyFixtures.background.options, background)
        assertArrayEquals(backgroundBytes, BackupJsonCodec.record(BackupPreferencesCodec.background(background)))
    }

    @Test fun completeNondefaultVersionTwoValuesRoundTripAndBrokenExtensionsStayRejected(): Unit = runBlocking {
        val appearance = AppearanceBackgroundLegacyFixtures.appearance.copy(revision = 42L,
            options = AppearanceBackgroundLegacyFixtures.appearance.options.copy(shrinkPaused = true, showArtist = false))
        val nativeAppearance = AppearancePreferencesCodec.encode(appearance)
        assertEquals(2, nativeAppearance[intPreferencesKey("schema")])
        val appearanceRead = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(nativeBytes(nativeAppearance))))
        assertNull(appearanceRead.issue)
        assertEquals(appearance, appearanceRead.settings)
        val appearanceBytes = BackupJsonCodec.record(BackupPreferencesCodec.appearance(appearance.options))
        assertEquals(appearance.options, BackupPreferencesCodec.appearance(BackupJsonCodec.readRecord(appearanceBytes)))

        val background = AppearanceBackgroundLegacyFixtures.background.copy(revision = 52L,
            options = AppearanceBackgroundLegacyFixtures.background.options.copy(saturationPercent = 135))
        val nativeBackground = BackgroundSettingsRecords.encode(background)
        assertEquals(2, ByteBuffer.wrap(nativeBackground, 4, 4).int)
        assertEquals(background, BackgroundSettingsRecords.decode(nativeBackground))
        val backgroundBytes = BackupJsonCodec.record(BackupPreferencesCodec.background(background.options))
        assertEquals(background.options, BackupPreferencesCodec.background(BackupJsonCodec.readRecord(backgroundBytes)))

        val missingNative = nativeAppearance.toMutablePreferences().apply { remove(booleanPreferencesKey("show_artist")) }
        val originalBadNative = nativeBytes(missingNative)
        assertEquals(AppearanceIssue.INVALID_SETTINGS, AppearancePreferencesCodec.decode(missingNative).issue)
        assertArrayEquals(originalBadNative, nativeBytes(missingNative))
        val missingPortable = appearanceBytes.toString(Charsets.UTF_8).replace("\"showArtist\":false,", "").toByteArray()
        assertFalse(appearanceBytes.contentEquals(missingPortable))
        expectBackupIssue(BackupIssue.INVALID_INPUT) { BackupJsonCodec.readRecord(missingPortable) }

        val invalidPayload = nativeBackground.copyOfRange(0, nativeBackground.size - 32)
        ByteBuffer.wrap(invalidPayload).putInt(invalidPayload.size - Int.SIZE_BYTES, 151)
        val invalidNative = invalidPayload + MessageDigest.getInstance("SHA-256").digest(invalidPayload)
        val failure = assertThrows(PlaybackBackgroundException::class.java) { BackgroundSettingsRecords.decode(invalidNative) }
        assertEquals(PlaybackBackgroundIssue.RECOVERY_REQUIRED, failure.issue)
        val invalidPortable = backgroundBytes.toString(Charsets.UTF_8).replace("\"saturationPercent\":135", "\"saturationPercent\":151").toByteArray()
        assertFalse(backgroundBytes.contentEquals(invalidPortable))
        expectBackupIssue(BackupIssue.INVALID_INPUT) { BackupJsonCodec.readRecord(invalidPortable) }
    }

    @Test fun fullLegacyVersionTwoAppearanceRetainsItsBytesAndShowsVolumeByDefault(): Unit = runBlocking {
        val stored = AppearanceBackgroundLegacyFixtures.appearancePreferences().toMutablePreferences().apply {
            this[intPreferencesKey("schema")] = 2
            this[booleanPreferencesKey("shrink_paused")] = true
            this[booleanPreferencesKey("show_artist")] = false
        }
        val originalNative = nativeBytes(stored)
        val expected = AppearanceBackgroundLegacyFixtures.appearance.copy(options =
            AppearanceBackgroundLegacyFixtures.appearance.options.copy(shrinkPaused = true, showArtist = false))
        val read = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(originalNative)))
        assertNull(read.issue)
        assertEquals(expected, read.settings)
        assertEquals(true, read.effective.showVolumeButton)
        assertTrue(read.effective.dynamicBlurEnabled)
        assertArrayEquals(originalNative, nativeBytes(AppearancePreferencesCodec.encode(checkNotNull(read.settings))))

        val originalPortable = """{"key":"appearance","kind":"PREFERENCE","values":{"appearanceVersion":2,"compactPlaybackTitle":true,"horizontalMarginDp":4,"language":"ENGLISH","lyricsKeepBright":false,"scalePercent":110,"showArtist":false,"shrinkPaused":true,"verticalMarginDp":7}}""".toByteArray(Charsets.UTF_8)
        val record = BackupJsonCodec.readRecord(originalPortable)
        assertEquals(expected.options, BackupPreferencesCodec.appearance(record))
        assertArrayEquals(originalPortable, BackupJsonCodec.record(canonicalConfigPreference(record)))
    }

    @Test fun hiddenVolumeUsesCompleteVersionThreeAndRejectsPartialPortableRecords(): Unit = runBlocking {
        val expected = AppearanceBackgroundLegacyFixtures.appearance.copy(options =
            AppearanceBackgroundLegacyFixtures.appearance.options.copy(showVolumeButton = false))
        val stored = AppearancePreferencesCodec.encode(expected)
        assertEquals(3, stored[intPreferencesKey("schema")])
        assertEquals(setOf("schema", "revision", "scale_percent", "horizontal_margin_dp", "vertical_margin_dp",
            "compact_playback_title", "lyrics_keep_bright", "language", "shrink_paused", "show_artist", "show_volume_button"),
            stored.asMap().keys.map { it.name }.toSet())
        val original = nativeBytes(stored)
        val read = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(original)))
        assertNull(read.issue)
        assertEquals(expected, read.settings)
        assertArrayEquals(original, nativeBytes(AppearancePreferencesCodec.encode(checkNotNull(read.settings))))
        val missingNative = stored.toMutablePreferences().apply { remove(booleanPreferencesKey("show_volume_button")) }
        assertEquals(AppearanceIssue.INVALID_SETTINGS, AppearancePreferencesCodec.decode(missingNative).issue)

        val portable = BackupPreferencesCodec.appearance(expected.options)
        assertEquals(BackupCell.Integer(3L), portable.values["appearanceVersion"])
        assertEquals(setOf("scalePercent", "horizontalMarginDp", "verticalMarginDp", "compactPlaybackTitle",
            "lyricsKeepBright", "language", "appearanceVersion", "shrinkPaused", "showArtist", "showVolumeButton"),
            portable.values.keys)
        val bytes = BackupJsonCodec.record(portable)
        assertEquals(expected.options, BackupPreferencesCodec.appearance(BackupJsonCodec.readRecord(bytes)))
        assertArrayEquals(bytes, BackupJsonCodec.record(canonicalConfigPreference(portable)))
        expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.validate(BackupRecord(portable.kind, portable.key, portable.values - "showVolumeButton"))
        }
        expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.validate(BackupRecord(portable.kind, portable.key,
                portable.values + ("showVolumeButton" to BackupCell.Flag(true))))
        }
        expectBackupIssue(BackupIssue.UNSUPPORTED_VERSION) {
            BackupPreferencesCodec.validate(BackupRecord(portable.kind, portable.key,
                portable.values + ("appearanceVersion" to BackupCell.Integer(9L))))
        }
    }

    @Test fun disabledDynamicBlurUsesCompleteVersionFourAndEnablingItKeepsPriorCanonicalBytes(): Unit = runBlocking {
        val enabled = AppearanceBackgroundLegacyFixtures.appearance.copy(options =
            AppearanceBackgroundLegacyFixtures.appearance.options.copy(shrinkPaused = true, showArtist = false, showVolumeButton = false))
        val originalNative = nativeBytes(AppearancePreferencesCodec.encode(enabled))
        val originalPortable = BackupJsonCodec.record(BackupPreferencesCodec.appearance(enabled.options))
        val disabled = enabled.copy(options = enabled.options.copy(dynamicBlurEnabled = false))
        val stored = AppearancePreferencesCodec.encode(disabled)
        assertEquals(4, stored[intPreferencesKey("schema")])
        assertEquals(false, stored[booleanPreferencesKey("dynamic_blur_enabled")])
        val decoded = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(nativeBytes(stored))))
        assertNull(decoded.issue)
        assertEquals(disabled, decoded.settings)
        assertEquals(AppearanceIssue.INVALID_SETTINGS, AppearancePreferencesCodec.decode(stored.toMutablePreferences().apply {
            remove(booleanPreferencesKey("dynamic_blur_enabled"))
        }).issue)

        val portable = BackupPreferencesCodec.appearance(disabled.options)
        assertEquals(BackupCell.Integer(4L), portable.values["appearanceVersion"])
        val encodedPortable = BackupJsonCodec.record(portable)
        val parsed = BackupJsonCodec.readRecord(encodedPortable)
        assertEquals(disabled.options, BackupPreferencesCodec.appearance(parsed))
        assertArrayEquals(encodedPortable, BackupJsonCodec.record(canonicalConfigPreference(parsed)))
        expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.appearance(BackupRecord(portable.kind, portable.key, portable.values - "showVolumeButton"))
        }
        expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.appearance(BackupRecord(portable.kind, portable.key,
                portable.values + ("dynamicBlurEnabled" to BackupCell.Flag(true))))
        }
        assertArrayEquals(originalNative, nativeBytes(AppearancePreferencesCodec.encode(disabled.copy(
            options = disabled.options.copy(dynamicBlurEnabled = true)))))
        assertArrayEquals(originalPortable, BackupJsonCodec.record(BackupPreferencesCodec.appearance(disabled.options.copy(dynamicBlurEnabled = true))))

        val defaultsOff = AppearanceSettings(options = AppearanceOptions(dynamicBlurEnabled = false))
        val defaultsNative = AppearancePreferencesCodec.encode(defaultsOff)
        assertEquals(true, defaultsNative[booleanPreferencesKey("show_volume_button")])
        assertEquals(defaultsOff, AppearancePreferencesCodec.decode(defaultsNative).settings)
    }

    @Test fun appPowerChoicesUseCompleteVersionFiveWithoutChangingLegacyEnvelopes(): Unit = runBlocking {
        for (options in listOf(
            AppearanceOptions(lowPowerMode = true),
            AppearanceOptions(autoLowPower = false, lowPowerThresholdPercent = 5),
            AppearanceOptions(lowPowerMode = true, lowPowerThresholdPercent = 50, dynamicBlurEnabled = false),
        )) {
            val expected = AppearanceSettings(61L, options)
            val stored = AppearancePreferencesCodec.encode(expected)
            assertEquals(5, stored[intPreferencesKey("schema")])
            val decoded = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(nativeBytes(stored))))
            assertNull(decoded.issue)
            assertEquals(expected, decoded.settings)
            val portable = BackupPreferencesCodec.appearance(options)
            assertEquals(BackupCell.Integer(5L), portable.values["appearanceVersion"])
            val bytes = BackupJsonCodec.record(portable)
            assertEquals(options, BackupPreferencesCodec.appearance(BackupJsonCodec.readRecord(bytes)))
            assertArrayEquals(bytes, BackupJsonCodec.record(canonicalConfigPreference(portable)))
        }
        for (options in listOf(
            AppearanceOptions(globalHapticsEnabled = false),
            AppearanceOptions(alwaysOnDisplay = false),
            AppearanceOptions(theaterMode = true, lowPowerMode = true, dynamicBlurEnabled = false),
        )) {
            val expected = AppearanceSettings(62L, options)
            val stored = AppearancePreferencesCodec.encode(expected)
            assertEquals(6, stored[intPreferencesKey("schema")])
            val decoded = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(nativeBytes(stored))))
            assertNull(decoded.issue)
            assertEquals(expected, decoded.settings)
            val portable = BackupPreferencesCodec.appearance(options)
            assertEquals(BackupCell.Integer(6L), portable.values["appearanceVersion"])
            val bytes = BackupJsonCodec.record(portable)
            assertEquals(options, BackupPreferencesCodec.appearance(BackupJsonCodec.readRecord(bytes)))
            assertArrayEquals(bytes, BackupJsonCodec.record(canonicalConfigPreference(portable)))
        }
    }

    @Test fun appPowerExtensionsRejectMissingWrongTypedAndOutOfRangeValues(): Unit = runBlocking {
        val stored = AppearancePreferencesCodec.encode(AppearanceSettings(options = AppearanceOptions(lowPowerMode = true)))
        for (key in listOf(booleanPreferencesKey("low_power_mode"), booleanPreferencesKey("auto_low_power"))) {
            assertEquals(AppearanceIssue.INVALID_SETTINGS, AppearancePreferencesCodec.decode(stored.toMutablePreferences().apply {
                remove(key)
            }).issue)
        }
        assertEquals(AppearanceIssue.INVALID_SETTINGS, AppearancePreferencesCodec.decode(stored.toMutablePreferences().apply {
            this[intPreferencesKey("low_power_threshold_percent")] = 21
        }).issue)
        val portable = BackupPreferencesCodec.appearance(AppearanceOptions(lowPowerMode = true))
        for (values in listOf(
            portable.values - "lowPowerMode",
            portable.values + ("autoLowPower" to BackupCell.Integer(1L)),
            portable.values + ("lowPowerThresholdPercent" to BackupCell.Integer(55L)),
        )) expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.validate(BackupRecord(portable.kind, portable.key, values))
        }
        expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.validate(BackupRecord(portable.kind, portable.key,
                portable.values + ("lowPowerMode" to BackupCell.Flag(false))))
        }
        val displayStored = AppearancePreferencesCodec.encode(AppearanceSettings(options = AppearanceOptions(theaterMode = true)))
        for (key in listOf(booleanPreferencesKey("global_haptics_enabled"), booleanPreferencesKey("always_on_display"), booleanPreferencesKey("theater_mode"))) {
            assertEquals(AppearanceIssue.INVALID_SETTINGS, AppearancePreferencesCodec.decode(displayStored.toMutablePreferences().apply { remove(key) }).issue)
        }
        val displayPortable = BackupPreferencesCodec.appearance(AppearanceOptions(theaterMode = true))
        for (values in listOf(
            displayPortable.values - "globalHapticsEnabled",
            displayPortable.values + ("alwaysOnDisplay" to BackupCell.Integer(1L)),
            displayPortable.values + ("theaterMode" to BackupCell.Flag(false)),
        )) expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.validate(BackupRecord(displayPortable.kind, displayPortable.key, values))
        }
    }

    @Test fun queuePlacementKeepsPriorCanonicalEnvelopesAndRejectsIncompleteVersionSeven(): Unit = runBlocking {
        val prior = listOf(
            AppearanceBackgroundLegacyFixtures.appearance.options,
            AppearanceOptions(shrinkPaused = true), AppearanceOptions(showVolumeButton = false),
            AppearanceOptions(dynamicBlurEnabled = false), AppearanceOptions(lowPowerMode = true),
            AppearanceOptions(globalHapticsEnabled = false, alwaysOnDisplay = false, theaterMode = true),
        )
        for (options in prior) {
            val saved = AppearanceSettings(63L, options)
            val beforeNative = nativeBytes(AppearancePreferencesCodec.encode(saved))
            val beforePortable = BackupJsonCodec.record(BackupPreferencesCodec.appearance(options))
            val reordered = saved.copy(options = options.copy(queueAfterLyrics = true))
            val native = AppearancePreferencesCodec.encode(reordered)
            assertEquals(7, native[intPreferencesKey("schema")])
            val restored = AppearancePreferencesCodec.decode(PreferencesSerializer.readFrom(Buffer().write(nativeBytes(native))))
            assertNull(restored.issue)
            assertEquals(reordered, restored.settings)
            val portable = BackupPreferencesCodec.appearance(reordered.options)
            assertEquals(BackupCell.Integer(7L), portable.values["appearanceVersion"])
            assertEquals(reordered.options, BackupPreferencesCodec.appearance(BackupJsonCodec.readRecord(BackupJsonCodec.record(portable))))
            assertArrayEquals(beforeNative, nativeBytes(AppearancePreferencesCodec.encode(reordered.copy(options = reordered.options.copy(queueAfterLyrics = false)))))
            assertArrayEquals(beforePortable, BackupJsonCodec.record(BackupPreferencesCodec.appearance(reordered.options.copy(queueAfterLyrics = false))))
        }
        val reordered = AppearanceOptions(queueAfterLyrics = true, theaterMode = true)
        val stored = AppearancePreferencesCodec.encode(AppearanceSettings(options = reordered))
        val missing = stored.toMutablePreferences().apply { remove(booleanPreferencesKey("queue_after_lyrics")) }
        val originalMissing = nativeBytes(missing)
        assertEquals(AppearanceIssue.INVALID_SETTINGS, AppearancePreferencesCodec.decode(missing).issue)
        assertArrayEquals(originalMissing, nativeBytes(missing))
        val portable = BackupPreferencesCodec.appearance(reordered)
        for (values in listOf(portable.values - "queueAfterLyrics",
            portable.values + ("queueAfterLyrics" to BackupCell.Integer(1L)),
            portable.values + ("queueAfterLyrics" to BackupCell.Flag(false)))) expectBackupIssue(BackupIssue.INVALID_INPUT) {
            BackupPreferencesCodec.validate(BackupRecord(portable.kind, portable.key, values))
        }
    }

    private suspend fun nativeBytes(value: Preferences): ByteArray = Buffer().let {
        PreferencesSerializer.writeTo(value, it)
        it.readByteArray()
    }
}

/** Frozen old fields and an independently encoded checksummed v1 background, without live app data. */
internal object AppearanceBackgroundLegacyFixtures {
    val appearance = AppearanceSettings(41L, AppearanceOptions(scalePercent = 110, horizontalMarginDp = 4,
        verticalMarginDp = 7, compactPlaybackTitle = true, lyricsKeepBright = false, language = AppLanguage.ENGLISH))
    val background = PlaybackBackgroundSettings(51L, PlaybackBackgroundOptions(mode = ThemeBackgroundMode.COVER_BLUR,
        blurLevel = 13, darkMaskPercent = 77, crop = BackgroundCrop(1.5f, 0.25f, 0.75f)))

    fun appearancePreferences(): Preferences = mutablePreferencesOf(
        intPreferencesKey("schema") to 1, longPreferencesKey("revision") to 41L,
        intPreferencesKey("scale_percent") to 110, intPreferencesKey("horizontal_margin_dp") to 4,
        intPreferencesKey("vertical_margin_dp") to 7, booleanPreferencesKey("compact_playback_title") to true,
        booleanPreferencesKey("lyrics_keep_bright") to false, stringPreferencesKey("language") to "ENGLISH",
    )

    fun backgroundNative(): ByteArray = BACKGROUND_NATIVE_HEX.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    fun appearancePortable(): ByteArray = APPEARANCE_PORTABLE.toByteArray(Charsets.UTF_8)
    fun backgroundPortable(): ByteArray = BACKGROUND_PORTABLE.toByteArray(Charsets.UTF_8)
    fun appearanceTarget(): ByteArray = APPEARANCE_PORTABLE.replace("\"scalePercent\":110", "\"scalePercent\":115").toByteArray(Charsets.UTF_8)
    fun backgroundTarget(): ByteArray = BACKGROUND_PORTABLE.replace("\"darkMaskPercent\":77", "\"darkMaskPercent\":67").toByteArray(Charsets.UTF_8)

    private const val BACKGROUND_NATIVE_HEX = "4d424731000000010000000000000033000a434f5645525f424c55520000000d0000004d3fc000003e8000003f40000000e53d7ef81e5960dfbfb1c4a971eec94127ef8787673829dfcc0dfd0344b20b13"
    private const val APPEARANCE_PORTABLE = """{"key":"appearance","kind":"PREFERENCE","values":{"compactPlaybackTitle":true,"horizontalMarginDp":4,"language":"ENGLISH","lyricsKeepBright":false,"scalePercent":110,"verticalMarginDp":7}}"""
    private const val BACKGROUND_PORTABLE = """{"key":"background","kind":"PREFERENCE","values":{"blurLevel":13,"darkMaskPercent":77,"horizontal":0.25,"imageBytes":null,"imageHeight":null,"imageId":null,"imageMediaType":null,"imageOrientation":null,"imageSha256":null,"imageWidth":null,"mode":"COVER_BLUR","vertical":0.75,"zoom":1.5}}"""
}
