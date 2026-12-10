package io.github.onlinemo.meloxwatch.playback.resources.metadata

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.media3.extractor.wav.WavExtractor
import io.github.onlinemo.meloxwatch.data.codec.CodecPcmObservation
import io.github.onlinemo.meloxwatch.data.codec.CodecPcmResponseHeaders
import io.github.onlinemo.meloxwatch.data.formats.AudioContainer
import io.github.onlinemo.meloxwatch.data.formats.AudioEncoding
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatParameters
import io.github.onlinemo.meloxwatch.data.formats.AudioProfile
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.playback.resources.MediaTransportException

/** 保持 delegate 的 MIME/URI 顺序与配置，给已经审读的 bundled 音频 extractor 加准入边界。 */
@UnstableApi
internal class BoundedExtractorsFactory(private var delegate: ExtractorsFactory = DefaultExtractorsFactory()) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = wrap(delegate.createExtractors())
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> {
        val codec = (responseHeaders as? CodecPcmResponseHeaders)?.forSource(uri)
        // 转换流失去原来源证明时只能继续读其 PCM，不能把虚拟 WAVE 当原文件格式。
        val canObserveInput = codec != null || responseHeaders.keys.none { it.startsWith("X-MeloX-Input-", ignoreCase = true) }
        return wrap(delegate.createExtractors(uri, responseHeaders), codec, uri.takeIf { canObserveInput })
    }
    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        delegate = delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }
    // DEPRECATION / OVERRIDE_DEPRECATION：兼容固定 1.8.0 已弃用入口；仅限此 override 与内部调用。
    // 跟踪 LP-05-media3-metadata-admission 的 factory 转发回归；接口升级时移除，云编译仍未执行。
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        delegate = delegate.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }
    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory {
        delegate = delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }
    private fun wrap(extractors: Array<Extractor>, observation: CodecPcmObservation? = null, source: Uri? = null): Array<Extractor> = extractors.mapNotNull { extractor ->
        val kind = when (extractor.underlyingImplementation) {
            is Mp3Extractor -> GuardedContainer.MP3
            is FlacExtractor -> GuardedContainer.FLAC
            is OggExtractor -> GuardedContainer.OGG
            is Mp4Extractor -> GuardedContainer.MP4
            is FragmentedMp4Extractor -> GuardedContainer.FRAGMENTED_MP4
            is WavExtractor -> GuardedContainer.WAVE
            is AdtsExtractor -> GuardedContainer.ADTS
            // 其他容器有不同的分配语法；其完整准入契约审读后再加入支持路径。
            else -> null
        }
        val guarded: Extractor? = if (kind != null) {
            BoundedExtractor(extractor, kind, observation.takeIf { kind == GuardedContainer.WAVE }, source)
        } else {
            // factory 创建但不会交给 adapter 的实例，由这里释放。
            extractor.release()
            null
        }
        guarded
    }.toTypedArray()
}

internal enum class GuardedContainer { MP3, FLAC, OGG, MP4, FRAGMENTED_MP4, WAVE, ADTS }

