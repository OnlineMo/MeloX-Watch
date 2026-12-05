package io.github.onlinemo.meloxwatch.data.fileoperations

import android.os.CancellationSignal
import io.github.onlinemo.meloxwatch.data.local.AudioTagReader
import io.github.onlinemo.meloxwatch.data.local.AudioTextTags
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Collections

/** RIFF PCM metadata is rebuilt in an empty seekable candidate, never in the original file. */
internal class WaveTagFileCodec(private val id3: AudioTagFileCodec) {
    private data class InfoItem(val id: String, val raw: ByteArray, val value: ByteArray)
    private data class Scan(val values: Map<AudioTagField, List<String>?>, val audioHash: String?,
        val audioBytes: Long, val fileBytes: Long)
    private class Writer(private val output: OutputStream, private val signal: CancellationSignal,
        private val beforeWrite: (Int) -> Unit) {
        var bytes = 0L
            private set
        fun write(value: ByteArray, count: Int = value.size) {
            signal.throwIfCanceled()
            beforeWrite(count)
            output.write(value, 0, count)
            bytes = Math.addExact(bytes, count.toLong())
        }
    }

    fun inspect(input: InputStream, signal: CancellationSignal): AudioTagFileFacts {
        val read = scan(input, signal, verifyAudio = true)
        return AudioTagFileFacts(WritableTagContainer.RIFF_WAVE_PCM, read.values, checkNotNull(read.audioHash),
            read.audioBytes, read.fileBytes - read.audioBytes)
    }

    fun rewrite(input: InputStream, output: OutputStream, patch: AudioTagPatch, signal: CancellationSignal,
        beforeWrite: (Int) -> Unit): AudioTagFileFacts {
        val file = output as? FileOutputStream ?: unsupported()
        if (file.channel.position() != 0L || file.channel.size() != 0L) invalid()
        val writer = Writer(output, signal, beforeWrite)
        val read = scan(input, signal, verifyAudio = true, patch = patch, writer = writer)
        if (writer.bytes - 8L !in 0L..UINT32) unsupported()
        // Only the already verified empty candidate's RIFF length is patched. Restore its EOF.
        val end = writer.bytes
        signal.throwIfCanceled()
        file.channel.position(4L)
        beforeWrite(4)
        output.write(little32(end - 8L))
        file.channel.position(end)
        return AudioTagFileFacts(WritableTagContainer.RIFF_WAVE_PCM, read.values, checkNotNull(read.audioHash),
            read.audioBytes, end - read.audioBytes)
    }

    /** Metadata scanning may skip PCM bytes; this path supplies no audio-content proof. */
    fun readText(input: InputStream, first: ByteArray, signal: CancellationSignal): AudioTextTags {
        val fields = scan(input, signal, verifyAudio = false, first = first).values
        fun one(field: AudioTagField) = fields[field]?.firstOrNull()
        val artists = fields[AudioTagField.ARTISTS].orEmpty()
        return AudioTextTags(one(AudioTagField.TITLE), artists.takeIf { it.isNotEmpty() }?.joinToString("\u0000"),
            artists, one(AudioTagField.ALBUM), one(AudioTagField.ALBUM_ARTIST), one(AudioTagField.TRACK_NUMBER),
            one(AudioTagField.DISC_NUMBER), year = one(AudioTagField.YEAR), genre = one(AudioTagField.GENRE))
    }

