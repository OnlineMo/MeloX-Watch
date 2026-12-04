package io.github.onlinemo.meloxwatch.data.lyrics.active

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import io.github.onlinemo.meloxwatch.data.local.AndroidLocalSources
import io.github.onlinemo.meloxwatch.data.local.LocalProviderIo
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import io.github.onlinemo.meloxwatch.data.local.SourceReadIssue
import io.github.onlinemo.meloxwatch.data.local.requirePlatformLocalProvider
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsDocument
import io.github.onlinemo.meloxwatch.data.lyrics.LyricsLimits
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsDocumentInput
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Selected text and fresh export documents use the existing physical channel and byte limit. */
internal class LibraryLyricsTextIo(context: Context, private val io: LocalProviderIo) {
    private val context = context.applicationContext

    suspend fun read(input: LyricsDocumentInput): ByteArray = io.read { signal ->
        if (input.candidate.directory || input.candidate.sizeBytes?.let { it > LyricsLimits.INPUT_BYTES } == true) fail()
        context.contentResolver.openAssetFileDescriptor(AndroidLocalSources.contentUri(input.candidate.uri), "r", signal)
            ?.use { descriptor -> descriptor.createInputStream().use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8_192)
                var reads = 0
                while (true) {
                    signal.throwIfCanceled()
                    if (++reads > 65_536) fail()
                    val count = stream.read(buffer)
                    if (count < 0) break
                    if (count == 0 || count > buffer.size || count > LyricsLimits.INPUT_BYTES - output.size()) fail()
                    output.write(buffer, 0, count)
                }
                val bytes = output.toByteArray()
                if (bytes.isEmpty() || input.candidate.sizeBytes?.let { it != bytes.size.toLong() } == true ||
                    descriptor.declaredLength >= 0 && descriptor.declaredLength != bytes.size.toLong() ||
                    input.expectedContentSha256?.let { it != lyricsBytesSha256(bytes) } == true) fail()
                bytes
            } } ?: fail()
    }

    /** CREATE_DOCUMENT is independently checked to be an empty regular local document before writing. */
    suspend fun export(uri: String, flags: Int, bytes: ByteArray, forbiddenUris: Set<String>,
        stillCurrent: () -> Boolean = { true }) = io.read(admitted = { if (!stillCurrent()) fail() }) { signal ->
        if (bytes.size !in 1..LyricsLimits.INPUT_BYTES || uri in forbiddenUris ||
            flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION == 0 || flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) fail()
        val target = AndroidLocalSources.contentUri(uri)
        requirePlatformLocalProvider(context, target)
        val descriptor = context.contentResolver.openFileDescriptor(target, "rw", signal) ?: fail()
        val original = try {
            Os.fstat(descriptor.fileDescriptor).also {
                if (!OsConstants.S_ISREG(it.st_mode) || it.st_size != 0L) fail()
            }
        } catch (failure: Throwable) { descriptor.close(); throw failure }
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
            var offset = 0
            while (offset < bytes.size) {
                signal.throwIfCanceled()
                if (!stillCurrent()) fail()
                val count = minOf(8_192, bytes.size - offset)
                output.write(bytes, offset, count)
                offset += count
            }
            output.flush()
            Os.fsync(descriptor.fileDescriptor)
            val after = Os.fstat(descriptor.fileDescriptor)
            if (after.st_dev != original.st_dev || after.st_ino != original.st_ino || after.st_size != bytes.size.toLong()) fail()
        }
        signal.throwIfCanceled()
        if (!stillCurrent()) fail()
        val check = context.contentResolver.openFileDescriptor(target, "r", signal) ?: fail()
        val actual = try {
            Os.fstat(check.fileDescriptor).also {
                if (!OsConstants.S_ISREG(it.st_mode) || it.st_dev != original.st_dev || it.st_ino != original.st_ino ||
                    it.st_size != bytes.size.toLong()) fail()
            }
        } catch (failure: Throwable) { check.close(); throw failure }
        ParcelFileDescriptor.AutoCloseInputStream(check).use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8_192)
            var total = 0
            while (true) {
                signal.throwIfCanceled()
                if (!stillCurrent()) fail()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0 || count > buffer.size || count > bytes.size - total) fail()
                digest.update(buffer, 0, count); total += count
            }
            if (total.toLong() != actual.st_size || digest.digest().hex() != lyricsBytesSha256(bytes)) fail()
        }
    }

    private fun fail(): Nothing = throw SourceReadException(SourceReadIssue.INVALID_SOURCE)
}

internal fun lyricsBytesSha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
private fun ByteArray.hex(): String = joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }

/** Only original line/word timestamps are emitted; the user delay stays in the application record. */
internal suspend fun normalizedLibraryLrc(document: LyricsDocument): ByteArray = withContext(Dispatchers.Default) {
    val caller = currentCoroutineContext()
    val first = IntArray(document.physicalLineCount + 1) { -1 }
    val last = IntArray(first.size) { -1 }
    val next = IntArray(document.timeline.size) { -1 }
    val times = LongArray(document.timeline.size)
    for (index in 0 until document.timeline.size) {
        caller.ensureActive()
        val line = document.timeline.line(index)
        val source = line.source.sourceLineNumber
        times[index] = line.startsAtMs
        if (last[source] < 0) first[source] = index else next[last[source]] = index
        last[source] = index
    }
    fun row(index: Int): ByteArray {
        caller.ensureActive()
        val line = document.sourceLines[index]
        val text = StringBuilder()
        var timed = first[line.sourceLineNumber]
        while (timed >= 0) {
            text.append('[').append(lrcTimestamp(times[timed])).append(']')
            timed = next[timed]
        }
        var position = 0
        for (word in line.wordTimings) {
            text.append(line.text, position, word.startChar)
                .append('<').append(lrcTimestamp(word.startsAtMs)).append('>')
                .append(line.text, word.startChar, word.endChar)
            position = word.endChar
        }
        val last = line.wordTimings.lastOrNull()
        if (last?.endsAtMs != null && position == line.text.length) {
            text.append('<').append(lrcTimestamp(last.endsAtMs)).append('>')
        }
        text.append(line.text, position, line.text.length).append('\n')
        return text.toString().toByteArray(Charsets.UTF_8)
    }
    val header = if (document.sourceOffsetMs == 0L) ByteArray(0)
        else ("[offset:" + document.sourceOffsetMs + "]\n").toByteArray(Charsets.UTF_8)
    var size = header.size
    for (index in document.sourceLines.indices) {
        val bytes = row(index)
        if (bytes.size > LyricsLimits.INPUT_BYTES - size) throw SourceReadException(SourceReadIssue.INVALID_SOURCE)
        size += bytes.size
    }
    if (size !in 1..LyricsLimits.INPUT_BYTES) throw SourceReadException(SourceReadIssue.INVALID_SOURCE)
    val output = ByteArray(size)
    header.copyInto(output)
    var offset = header.size
    for (index in document.sourceLines.indices) {
        val bytes = row(index)
        bytes.copyInto(output, offset); offset += bytes.size
    }
    caller.ensureActive()
    output
}

private fun lrcTimestamp(time: Long): String = String.format(Locale.ROOT, "%02d:%02d.%03d", time / 60_000L, time / 1_000L % 60L, time % 1_000L)
