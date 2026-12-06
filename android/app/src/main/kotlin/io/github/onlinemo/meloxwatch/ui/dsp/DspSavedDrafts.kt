package io.github.onlinemo.meloxwatch.ui.dsp

import androidx.lifecycle.SavedStateHandle
import io.github.onlinemo.meloxwatch.playback.dsp.DspLimits
import io.github.onlinemo.meloxwatch.playback.dsp.DspPreset
import io.github.onlinemo.meloxwatch.playback.dsp.DspSettings
import io.github.onlinemo.meloxwatch.playback.dsp.DspStored
import io.github.onlinemo.meloxwatch.playback.dsp.ReplayGainMode

/** 原基线和未保存值共同保留；恢复本身不建立预览、写入或播放许可。 */
data class DspDraftProposal(
    val baseline: DspStored,
    val proposed: DspStored,
    val presetName: String = "",
    val renamePresetId: String? = null,
) {
    init {
        require(baseline.revision == proposed.revision)
        require(validDspPresetInput(presetName))
        require(renamePresetId == null || proposed.presets.any { it.id == renamePresetId })
    }

    fun immutableCopy(): DspDraftProposal = copy(baseline = baseline.immutableCopy(), proposed = proposed.immutableCopy())
}

internal fun validDspPresetInput(value: String): Boolean = value.length <= DspLimits.MAX_NAME_CHARACTERS &&
    value.none(Char::isISOControl) && value.codePoints().noneMatch { it in 0xd800..0xdfff }

/** 只保存有界 primitive 列表；原生句柄、预览所有者、确认和未完成命令没有恢复字段。 */
internal class DspSavedDrafts(private val saved: SavedStateHandle) {
    private var lastRecorded: DspDraftProposal? = null

    fun restore(): DspDraftProposal? {
        if (!saved.contains(KEY_PROPOSAL)) return null
        val fields = saved.get<Any?>(KEY_PROPOSAL) as? List<*>
        val restored = try {
            require(fields != null && fields.size in MIN_FIELDS..MAX_FIELDS)
            val reader = Reader(fields)
            require(reader.integer() == FORMAT_VERSION)
            val baseline = reader.stored()
            val proposed = reader.stored()
            val name = reader.text()
            val rename = reader.text().ifEmpty { null }
            require(reader.finished())
            DspDraftProposal(baseline, proposed, name, rename)
        } catch (_: IllegalArgumentException) {
            saved.remove<Any?>(KEY_PROPOSAL)
            null
        }
        lastRecorded = restored
        return restored
    }

    fun record(proposal: DspDraftProposal?) {
        if (proposal == lastRecorded) return
        if (proposal == null) saved.remove<Any?>(KEY_PROPOSAL)
        else {
            val frozen = proposal.immutableCopy()
            val fields = ArrayList<Any>()
            fields.add(FORMAT_VERSION)
            fields.stored(frozen.baseline)
            fields.stored(frozen.proposed)
            fields.add(frozen.presetName)
            fields.add(frozen.renamePresetId.orEmpty())
            check(fields.size in MIN_FIELDS..MAX_FIELDS)
            saved[KEY_PROPOSAL] = fields
        }
        lastRecorded = proposal?.immutableCopy()
    }

    private fun MutableList<Any>.stored(value: DspStored) {
        add(value.revision)
        val settings = value.settings
        add(settings.equalizerEnabled)
        addAll(settings.bandGainTenthsDb)
        add(settings.selectedPresetId.orEmpty())
        add(settings.replayGainMode.name)
        add(settings.preampTenthsDb)
        add(settings.preventClipping)
        add(settings.leftPercent)
        add(settings.rightPercent)
        add(settings.limiterEnabled)
        add(settings.limiterThresholdTenthsDb)
        add(settings.limiterAttackMicros)
        add(settings.limiterReleaseMillis)
        add(settings.limiterLookaheadMillis)
        add(value.presets.size)
        for (preset in value.presets) {
            add(preset.id)
            add(preset.name)
            addAll(preset.bandGainTenthsDb)
        }
    }

    private class Reader(private val fields: List<*>) {
        private var index = 0
        private fun field(): Any? = fields.getOrNull(index++)
        fun integer(): Int = field() as? Int ?: invalid()
        private fun long(): Long = field() as? Long ?: invalid()
        private fun boolean(): Boolean = field() as? Boolean ?: invalid()
        fun text(): String = (field() as? String ?: invalid()).also { require(validDspPresetInput(it)) }
        fun finished(): Boolean = index == fields.size

        fun stored(): DspStored {
            val revision = long()
            val equalizer = boolean()
            val gains = List(DspLimits.FREQUENCIES_HZ.size) { integer() }
            val selected = text().ifEmpty { null }
            val modeName = text()
            val mode = ReplayGainMode.entries.firstOrNull { it.name == modeName } ?: invalid()
            val settings = DspSettings(equalizer, gains, selected, mode, integer(), boolean(), integer(), integer(),
                boolean(), integer(), integer(), integer(), integer())
            val count = integer()
            require(count in 0..DspLimits.MAX_PRESETS)
            val presets = List(count) { DspPreset(text(), text(), List(DspLimits.FREQUENCIES_HZ.size) { integer() }) }
            return DspStored(revision, settings, presets)
        }

        private fun invalid(): Nothing = throw IllegalArgumentException("Invalid DSP saved draft")
    }

    companion object {
        internal const val KEY_PROPOSAL = "dsp.editor.proposal-v1"
        private const val FORMAT_VERSION = 1
        private val MIN_FIELDS = 3 + 2 * (14 + DspLimits.FREQUENCIES_HZ.size)
        private val MAX_FIELDS = MIN_FIELDS + 2 * DspLimits.MAX_PRESETS * (2 + DspLimits.FREQUENCIES_HZ.size)
    }
}
