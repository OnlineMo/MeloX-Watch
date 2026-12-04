package io.github.onlinemo.meloxwatch.data.fileoperations.fixture

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

internal data class IndependentTagRecord(val key: String, val raw: ByteArray)
internal data class IndependentTagFile(val fields: Map<String, List<String>>, val audio: ByteArray,
    val retained: List<IndependentTagRecord>, val vendor: ByteArray?)

/** 独立 oracle 不调用生产标签 codec、字段映射、摘要或解析工具；只读取本套件小型完整文件。 */
internal object IndependentAudioTagReader {
    fun read(bytes: ByteArray): IndependentTagFile = when {
        bytes.take(4).toByteArray().contentEquals("fLaC".toByteArray(Charsets.US_ASCII)) -> flac(bytes)
        bytes.take(3).toByteArray().contentEquals("ID3".toByteArray(Charsets.US_ASCII)) -> id3(bytes)
        bytes.take(4).toByteArray().contentEquals("RIFF".toByteArray(Charsets.US_ASCII)) -> wave(bytes)
        else -> IndependentTagFile(emptyMap(), bytes, emptyList(), null)
    }

    private fun flac(bytes: ByteArray): IndependentTagFile {
        val fields = LinkedHashMap<String, MutableList<String>>()
        val retained = ArrayList<IndependentTagRecord>()
        var position = 4
        var vendor: ByteArray? = null
        while (true) {
            check(position + 4 <= bytes.size)
            val flag = bytes[position].toInt() and 255
            val length = ((bytes[position + 1].toInt() and 255) shl 16) or
                ((bytes[position + 2].toInt() and 255) shl 8) or (bytes[position + 3].toInt() and 255)
            val start = position + 4
            val end = Math.addExact(start, length)
            check(end <= bytes.size)
            val body = bytes.copyOfRange(start, end)
            if (flag and 127 == 4) {
                val input = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
                fun blob(): ByteArray {
                    val count = input.int
                    check(count >= 0 && count <= input.remaining())
                    return ByteArray(count).also(input::get)
                }
                vendor = blob()
                val count = input.int
                check(count in 0..4096)
                repeat(count) {
                    val raw = blob()
                    val entry = String(raw, Charsets.UTF_8)
                    val separator = entry.indexOf('=')
                    check(separator > 0)
                    val key = entry.substring(0, separator).uppercase(Locale.ROOT)
                    if (key in setOf("TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "TRACKNUMBER", "DISCNUMBER", "DATE", "GENRE")) {
                        fields.getOrPut(key, ::ArrayList).add(entry.substring(separator + 1))
                    } else retained += IndependentTagRecord("FLAC-COMMENT:$key", raw)
                }
                check(!input.hasRemaining())
            } else retained += IndependentTagRecord("FLAC:${flag and 127}", body)
            position = end
            if (flag and 128 != 0) break
        }
        check(position < bytes.size)
        return IndependentTagFile(fields, bytes.copyOfRange(position, bytes.size), retained, vendor)
    }

    private fun id3(bytes: ByteArray): IndependentTagFile {
        check(bytes.size >= 10 && bytes[3].toInt() == 4 && bytes[5].toInt() == 0)
        val end = 10 + syncsafe(bytes, 6)
        check(end <= bytes.size)
        val fields = LinkedHashMap<String, List<String>>()
        val retained = ArrayList<IndependentTagRecord>()
        var position = 10
        while (position < end && bytes[position].toInt() != 0) {
            check(position + 10 <= end)
            val id = String(bytes, position, 4, Charsets.US_ASCII)
            val size = syncsafe(bytes, position + 4)
            val next = Math.addExact(position + 10, size)
            check(size > 0 && next <= end)
            val name = when (id) {
                "TIT2" -> "TITLE"
                "TPE1" -> "ARTIST"
                "TALB" -> "ALBUM"
                "TPE2" -> "ALBUMARTIST"
                "TRCK" -> "TRACKNUMBER"
                "TPOS" -> "DISCNUMBER"
                "TDRC" -> "DATE"
                "TCON" -> "GENRE"
                else -> null
            }
            if (name == null) retained += IndependentTagRecord("ID3:$id", bytes.copyOfRange(position, next))
            else {
                check(bytes[position + 10].toInt() == 3)
                fields[name] = String(bytes, position + 11, size - 1, Charsets.UTF_8).split('\u0000')
            }
            position = next
        }
        check(bytes.copyOfRange(position, end).all { it.toInt() == 0 })
        return IndependentTagFile(fields, bytes.copyOfRange(end, bytes.size), retained, null)
    }

    private fun syncsafe(bytes: ByteArray, at: Int): Int {
        var value = 0
        for (index in at until at + 4) {
            val octet = bytes[index].toInt() and 255
            check(octet < 128)
            value = value * 128 + octet
        }
        return value
    }

    private fun wave(bytes: ByteArray): IndependentTagFile {
        check(bytes.size >= 12 && String(bytes, 8, 4, Charsets.US_ASCII) == "WAVE")
        val input = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        check((input.getInt(4).toLong() and 0xffffffffL) == bytes.size - 8L)
        val chunks = ArrayList<Pair<String, ByteArray>>()
        var offset = 12
        while (offset < bytes.size) {
            check(offset + 8 <= bytes.size)
            val name = String(bytes, offset, 4, Charsets.US_ASCII)
            val count = input.getInt(offset + 4)
            check(count >= 0 && count <= bytes.size - offset - 8)
            val end = offset + 8 + count + (count and 1)
            check(end <= bytes.size)
            chunks += name to bytes.copyOfRange(offset, end)
            offset = end
        }
        val charset = chunks.singleOrNull { it.first == "CSET" }?.second?.let { raw ->
            when (ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getShort(8).toInt() and 0xffff) {
                65001 -> Charsets.UTF_8
                28591 -> Charsets.ISO_8859_1
                1252 -> java.nio.charset.Charset.forName("windows-1252")
                else -> error("Unknown fixture code page")
            }
        } ?: Charsets.ISO_8859_1
        val fields = LinkedHashMap<String, MutableList<String>>()
        val retained = ArrayList<IndependentTagRecord>()
        var audio: ByteArray? = null
        var embedded: IndependentTagFile? = null
        for ((name, raw) in chunks) when {
            name == "data" -> {
                check(audio == null)
                // Include the data header and odd-byte pad in the independent preservation proof.
                audio = raw
            }
            name == "CSET" -> Unit
            name in setOf("ID3 ", "id3 ") -> {
                val count = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                val tag = id3(raw.copyOfRange(8, 8 + count))
                check(tag.audio.isEmpty())
                embedded = tag
            }
            name == "LIST" && raw.size >= 12 && String(raw, 8, 4, Charsets.US_ASCII) == "INFO" -> {
                val limit = 8 + ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                var position = 12
                while (position < limit) {
                    check(position + 8 <= limit)
                    val id = String(raw, position, 4, Charsets.US_ASCII)
                    val length = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(position + 4)
                    check(length >= 0)
                    val end = position + 8 + length + (length and 1)
                    check(end <= limit)
                    val key = when (id) {
                        "INAM" -> "TITLE"; "IART" -> "ARTIST"; "IPRD" -> "ALBUM"
                        "ITRK" -> "TRACKNUMBER"; "ICRD" -> "DATE"; "IGNR" -> "GENRE"
                        else -> null
                    }
                    if (key == null) retained += IndependentTagRecord("WAVE-INFO:$id", raw.copyOfRange(position, end))
                    else {
                        val value = String(raw, position + 8, length, charset).trimEnd('\u0000')
                        if (value.isNotEmpty()) fields.getOrPut(key, ::ArrayList).add(value)
                    }
                    position = end
                }
            }
            else -> retained += IndependentTagRecord("WAVE:$name", raw)
        }
        embedded?.let { tag ->
            for ((field, values) in tag.fields) fields[field] = values.toMutableList()
            retained += tag.retained
        }
        return IndependentTagFile(fields, checkNotNull(audio), retained, null)
    }

    fun requirePreserved(before: IndependentTagFile, after: IndependentTagFile) {
        check(before.audio.contentEquals(after.audio))
        check(before.vendor?.contentEquals(after.vendor ?: byteArrayOf()) ?: (after.vendor == null))
        check(before.retained.size == after.retained.size)
        before.retained.zip(after.retained).forEach { (old, current) ->
            check(old.key == current.key && old.raw.contentEquals(current.raw))
        }
    }
}
