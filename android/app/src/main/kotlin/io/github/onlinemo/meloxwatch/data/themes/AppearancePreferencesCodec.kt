package io.github.onlinemo.meloxwatch.data.themes

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

internal object AppearancePreferencesCodec {
    private val schema = intPreferencesKey("schema")
    private val revision = longPreferencesKey("revision")
    private val scale = intPreferencesKey("scale_percent")
    private val horizontal = intPreferencesKey("horizontal_margin_dp")
    private val vertical = intPreferencesKey("vertical_margin_dp")
    private val compactTitle = booleanPreferencesKey("compact_playback_title")
    private val keepBright = booleanPreferencesKey("lyrics_keep_bright")
    private val language = stringPreferencesKey("language")
    private val shrinkPaused = booleanPreferencesKey("shrink_paused")
    private val showArtist = booleanPreferencesKey("show_artist")
    private val showVolumeButton = booleanPreferencesKey("show_volume_button")
    private val dynamicBlur = booleanPreferencesKey("dynamic_blur_enabled")
    private val lowPower = booleanPreferencesKey("low_power_mode")
    private val autoLowPower = booleanPreferencesKey("auto_low_power")
    private val lowPowerThreshold = intPreferencesKey("low_power_threshold_percent")
    private val globalHaptics = booleanPreferencesKey("global_haptics_enabled")
    private val alwaysOnDisplay = booleanPreferencesKey("always_on_display")
    private val theaterMode = booleanPreferencesKey("theater_mode")
    private val queueAfterLyrics = booleanPreferencesKey("queue_after_lyrics")
    private val edgeScaling = booleanPreferencesKey("edge_scaling_enabled")

    fun decode(stored: Preferences): AppearanceSnapshot {
        val values = try { boundedValues(stored.asMap()) }
        catch (error: InputRejected) { return AppearanceSnapshot(null, error.issue) }
        if (values.isEmpty()) return AppearanceSnapshot(AppearanceSettings())
        val version = values[schema.name] as? Int
        if (version == null || version !in 1..8) return if (version != null && version > 8) AppearanceSnapshot(null, AppearanceIssue.NEWER_SCHEMA)
            else AppearanceSnapshot(null, AppearanceIssue.INVALID_SETTINGS, recoveryToken(values))
        val savedRevision = values[revision.name] as? Long
        if (savedRevision == null || savedRevision < 0L) return AppearanceSnapshot(null, AppearanceIssue.INVALID_SETTINGS, recoveryToken(values))
        val scalePercent = values[scale.name] as? Int
        val horizontalDp = values[horizontal.name] as? Int
        val verticalDp = values[vertical.name] as? Int
        val compact = values[compactTitle.name] as? Boolean
        val bright = values[keepBright.name] as? Boolean
        val selectedLanguage = AppLanguage.entries.firstOrNull { it.name == values[language.name] }
        // schema 1 与真实空存储冻结旧默认；读取不隐式迁移或重写前像。
        val shrink = if (version == 1) false else values[shrinkPaused.name] as? Boolean
        val artist = if (version == 1) true else values[showArtist.name] as? Boolean
        val volume = if (version >= 3) values[showVolumeButton.name] as? Boolean else true
        val dynamic = if (version >= 4) values[dynamicBlur.name] as? Boolean else true
        val power = if (version >= 5) values[lowPower.name] as? Boolean else false
        val automatic = if (version >= 5) values[autoLowPower.name] as? Boolean else true
        val threshold = if (version >= 5) values[lowPowerThreshold.name] as? Int else 20
        val haptics = if (version >= 6) values[globalHaptics.name] as? Boolean else true
        val display = if (version >= 6) values[alwaysOnDisplay.name] as? Boolean else true
        val theater = if (version >= 6) values[theaterMode.name] as? Boolean else false
        val queueOnRight = if (version >= 7) values[queueAfterLyrics.name] as? Boolean else false
        val edge = if (version >= 8) values[edgeScaling.name] as? Boolean else true
        val valid = scalePercent != null && scalePercent in 85..120 && scalePercent % 5 == 0 &&
            horizontalDp != null && horizontalDp in 0..24 && verticalDp != null && verticalDp in 0..24 &&
            compact != null && bright != null && selectedLanguage != null && shrink != null && artist != null && volume != null && dynamic != null &&
            power != null && automatic != null && threshold != null && threshold in 5..50 && threshold % 5 == 0 &&
            haptics != null && display != null && theater != null && queueOnRight != null && edge != null
        // 无效字段回安全显示值；保留可信修订号，明确保存才能修复此偏好文件。
        val options = AppearanceOptions(
            scalePercent = scalePercent?.takeIf { it in 85..120 && it % 5 == 0 } ?: 100,
            horizontalMarginDp = horizontalDp?.takeIf { it in 0..24 } ?: 0,
            verticalMarginDp = verticalDp?.takeIf { it in 0..24 } ?: 0,
            compactPlaybackTitle = compact ?: false,
            lyricsKeepBright = bright ?: false,
            language = selectedLanguage ?: AppLanguage.SYSTEM,
            shrinkPaused = shrink ?: false,
            showArtist = artist ?: true,
            showVolumeButton = volume ?: true,
            dynamicBlurEnabled = dynamic ?: true,
            lowPowerMode = power ?: false,
            autoLowPower = automatic ?: true,
            lowPowerThresholdPercent = threshold?.takeIf { it in 5..50 && it % 5 == 0 } ?: 20,
            globalHapticsEnabled = haptics ?: true,
            alwaysOnDisplay = display ?: true,
            theaterMode = theater ?: false,
            queueAfterLyrics = queueOnRight ?: false,
            edgeScalingEnabled = edge ?: true,
        )
        return AppearanceSnapshot(AppearanceSettings(savedRevision, options),
            if (valid) null else AppearanceIssue.INVALID_SETTINGS)
    }

