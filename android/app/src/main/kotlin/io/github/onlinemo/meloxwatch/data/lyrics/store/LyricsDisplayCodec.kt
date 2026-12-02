package io.github.onlinemo.meloxwatch.data.lyrics.store

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey

internal data class DecodedLyricsDisplay(
    val preferences: LyricsDisplayPreferences?,
    val persisted: Boolean,
    val issue: LyricsDisplayIssue? = null,
)

/** A malformed or unknown envelope stays read-only; decoding never invents a saved default. */
internal object LyricsDisplayCodec {
    private val schema = intPreferencesKey("schema_version")
    private val revision = longPreferencesKey("revision")
    private val textSize = floatPreferencesKey("text_size_sp")
    private val blockSpacing = floatPreferencesKey("block_spacing_dp")
    private val alignment = stringPreferencesKey("alignment")
    private val anchor = floatPreferencesKey("anchor_fraction")
    private val margin = floatPreferencesKey("horizontal_margin_dp")
    private val translation = booleanPreferencesKey("show_translation")
    private val words = booleanPreferencesKey("emphasize_words")
    private val keepScreen = booleanPreferencesKey("keep_screen_on")
    private val focusMode = stringPreferencesKey("focus_coordinate_mode")
    private val windowFocus = floatPreferencesKey("window_focus_fraction")
    private val romanization = booleanPreferencesKey("show_romanization")
    private val romanizationScale = floatPreferencesKey("romanization_scale")
    private val romanizationOpacity = floatPreferencesKey("romanization_opacity")
    private val wordAnimation = stringPreferencesKey("word_animation_quality")
    private val glow = booleanPreferencesKey("glow_enabled")
    private val glowIntensity = floatPreferencesKey("glow_intensity")
    private val baseBlur = floatPreferencesKey("base_blur_intensity")
    private val distanceBlur = floatPreferencesKey("distance_blur_intensity")
    private val nonFocusedDim = floatPreferencesKey("non_focused_dim")
    private val uniformBrowseDim = booleanPreferencesKey("uniform_browse_dim")
    private val advance = intPreferencesKey("advance_ms")
    private val currentLineScale = floatPreferencesKey("current_line_scale")
    private val longToneThreshold = intPreferencesKey("long_tone_threshold_ms")
    private val longToneExpansion = floatPreferencesKey("long_tone_expansion")
    private val legacyNames = setOf(schema.name, revision.name, textSize.name, blockSpacing.name,
        alignment.name, anchor.name, margin.name, translation.name, words.name, keepScreen.name)
    private val canonicalNames = legacyNames + setOf(focusMode.name, windowFocus.name, romanization.name,
        romanizationScale.name, romanizationOpacity.name, wordAnimation.name, glow.name, glowIntensity.name,
        baseBlur.name, distanceBlur.name, nonFocusedDim.name, uniformBrowseDim.name, advance.name,
        currentLineScale.name, longToneThreshold.name, longToneExpansion.name)