    private fun scan(input: InputStream, signal: CancellationSignal, verifyAudio: Boolean,
        first: ByteArray? = null, patch: AudioTagPatch? = null, writer: Writer? = null): Scan {
        val riff = first ?: read(input, 4, signal)
        val tail = read(input, 8, signal)
        if (!riff.contentEquals(ascii("RIFF")) || !tail.copyOfRange(4, 8).contentEquals(ascii("WAVE"))) unsupported()
        val declared = uint32(tail, 0)
        if (declared < 4L) invalid()
        writer?.write(riff + tail)
        var remaining = declared - 4L
        var chunks = 0
        var format: ByteArray? = null
        var audioBytes = 0L
        var dataChunks = 0
        var info: List<InfoItem>? = null
        var embedded: ByteArray? = null
        var codePage: Int? = null
        var metadataBytes = 0L
        val metadataLimit = if (verifyAudio) FileOperationLimits.TAG_METADATA_BYTES.toLong() else AudioTagReader.MAX_TEXT_BYTES.toLong()
        val audio = if (verifyAudio) MessageDigest.getInstance("SHA-256") else null
        while (remaining > 0L) {
            signal.throwIfCanceled()
            if (++chunks > FileOperationLimits.TAG_RECORDS || remaining < 8L) invalid()
            val header = read(input, 8, signal)
            val kind = String(header, 0, 4, Charsets.US_ASCII)
            val size = uint32(header, 4)
            val pad = size and 1L
            val span = Math.addExact(8L, Math.addExact(size, pad))
            if (span > remaining) invalid()
            when (kind) {
                "fmt " -> {
                    if (format != null || size !in 16L..256L) unsupported()
                    val body = read(input, size.toInt(), signal)
                    if (verifyAudio) validatePcm(body)
                    format = body
                    writer?.write(header)
                    writer?.write(body)
                    audio?.update(header)
                    audio?.update(body)
                    if (pad != 0L) {
                        val padding = read(input, 1, signal)
                        writer?.write(padding); audio?.update(padding)
                    }
                }
                "data" -> {
                    if (++dataChunks != 1 || verifyAudio && format == null || size == 0L) unsupported()
                    writer?.write(header)
                    audio?.update(header)
                    if (audio != null || writer != null) transfer(input, size, signal, writer, audio)
                    else skip(input, size, signal)
                    audioBytes = size
                    if (pad != 0L) {
                        val padding = read(input, 1, signal)
                        writer?.write(padding); audio?.update(padding)
                    }
                }
                "LIST" -> {
                    if (size < 4L) invalid()
                    val listType = read(input, 4, signal)
                    if (listType.contentEquals(ascii("INFO"))) {
                        if (info != null || size > metadataLimit) unsupported()
                        val body = read(input, (size - 4L).toInt(), signal)
                        info = parseInfo(body)
                        metadataBytes = Math.addExact(metadataBytes, size)
                        if (metadataBytes > metadataLimit) unsupported()
                        // Consolidate into one INFO list after all chunks, preserving opaque entries.
                        if (pad != 0L) read(input, 1, signal)
                    } else {
                        writer?.write(header); writer?.write(listType)
                        if (writer != null) transfer(input, size - 4L, signal, writer, null)
                        else skip(input, size - 4L, signal)
                        if (pad != 0L) writer?.write(read(input, 1, signal)) ?: read(input, 1, signal)
                    }
                }
                "ID3 ", "id3 " -> {
                    if (embedded != null || size > metadataLimit) unsupported()
                    embedded = read(input, size.toInt(), signal)
                    metadataBytes = Math.addExact(metadataBytes, size)
                    if (metadataBytes > metadataLimit) unsupported()
                    if (pad != 0L) read(input, 1, signal)
                }
                "CSET" -> {
                    if (codePage != null || size != 8L) unsupported()
                    val body = read(input, 8, signal)
                    codePage = uint16(body, 0)
                    writer?.write(header); writer?.write(body)
                }
                else -> {
                    writer?.write(header)
                    if (writer != null) transfer(input, size, signal, writer, null)
                    else skip(input, size, signal)
                    if (pad != 0L) writer?.write(read(input, 1, signal)) ?: read(input, 1, signal)
                }
            }
            remaining -= span
        }
        if (input.read() != -1 || format == null || dataChunks != 1) invalid()
        if (verifyAudio && audioBytes % uint16(checkNotNull(format), 12) != 0L) invalid()
        val oldCharset = charset(codePage)
        val before = infoFields(info.orEmpty(), oldCharset).toMutableMap()
        val embeddedFields = embedded?.let { body ->
            try { id3.embeddedTagValues(body, signal) }
            catch (failure: FileOperationException) {
                if (verifyAudio || failure.issue != FileOperationIssue.UNSUPPORTED_FORMAT) throw failure
                textFields(AudioTagReader.readText(java.io.ByteArrayInputStream(body), signal))
            }
        }
        for (field in AudioTagField.entries) embeddedFields?.get(field)?.let { before[field] = it }
        val after = before.toMutableMap().apply { patch?.values?.let(::putAll) }
        if (writer != null && patch != null) {
            val canDeclareUtf8 = codePage == null && info.orEmpty().all { item -> item.value.all { (it.toInt() and 255) < 128 } }
            val targetCharset = if (canDeclareUtf8) Charsets.UTF_8 else oldCharset
            val retained = info.orEmpty().filter { INFO_FIELDS[it.id] !in patch.values }.map { it.raw }
            val additions = ArrayList<ByteArray>()
            for ((field, values) in patch.values) INFO_NAMES[field]?.let { key ->
                values?.forEach { value -> additions += chunk(key, encodeInfo(value, targetCharset)) }
            }
            val infoBody = ByteArrayOutputStream().apply {
                write(ascii("INFO")); retained.forEach { write(it) }; additions.forEach { write(it) }
            }.toByteArray()
            if (infoBody.size > FileOperationLimits.TAG_METADATA_BYTES) unsupported()
            if (infoBody.size > 4) {
                if (canDeclareUtf8) writer.write(chunk("CSET", byteArrayOf(0xe9.toByte(), 0xfd.toByte(), 0, 0, 0, 0, 0, 0)))
                writer.write(chunk("LIST", infoBody))
            }
            // ID3 stores album artist/disc and unambiguous multiple text values alongside INFO.
            val nextId3 = id3.rewriteEmbeddedTag(embedded, patch, signal)
            if (nextId3.isNotEmpty()) writer.write(chunk("ID3 ", nextId3))
        }
        return Scan(immutable(after), audio?.digest()?.let(::fileOperationHex), audioBytes, declared + 8L)
    }

