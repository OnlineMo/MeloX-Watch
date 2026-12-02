package io.github.onlinemo.meloxwatch.ui.lyrics.options

import androidx.lifecycle.SavedStateHandle
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayAlignment
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayEffects
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayIssue
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayLimits
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsDisplayPreferences
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsFocusCoordinateMode
import io.github.onlinemo.meloxwatch.data.lyrics.store.LyricsWordAnimationQuality

/** Only bounded display values survive recreation; a write, page ticket or media text never does. */
internal class LyricsDisplaySavedDrafts(private val saved: SavedStateHandle) {
    fun restore(): LyricsDisplayEditorState {
        val legacy = when {
            saved.contains(KEY_PROPOSAL) -> false
            saved.contains(LEGACY_KEY_PROPOSAL) -> true
            else -> return LyricsDisplayEditorState()
        }
        val key = if (legacy) LEGACY_KEY_PROPOSAL else KEY_PROPOSAL
        val fields = saved.get<Any?>(key) as? List<*>
        val count = if (legacy) LEGACY_FIELD_COUNT else FIELD_COUNT
        val version = if (legacy) LEGACY_FORMAT_VERSION else FORMAT_VERSION
        if (fields == null || fields.size != count || fields[0] as? Int != version) return rejected()
        val revision = fields[1] as? Long ?: return rejected()
        val textSize = fields[2] as? Float ?: return rejected()
        val blockSpacing = fields[3] as? Float ?: return rejected()
        val alignment = when (fields[4] as? Int) {
            0 -> LyricsDisplayAlignment.START
            1 -> LyricsDisplayAlignment.CENTER
            else -> return rejected()
        }
        val anchor = fields[5] as? Float ?: return rejected()
        val margin = fields[6] as? Float ?: return rejected()
        val translation = fields[7] as? Boolean ?: return rejected()
        val words = fields[8] as? Boolean ?: return rejected()
        val legacyKeepScreenOn = fields[9] as? Boolean ?: return rejected()
        val focusMode = if (legacy) LyricsFocusCoordinateMode.CONTENT_AREA else when (fields[10] as? Int) {
            0 -> LyricsFocusCoordinateMode.CONTENT_AREA
            1 -> LyricsFocusCoordinateMode.WINDOW
            else -> return rejected()
        }
        val windowFocus = if (legacy) LyricsDisplayLimits.DEFAULT_WINDOW_FOCUS_FRACTION else {
            fields[11] as? Float ?: return rejected()
        }
        val wordAnimation = if (legacy) LyricsWordAnimationQuality.STATIC else when (fields[15] as? Int) {
            0 -> LyricsWordAnimationQuality.STATIC
            1 -> LyricsWordAnimationQuality.POWER_SAVING
            2 -> LyricsWordAnimationQuality.SMOOTH
            else -> return rejected()
        }
        val proposal = try {
            val effects = if (legacy) LyricsDisplayEffects.LEGACY else LyricsDisplayEffects(
                showRomanization = fields[12] as? Boolean ?: return rejected(),
                romanizationScale = fields[13] as? Float ?: return rejected(),
                romanizationOpacity = fields[14] as? Float ?: return rejected(),
                wordAnimationQuality = wordAnimation,
                glowEnabled = fields[16] as? Boolean ?: return rejected(),
                glowIntensity = fields[17] as? Float ?: return rejected(),
                baseBlurIntensity = fields[18] as? Float ?: return rejected(),
                distanceBlurIntensity = fields[19] as? Float ?: return rejected(),
                nonFocusedDim = fields[20] as? Float ?: return rejected(),
                uniformBrowseDim = fields[21] as? Boolean ?: return rejected(),
                advanceMs = fields[22] as? Int ?: return rejected(),
                currentLineScale = fields[23] as? Float ?: return rejected(),
                longToneThresholdMs = fields[24] as? Int ?: return rejected(),
                longToneExpansion = fields[25] as? Float ?: return rejected(),
            )
            LyricsDisplayPreferences(revision, textSize, blockSpacing, alignment, anchor, margin,
                translation, words, legacyKeepScreenOn, effects, focusMode, windowFocus)
        } catch (_: IllegalArgumentException) { return rejected() }
        // A fresh owner cannot tell whether an interrupted save committed. Existing review logic
        // checks verified storage before this proposal may preview or be explicitly saved again.
        return LyricsDisplayEditorState(retry = proposal)
    }

    fun record(proposal: LyricsDisplayPreferences?) {
        if (proposal == null) {
            saved.remove<Any?>(KEY_PROPOSAL)
            saved.remove<Any?>(LEGACY_KEY_PROPOSAL)
            return
        }
        saved[KEY_PROPOSAL] = arrayListOf<Any>(FORMAT_VERSION, proposal.revision, proposal.textSizeSp,
            proposal.blockSpacingDp, when (proposal.alignment) {
                LyricsDisplayAlignment.START -> 0
                LyricsDisplayAlignment.CENTER -> 1
            }, proposal.anchorFraction,
            proposal.horizontalMarginDp, proposal.showTranslation, proposal.emphasizeWords,
            proposal.legacyKeepScreenOn, when (proposal.focusCoordinateMode) {
                LyricsFocusCoordinateMode.CONTENT_AREA -> 0
                LyricsFocusCoordinateMode.WINDOW -> 1
            }, proposal.windowFocusFraction, proposal.effects.showRomanization,
            proposal.effects.romanizationScale, proposal.effects.romanizationOpacity,
            when (proposal.effects.wordAnimationQuality) {
                LyricsWordAnimationQuality.STATIC -> 0
                LyricsWordAnimationQuality.POWER_SAVING -> 1
                LyricsWordAnimationQuality.SMOOTH -> 2
            }, proposal.effects.glowEnabled, proposal.effects.glowIntensity,
            proposal.effects.baseBlurIntensity, proposal.effects.distanceBlurIntensity,
            proposal.effects.nonFocusedDim, proposal.effects.uniformBrowseDim,
            proposal.effects.advanceMs, proposal.effects.currentLineScale,
            proposal.effects.longToneThresholdMs, proposal.effects.longToneExpansion)
        saved.remove<Any?>(LEGACY_KEY_PROPOSAL)
    }

    private fun rejected(): LyricsDisplayEditorState {
        saved.remove<Any?>(KEY_PROPOSAL)
        saved.remove<Any?>(LEGACY_KEY_PROPOSAL)
        return LyricsDisplayEditorState(issue = LyricsDisplayIssue.INVALID_FIELDS,
            notice = LyricsDisplayNotice.READ_REQUIRED)
    }

    companion object {
        internal const val LEGACY_KEY_PROPOSAL = "lyrics_display:proposal_v1"
        internal const val KEY_PROPOSAL = "lyrics_display:proposal_v2"
        private const val LEGACY_FORMAT_VERSION = 1
        private const val LEGACY_FIELD_COUNT = 10
        private const val FORMAT_VERSION = 2
        private const val FIELD_COUNT = 26
    }
}