@UnstableApi
internal class BoundedExtractor(
    private val delegate: Extractor,
    private val kind: GuardedContainer,
    private var codecObservation: CodecPcmObservation? = null,
    private val source: Uri? = null,
) : Extractor {
    private var budget = MetadataBudget()
    private var id3 = Id3Admission(budget)
    private var admission: ContainerAdmission = container()
    private var sniffed = false
    private var oggSeekMapDelivered = false
    private var oggHeadersRetained = false
    private fun container(): ContainerAdmission = when (kind) {
        GuardedContainer.MP3 -> object : ContainerAdmission {}
        GuardedContainer.FLAC -> FlacAdmission(budget)
        GuardedContainer.OGG -> OggAdmission(budget)
        GuardedContainer.MP4 -> Mp4Admission(budget, fragmented = false)
        GuardedContainer.FRAGMENTED_MP4 -> Mp4Admission(budget, fragmented = true)
        GuardedContainer.WAVE -> WaveAdmission()
        GuardedContainer.ADTS -> AdtsAdmission()
    }
    override fun sniff(input: ExtractorInput): Boolean = translate {
        // sniff 可先分配 ID3/ftyp；其临时状态不能与 extraction 的固定 scratch identity 混用。
        val sniffContainer = when (kind) {
            GuardedContainer.MP4, GuardedContainer.FRAGMENTED_MP4 -> Mp4SniffAdmission(input.peekPosition)
            else -> object : ContainerAdmission {}
        }
        val recognized = delegate.sniff(BoundedExtractorInput(input, Id3Admission(MetadataBudget()), sniffContainer))
        val result = recognized && ((sniffContainer as? Mp4SniffAdmission)?.matchesInput != false)
        if (result) sniffed = true
        result
    }
    override fun init(output: ExtractorOutput) = delegate.init(object : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput {
            val track = output.track(id, type)
            if (type != C.TRACK_TYPE_AUDIO || codecObservation == null && source?.scheme != "content") return track
            return object : ForwardingTrackOutput(track) {
                override fun format(format: Format) {
                    admit(format.drmInitData == null, MetadataAdmissionIssue.ENCRYPTED)
                    val codec = codecObservation
                    val originalTags = codec?.metadataFor(format)
                    val original = codec?.formatFor(format)
                    if (codec != null && original == null) {
                        // 原转换参数不匹配时保留原格式与标签，不能退而宣称虚拟 WAVE 是原输入。
                        super.format(format)
                        return
                    }
                    val input = if (original != null) AudioFormatParameters(
                        AudioContainer.valueOf(original.container),
                        if (original.container == "APE") AudioEncoding.APE else AudioEncoding.DSD,
                        when (original.compressionLevel) {
                            1000 -> AudioProfile.APE_FAST
                            2000 -> AudioProfile.APE_NORMAL
                            else -> AudioProfile.UNCOMPRESSED
                        }, original.inputSampleRate, original.inputBitsPerSample, original.channels,
                        original.pcm.sampleRate, original.pcm.bitsPerSample,
                    ) else {
                        val parsed = (admission as? WaveAdmission)?.inputParameters ?: extractedAudioParameters(kind, format)
                        val extracted = extractedAudioParameters(kind, format)
                        if (format.sampleMimeType == MimeTypes.AUDIO_RAW) parsed.copy(
                            pcmSampleRate = extracted.sampleRate, pcmBitsPerSample = extracted.bitsPerSample,
                        ) else parsed
                    }
                    val added = originalTags?.length() ?: 0
                    admit(added <= MetadataLimits.ENTRIES, MetadataAdmissionIssue.RESOURCE_LIMIT)
                    admit((format.metadata?.length() ?: 0) <= MetadataLimits.ENTRIES - added,
                        MetadataAdmissionIssue.RESOURCE_LIMIT)
                    var merged = format.metadata
                    if (originalTags != null) merged = merged?.copyWithAppendedEntriesFrom(originalTags) ?: originalTags
                    // 可选观察不能挤掉已准入的原标签，或把正常音频变成预算失败。
                    val observation = source?.takeIf { it.scheme == "content" && (merged?.length() ?: 0) < MetadataLimits.ENTRIES }
                        ?.let { InputAudioFormatObservation(it, input) }
                    if (observation != null) {
                        val item = Metadata(observation)
                        merged = merged?.copyWithAppendedEntriesFrom(item) ?: item
                    }
                    super.format(format.buildUpon().setMetadata(merged).build())
                }
            }
        }
        override fun endTracks() = output.endTracks()
        override fun seekMap(seekMap: SeekMap) {
            output.seekMap(seekMap)
            oggSeekMapDelivered = true
        }
    })
    override fun getSniffFailureDetails(): List<SniffFailure> = delegate.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = translate {
        // 单 extractor adapter 可省略 sniff；先完成 Ogg 的临时识别，避免把其 scratch 当成 OggPacket。
        if (kind == GuardedContainer.OGG && !sniffed) {
            admit(input.position == 0L, MetadataAdmissionIssue.UNSUPPORTED_SURFACE)
            admit(sniff(input), MetadataAdmissionIssue.UNSUPPORTED_SURFACE)
            input.resetPeekPosition()
        }
        try {
            delegate.read(BoundedExtractorInput(input, id3, admission), seekPosition)
        } finally {
            // 固定 StreamReader 在 seekMap 回调返回后设置 seekMapSet；等本次 read 结束再承接该阶段。
            if (kind == GuardedContainer.OGG && oggSeekMapDelivered) oggHeadersRetained = true
        }
    }
    override fun seek(position: Long, timeUs: Long) {
        admission.seek(position)
        if (position == 0L && (kind != GuardedContainer.OGG || !oggHeadersRetained)) {
            budget = MetadataBudget()
            id3 = Id3Admission(budget)
            admission = container()
        }
        delegate.seek(position, timeUs)
    }
    override fun release() {
        try {
            delegate.release()
        } finally {
            codecObservation = null
            admission.release()
        }
    }
    private fun <T> translate(action: () -> T): T = try { action() }
    catch (error: MetadataAdmissionException) {
        val issue = when (error.issue) {
            MetadataAdmissionIssue.MALFORMED -> QueuePlaybackIssue.SOURCE_DAMAGED
            MetadataAdmissionIssue.RESOURCE_LIMIT -> QueuePlaybackIssue.FORMAT_INPUT_LIMIT
            MetadataAdmissionIssue.UNSUPPORTED_SURFACE -> QueuePlaybackIssue.FORMAT_CONTAINER_UNSUPPORTED
            MetadataAdmissionIssue.ENCRYPTED -> QueuePlaybackIssue.FORMAT_ENCRYPTED
        }
        throw MediaTransportException(issue).also { it.initCause(error) }
    }
}
