package io.github.onlinemo.meloxwatch.data.lyrics.store

import kotlinx.coroutines.flow.StateFlow

object LyricsDisplayLimits {
    const val LEGACY_SCHEMA_VERSION = 1
    const val SCHEMA_VERSION = 2
    const val MIN_TEXT_SP = 14f
    const val MAX_TEXT_SP = 32f
    const val MIN_BLOCK_DP = 4f
    const val MAX_BLOCK_DP = 24f
    const val MIN_ANCHOR_FRACTION = 0.25f
    const val MAX_ANCHOR_FRACTION = 0.75f
    const val MIN_MARGIN_DP = 0f
    const val MAX_MARGIN_DP = 24f
    const val MIN_ROMANIZATION_SCALE = 0.45f
    const val MAX_ROMANIZATION_SCALE = 0.85f
    const val MIN_ROMANIZATION_OPACITY = 0.4f
    const val MAX_ROMANIZATION_OPACITY = 1f
    const val MIN_EFFECT_INTENSITY = 0f
    const val MAX_EFFECT_INTENSITY = 1.5f
    const val MIN_NON_FOCUSED_DIM = 0f
    const val MAX_NON_FOCUSED_DIM = 1f
    const val MIN_ADVANCE_MS = -500
    const val MAX_ADVANCE_MS = 800
    const val MIN_CURRENT_LINE_SCALE = 1f
    const val MAX_CURRENT_LINE_SCALE = 1.15f
    const val MIN_LONG_TONE_THRESHOLD_MS = 300
    const val MAX_LONG_TONE_THRESHOLD_MS = 1500
    const val MIN_LONG_TONE_EXPANSION = 0f
    const val MAX_LONG_TONE_EXPANSION = 0.15f
    const val MIN_WINDOW_FOCUS_FRACTION = 0.12f
    const val MAX_WINDOW_FOCUS_FRACTION = 0.5f
    const val DEFAULT_WINDOW_FOCUS_FRACTION = 0.25f
}

enum class LyricsDisplayAlignment { START, CENTER }

/** Quality requests never assert a supported frame rate; the visible renderer owns scheduling. */
enum class LyricsWordAnimationQuality { STATIC, POWER_SAVING, SMOOTH }

/** Existing anchorFraction remains a content-area coordinate, independent of the window request. */
enum class LyricsFocusCoordinateMode { CONTENT_AREA, WINDOW }

/** Bounded requests; actual text contrast, safe geometry and real timing remain renderer contracts. */
data class LyricsDisplayEffects(
    val showRomanization: Boolean = false,
    val romanizationScale: Float = 0.65f,
    val romanizationOpacity: Float = 0.9f,
    val wordAnimationQuality: LyricsWordAnimationQuality = LyricsWordAnimationQuality.STATIC,
    val glowEnabled: Boolean = false,
    val glowIntensity: Float = 1f,
    val baseBlurIntensity: Float = 0f,
    val distanceBlurIntensity: Float = 0f,
    val nonFocusedDim: Float = 0f,
    val uniformBrowseDim: Boolean = false,
    /** Positive advance affects display time only, never a track delay or confirmed seek target. */
    val advanceMs: Int = 0,
    val currentLineScale: Float = 1f,
    val longToneThresholdMs: Int = 950,
    val longToneExpansion: Float = 0f,
) {
    init {
        require(romanizationScale.isFinite() && romanizationScale in LyricsDisplayLimits.MIN_ROMANIZATION_SCALE..LyricsDisplayLimits.MAX_ROMANIZATION_SCALE)
        require(romanizationOpacity.isFinite() && romanizationOpacity in LyricsDisplayLimits.MIN_ROMANIZATION_OPACITY..LyricsDisplayLimits.MAX_ROMANIZATION_OPACITY)
        require(glowIntensity.isFinite() && glowIntensity in LyricsDisplayLimits.MIN_EFFECT_INTENSITY..LyricsDisplayLimits.MAX_EFFECT_INTENSITY)
        require(baseBlurIntensity.isFinite() && baseBlurIntensity in LyricsDisplayLimits.MIN_EFFECT_INTENSITY..LyricsDisplayLimits.MAX_EFFECT_INTENSITY)
        require(distanceBlurIntensity.isFinite() && distanceBlurIntensity in LyricsDisplayLimits.MIN_EFFECT_INTENSITY..LyricsDisplayLimits.MAX_EFFECT_INTENSITY)
        require(nonFocusedDim.isFinite() && nonFocusedDim in LyricsDisplayLimits.MIN_NON_FOCUSED_DIM..LyricsDisplayLimits.MAX_NON_FOCUSED_DIM)
        require(advanceMs in LyricsDisplayLimits.MIN_ADVANCE_MS..LyricsDisplayLimits.MAX_ADVANCE_MS)
        require(currentLineScale.isFinite() && currentLineScale in LyricsDisplayLimits.MIN_CURRENT_LINE_SCALE..LyricsDisplayLimits.MAX_CURRENT_LINE_SCALE)
        require(longToneThresholdMs in LyricsDisplayLimits.MIN_LONG_TONE_THRESHOLD_MS..LyricsDisplayLimits.MAX_LONG_TONE_THRESHOLD_MS)
        require(longToneExpansion.isFinite() && longToneExpansion in LyricsDisplayLimits.MIN_LONG_TONE_EXPANSION..LyricsDisplayLimits.MAX_LONG_TONE_EXPANSION)
    }

    companion object {
        /** Schema1 and existing constructor calls preserve their previous static appearance. */
        val LEGACY = LyricsDisplayEffects()

        /** An explicit profile; missing auxiliary text still has no synthetic romanization. */
        val REFERENCE = LyricsDisplayEffects(
            showRomanization = true,
            romanizationScale = 0.65f,
            romanizationOpacity = 0.9f,
            wordAnimationQuality = LyricsWordAnimationQuality.SMOOTH,
            glowEnabled = true,
            glowIntensity = 1f,
            baseBlurIntensity = 0.8f,
            distanceBlurIntensity = 1.05f,
            nonFocusedDim = 1f,
            uniformBrowseDim = true,
            advanceMs = 200,
            currentLineScale = 1.02f,
            longToneThresholdMs = 950,
            longToneExpansion = 0.05f,
        )
    }
}

