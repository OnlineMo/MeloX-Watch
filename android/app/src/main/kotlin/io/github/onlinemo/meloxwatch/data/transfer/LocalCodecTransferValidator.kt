package io.github.onlinemo.meloxwatch.data.transfer

import android.os.CancellationSignal
import io.github.onlinemo.meloxwatch.data.codec.CodecInput
import io.github.onlinemo.meloxwatch.data.codec.CodecReadException
import io.github.onlinemo.meloxwatch.data.codec.CodecReadIssue
import io.github.onlinemo.meloxwatch.data.codec.LocalPcmCodecs
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption

/** Reuse the playback container limits and real PCM decoder; do not stage a converted copy. */
internal object LocalCodecTransferValidator : TransferContentValidator {
    override fun validate(file: File, declaration: TransferUploadDeclaration, signal: CancellationSignal) {
        val expected = when (declaration.mediaType) {
            "audio/x-ape" -> "APE"
            "audio/x-dsf" -> "DSF"
            "audio/x-dff" -> "DFF"
            else -> throw TransferException(TransferIssue.UNSUPPORTED_TYPE)
        }
        if (declaration.kind != TransferUploadKind.AUDIO) throw TransferException(TransferIssue.UNSUPPORTED_TYPE)
        try {
            signal.throwIfCanceled()
            FileChannel.open(file.toPath(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
                val length = channel.size()
                if (length !in 1..TransferLimits.AUDIO_BYTES || declaration.declaredBytes?.let { it != length } == true) {
                    throw TransferException(TransferIssue.INTEGRITY_FAILED)
                }
                val input = ReceivedCodecInput(channel, length, signal)
                val decoder = LocalPcmCodecs.open(input) ?: throw TransferException(TransferIssue.NOT_AUDIO)
                decoder.use {
                    if (decoder.format.container != expected) throw TransferException(TransferIssue.NOT_AUDIO)
                    val pcm = ByteArray(64 * decoder.format.pcm.frameBytes)
                    if (decoder.readFrames(pcm, 0, 64) <= 0) throw TransferException(TransferIssue.NOT_AUDIO)
                    signal.throwIfCanceled()
                }
            }
        } catch (error: CodecReadException) {
            throw TransferException(when (error.issue) {
                CodecReadIssue.INVALID_CONTAINER -> TransferIssue.NOT_AUDIO
                CodecReadIssue.SOURCE_CHANGED -> TransferIssue.INTEGRITY_FAILED
                CodecReadIssue.RESOURCE_LIMIT -> TransferIssue.QUOTA_EXCEEDED
                else -> TransferIssue.UNSUPPORTED_TYPE
            })
        } catch (_: IOException) { throw TransferException(TransferIssue.STORAGE_UNAVAILABLE) }
    }
}

/** The surrounding channel owns close; each read and seek stays inside the verified incoming file. */
private class ReceivedCodecInput(
    private val channel: FileChannel,
    override val length: Long,
    private val signal: CancellationSignal,
) : CodecInput {
    override val position: Long get() = channel.position()
    override fun read(bytes: ByteArray, offset: Int, count: Int): Int {
        checkCancellation()
        require(offset >= 0 && count >= 0 && offset <= bytes.size - count)
        if (count == 0) return 0
        if (position == length) return -1
        val size = minOf(count.toLong(), length - position, 16 * 1024L).toInt()
        if (size <= 0) throw CodecReadException(CodecReadIssue.SOURCE_CHANGED)
        return channel.read(ByteBuffer.wrap(bytes, offset, size)).also { checkCancellation() }
    }
    override fun seek(position: Long) {
        checkCancellation()
        if (position !in 0..length) throw CodecReadException(CodecReadIssue.INVALID_CONTAINER)
        channel.position(position)
    }
    override fun checkCancellation() {
        signal.throwIfCanceled()
        if (channel.size() != length) throw CodecReadException(CodecReadIssue.SOURCE_CHANGED)
    }
    override fun close() = Unit
}
