package io.github.onlinemo.meloxwatch.data.transfer

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.Locale
import java.util.UUID

/** One bounded HTTP request; only the original MXTR frame reaches the transfer processor. */
class BrowserTransferHttp(expectedOrigin: String) {
    private val origin = URI(expectedOrigin).also {
        require(expectedOrigin.length <= 512 && it.scheme == "https" && it.rawAuthority != null && it.userInfo == null &&
            it.port in 1..65535 && it.rawPath.isNullOrEmpty() && it.rawQuery == null && it.rawFragment == null)
    }
    private val exactOrigin = origin.toASCIIString()
    private val exactHost = origin.rawAuthority

    class Request internal constructor(
        val method: String,
        val path: String,
        headers: Map<String, String>,
        val body: ByteArray,
        val keepAlive: Boolean,
    ) {
        val headers: Map<String, String> = Collections.unmodifiableMap(LinkedHashMap(headers))
        fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]
        override fun toString(): String = "<local-browser-request>"
    }

    /** Clean EOF ends an idle wire; a partial header/body is rejected rather than reused. */
    fun read(input: InputStream): Request? {
        var consumed = 0
        fun line(first: Boolean = false): String? {
            val bytes = ByteArrayOutputStream()
            while (true) {
                val value = input.read()
                if (value < 0) {
                    if (first && consumed == 0) return null
                    invalid()
                }
                if (++consumed > HEADER_BYTES) invalid()
                if (value == 13) {
                    if (input.read() != 10 || ++consumed > HEADER_BYTES) invalid()
                    return bytes.toString(StandardCharsets.US_ASCII.name())
                }
                if (value < 32 && value != 9 || value > 126 || value == 10) invalid()
                bytes.write(value)
            }
        }
        val first = line(first = true) ?: return null
        val fields = first.split(' ')
        if (fields.size != 3 || fields[2] != "HTTP/1.1" || fields.any(String::isEmpty)) invalid()
        val method = fields[0]
        val path = fields[1]
        if (method !in setOf("GET", "POST", "DELETE") ||
            !(method == "GET" && (path in ASSETS || path == HELLO) ||
                method == "POST" && path == REQUEST || method == "DELETE" && path == PEER)) invalid()
        val headers = linkedMapOf<String, String>()
        while (true) {
            val next = checkNotNull(line())
            if (next.isEmpty()) break
            if (headers.size >= HEADER_FIELDS || next.startsWith(' ') || next.startsWith('\t')) invalid()
            val colon = next.indexOf(':')
            if (colon <= 0) invalid()
            val name = next.substring(0, colon)
            if (!HEADER_NAME.matches(name)) invalid()
            val key = name.lowercase(Locale.ROOT)
            val value = next.substring(colon + 1).trim(' ', '\t')
            if (value.any { it.code < 32 || it.code > 126 } || headers.put(key, value) != null) invalid()
        }
        if (headers["host"] != exactHost) throw TransferException(TransferIssue.WRONG_TARGET)
        val suppliedOrigin = headers["origin"]
        if (suppliedOrigin != null && suppliedOrigin != exactOrigin || method != "GET" && suppliedOrigin == null) {
            throw TransferException(TransferIssue.WRONG_TARGET)
        }
        if (headers.keys.any { it in FORBIDDEN_HEADERS } ||
            headers.keys.any { it.startsWith("x-melox-") && it !in BRIDGE_HEADERS }) invalid()
        val fetchSite = headers["sec-fetch-site"]
        if (fetchSite != null && fetchSite !in setOf("same-origin", "none")) throw TransferException(TransferIssue.WRONG_TARGET)
        val connection = headers["connection"]?.lowercase(Locale.ROOT)
        if (connection != null && connection !in setOf("close", "keep-alive")) invalid()
        val lengthText = headers["content-length"]
        val length = if (lengthText == null) 0 else {
            if (!DECIMAL.matches(lengthText)) invalid()
            lengthText.toIntOrNull()?.takeIf { it in 0..TransferLimits.FRAME_BYTES } ?: invalid()
        }
        if (method == "POST") {
            if (lengthText == null || length !in 28..TransferLimits.FRAME_BYTES ||
                headers["content-type"] != "application/octet-stream") invalid()
        } else {
            if (length != 0 || method == "GET" && headers.containsKey("content-type") ||
                method == "DELETE" && headers["content-type"]?.let { it != "application/octet-stream" } == true) invalid()
        }
        val body = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(body, offset, length - offset)
            if (count <= 0) invalid()
            offset += count
        }
        return Request(method, path, headers, body, connection != "close")
    }

    fun writeHello(output: OutputStream, opening: TransferOpening, challengeId: String, challengeNonce: String) {
        val response = TransferResponse.Greeting(UUID(0L, 0L).toString(), opening.target, opening.sessionId, opening.remainingMs)
        if (!UUID_TEXT.matches(challengeId) || !BASE64URL.matches(challengeNonce) || challengeNonce.length != 43) invalid()
        response(output, linkedMapOf("X-MeloX-Bridge" to "1", "X-MeloX-Challenge" to challengeId,
            "X-MeloX-Challenge-Nonce" to challengeNonce)) {
            TransferProtocolCodec.writeResponse(it, response)
        }
    }

    fun writeResponse(output: OutputStream, result: TransferProcessedResponse) {
        response(output) { TransferProtocolCodec.writeResponse(it, result.response, result.checkActive) }
    }

    /** Assets come from the fixed packaged whitelist, without session-specific interpolation. */
    fun writeAsset(output: OutputStream, contentType: String, bytes: ByteArray) {
        if (contentType !in ASSET_TYPES || bytes.size > ASSET_BYTES) invalid()
        headers(output, "200 OK", contentType, mapOf("Content-Length" to bytes.size.toString()))
        output.write(bytes)
        output.flush()
    }

    fun writeFailure(output: OutputStream, issue: TransferIssue) {
        val status = when (issue) {
            TransferIssue.BUSY, TransferIssue.CONFLICT -> "409 Conflict"
            TransferIssue.UNAUTHENTICATED, TransferIssue.NOT_APPROVED, TransferIssue.PERMISSION_DENIED,
            TransferIssue.WRONG_TARGET -> "403 Forbidden"
            TransferIssue.EXPIRED, TransferIssue.CLOSED -> "410 Gone"
            TransferIssue.RATE_LIMITED -> "429 Too Many Requests"
            TransferIssue.NOT_FOUND -> "404 Not Found"
            TransferIssue.RECOVERY_REQUIRED, TransferIssue.TRANSPORT_FAILED -> "503 Service Unavailable"
            else -> "400 Bad Request"
        }
        val bytes = issue.name.toByteArray(StandardCharsets.US_ASCII)
        headers(output, status, "text/plain; charset=utf-8", mapOf("Content-Length" to bytes.size.toString()))
        output.write(bytes)
        output.flush()
    }

    fun writeClosed(output: OutputStream) {
        headers(output, "204 No Content", null, emptyMap())
        output.flush()
    }

    private fun response(output: OutputStream, extra: Map<String, String> = emptyMap(), write: (OutputStream) -> Unit) {
        headers(output, "200 OK", "application/octet-stream", extra + ("Transfer-Encoding" to "chunked"))
        val chunks = ChunkedOutput(output)
        write(chunks)
        chunks.finish()
    }

    private fun headers(output: OutputStream, status: String, contentType: String?, extra: Map<String, String>) {
        val text = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Cache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n")
            append("X-Content-Type-Options: nosniff\r\nConnection: keep-alive\r\n")
            append("Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'\r\n")
            contentType?.let { append("Content-Type: ").append(it).append("\r\n") }
            extra.forEach { (key, value) -> append(key).append(": ").append(value).append("\r\n") }
            append("\r\n")
        }
        output.write(text.toByteArray(StandardCharsets.US_ASCII))
    }

    /** Every codec write remains bounded; a page is never accumulated on the watch. */
    private class ChunkedOutput(private val output: OutputStream) : OutputStream() {
        private var total = 0L
        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (offset < 0 || length < 0 || offset > bytes.size - length || length > TransferLimits.FRAME_BYTES) invalid()
            if (length == 0) return
            total += length
            if (total > TransferLimits.PAGE_BYTES) invalid()
            output.write(length.toString(16).toByteArray(StandardCharsets.US_ASCII))
            output.write(CRLF)
            output.write(bytes, offset, length)
            output.write(CRLF)
        }
        override fun flush() = output.flush()
        fun finish() { output.write("0\r\n\r\n".toByteArray(StandardCharsets.US_ASCII)); output.flush() }
    }

    companion object {
        const val HELLO = "/bridge/v1/hello"
        const val REQUEST = "/bridge/v1/request"
        const val PEER = "/bridge/v1/peer"
        val ASSETS = setOf("/", "/index.html", "/styles.css", "/app.js", "/components.js",
            "/transport.js", "/browser-client.js", "/wire.js", "/sha256.js")
        private const val HEADER_BYTES = 8 * 1024
        private const val HEADER_FIELDS = 32
        private const val ASSET_BYTES = 1024 * 1024
        private val CRLF = byteArrayOf(13, 10)
        private val DECIMAL = Regex("0|[1-9][0-9]*")
        private val UUID_TEXT = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val BASE64URL = Regex("[A-Za-z0-9_-]+")
        private val HEADER_NAME = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
        private val FORBIDDEN_HEADERS = setOf("transfer-encoding", "content-encoding", "cookie", "authorization",
            "proxy-authorization", "upgrade", "expect", "trailer", "te", "forwarded", "x-forwarded-host", "x-forwarded-proto")
        private val BRIDGE_HEADERS = setOf("x-melox-bridge", "x-melox-target", "x-melox-session", "x-melox-peer",
            "x-melox-challenge", "x-melox-sequence", "x-melox-nonce", "x-melox-body-sha256", "x-melox-signature", "x-melox-public-key")
        private val ASSET_TYPES = setOf("text/html; charset=utf-8", "text/css; charset=utf-8",
            "text/javascript; charset=utf-8", "application/javascript; charset=utf-8")
        private fun invalid(): Nothing = throw TransferException(TransferIssue.INVALID_INPUT)
    }
}
