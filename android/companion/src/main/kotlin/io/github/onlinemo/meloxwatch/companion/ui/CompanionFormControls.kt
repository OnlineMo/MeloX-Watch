package io.github.onlinemo.meloxwatch.companion.ui

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.companion.R

internal fun companionInputEditable(state: CompanionUiState, slot: CompanionFormSlot, ui: CompanionFormUiLease?): Boolean =
    ui != null && state.available && state.formInputs[slot]?.key == companionFormKey(state, slot)

/** Retained edits can be recovered by returning to their object; discard always needs a fresh confirmation. */
internal fun LazyListScope.companionFormItems(state: CompanionUiState, model: CompanionViewModel, ui: CompanionFormUiLease?) {
    for (slot in CompanionFormSlot.entries.filter { it.screen == state.screen }) {
        val input = state.formInputs[slot] ?: continue
        val conflict = input.key != companionFormKey(state, slot)
        if (!input.dirty || !conflict && slot != CompanionFormSlot.PLAYLIST_MOVE) continue
        item(key = "retained-form:${slot.name}") {
            var discard by remember(input, ui) { mutableStateOf(false) }
            MeloXCard {
                MeloXText(stringResource(R.string.pending_form_input), heading = true)
                MeloXText(input.value)
                if (conflict) MeloXText(stringResource(R.string.pending_form_context_changed), secondary = true)
                else MeloXText(stringResource(R.string.pending_move_input), secondary = true)
                MeloXAction(stringResource(R.string.discard_form_input), { discard = true }, enabled = ui != null && state.available)
            }
            if (discard) MeloXConfirmation(stringResource(R.string.discard_form_input),
                stringResource(R.string.discard_form_input_message), stringResource(R.string.discard_form_input),
                onConfirm = { discard = false; model.discardForm(slot, input, ui) },
                onDismiss = { discard = false })
        }
    }
}
