package io.github.onlinemo.meloxwatch.data.transfer

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/** Container validation and a real decode qualify received audio, independently of its filename. */
class PlatformAudioTransferValidator(
    private val decodeMpeg: (File, CancellationSignal) -> Unit = ::decodeMpegSample,
) : TransferContentValidator {
    override fun validate(file: File, declaration: TransferUploadDeclaration, signal: CancellationSignal) {
        if (declaration.kind != TransferUploadKind.AUDIO) throw TransferException(TransferIssue.UNSUPPORTED_TYPE)
        when (declaration.mediaType) {
            "audio/wav", "audio/x-wav" -> PcmWavTransferValidator.validate(file, declaration, signal)
            "audio/mpeg" -> {
                Mp3TransferValidator.validate(file, declaration, signal)
                decodeMpeg(file, signal)
            }
            "audio/x-ape", "audio/x-dsf", "audio/x-dff" -> LocalCodecTransferValidator.validate(file, declaration, signal)
            "audio/flac", "audio/mp4", "audio/ogg", "audio/aac", "audio/x-aiff" -> decodePlatformSample(file, declaration.mediaType, signal)
            else -> throw TransferException(TransferIssue.UNSUPPORTED_TYPE)
        }
    }
}

/** A bounded actual PCM decode complements the complete structural walk; metadata is read at import. */
private fun decodeMpegSample(file: File, signal: CancellationSignal) = decodePlatformSample(file, "audio/mpeg", signal)

private fun decodePlatformSample(file: File, declaredType: String, signal: CancellationSignal) {
    validatePlatformContainer(file, declaredType, signal)
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    var started = false
    try {
        signal.throwIfCanceled()
        extractor.setDataSource(file.absolutePath)
        if (extractor.trackCount != 1) throw TransferException(TransferIssue.NOT_AUDIO)
        val format = extractor.getTrackFormat(0)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: throw TransferException(TransferIssue.NOT_AUDIO)
        val matching = when (declaredType) {
            "audio/mpeg" -> mime == "audio/mpeg"
            "audio/flac" -> mime == "audio/flac"
            "audio/mp4", "audio/aac" -> mime == "audio/mp4a-latm"
            "audio/ogg" -> mime == "audio/vorbis" || mime == "audio/opus"
            "audio/x-aiff" -> mime == "audio/raw"
            else -> false
        }
        if (!matching) throw TransferException(if (mime.startsWith("audio/")) TransferIssue.UNSUPPORTED_TYPE else TransferIssue.NOT_AUDIO)
        if (!format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) || !format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ||
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) !in 1..2 ||
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE) !in 8_000..192_000) throw TransferException(TransferIssue.UNSUPPORTED_TYPE)
        // Request a bounded input. The fixed sample buffer also covers codecs that allocate more.
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_SAMPLE_BYTES)
        extractor.selectTrack(0)
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()
        started = true
        val deadline = System.nanoTime() + 8_000_000_000L
        val info = MediaCodec.BufferInfo()
        // MediaExtractor JNI uses actual buffer capacity, not ByteBuffer.limit().
        val sample = ByteBuffer.allocateDirect(MAX_SAMPLE_BYTES)
        var sent = 0
        var inputEnded = false
        while (System.nanoTime() < deadline) {
            signal.throwIfCanceled()
            if (!inputEnded) {
                val index = codec.dequeueInputBuffer(10_000L)
                if (index >= 0) {
                    val buffer = codec.getInputBuffer(index) ?: throw TransferException(TransferIssue.UNSUPPORTED_TYPE)
                    buffer.clear()
                    sample.clear()
                    val count = if (sent >= MAX_SAMPLES) -1 else extractor.readSampleData(sample, 0)
                    if (count < 0) {
                        codec.queueInputBuffer(index, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    } else {
                        if (count == 0) throw TransferException(TransferIssue.NOT_AUDIO)
                        if (count > MAX_SAMPLE_BYTES || count > buffer.capacity() ||
                            (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) != 0) throw TransferException(TransferIssue.UNSUPPORTED_TYPE)
                        sample.position(0)
                        sample.limit(count)
                        buffer.put(sample)
                        codec.queueInputBuffer(index, 0, count, maxOf(0L, extractor.sampleTime), 0)
                        sent++
                        extractor.advance()
                    }
                }
            }
            val output = codec.dequeueOutputBuffer(info, 10_000L)
            if (output >= 0) {
                val decoded = info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                codec.releaseOutputBuffer(output, false)
                signal.throwIfCanceled()
                if (decoded) return
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) throw TransferException(TransferIssue.NOT_AUDIO)
            }
        }
        throw TransferException(TransferIssue.INTERRUPTED)
    } catch (error: OperationCanceledException) { throw error }
    catch (error: TransferException) { throw error }
    catch (_: IOException) { throw TransferException(TransferIssue.UNSUPPORTED_TYPE) }
    catch (_: IllegalArgumentException) { throw TransferException(TransferIssue.NOT_AUDIO) }
    catch (_: IllegalStateException) { throw TransferException(TransferIssue.UNSUPPORTED_TYPE) }
    finally {
        try { if (started) codec?.stop() }
        finally { try { codec?.release() } finally { extractor.release() } }
    }
}

