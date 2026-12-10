package io.github.onlinemo.meloxwatch.data.codec

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import io.github.onlinemo.meloxwatch.playback.QueuePlaybackIssue
import io.github.onlinemo.meloxwatch.playback.resources.HttpsMediaStreams
import io.github.onlinemo.meloxwatch.playback.resources.MediaTransportException
import io.github.onlinemo.meloxwatch.playback.resources.PlaybackDataSources
import io.github.onlinemo.meloxwatch.playback.resources.RuntimePlaybackResources
import io.github.onlinemo.meloxwatch.playback.resources.mediaTransportIssue
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30], manifest = Config.NONE)
class RoutedCodecRetirementTest {
    @Test(timeout = 15_000L)
    fun routedCodecFailuresKeepTheirFormatLayerAndReleaseRawOwnersWithoutNetwork() {
        val context = RuntimeEnvironment.getApplication()
        OkHttp.initialize(context)
        val uri = Uri.parse("content://codec-layer-fixture/wrong-extension.mp3")
        val spec = DataSpec.Builder().setUri(uri).build()
        val networkRequests = AtomicInteger()
        val client = OkHttpClient.Builder().addInterceptor {
            networkRequests.incrementAndGet()
            throw AssertionError("Local codec validation cannot dispatch a network request")
        }.build()
        val resources = RuntimePlaybackResources()
        var rawBytes = CodecFixtures.apeOne()
        var rawFailure: CodecReadIssue? = null
        var opened = 0
        var retired = 0
        val raw = DataSource.Factory {
            val bytes = rawBytes
            val failure = rawFailure
            object : DataSource {
                private var position = 0
                private var active = false
                override fun addTransferListener(transferListener: TransferListener) = Unit
                override fun open(dataSpec: DataSpec): Long {
                    check(!active)
                    active = true
                    opened++
                    position = dataSpec.position.toInt()
                    return bytes.size - dataSpec.position
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    if (failure != null) throw CodecReadException(failure)
                    if (position == bytes.size) return -1
                    val count = minOf(length, bytes.size - position)
                    bytes.copyInto(buffer, offset, position, position + count)
                    position += count
                    return count
                }
                override fun getUri(): Uri = uri
                override fun close() {
                    if (active) { active = false; retired++ }
                }
            }
        }
        val streams = HttpsMediaStreams(context, resources, client, Executor { command -> command.run() })
        val owners = PlaybackDataSources(context, resources, streams, controlledLocalRaw = raw)
        val version = CodecFixtures.apeOne().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(4, 4000) }
        val encoding = CodecFixtures.apeOne().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putShort(52, 5000) }
        val rate = CodecFixtures.apeOne().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(72, 12_345) }
        val cases = listOf(
            Triple(version, null, QueuePlaybackIssue.FORMAT_CONTAINER_UNSUPPORTED),
            Triple(encoding, null, QueuePlaybackIssue.FORMAT_ENCODING_UNSUPPORTED),
            Triple(rate, null, QueuePlaybackIssue.FORMAT_CAPABILITY_EXCEEDED),
            // 控制 raw 读取返回同一结构化省电错误；不伪称已验证真实低电设备条件。
            Triple(CodecFixtures.apeOne(), CodecReadIssue.LOW_POWER_RESTRICTED, QueuePlaybackIssue.FORMAT_POWER_RESTRICTED),
        )
        try {
            for ((bytes, failure, expected) in cases) {
                rawBytes = bytes
                rawFailure = failure
                val route = owners.createDataSource()
                try {
                    route.open(spec)
                    fail("The admitted codec error must reach the routed playback boundary")
                } catch (error: MediaTransportException) {
                    assertEquals(expected, error.issue)
                    assertEquals(expected, mediaTransportIssue(IOException("Fixture player wrapper", error)))
                    assertTrue(error.cause is CodecReadException)
                } finally { route.close() }
                assertEquals(opened, retired)
                assertEquals(0, networkRequests.get())
            }
            rawBytes = CodecFixtures.apeOne()
            rawFailure = null
            val recovered = owners.createDataSource()
            try {
                val bytes = ByteArray(recovered.open(spec).toInt())
                var position = 0
                while (position < bytes.size) {
                    val count = recovered.read(bytes, position, bytes.size - position)
                    assertTrue(count > 0)
                    position += count
                }
                assertArrayEquals(byteArrayOf(1, 0), bytes.copyOfRange(44, 46))
            } finally { recovered.close() }
            assertEquals(opened, retired)
            assertEquals(0, networkRequests.get())
        } finally { owners.close() }
    }

    @Test fun routedCloseFailureRetainsTheExactRawOwnerAndRetryConfirmsRetirementBeforeNewAcquire() {
        val uri = Uri.parse("content://retirement-fixture/item")
        val bytes = "ordinary raw fixture".toByteArray()
        var opened = 0
        var rejectClose = false
        val attempts = ArrayList<Int>()
        val raw = DataSource.Factory {
            val id = ++opened
            object : DataSource {
                private var position = 0
                override fun addTransferListener(transferListener: TransferListener) = Unit
                override fun open(dataSpec: DataSpec): Long {
                    position = dataSpec.position.toInt()
                    return bytes.size - dataSpec.position
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (position == bytes.size) return -1
                    val count = minOf(length, bytes.size - position)
                    bytes.copyInto(buffer, offset, position, position + count)
                    position += count
                    return count
                }
                override fun getUri(): Uri = uri
                override fun close() {
                    attempts += id
                    if (rejectClose) throw IOException("Fixture provider close failure")
                }
            }
        }
        val owners = PlaybackDataSources(
            RuntimeEnvironment.getApplication(),
            RuntimePlaybackResources(),
            controlledLocalRaw = raw,
        )
        val route = owners.createDataSource()
        val spec = DataSpec.Builder().setUri(uri).build()
        route.open(spec)
        val currentOwner = opened
        rejectClose = true
        try {
            route.close()
            fail("The failed physical close must remain retryable")
        } catch (_: IOException) {
        }
        assertEquals(currentOwner, attempts.last())
        val later = owners.createDataSource()
        try {
            later.open(spec)
            fail("Failed retirement blocks new raw opens")
        } catch (error: MediaTransportException) {
            assertEquals(QueuePlaybackIssue.SOURCE_CHANGED, error.issue)
        }
        assertEquals(currentOwner, opened)
        rejectClose = false
        route.close()
        assertEquals(listOf(currentOwner, currentOwner), attempts.takeLast(2))
        assertEquals(bytes.size.toLong(), later.open(spec))
        later.close()
        owners.close()
    }
}