    fun encode(settings: AppearanceSettings): Preferences = mutablePreferencesOf(
        schema to when {
            !settings.options.edgeScalingEnabled -> 8
            settings.options.queueAfterLyrics -> 7
            !settings.options.hasLegacyDisplayPolicy -> 6
            !settings.options.hasLegacyPowerMode -> 5
            !settings.options.dynamicBlurEnabled -> 4
            !settings.options.showVolumeButton -> 3
            settings.options.hasLegacyPlaybackDisplay -> 1
            else -> 2
        },
        revision to settings.revision,
        scale to settings.options.scalePercent,
        horizontal to settings.options.horizontalMarginDp,
        vertical to settings.options.verticalMarginDp,
        compactTitle to settings.options.compactPlaybackTitle,
        keepBright to settings.options.lyricsKeepBright,
        language to settings.options.language.name,
    ).apply {
        if (!settings.options.hasLegacyPlaybackDisplay || !settings.options.dynamicBlurEnabled || !settings.options.hasLegacyPowerMode || !settings.options.hasLegacyDisplayPolicy || settings.options.queueAfterLyrics || !settings.options.edgeScalingEnabled) {
            this[shrinkPaused] = settings.options.shrinkPaused
            this[showArtist] = settings.options.showArtist
        }
        if (!settings.options.showVolumeButton || !settings.options.dynamicBlurEnabled || !settings.options.hasLegacyPowerMode || !settings.options.hasLegacyDisplayPolicy || settings.options.queueAfterLyrics || !settings.options.edgeScalingEnabled) {
            this[showVolumeButton] = settings.options.showVolumeButton
        }
        if (!settings.options.hasLegacyPowerMode || !settings.options.hasLegacyDisplayPolicy || settings.options.queueAfterLyrics || !settings.options.edgeScalingEnabled) {
            this[dynamicBlur] = settings.options.dynamicBlurEnabled
            this[lowPower] = settings.options.lowPowerMode
            this[autoLowPower] = settings.options.autoLowPower
            this[lowPowerThreshold] = settings.options.lowPowerThresholdPercent
        } else if (!settings.options.dynamicBlurEnabled) this[dynamicBlur] = false
        if (!settings.options.hasLegacyDisplayPolicy || settings.options.queueAfterLyrics || !settings.options.edgeScalingEnabled) {
            this[globalHaptics] = settings.options.globalHapticsEnabled
            this[alwaysOnDisplay] = settings.options.alwaysOnDisplay
            this[theaterMode] = settings.options.theaterMode
        }
        if (settings.options.queueAfterLyrics || !settings.options.edgeScalingEnabled) this[queueAfterLyrics] = settings.options.queueAfterLyrics
        if (!settings.options.edgeScalingEnabled) this[edgeScaling] = false
    }

