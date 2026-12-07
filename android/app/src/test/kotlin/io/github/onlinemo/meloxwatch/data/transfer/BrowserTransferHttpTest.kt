package io.github.onlinemo.meloxwatch.data.transfer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BrowserTransferHttpTest {
    private val http = BrowserTransferHttp("https://127.0.0.1:8443")

    @Test fun framingRejectsAmbiguousLengthCompressionCrossOriginAndOversizeBeforeReadingPayload() {
        val valid = "POST /bridge/v1/request HTTP/1.1\r\nHost: 127.0.0.1:8443\r\nOrigin: https://127.0.0.1:8443\r\nContent-Type: application/octet-stream\r\nContent-Length: 28\r\n"
        val failures = listOf(
            valid + "Content-Length: 28\r\n\r\n",
            valid + "Transfer-Encoding: chunked\r\n\r\n",
            valid + "Content-Encoding: gzip\r\n\r\n",
            valid.replace("Origin: https://127.0.0.1:8443", "Origin: https://example.invalid") + "\r\n",
            valid.replace("Content-Length: 28", "Content-Length: 65537") + "\r\n",
            valid + "X-Padding: " + "x".repeat(8192) + "\r\n\r\n",
        )
        failures.forEach { header ->
            var payloadRead = false
            val bytes = header.toByteArray(Charsets.US_ASCII)
            val input = object : ByteArrayInputStream(bytes) {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    payloadRead = true
                    return super.read(buffer, offset, length)
                }
            }
            try { http.read(input); fail("Expected an HTTP boundary rejection") }
            catch (_: TransferException) { assertTrue(!payloadRead) }
        }
        val wire = "GET / HTTP/1.1\r\nHost: 127.0.0.1:8443\r\n\r\nGET /bridge/v1/hello HTTP/1.1\r\nHost: 127.0.0.1:8443\r\nConnection: close\r\n\r\n"
        val input = ByteArrayInputStream(wire.toByteArray(Charsets.US_ASCII))
        assertEquals("/", http.read(input)?.path)
        assertTrue(checkNotNull(http.read(input)).let { it.path == BrowserTransferHttp.HELLO && !it.keepAlive })
        assertNull(http.read(input))
        val ipv6 = browserTransferOrigin(java.net.InetAddress.getByName("2001:db8::1"), 8443)
        assertEquals("https://[2001:db8::1]:8443", ipv6)
        val ipv6Header = "GET /bridge/v1/hello HTTP/1.1\r\nHost: [2001:db8::1]:8443\r\nOrigin: $ipv6\r\n\r\n"
        assertEquals(BrowserTransferHttp.HELLO, BrowserTransferHttp(ipv6).read(
            ByteArrayInputStream(ipv6Header.toByteArray(Charsets.US_ASCII)))?.path)
    }

    @Test fun helloUsesOriginalGreetingAndResponseWritesOriginalFramesWithoutCloudOrCredentialHeaders() {
        val authority = TransferSessionAuthority()
        val opening = authority.begin(TransferFingerprint.digest(byteArrayOf(1)))
        val output = ByteArrayOutputStream()
        val challenge = "00000000-0000-0000-0000-000000000001"
        val nonce = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
        http.writeHello(output, opening, challenge, nonce)
        val wire = output.toByteArray()
        val text = wire.toString(Charsets.ISO_8859_1)
        val headerEnd = text.indexOf("\r\n\r\n") + 4
        val headers = text.substring(0, headerEnd)
        assertTrue(headers.contains("X-MeloX-Bridge: 1\r\n") && headers.contains("X-MeloX-Challenge: $challenge\r\n"))
        assertTrue(headers.contains("Referrer-Policy: no-referrer") && !headers.contains("Access-Control-Allow") && !headers.contains("Set-Cookie"))
        val chunks = ByteArrayInputStream(wire, headerEnd, wire.size - headerEnd)
        val body = ByteArrayOutputStream()
        fun line(): String = buildString {
            while (true) {
                val value = chunks.read()
                check(value >= 0)
                if (value == 13) { check(chunks.read() == 10); return@buildString }
                append(value.toChar())
            }
        }
        while (true) {
            val size = line().toInt(16)
            if (size == 0) { assertEquals("", line()); break }
            assertTrue(size <= TransferLimits.FRAME_BYTES)
            val bytes = ByteArray(size)
            assertEquals(size, chunks.read(bytes))
            body.write(bytes)
            assertEquals("", line())
        }
        val decoded = TransferProtocolCodec.readResponse(ByteArrayInputStream(body.toByteArray())) as TransferResponse.Greeting
        assertEquals(opening.target, decoded.target)
        assertEquals(opening.sessionId, decoded.sessionId)
        assertTrue(decoded.remainingMs > 0)
        authority.stop()
    }
}