/** A shared codec MIME (such as AAC) cannot substitute for the declared outer container. */
private fun validatePlatformContainer(file: File, declaredType: String, signal: CancellationSignal) {
    if (declaredType == "audio/mpeg") return // Its complete frame and ID3 walk already ran.
    FileChannel.open(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { input ->
        val length = input.size()
        if (length !in 1..TransferLimits.AUDIO_BYTES) throw TransferException(TransferIssue.NOT_AUDIO)
        fun header(): ByteArray {
            signal.throwIfCanceled()
            val count = minOf(12L, length - input.position()).toInt()
            if (count <= 0) throw TransferException(TransferIssue.NOT_AUDIO)
            val buffer = ByteBuffer.allocate(count)
            while (buffer.hasRemaining()) {
                signal.throwIfCanceled()
                if (input.read(buffer) <= 0) throw TransferException(TransferIssue.NOT_AUDIO)
            }
            return buffer.array()
        }
        var bytes = header()
        fun tag(at: Int, count: Int) = if (bytes.size >= at + count) String(bytes, at, count, Charsets.US_ASCII) else ""
        if (declaredType in setOf("audio/flac", "audio/aac") && tag(0, 3) == "ID3") {
            if (bytes.size < 10 || bytes[3].toInt() !in 3..4) throw TransferException(TransferIssue.NOT_AUDIO)
            var size = 0L
            for (at in 6..9) {
                val value = bytes[at].toInt() and 255
                if (value and 128 != 0) throw TransferException(TransferIssue.NOT_AUDIO)
                size = (size shl 7) or value.toLong()
            }
            if (size > 1024 * 1024L) throw TransferException(TransferIssue.QUOTA_EXCEEDED)
            val footer = if (bytes[3].toInt() == 4 && bytes[5].toInt() and 16 != 0) 10L else 0L
            val offset = 10L + size + footer
            if (offset >= length) throw TransferException(TransferIssue.NOT_AUDIO)
            input.position(offset)
            bytes = header()
        }
        val matching = when (declaredType) {
            "audio/flac" -> tag(0, 4) == "fLaC"
            "audio/mp4" -> tag(4, 4) == "ftyp"
            "audio/ogg" -> tag(0, 4) == "OggS" && bytes.size >= 5 && bytes[4].toInt() == 0
            "audio/aac" -> bytes.size >= 7 && bytes[0].toInt() and 255 == 255 && bytes[1].toInt() and 246 == 240
            "audio/x-aiff" -> tag(0, 4) == "FORM" && tag(8, 4) in setOf("AIFF", "AIFC")
            else -> false
        }
        if (!matching) throw TransferException(TransferIssue.NOT_AUDIO)
        signal.throwIfCanceled()
    }
}

private const val MAX_SAMPLE_BYTES = 64 * 1024
private const val MAX_SAMPLES = 16