    private fun boundedValues(stored: Map<Preferences.Key<*>, Any>): Map<String, Any> {
        if (stored.size > AppearanceCodecLimits.KEYS) throw InputRejected(AppearanceIssue.SETTINGS_TOO_LARGE)
        val result = LinkedHashMap<String, Any>(stored.size)
        var units = 0
        fun add(count: Int) {
            if (count < 0 || count > AppearanceCodecLimits.RECORD_UNITS - units) {
                throw InputRejected(AppearanceIssue.SETTINGS_TOO_LARGE)
            }
            units += count
        }
        fun string(value: String, limit: Int = AppearanceCodecLimits.STRING_CHARACTERS) {
            if (value.length > limit) throw InputRejected(AppearanceIssue.SETTINGS_TOO_LARGE)
            add(value.length)
        }
        for ((key, value) in stored) {
            string(key.name, AppearanceCodecLimits.KEY_CHARACTERS)
            if (result.put(key.name, value) != null) throw InputRejected(AppearanceIssue.UNRECOVERABLE_SETTINGS)
            when (value) {
                is Boolean -> add(1)
                is Int, is Float -> add(4)
                is Long, is Double -> add(8)
                is String -> string(value)
                is ByteArray -> {
                    if (value.size > AppearanceCodecLimits.BINARY_BYTES) throw InputRejected(AppearanceIssue.SETTINGS_TOO_LARGE)
                    add(value.size)
                }
                is Set<*> -> {
                    if (value.size > AppearanceCodecLimits.SET_ITEMS) throw InputRejected(AppearanceIssue.SETTINGS_TOO_LARGE)
                    for (item in value) {
                        if (item !is String) throw InputRejected(AppearanceIssue.UNRECOVERABLE_SETTINGS)
                        string(item)
                    }
                }
                else -> throw InputRejected(AppearanceIssue.UNRECOVERABLE_SETTINGS)
            }
        }
        return result
    }

    /** Typed, length-framed UTF-16 code units distinguish NUL, surrogates and collection elements. */
    private fun recoveryToken(values: Map<String, Any>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DataOutputStream(DigestOutputStream(DiscardOutput, digest)).use { output ->
            output.writeInt(1)
            output.writeInt(values.size)
            for ((key, value) in values.entries.sortedBy { it.key }) {
                output.framedString(key)
                when (value) {
                    is Boolean -> { output.writeByte(1); output.writeBoolean(value) }
                    is Int -> { output.writeByte(2); output.writeInt(value) }
                    is Long -> { output.writeByte(3); output.writeLong(value) }
                    is Float -> { output.writeByte(4); output.writeInt(value.toRawBits()) }
                    is Double -> { output.writeByte(5); output.writeLong(value.toRawBits()) }
                    is String -> { output.writeByte(6); output.framedString(value) }
                    is Set<*> -> {
                        output.writeByte(7)
                        output.writeInt(value.size)
                        value.map { it as String }.sorted().forEach { output.framedString(it) }
                    }
                    is ByteArray -> { output.writeByte(8); output.writeInt(value.size); output.write(value) }
                    else -> throw InputRejected(AppearanceIssue.UNRECOVERABLE_SETTINGS)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun DataOutputStream.framedString(value: String) {
        writeInt(value.length)
        for (character in value) writeChar(character.code)
    }

    private object DiscardOutput : OutputStream() {
        override fun write(value: Int) = Unit
        override fun write(buffer: ByteArray, offset: Int, length: Int) = Unit
    }

    private class InputRejected(val issue: AppearanceIssue) : Exception(issue.name)
}

/** Bounds apply before hashing or sorting; over-limit records cannot obtain a repair token. */
internal object AppearanceCodecLimits {
    const val KEYS = 32
    const val KEY_CHARACTERS = 128
    const val STRING_CHARACTERS = 4096
    const val SET_ITEMS = 64
    const val BINARY_BYTES = 4096
    const val RECORD_UNITS = 8192
}
