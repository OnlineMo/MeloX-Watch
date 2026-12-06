package io.github.onlinemo.meloxwatch.data.fileoperations.fixture

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 合成 PCM 与 RIFF 元数据；真实解码结果由精确云端 APK 的独立设备入口记录。 */
internal object WaveWriteFixtures {
    fun pcm(eightBit: Boolean = false, withInfo: Boolean = true): ByteArray {
        val width = if (eightBit) 8 else 16
        val align = width / 8
        val format = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1).putShort(1).putInt(44_100).putInt(44_100 * align)
            .putShort(align.toShort()).putShort(width.toShort()).array()
        val audio = if (eightBit) ByteArray(2049) { 128.toByte() } else ByteArray(4096)
        val body = ByteArrayOutputStream().apply {
            write("WAVE".toByteArray(Charsets.US_ASCII))
            write(chunk("fmt ", format))
            write(chunk("JUNK", byteArrayOf(0, 0x7f, 0xff.toByte())))
            write(chunk("data", audio, 0x55))
            if (withInfo) {
                val info = ByteArrayOutputStream().apply {
                    write("INFO".toByteArray(Charsets.US_ASCII))
                    for ((name, value) in listOf("INAM" to "Before", "IART" to "Before artist", "IPRD" to "Keep album",
                            "ICRD" to "2001", "IGNR" to "Before genre")) {
                        write(chunk(name, value.toByteArray(Charsets.US_ASCII) + byteArrayOf(0)))
                    }
                    write(chunk("IKEY", "Keep opaque".toByteArray(Charsets.US_ASCII), 0x33))
                }.toByteArray()
                write(chunk("LIST", info))
            }
        }.toByteArray()
        return "RIFF".toByteArray(Charsets.US_ASCII) + little(body.size) + body
    }

    private fun chunk(name: String, bytes: ByteArray, padding: Int = 0): ByteArray =
        name.toByteArray(Charsets.US_ASCII) + little(bytes.size) + bytes +
            if (bytes.size and 1 != 0) byteArrayOf(padding.toByte()) else byteArrayOf()

    private fun little(value: Int) = ByteArray(4) { (value ushr (it * 8)).toByte() }
}
