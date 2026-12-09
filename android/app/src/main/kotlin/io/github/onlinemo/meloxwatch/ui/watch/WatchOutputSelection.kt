package io.github.onlinemo.meloxwatch.ui.watch

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.BuildConfig
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionIssue
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionKind
import io.github.onlinemo.meloxwatch.playback.route.OutputSelectionOption
import io.github.onlinemo.meloxwatch.ui.playback.OutputSelectionUiState
import io.github.onlinemo.meloxwatch.ui.playback.ServiceOutputSelectionClient

internal fun LazyListScope.outputSelectionContent(state: OutputSelectionUiState, client: ServiceOutputSelectionClient,
    visible: Boolean, visibleNow: () -> Boolean) {
    val snapshot = state.snapshot
    if (snapshot != null) snapshot.options.forEach { option ->
        item(key = "output:${option.token}") {
            WatchOutputChoiceRow(outputLabel(option),
                glyph = if (option.kind == OutputSelectionKind.SPEAKER) WatchGlyph.VOLUME else WatchGlyph.OUTPUT,
                selected = option.token == (snapshot.requestedToken ?: snapshot.actualToken),
                enabled = visible && !state.working && snapshot.selectable) {
                if (visibleNow()) client.request(option.token)
            }
        }
    }
    val actual = snapshot?.actualToken?.let { target -> snapshot.options.firstOrNull { it.token == target } }
    if (actual != null || BuildConfig.DEBUG) item(key = "output:actual") {
        WatchText(if (actual == null) stringResource(R.string.output_selection_actual_unknown)
            else stringResource(R.string.output_selection_actual, outputLabel(actual)))
    }
    if (BuildConfig.DEBUG) item(key = "output:scope") { WatchText(stringResource(R.string.output_selection_scope)) }
    if (state.preferenceSubmitted) item(key = "output:submitted") { WatchText(stringResource(R.string.output_selection_submitted)) }
    state.issue?.let { issue -> item(key = "output:issue") { WatchText(stringResource(when (issue) {
        OutputSelectionIssue.UNSUPPORTED -> R.string.output_selection_unsupported
        OutputSelectionIssue.UNAVAILABLE -> R.string.output_selection_unavailable
        OutputSelectionIssue.BUSY -> R.string.output_selection_busy
        OutputSelectionIssue.STALE, OutputSelectionIssue.EXPIRED -> R.string.output_selection_stale
        OutputSelectionIssue.REJECTED -> R.string.output_selection_rejected
    }), error = true) } }
    item(key = "output:refresh") {
        WatchActionRow(stringResource(R.string.output_selection_refresh), visible && !state.working) {
            if (visibleNow()) client.refresh()
        }
    }
}

@androidx.compose.runtime.Composable
private fun outputLabel(option: OutputSelectionOption): String = option.name.takeIf { it.isNotBlank() } ?: stringResource(when (option.kind) {
    OutputSelectionKind.DEFAULT -> R.string.output_selection_default
    OutputSelectionKind.SPEAKER -> R.string.output_selection_speaker
    OutputSelectionKind.HEADPHONES -> R.string.output_selection_headphones
    OutputSelectionKind.BLUETOOTH -> R.string.output_selection_bluetooth
    OutputSelectionKind.USB -> R.string.output_selection_usb
    OutputSelectionKind.OTHER -> R.string.output_selection_device
})