/** Only persisted display choices; actual system font scale and round-safe layout remain in UI. */
data class LyricsDisplayPreferences(
    val revision: Long = 0L,
    val textSizeSp: Float = 18f,
    val blockSpacingDp: Float = 12f,
    val alignment: LyricsDisplayAlignment = LyricsDisplayAlignment.CENTER,
    val anchorFraction: Float = 0.5f,
    val horizontalMarginDp: Float = 0f,
    val showTranslation: Boolean = true,
    val emphasizeWords: Boolean = false,
    /** Old display-file value survives round trips; saved appearance settings alone control F-103. */
    val legacyKeepScreenOn: Boolean = false,
    val effects: LyricsDisplayEffects = LyricsDisplayEffects.LEGACY,
    val focusCoordinateMode: LyricsFocusCoordinateMode = LyricsFocusCoordinateMode.CONTENT_AREA,
    val windowFocusFraction: Float = LyricsDisplayLimits.DEFAULT_WINDOW_FOCUS_FRACTION,
) {
    init {
        require(revision >= 0L)
        require(textSizeSp.isFinite() && textSizeSp in LyricsDisplayLimits.MIN_TEXT_SP..LyricsDisplayLimits.MAX_TEXT_SP)
        require(blockSpacingDp.isFinite() && blockSpacingDp in LyricsDisplayLimits.MIN_BLOCK_DP..LyricsDisplayLimits.MAX_BLOCK_DP)
        require(anchorFraction.isFinite() && anchorFraction in LyricsDisplayLimits.MIN_ANCHOR_FRACTION..LyricsDisplayLimits.MAX_ANCHOR_FRACTION)
        require(horizontalMarginDp.isFinite() && horizontalMarginDp in LyricsDisplayLimits.MIN_MARGIN_DP..LyricsDisplayLimits.MAX_MARGIN_DP)
        require(windowFocusFraction.isFinite() && windowFocusFraction in LyricsDisplayLimits.MIN_WINDOW_FOCUS_FRACTION..LyricsDisplayLimits.MAX_WINDOW_FOCUS_FRACTION)
    }

    /** Legacy representation is valid only when every new request matches the compatible profile. */
    val hasLegacyEffects: Boolean
        get() = effects == LyricsDisplayEffects.LEGACY && focusCoordinateMode == LyricsFocusCoordinateMode.CONTENT_AREA &&
            windowFocusFraction == LyricsDisplayLimits.DEFAULT_WINDOW_FOCUS_FRACTION

    companion object {
        /** Empty storage and an explicit defaults preview select this profile without a read-time write. */
        fun referenceDefaults(revision: Long = 0L): LyricsDisplayPreferences = LyricsDisplayPreferences(
            revision = revision,
            emphasizeWords = true,
            effects = LyricsDisplayEffects.REFERENCE,
            focusCoordinateMode = LyricsFocusCoordinateMode.WINDOW,
        )
    }
}

enum class LyricsDisplayIssue {
    IO, CORRUPT_FILE, UNSUPPORTED_SCHEMA, INVALID_FIELDS, INVALID_REVISION, REVISION_EXHAUSTED, BUSY, LOW_MEMORY,
}

sealed interface LyricsDisplayState {
    data object Loading : LyricsDisplayState
    /** persisted=false is an actually empty file/store, not an asserted successful save. */
    data class Ready(val preferences: LyricsDisplayPreferences, val persisted: Boolean) : LyricsDisplayState
    /** Last confirmed values may be rendered read-only; unavailable never authorizes a repair write. */
    data class Unavailable(val lastKnown: LyricsDisplayPreferences?, val issue: LyricsDisplayIssue) : LyricsDisplayState
}

enum class LyricsDisplayResetConfirmation { CANCELLED, CONFIRMED }

sealed interface LyricsDisplayWriteResult {
    data class Saved(val preferences: LyricsDisplayPreferences) : LyricsDisplayWriteResult
    data class Unchanged(val preferences: LyricsDisplayPreferences) : LyricsDisplayWriteResult
    data class Conflict(val current: LyricsDisplayPreferences) : LyricsDisplayWriteResult
    data class Cancelled(val current: LyricsDisplayPreferences?) : LyricsDisplayWriteResult
    data class Failed(val current: LyricsDisplayPreferences?, val issue: LyricsDisplayIssue) : LyricsDisplayWriteResult
}

interface LyricsDisplayStore {
    val state: StateFlow<LyricsDisplayState>

    /** Atomic DataStore CAS; next retains expectedRevision, changed success increments once. */
    suspend fun save(expectedRevision: Long, next: LyricsDisplayPreferences): LyricsDisplayWriteResult

    /** Resets only this display file, leaving fonts, lyric associations, music and grants intact. */
    suspend fun reset(expectedRevision: Long, confirmation: LyricsDisplayResetConfirmation): LyricsDisplayWriteResult

    /** Wakes a single failed observation; it does not queue retries or rewrite a corrupt file. */
    fun retryRead()
}
