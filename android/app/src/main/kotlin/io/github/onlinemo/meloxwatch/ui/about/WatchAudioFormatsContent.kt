package io.github.onlinemo.meloxwatch.ui.about

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.res.stringResource
import io.github.onlinemo.meloxwatch.R
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatObservation
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatObservationStage
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatPathStatus
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatSupportCatalog
import io.github.onlinemo.meloxwatch.data.formats.AudioOutputRoute
import io.github.onlinemo.meloxwatch.data.formats.AudioProfile
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import io.github.onlinemo.meloxwatch.ui.watch.WatchActionRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchInformationRow
import io.github.onlinemo.meloxwatch.ui.watch.WatchText

/** 小屏逐行显示实际组合，表的实现边界不会把运行观察升级为设备验收。 */
internal fun LazyListScope.watchAudioFormatsContent(state: AboutUiState, model: AboutViewModel) {
    item("formats:contract") {
        WatchText(stringResource(R.string.formats_contract, AudioFormatSupportCatalog.VERSION), primary = true)
        WatchText(stringResource(R.string.formats_unverified))
    }
    state.currentFormat?.let { observation ->
        item("formats:current-title") { WatchText(stringResource(R.string.formats_current), primary = true) }
        formatObservationRows("formats:current", observation)
    }
    if (state.currentFormat == null) item("formats:current-empty") { WatchText(stringResource(R.string.formats_current_unknown)) }
    if (state.formatReadFailed) item("formats:read-failure") {
        WatchText(stringResource(R.string.formats_record_failure), error = true)
        WatchActionRow(stringResource(R.string.help_retry), !state.reading, onClick = model::retryPage)
    }
    item("formats:rules-title") { WatchText(stringResource(R.string.formats_paths), primary = true) }
    for (rule in AudioFormatSupportCatalog.rules) {
        item("formats:rule:${rule.id}") {
            WatchText("${rule.containers.joinToString("/") { it.name }} · ${rule.encoding.name}", primary = true)
            val uncompressed = stringResource(R.string.formats_uncompressed)
            val unknown = stringResource(R.string.formats_unknown)
            WatchInformationRow(stringResource(R.string.formats_profile), if (rule.profiles.isEmpty())
                stringResource(R.string.formats_profile_actual) else rule.profiles.joinToString("/") { profileName(it, uncompressed, unknown) })
            val rates = rule.sampleRates
            val rateText = when {
                rule.exactRates != null -> rule.exactRates.sorted().joinToString(" / ")
                rates == null -> stringResource(R.string.formats_rate_actual)
                rates.first == rates.last -> "${rates.first} Hz"
                else -> "${rates.first}–${rates.last} Hz"
            }
            WatchInformationRow(stringResource(R.string.formats_input_rate), rateText)
            WatchInformationRow(stringResource(R.string.formats_input_bits), rule.bits?.sorted()?.joinToString(" / ")
                ?: stringResource(R.string.formats_compressed_bits))
            WatchInformationRow(stringResource(R.string.formats_channels), "${rule.channels.first}–${rule.channels.last}")
            WatchText(stringResource(if (rule.media3Pcm) R.string.formats_media3_pcm else R.string.formats_media3_platform))
            WatchText(stringResource(if (rule.systemBackend) R.string.formats_system_platform else R.string.formats_system_custom_unavailable))
            WatchText(stringResource(R.string.formats_route_boundary))
        }
    }
    item("formats:records-title") {
        WatchText(stringResource(R.string.formats_records), primary = true)
        WatchText(stringResource(R.string.formats_records_scope))
        WatchActionRow(stringResource(R.string.formats_read_records), !state.reading, onClick = model::retryPage)
    }
    if (state.formats.isEmpty() && !state.formatReadFailed) item("formats:records-empty") { WatchText(stringResource(R.string.formats_records_empty)) }
    state.formats.asReversed().forEachIndexed { index, observation -> formatObservationRows("formats:record:$index", observation) }
}

private fun LazyListScope.formatObservationRows(key: String, observation: AudioFormatObservation) {
    val parameters = observation.parameters
    val environment = observation.environment
    item("$key:identity") {
        WatchText("${parameters.container.name} · ${parameters.encoding.name}", primary = true)
        WatchInformationRow(stringResource(R.string.formats_profile), profileName(parameters.profile,
            stringResource(R.string.formats_uncompressed), stringResource(R.string.formats_unknown)))
        WatchText(stringResource(when (AudioFormatSupportCatalog.assess(observation)) {
            AudioFormatPathStatus.IMPLEMENTED_PCM -> R.string.formats_implemented_pcm
            AudioFormatPathStatus.PLATFORM_DECODER -> R.string.formats_platform_decoder
            AudioFormatPathStatus.PARAMETERS_UNKNOWN -> R.string.formats_parameters_unknown
            AudioFormatPathStatus.OUTSIDE_BOUNDARY -> R.string.formats_outside_boundary
            AudioFormatPathStatus.BACKEND_UNAVAILABLE -> R.string.formats_backend_unavailable
        }))
        WatchText(stringResource(if (observation.stage == AudioFormatObservationStage.PLAYBACK_STATE_OBSERVED)
            R.string.formats_playback_observed else R.string.formats_extracted))
    }
    item("$key:parameters") {
        WatchInformationRow(stringResource(R.string.formats_input_rate), parameters.sampleRate?.let { "$it Hz" } ?: stringResource(R.string.formats_unknown))
        WatchInformationRow(stringResource(R.string.formats_input_bits), parameters.bitsPerSample?.toString() ?: stringResource(R.string.formats_compressed_bits))
        WatchInformationRow(stringResource(R.string.formats_channels), parameters.channels?.toString() ?: stringResource(R.string.formats_unknown))
        WatchInformationRow(stringResource(R.string.formats_pcm), if (parameters.pcmSampleRate != null && parameters.pcmBitsPerSample != null)
            "${parameters.pcmSampleRate} Hz · ${parameters.pcmBitsPerSample} bit" else stringResource(R.string.formats_unknown))
    }
    item("$key:environment") {
        WatchInformationRow(stringResource(R.string.formats_backend), stringResource(if (environment.backend == PlaybackBackendKind.MEDIA3)
            R.string.native_settings_backend_media3 else R.string.native_settings_backend_system))
        WatchInformationRow(stringResource(R.string.formats_output), stringResource(when (environment.route) {
            AudioOutputRoute.PERSONAL -> R.string.formats_personal
            AudioOutputRoute.SPEAKER -> R.string.formats_speaker
            AudioOutputRoute.UNKNOWN -> R.string.formats_unknown
        }))
        WatchText("API ${environment.api} · ${environment.abi.name}")
        WatchText(stringResource(R.string.formats_build, environment.build.name, environment.build.code.toString()))
        WatchInformationRow("SHA-256", environment.apkSha256?.take(12) ?: stringResource(R.string.formats_unknown))
        WatchText(stringResource(R.string.formats_validation_version, observation.contractVersion, observation.deviceAcceptanceVersion))
    }
}

private fun profileName(profile: AudioProfile, uncompressed: String, unknown: String): String = when (profile) {
    AudioProfile.AAC_LC -> "AAC LC"
    AudioProfile.HE_AAC -> "HE-AAC"
    AudioProfile.HE_AAC_V2 -> "HE-AAC v2"
    AudioProfile.APE_FAST -> "APE 3990 Fast"
    AudioProfile.APE_NORMAL -> "APE 3990 Normal"
    AudioProfile.UNCOMPRESSED -> uncompressed
    AudioProfile.UNSPECIFIED -> unknown
}
