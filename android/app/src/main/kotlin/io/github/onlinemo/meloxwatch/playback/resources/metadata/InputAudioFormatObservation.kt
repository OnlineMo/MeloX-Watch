package io.github.onlinemo.meloxwatch.playback.resources.metadata

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import io.github.onlinemo.meloxwatch.data.formats.AudioContainer
import io.github.onlinemo.meloxwatch.data.formats.AudioEncoding
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatParameters
import io.github.onlinemo.meloxwatch.data.formats.AudioProfile

/** 实际 extractor 的格式随音轨保留；预读后项不能冒充当前来源或设备验收。 */
@UnstableApi
internal class InputAudioFormatObservation(
    private val source: Uri,
    private val parameters: AudioFormatParameters,
) : Metadata.Entry {
    fun forSource(uri: Uri): AudioFormatParameters? = parameters.takeIf { source == uri && uri.scheme == "content" }
}

@UnstableApi
internal fun extractedAudioParameters(kind: GuardedContainer, format: Format): AudioFormatParameters {
    val encoding = when (format.sampleMimeType) {
        MimeTypes.AUDIO_MPEG -> AudioEncoding.MPEG_AUDIO
        MimeTypes.AUDIO_AAC -> AudioEncoding.AAC
        MimeTypes.AUDIO_FLAC -> AudioEncoding.FLAC
        MimeTypes.AUDIO_RAW -> if (format.pcmEncoding == C.ENCODING_PCM_FLOAT) AudioEncoding.PCM_FLOAT else AudioEncoding.PCM
        MimeTypes.AUDIO_VORBIS -> AudioEncoding.VORBIS
        MimeTypes.AUDIO_OPUS -> AudioEncoding.OPUS
        else -> AudioEncoding.UNKNOWN
    }
    val profile = when {
        // ADTS 的两位字段只描述 core；Reader 的规范化 codecs 不能排除隐式 SBR/PS。
        kind == GuardedContainer.ADTS -> AudioProfile.UNSPECIFIED
        encoding == AudioEncoding.AAC -> when (format.codecs?.takeIf { it.length <= 64 }) {
            "mp4a.40.2" -> AudioProfile.AAC_LC
            "mp4a.40.5" -> AudioProfile.HE_AAC
            "mp4a.40.29" -> AudioProfile.HE_AAC_V2
            else -> AudioProfile.UNSPECIFIED
        }
        encoding == AudioEncoding.PCM || encoding == AudioEncoding.PCM_FLOAT -> AudioProfile.UNCOMPRESSED
        else -> AudioProfile.UNSPECIFIED
    }
    val bits = when (format.pcmEncoding) {
        C.ENCODING_PCM_8BIT -> 8
        C.ENCODING_PCM_16BIT -> 16
        C.ENCODING_PCM_24BIT -> 24
        C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 32
        else -> null
    }
    return AudioFormatParameters(
        container = AudioContainer.valueOf(kind.name), encoding = encoding, profile = profile,
        sampleRate = format.sampleRate.takeIf { it in 1..24_576_000 }, bitsPerSample = bits,
        channels = format.channelCount.takeIf { it in 1..8 },
    )
}
