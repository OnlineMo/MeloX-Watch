package io.github.onlinemo.meloxwatch.data.formats

import io.github.onlinemo.meloxwatch.data.about.AppVersion
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind

enum class AudioContainer { MP3, ADTS, MP4, FRAGMENTED_MP4, FLAC, WAVE, OGG, APE, DSF, DFF, UNKNOWN }
enum class AudioEncoding { MPEG_AUDIO, AAC, FLAC, PCM, PCM_FLOAT, IMA_ADPCM, VORBIS, OPUS, APE, DSD, UNKNOWN }
enum class AudioProfile { AAC_LC, HE_AAC, HE_AAC_V2, APE_FAST, APE_NORMAL, UNCOMPRESSED, UNSPECIFIED }
enum class AudioOutputRoute { PERSONAL, SPEAKER, UNKNOWN }

enum class AudioAbi {
    ARM64_V8A, ARMEABI_V7A, X86_64, X86, UNKNOWN;

    companion object {
        fun fromAndroidAbi(value: String?): AudioAbi = when (value) {
            "arm64-v8a" -> ARM64_V8A
            "armeabi-v7a" -> ARMEABI_V7A
            "x86_64" -> X86_64
            "x86" -> X86
            else -> UNKNOWN
        }
    }
}

/** 参数上界只约束匿名记录；未知字段保持未知，不借输入参数推定实际 PCM 或设备支持。 */
data class AudioFormatParameters(
    val container: AudioContainer,
    val encoding: AudioEncoding,
    val profile: AudioProfile = AudioProfile.UNSPECIFIED,
    val sampleRate: Int? = null,
    val bitsPerSample: Int? = null,
    val channels: Int? = null,
    val pcmSampleRate: Int? = null,
    val pcmBitsPerSample: Int? = null,
) {
    init {
        require(sampleRate == null || sampleRate in 1..MAX_SAMPLE_RATE)
        require(pcmSampleRate == null || pcmSampleRate in 1..MAX_SAMPLE_RATE)
        require(bitsPerSample == null || bitsPerSample in 1..64)
        require(pcmBitsPerSample == null || pcmBitsPerSample in 1..64)
        require(channels == null || channels in 1..8)
    }

    companion object { const val MAX_SAMPLE_RATE = 24_576_000 }
}

/** 仅包含构建版本和匿名能力类别，不能承载设备名、位置或控制身份。 */
data class AudioFormatEnvironment(
    val build: AppVersion,
    val api: Int,
    val abi: AudioAbi,
    val backend: PlaybackBackendKind,
    val route: AudioOutputRoute,
    val apkSha256: String? = null,
) {
    init {
        require(api in 1..10_000)
        require(apkSha256 == null || APK_SHA256.matches(apkSha256))
    }

    companion object { private val APK_SHA256 = Regex("[0-9a-f]{64}") }
}

enum class AudioFormatObservationStage { EXTRACTED, PLAYBACK_STATE_OBSERVED }

/** 解析和播放状态观察均不授予设备 AC；验收版本固定为未验收，不能随正常回调升级。 */
data class AudioFormatObservation(
    val parameters: AudioFormatParameters,
    val environment: AudioFormatEnvironment,
    val stage: AudioFormatObservationStage,
    val contractVersion: Int = 1,
    val deviceAcceptanceVersion: Int = 0,
) {
    init {
        require(contractVersion == 1)
        require(deviceAcceptanceVersion == 0)
    }

    internal fun sameCombination(other: AudioFormatObservation): Boolean =
        parameters == other.parameters && environment == other.environment &&
            contractVersion == other.contractVersion && deviceAcceptanceVersion == other.deviceAcceptanceVersion
}
