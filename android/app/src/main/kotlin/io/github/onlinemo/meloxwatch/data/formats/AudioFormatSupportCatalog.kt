package io.github.onlinemo.meloxwatch.data.formats

import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind

internal enum class AudioFormatPathStatus { IMPLEMENTED_PCM, PLATFORM_DECODER, PARAMETERS_UNKNOWN, OUTSIDE_BOUNDARY, BACKEND_UNAVAILABLE }

/** 实现组合与已验收设备分开；本表不查询解码器列表，也不改变实际播放准入。 */
internal data class AudioFormatSupportRule(
    val id: String,
    val containers: Set<AudioContainer>,
    val encoding: AudioEncoding,
    val profiles: Set<AudioProfile> = emptySet(),
    val sampleRates: IntRange?,
    val bits: Set<Int>? = null,
    val channels: IntRange = 1..2,
    val media3Pcm: Boolean = false,
    val systemBackend: Boolean = true,
    val exactRates: Set<Int>? = null,
) {
    fun assess(parameters: AudioFormatParameters, backend: PlaybackBackendKind): AudioFormatPathStatus {
        if (backend == PlaybackBackendKind.SYSTEM_MEDIA_PLAYER && !systemBackend) return AudioFormatPathStatus.BACKEND_UNAVAILABLE
        val rate = parameters.sampleRate ?: return AudioFormatPathStatus.PARAMETERS_UNKNOWN
        val count = parameters.channels ?: return AudioFormatPathStatus.PARAMETERS_UNKNOWN
        if (sampleRates != null && rate !in sampleRates || exactRates?.contains(rate) == false || count !in channels ||
            bits != null && parameters.bitsPerSample != null && parameters.bitsPerSample !in bits ||
            profiles.isNotEmpty() && parameters.profile != AudioProfile.UNSPECIFIED && parameters.profile !in profiles)
            return AudioFormatPathStatus.OUTSIDE_BOUNDARY
        if (sampleRates == null || bits != null && parameters.bitsPerSample == null ||
            encoding == AudioEncoding.AAC && parameters.profile == AudioProfile.UNSPECIFIED ||
            profiles.isNotEmpty() && parameters.profile == AudioProfile.UNSPECIFIED)
            return AudioFormatPathStatus.PARAMETERS_UNKNOWN
        return if (backend == PlaybackBackendKind.MEDIA3 && media3Pcm) AudioFormatPathStatus.IMPLEMENTED_PCM
            else AudioFormatPathStatus.PLATFORM_DECODER
    }
}

internal object AudioFormatSupportCatalog {
    const val VERSION = 1
    val rules = listOf(
        AudioFormatSupportRule("mp3", setOf(AudioContainer.MP3), AudioEncoding.MPEG_AUDIO, sampleRates = null),
        AudioFormatSupportRule("adts-aac", setOf(AudioContainer.ADTS), AudioEncoding.AAC,
            sampleRates = 7_350..96_000,
            exactRates = setOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)),
        AudioFormatSupportRule("mp4-aac", setOf(AudioContainer.MP4, AudioContainer.FRAGMENTED_MP4), AudioEncoding.AAC,
            setOf(AudioProfile.AAC_LC, AudioProfile.HE_AAC, AudioProfile.HE_AAC_V2), null),
        AudioFormatSupportRule("flac", setOf(AudioContainer.FLAC, AudioContainer.OGG), AudioEncoding.FLAC,
            sampleRates = 1..192_000, bits = (4..32).toSet()),
        AudioFormatSupportRule("wave-pcm", setOf(AudioContainer.WAVE), AudioEncoding.PCM,
            setOf(AudioProfile.UNCOMPRESSED), 1..192_000, setOf(8, 16, 24, 32), media3Pcm = true),
        AudioFormatSupportRule("wave-float", setOf(AudioContainer.WAVE), AudioEncoding.PCM_FLOAT,
            setOf(AudioProfile.UNCOMPRESSED), 1..192_000, setOf(32), media3Pcm = true),
        AudioFormatSupportRule("ogg-vorbis", setOf(AudioContainer.OGG), AudioEncoding.VORBIS, sampleRates = 1..192_000),
        AudioFormatSupportRule("ogg-opus", setOf(AudioContainer.OGG), AudioEncoding.OPUS, sampleRates = 48_000..48_000),
        AudioFormatSupportRule("ape", setOf(AudioContainer.APE), AudioEncoding.APE,
            setOf(AudioProfile.APE_FAST, AudioProfile.APE_NORMAL), 8_000..96_000, setOf(16),
            media3Pcm = true, systemBackend = false,
            exactRates = setOf(8_000, 11_025, 16_000, 22_050, 32_000, 44_100, 48_000, 88_200, 96_000)),
        AudioFormatSupportRule("dsd", setOf(AudioContainer.DSF, AudioContainer.DFF), AudioEncoding.DSD,
            setOf(AudioProfile.UNCOMPRESSED), 2_822_400..2_822_400, setOf(1), media3Pcm = true, systemBackend = false),
    )

    fun rule(parameters: AudioFormatParameters): AudioFormatSupportRule? = rules.firstOrNull {
        parameters.container in it.containers && parameters.encoding == it.encoding
    }

    fun assess(observation: AudioFormatObservation): AudioFormatPathStatus = rule(observation.parameters)
        ?.assess(observation.parameters, observation.environment.backend) ?: AudioFormatPathStatus.OUTSIDE_BOUNDARY
}
