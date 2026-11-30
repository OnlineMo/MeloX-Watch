package io.github.onlinemo.meloxwatch.companion.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import io.github.onlinemo.meloxwatch.data.transfer.TransferDisplayKind
import io.github.onlinemo.meloxwatch.data.transfer.TransferFingerprint
import io.github.onlinemo.meloxwatch.data.transfer.TransferLimits
import java.util.Collections

internal enum class CompanionFormSlot(val maximum: Int, val screen: CompanionScreen) {
    LIBRARY_SEARCH(256, CompanionScreen.LIBRARY),
    PLAYLIST_SEARCH(256, CompanionScreen.PLAYLIST),
    PLAYLIST_CREATE(160, CompanionScreen.PLAYLIST),
    PLAYLIST_RENAME(160, CompanionScreen.PLAYLIST),
    PLAYLIST_MOVE(19, CompanionScreen.PLAYLIST),
    DISPLAY_SEARCH(256, CompanionScreen.DISPLAY),
    DISPLAY_ID(128, CompanionScreen.DISPLAY),
    DISPLAY_KIND(8, CompanionScreen.DISPLAY),
    DISPLAY_RENAME(TransferLimits.FIELD_CHARACTERS, CompanionScreen.DISPLAY),
}

/** Session changes retire controls, but reconnecting never transfers an edit to a different object. */
internal data class CompanionFormKey(
    val target: TransferFingerprint?, val entityId: String? = null, val revision: Long? = null,
    val catalogRevision: Long? = null, val rulesRevision: Long? = null, val kind: TransferDisplayKind? = null,
    val memberId: String? = null,
) { override fun toString(): String = "<local-form-object>" }

internal class CompanionTextInput private constructor(
    val key: CompanionFormKey, val value: String, private val initial: String, private val identity: Any,
) {
    val dirty: Boolean get() = value != initial
    fun edited(value: String, maximum: Int): CompanionTextInput {
        require(value.length <= maximum)
        return CompanionTextInput(key, value, initial, identity)
    }
    fun sameBinding(other: CompanionTextInput): Boolean = identity === other.identity && key == other.key
    fun committed(): CompanionTextInput = CompanionTextInput(key, value, value, Any())
    override fun toString(): String = "<unsaved-companion-input>"
    companion object {
        fun start(key: CompanionFormKey, initial: String = ""): CompanionTextInput =
            CompanionTextInput(key, initial, initial, Any())
    }
}

/** Exactly nine slots, including one move input; no row, target or page history is retained. */
internal class CompanionFormInputs(inputs: Map<CompanionFormSlot, CompanionTextInput> = emptyMap()) {
    private val entries = Collections.unmodifiableMap(inputs.toMap())
    init { require(entries.size <= CompanionFormSlot.entries.size && entries.all { it.value.value.length <= it.key.maximum }) }
    operator fun get(slot: CompanionFormSlot): CompanionTextInput? = entries[slot]
    fun replace(slot: CompanionFormSlot, value: CompanionTextInput?): CompanionFormInputs =
        CompanionFormInputs(if (value == null) entries - slot else entries + (slot to value))
    fun reconcile(state: CompanionUiState): CompanionFormInputs {
        var result = this
        for (slot in CompanionFormSlot.entries) {
            val key = companionFormKey(state, slot) ?: continue
            val old = result[slot]
            // Dirty input remains bound to its original target/revision until explicit discard.
            if (old == null || old.key != key && !old.dirty) {
                result = result.replace(slot, CompanionTextInput.start(key, companionFormInitial(state, slot)))
            }
        }
        return result
    }
    override fun toString(): String = "<bounded-companion-form-inputs>"
}

internal fun companionFormKey(state: CompanionUiState, slot: CompanionFormSlot): CompanionFormKey? {
    val target = companionThemeTarget(state)
    return when (slot) {
        CompanionFormSlot.PLAYLIST_RENAME, CompanionFormSlot.PLAYLIST_MOVE -> state.playlist?.takeIf { it.target == target }?.let {
            CompanionFormKey(it.target, it.row.playlistId, it.row.revision,
                it.libraryRevision.catalogRevision, it.libraryRevision.rulesRevision,
                memberId = if (slot == CompanionFormSlot.PLAYLIST_MOVE) state.formInputs[slot]?.key?.memberId else null)
        }
        CompanionFormSlot.DISPLAY_RENAME -> state.group?.takeIf { it.target == target }?.let {
            CompanionFormKey(it.target, it.state.entityId, it.state.revision,
                it.state.libraryRevision.catalogRevision, it.state.libraryRevision.rulesRevision, it.state.kind)
        }
        else -> CompanionFormKey(target)
    }
}

private fun companionFormInitial(state: CompanionUiState, slot: CompanionFormSlot): String = when (slot) {
    CompanionFormSlot.PLAYLIST_RENAME -> state.playlist?.row?.name.orEmpty()
    CompanionFormSlot.DISPLAY_RENAME -> state.group?.state?.currentName.orEmpty()
    CompanionFormSlot.DISPLAY_KIND -> TransferDisplayKind.ALBUM.name
    else -> ""
}

/** Scope changes are counted even when the old target, route or session later becomes current again. */
internal fun companionFormControlContext(state: CompanionUiState): List<Any?> = listOf(
    state.screen, companionThemeTarget(state), state.connection.phase, state.connection.sessionId,
    state.connection.capabilities, state.pageWindow.kind, state.pageWindow.parentId, state.trackSelection,
    state.playlist?.target, state.playlist?.row?.playlistId, state.playlist?.row?.revision, state.playlist?.libraryRevision,
    state.group?.target, state.group?.state,
)

internal class CompanionFormUiLease(internal val generation: Long) {
    override fun toString(): String = "<companion-form-control-lease>"
}

/** Lazy item disposal releases no input; only the actual page container owns this lease. */
@Composable
internal fun rememberCompanionFormUiLease(state: CompanionUiState, model: CompanionViewModel): CompanionFormUiLease? {
    val ui = remember(model, state.screen, state.formUiGeneration) {
        if (state.screen in setOf(CompanionScreen.LIBRARY, CompanionScreen.PLAYLIST, CompanionScreen.DISPLAY))
            CompanionFormUiLease(state.formUiGeneration) else null
    }
    DisposableEffect(model, ui) {
        ui?.let(model::activateFormUi)
        onDispose { ui?.let(model::disposeFormUi) }
    }
    return ui
}