    private fun parseInfo(body: ByteArray): List<InfoItem> {
        val result = ArrayList<InfoItem>()
        var offset = 0
        while (offset < body.size) {
            if (result.size >= FileOperationLimits.TAG_RECORDS || body.size - offset < 8) invalid()
            val size = uint32(body, offset + 4)
            val span = 8L + size + (size and 1L)
            if (span > body.size - offset) invalid()
            val end = offset + span.toInt()
            result += InfoItem(String(body, offset, 4, Charsets.US_ASCII), body.copyOfRange(offset, end),
                body.copyOfRange(offset + 8, offset + 8 + size.toInt()))
            offset = end
        }
        return result
    }

    private fun infoFields(items: List<InfoItem>, encoding: Charset): Map<AudioTagField, List<String>?> {
        val values: MutableMap<AudioTagField, List<String>?> = AudioTagField.entries.associateWith { null }.toMutableMap()
        for (item in items) INFO_FIELDS[item.id]?.let { field ->
            var end = item.value.size
            while (end > 0 && item.value[end - 1].toInt() == 0) end--
            val text = try { encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(item.value, 0, end)).toString() }
            catch (_: CharacterCodingException) { invalid() }
            if (text.length > FileOperationLimits.FIELD_CHARACTERS || text.any(Char::isISOControl)) invalid()
            if (text.isNotBlank()) {
                val old = values[field].orEmpty()
                if (old.size >= FileOperationLimits.ARTIST_VALUES) unsupported()
                values[field] = old + text
            }
        }
        return values
    }

    private fun validatePcm(fmt: ByteArray) {
        if (uint16(fmt, 0) != 1 || fmt.size !in setOf(16, 18) || fmt.size == 18 && uint16(fmt, 16) != 0) unsupported()
        val channels = uint16(fmt, 2)
        val rate = uint32(fmt, 4)
        val width = uint16(fmt, 14)
        val align = uint16(fmt, 12)
        if (channels == 0 || rate !in 1L..Int.MAX_VALUE.toLong() || width !in setOf(8, 16, 24, 32) ||
            align != channels * (width / 8) || uint32(fmt, 8) != rate * align) invalid()
    }

    private fun encodeInfo(value: String, encoding: Charset): ByteArray = try {
        val buffer = encoding.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .encode(CharBuffer.wrap(value))
        ByteArray(buffer.remaining() + 1).also { buffer.get(it, 0, it.size - 1) }
    } catch (_: CharacterCodingException) { throw FileOperationException(FileOperationIssue.INVALID_INPUT) }

    private fun textFields(value: AudioTextTags): Map<AudioTagField, List<String>?> = mapOf(
        AudioTagField.TITLE to value.title?.let(::listOf), AudioTagField.ARTISTS to value.artists.takeIf { it.isNotEmpty() },
        AudioTagField.ALBUM to value.album?.let(::listOf), AudioTagField.ALBUM_ARTIST to value.albumArtist?.let(::listOf),
        AudioTagField.TRACK_NUMBER to value.trackNumber?.let(::listOf), AudioTagField.DISC_NUMBER to value.discNumber?.let(::listOf),
        AudioTagField.YEAR to value.year?.let(::listOf), AudioTagField.GENRE to value.genre?.let(::listOf))

    private fun charset(page: Int?): Charset = when (page) {
        null, 28591 -> Charsets.ISO_8859_1
        65001 -> Charsets.UTF_8
        1252 -> Charset.forName("windows-1252")
        else -> unsupported()
    }

    private fun read(input: InputStream, amount: Int, signal: CancellationSignal): ByteArray {
        if (amount < 0 || amount > FileOperationLimits.TAG_METADATA_BYTES) unsupported()
        val bytes = ByteArray(amount)
        var offset = 0
        while (offset < amount) {
            signal.throwIfCanceled()
            val count = input.read(bytes, offset, minOf(amount - offset, FileOperationLimits.BUFFER_BYTES))
            if (count <= 0) invalid()
            offset += count
        }
        return bytes
    }

    private fun transfer(input: InputStream, amount: Long, signal: CancellationSignal, writer: Writer?, digest: MessageDigest?) {
        val buffer = ByteArray(FileOperationLimits.BUFFER_BYTES)
        var left = amount
        while (left > 0L) {
            signal.throwIfCanceled()
            val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (count <= 0) invalid()
            writer?.write(buffer, count); digest?.update(buffer, 0, count)
            left -= count
        }
    }

    private fun skip(input: InputStream, amount: Long, signal: CancellationSignal) {
        var left = amount
        while (left > 0L) {
            signal.throwIfCanceled()
            val request = minOf(left, FileOperationLimits.BUFFER_BYTES.toLong())
            val count = input.skip(request)
            if (count > request || count < 0L) invalid()
            if (count > 0L) left -= count
            else { if (input.read() == -1) invalid(); left-- }
        }
    }

    private fun chunk(name: String, body: ByteArray): ByteArray = ascii(name) + little32(body.size.toLong()) + body +
        if (body.size and 1 != 0) byteArrayOf(0) else byteArrayOf()
    private fun little32(value: Long): ByteArray = ByteArray(4) { (value ushr (it * 8)).toByte() }
    private fun uint32(bytes: ByteArray, offset: Int): Long = (0..3).fold(0L) { value, part ->
        value or ((bytes[offset + part].toLong() and 255L) shl (part * 8)) }
    private fun uint16(bytes: ByteArray, offset: Int): Int = (bytes[offset].toInt() and 255) or ((bytes[offset + 1].toInt() and 255) shl 8)
    private fun ascii(value: String) = value.toByteArray(Charsets.US_ASCII)
    private fun immutable(value: Map<AudioTagField, List<String>?>): Map<AudioTagField, List<String>?> =
        Collections.unmodifiableMap(value.mapValues { (_, items) -> items?.let { Collections.unmodifiableList(it.toList()) } })
    private fun invalid(): Nothing = throw FileOperationException(FileOperationIssue.INVALID_FORMAT)
    private fun unsupported(): Nothing = throw FileOperationException(FileOperationIssue.UNSUPPORTED_FORMAT)

    private companion object {
        const val UINT32 = 0xffffffffL
        val INFO_FIELDS = mapOf("INAM" to AudioTagField.TITLE, "IART" to AudioTagField.ARTISTS, "IPRD" to AudioTagField.ALBUM,
            "ITRK" to AudioTagField.TRACK_NUMBER, "ICRD" to AudioTagField.YEAR, "IGNR" to AudioTagField.GENRE)
        val INFO_NAMES = INFO_FIELDS.entries.associate { it.value to it.key }
    }
}
