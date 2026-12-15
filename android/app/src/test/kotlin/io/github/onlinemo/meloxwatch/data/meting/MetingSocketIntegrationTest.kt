package io.github.onlinemo.meloxwatch.data.meting

import io.github.onlinemo.meloxwatch.data.auth.ControlledSessionStore
import io.github.onlinemo.meloxwatch.data.auth.SessionRepository
import io.github.onlinemo.meloxwatch.data.network.BoundedHttpGetClient
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.playback.resources.HttpsMediaStreams
import io.github.onlinemo.meloxwatch.playback.resources.MediaTransportException
import io.github.onlinemo.meloxwatch.playback.resources.PlaybackResolutionBudget
import io.github.onlinemo.meloxwatch.playback.resources.PlaybackResourceStatus
import io.github.onlinemo.meloxwatch.playback.resources.ResourceCompleteness
import io.github.onlinemo.meloxwatch.playback.resources.ResourceMatch
import io.github.onlinemo.meloxwatch.playback.resources.RuntimePlaybackResources
import io.github.onlinemo.meloxwatch.playback.resources.StreamingQuality
import io.github.onlinemo.meloxwatch.playback.resources.onlineEntry
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.OkHttp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Real loopback HTTP and generated PCM; no interceptor, external service or playback claim. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class MetingSocketIntegrationTest {
    @Before fun initializeUrlParsing() { OkHttp.initialize(RuntimeEnvironment.getApplication()) }

    @Test(timeout = 15_000)
    fun defaultOffThenExplicitOriginStreamsExactWavRangesAndCancelsPendingMetadata() = runBlocking(Dispatchers.IO) {
        val server = GeneratedMusicServer()
        val resources = RuntimePlaybackResources()
        val application = RuntimeEnvironment.getApplication()
        val http = BoundedHttpGetClient(application)
        val providerCalls = AtomicInteger()
        val provider = { providerCalls.incrementAndGet(); http }
        val sessions = SessionRepository(ControlledSessionStore())
        val owner = MetingRuntimeOwner(application, resources, provider,
            storeFactory = { ControlledMetingStore() })
        val streams = HttpsMediaStreams(application, resources)
        try {
            assertNull(owner.playbackResolver(sessions))
            assertFalse(owner.configuration.snapshot.value.enabled)
            assertEquals(0, providerCalls.get())
            assertEquals(0, server.accepted.get())

            val saved = owner.configuration.save(owner.configuration.snapshot.value.generation,
                MetingSettingsDraft(endpoint = server.endpoint.toString(), enabled = false,
                    allowCleartext = true, credentialEdit = MetingCredentialEdit.CLEAR))
            assertNull(owner.playbackResolver(sessions))
            assertEquals(0, providerCalls.get())
            assertEquals(0, server.accepted.get())
            owner.configuration.setEnabled(saved.generation, true)
            val use = checkNotNull(owner.configuration.capture(requireEnabled = true))
            val api = MetingProtocolApi(provider())
            val budget = PlaybackResolutionBudget()
            val song = api.resolve("201", use, budget)
            assertEquals(MetingTrackMatch.EXACT_SERVICE_DECLARATION, song.match)
            assertEquals(ResourceCompleteness.UNKNOWN, song.completeness)
            assertEquals(1, server.accepted.get())

            val resource = resources.register(onlineEntry(), song.target, budget, null,
                PlaybackResourceStatus("meting-custom", ResourceMatch.SERVICE_UNVERIFIED,
                    song.completeness, StreamingQuality.STANDARD, null, null, use.generation),
                accountCurrent = { true }, configurationCurrent = use::isCurrent)
            try {
                val full = streams.open(resource.mediaUri, 0L)
                try {
                    assertTrue(full.seekable)
                    assertEquals(server.wav.size.toLong(), full.totalSize)
                    assertArrayEquals(server.wav, readAll(full, server.wav.size))
                } finally { full.requestClose() }
                val tail = streams.open(resource.mediaUri, 44L)
                try {
                    assertTrue(tail.seekable)
                    assertArrayEquals(server.wav.copyOfRange(44, server.wav.size),
                        readAll(tail, server.wav.size - 44))
                } finally { tail.requestClose() }
                assertNull(resources.openedResource.value)

                val pending = async { api.resolve("202", use, PlaybackResolutionBudget()) }
                try {
                    assertTrue(server.slowEntered.await(3, TimeUnit.SECONDS))
                    assertTrue(http.hasPhysicalRequest())
                    owner.configuration.setEnabled(use.generation, false)
                    assertThrows(CancellationException::class.java) { runBlocking { pending.await() } }
                    assertTrue(server.slowPeerClosed.await(3, TimeUnit.SECONDS))
                    assertFalse(http.hasPhysicalRequest())
                    assertNull(owner.playbackResolver(sessions))
                    assertEquals(QueuePlaybackIssue.RESOURCE_EXPIRED,
                        assertThrows(MediaTransportException::class.java) { streams.open(resource.mediaUri, 0L) }.issue)
                    assertEquals(4, server.accepted.get())
                    server.awaitCompleted()
                } finally { withTimeout(3_000L) { pending.cancel(); pending.join() } }
            } finally { resource.close() }
        } finally {
            streams.close()
            owner.close()
            sessions.close()
            http.close()
            server.close()
        }
    }

    private fun readAll(stream: io.github.onlinemo.meloxwatch.playback.resources.MediaStream, expectedBytes: Int): ByteArray {
        val output = ByteArrayOutputStream(expectedBytes)
        val buffer = ByteArray(64)
        while (true) {
            val count = stream.read(buffer, 0, buffer.size)
            if (count < 0) break
            check(count > 0 && output.size() + count <= expectedBytes) { "Generated media exceeded its bound" }
            output.write(buffer, 0, count)
        }
        assertEquals(expectedBytes, output.size())
        return output.toByteArray()
    }

    private class GeneratedMusicServer : AutoCloseable {
        val wav = generatedWav()
        val accepted = AtomicInteger()
        val slowEntered = CountDownLatch(1)
        val slowPeerClosed = CountDownLatch(1)
        private val stopped = AtomicBoolean()
        private val failure = AtomicReference<Throwable?>()
        private val current = AtomicReference<Socket?>()
        private val listener = ServerSocket(0, 4, InetAddress.getLoopbackAddress()).apply { soTimeout = 5_000 }
        val endpoint: HttpUrl = HttpUrl.Builder().scheme("http")
            .host(checkNotNull(listener.inetAddress.hostAddress)).port(listener.localPort)
            .addPathSegment("api").build()
        private val worker = Thread({
            try {
                repeat(4) {
                    listener.accept().use { socket ->
                        current.set(socket)
                        socket.soTimeout = 3_000
                        accepted.incrementAndGet()
                        try { serve(socket) } finally { current.compareAndSet(socket, null) }
                    }
                }
            } catch (error: Exception) {
                if (!stopped.get()) failure.set(error)
            }
        }, "melox-generated-http-test").apply { isDaemon = true; start() }

        private fun serve(socket: Socket) {
            val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
            val line = checkNotNull(reader.readLine()) { "Missing generated request" }
            check(line.length <= 2048)
            val request = line.split(' ')
            check(request.size == 3 && request[0] == "GET" && request[2] == "HTTP/1.1")
            val headers = mutableMapOf<String, String>()
            var complete = false
            repeat(32) {
                if (!complete) {
                    val header = checkNotNull(reader.readLine()) { "Incomplete generated headers" }
                    check(header.length <= 2048)
                    if (header.isEmpty()) complete = true else {
                        val split = header.indexOf(':')
                        check(split > 0)
                        headers[header.substring(0, split).lowercase(java.util.Locale.ROOT)] = header.substring(split + 1).trim()
                    }
                }
            }
            check(complete && "cookie" !in headers && "authorization" !in headers)
            val target = endpoint.resolve(request[1]) ?: error("Invalid generated request target")
            if (target.encodedPath == "/api") {
                check(target.queryParameter("server") == "netease" && target.queryParameter("type") == "song")
                val id = target.queryParameter("id")
                check(id in setOf("201", "202"))
                val body = "[{\"id\":$id,\"server\":\"netease\",\"name\":\"Generated PCM\",\"url\":\"/audio.wav\"}]".toByteArray()
                if (id == "202") {
                    writeHeader(socket, "200 OK", "application/json", body.size)
                    slowEntered.countDown()
                    check(socket.getInputStream().read() == -1) { "Pending request did not close its physical socket" }
                    slowPeerClosed.countDown()
                } else {
                    writeHeader(socket, "200 OK", "application/json", body.size)
                    socket.getOutputStream().write(body)
                    socket.getOutputStream().flush()
                }
            } else {
                check(target.encodedPath == "/audio.wav")
                val position = when (headers["range"]) {
                    "bytes=0-" -> 0
                    "bytes=44-" -> 44
                    else -> error("Unexpected generated media range")
                }
                writeHeader(socket, "206 Partial Content", "audio/wav", wav.size - position,
                    "Content-Range: bytes $position-${wav.lastIndex}/${wav.size}\r\nAccept-Ranges: bytes\r\n")
                socket.getOutputStream().write(wav, position, wav.size - position)
                socket.getOutputStream().flush()
            }
        }

        private fun writeHeader(socket: Socket, status: String, type: String, length: Int, extra: String = "") {
            val header = "HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: $length\r\n$extra" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().write(header.toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()
        }

        fun awaitCompleted() {
            worker.join(3_000L)
            assertFalse("Generated HTTP worker remained active", worker.isAlive)
            assertNull("Generated HTTP server failed", failure.get())
        }

        override fun close() {
            stopped.set(true)
            listener.close()
            current.get()?.close()
            worker.join(3_000L)
            check(!worker.isAlive) { "Generated HTTP worker did not retire" }
        }

        companion object {
            private fun generatedWav(): ByteArray = ByteBuffer.allocate(44 + 160).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII)); putInt(36 + 160)
                put("WAVEfmt ".toByteArray(Charsets.US_ASCII)); putInt(16)
                putShort(1); putShort(1); putInt(8_000); putInt(16_000); putShort(2); putShort(16)
                put("data".toByteArray(Charsets.US_ASCII)); putInt(160)
                repeat(80) { putShort(((it % 20 - 10) * 1_000).toShort()) }
            }.array()
        }
    }
}