    fun decode(stored: Preferences): DecodedLyricsDisplay {
        val entries = stored.asMap()
        if (entries.isEmpty()) return DecodedLyricsDisplay(LyricsDisplayPreferences.referenceDefaults(), persisted = false)
        if (entries.size > canonicalNames.size) return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        // Typed getters would cast a corrupt/old value before its type was checked.
        val raw = entries.entries.associate { it.key.name to it.value }
        val storedSchema = raw[schema.name] as? Int ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val acceptedNames = when (storedSchema) {
            LyricsDisplayLimits.LEGACY_SCHEMA_VERSION -> legacyNames
            LyricsDisplayLimits.SCHEMA_VERSION -> canonicalNames
            else -> return rejected(LyricsDisplayIssue.UNSUPPORTED_SCHEMA)
        }
        if (entries.size != acceptedNames.size || raw.keys != acceptedNames) return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedRevision = raw[revision.name] as? Long ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedText = raw[textSize.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedBlock = raw[blockSpacing.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedAlignment = (raw[alignment.name] as? String)?.takeIf { it.length <= 6 }?.let { name ->
            LyricsDisplayAlignment.entries.firstOrNull { it.name == name }
        } ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedAnchor = raw[anchor.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedMargin = raw[margin.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedTranslation = raw[translation.name] as? Boolean ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedWords = raw[words.name] as? Boolean ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val storedKeepScreen = raw[keepScreen.name] as? Boolean ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        val legacy = storedSchema == LyricsDisplayLimits.LEGACY_SCHEMA_VERSION
        val storedFocusMode = if (legacy) LyricsFocusCoordinateMode.CONTENT_AREA else {
            (raw[focusMode.name] as? String)?.takeIf { it.length <= 12 }?.let { name ->
                LyricsFocusCoordinateMode.entries.firstOrNull { it.name == name }
            } ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        }
        val storedWindowFocus = if (legacy) LyricsDisplayLimits.DEFAULT_WINDOW_FOCUS_FRACTION else {
            raw[windowFocus.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        }
        val storedWordAnimation = if (legacy) LyricsWordAnimationQuality.STATIC else {
            (raw[wordAnimation.name] as? String)?.takeIf { it.length <= 12 }?.let { name ->
                LyricsWordAnimationQuality.entries.firstOrNull { it.name == name }
            } ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS)
        }
        return try {
            val effects = if (legacy) LyricsDisplayEffects.LEGACY else LyricsDisplayEffects(
                showRomanization = raw[romanization.name] as? Boolean ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                romanizationScale = raw[romanizationScale.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                romanizationOpacity = raw[romanizationOpacity.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                wordAnimationQuality = storedWordAnimation,
                glowEnabled = raw[glow.name] as? Boolean ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                glowIntensity = raw[glowIntensity.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                baseBlurIntensity = raw[baseBlur.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                distanceBlurIntensity = raw[distanceBlur.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                nonFocusedDim = raw[nonFocusedDim.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                uniformBrowseDim = raw[uniformBrowseDim.name] as? Boolean ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                advanceMs = raw[advance.name] as? Int ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                currentLineScale = raw[currentLineScale.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                longToneThresholdMs = raw[longToneThreshold.name] as? Int ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
                longToneExpansion = raw[longToneExpansion.name] as? Float ?: return rejected(LyricsDisplayIssue.INVALID_FIELDS),
            )
            DecodedLyricsDisplay(LyricsDisplayPreferences(storedRevision, storedText, storedBlock, storedAlignment,
                storedAnchor, storedMargin, storedTranslation, storedWords, storedKeepScreen,
                effects, storedFocusMode, storedWindowFocus), persisted = true)
        } catch (_: IllegalArgumentException) { rejected(LyricsDisplayIssue.INVALID_FIELDS) }
    }

    fun encode(preferences: LyricsDisplayPreferences): Preferences = mutablePreferencesOf(
        schema to LyricsDisplayLimits.SCHEMA_VERSION,
        revision to preferences.revision,
        textSize to preferences.textSizeSp,
        blockSpacing to preferences.blockSpacingDp,
        alignment to preferences.alignment.name,
        anchor to preferences.anchorFraction,
        margin to preferences.horizontalMarginDp,
        translation to preferences.showTranslation,
        words to preferences.emphasizeWords,
        keepScreen to preferences.legacyKeepScreenOn,
        focusMode to preferences.focusCoordinateMode.name,
        windowFocus to preferences.windowFocusFraction,
        romanization to preferences.effects.showRomanization,
        romanizationScale to preferences.effects.romanizationScale,
        romanizationOpacity to preferences.effects.romanizationOpacity,
        wordAnimation to preferences.effects.wordAnimationQuality.name,
        glow to preferences.effects.glowEnabled,
        glowIntensity to preferences.effects.glowIntensity,
        baseBlur to preferences.effects.baseBlurIntensity,
        distanceBlur to preferences.effects.distanceBlurIntensity,
        nonFocusedDim to preferences.effects.nonFocusedDim,
        uniformBrowseDim to preferences.effects.uniformBrowseDim,
        advance to preferences.effects.advanceMs,
        currentLineScale to preferences.effects.currentLineScale,
        longToneThreshold to preferences.effects.longToneThresholdMs,
        longToneExpansion to preferences.effects.longToneExpansion,
    )

    private fun rejected(issue: LyricsDisplayIssue) = DecodedLyricsDisplay(null, persisted = true, issue = issue)
}
