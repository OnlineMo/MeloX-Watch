package io.github.onlinemo.meloxwatch.data.transfer

import java.net.InetAddress

/** Browser URL serialization compresses IPv6; expanded platform text cannot be compared as an Origin. */
internal fun browserTransferOrigin(address: InetAddress, port: Int): String {
    require(port in 1..65535)
    val bytes = address.address
    val host = when (bytes.size) {
        4 -> bytes.joinToString(".") { (it.toInt() and 255).toString() }
        16 -> {
            val groups = List(8) { (bytes[it * 2].toInt() and 255) * 256 + (bytes[it * 2 + 1].toInt() and 255) }
            var start = -1
            var length = 1
            var index = 0
            while (index < groups.size) {
                if (groups[index] != 0) { index++; continue }
                val begin = index
                while (index < groups.size && groups[index] == 0) index++
                if (index - begin > length) { start = begin; length = index - begin }
            }
            val hexadecimal = groups.map { it.toString(16) }
            val text = if (start < 0) hexadecimal.joinToString(":") else
                hexadecimal.take(start).joinToString(":") + "::" + hexadecimal.drop(start + length).joinToString(":")
            "[$text]"
        }
        else -> throw TransferException(TransferIssue.INVALID_INPUT)
    }
    return "https://$host:$port"
}
