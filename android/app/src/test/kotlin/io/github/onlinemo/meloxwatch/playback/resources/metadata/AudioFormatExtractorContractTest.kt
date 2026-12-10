package io.github.onlinemo.meloxwatch.playback.resources.metadata

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.Metadata
import androidx.media3.extractor.ExtractorsFactory
import io.github.onlinemo.meloxwatch.data.codec.ApeReplayGainEntry
import io.github.onlinemo.meloxwatch.data.codec.CodecFixtures
import io.github.onlinemo.meloxwatch.data.codec.CodecPcmResponseHeaders
import io.github.onlinemo.meloxwatch.data.codec.LocalPcmCodecs
import io.github.onlinemo.meloxwatch.data.codec.MemoryCodecInput
import io.github.onlinemo.meloxwatch.data.formats.AudioContainer
import io.github.onlinemo.meloxwatch.data.formats.AudioEncoding
import io.github.onlinemo.meloxwatch.data.formats.AudioProfile
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatPathStatus
import io.github.onlinemo.meloxwatch.data.formats.AudioFormatSupportCatalog
import io.github.onlinemo.meloxwatch.model.PlaybackBackendKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 驱动真实容器提取和原样本字节；匿名格式观察不代替设备解码或原 AC。 */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class AudioFormatExtractorContractTest {
    @Test(timeout = 15_000L)
    fun actualContainerFormatsIgnoreTheFilenameAndOptionalObservationsKeepAllOriginalTagsAndSamples() {
        val source = Uri.parse("content://format-contract-fixtures/wrong-extension.mp3")
        val other = Uri.parse("content://format-contract-fixtures/another.mp3")
        val cases = listOf(
            Triple(GuardedContainer.WAVE, AudioEncoding.PCM, AudioMetadataFixtures.wave()),
            Triple(GuardedContainer.MP3, AudioEncoding.MPEG_AUDIO, AudioMetadataFixtures.mp3()),
            Triple(GuardedContainer.ADTS, AudioEncoding.AAC, AudioMetadataFixtures.adts()),
            Triple(GuardedContainer.MP4, AudioEncoding.AAC, M4aMetadataFixtures.movie()),
            Triple(GuardedContainer.FLAC, AudioEncoding.FLAC, AudioMetadataFixtures.flac()),
            Triple(GuardedContainer.OGG, AudioEncoding.OPUS, AudioMetadataFixtures.opusPackets()),
            Triple(GuardedContainer.OGG, AudioEncoding.VORBIS, AudioMetadataFixtures.vorbisPackets()),
        )
        for ((kind, encoding, bytes) in cases) {
            val original = ExtractorFixtureHarness(kind, bytes, extractor = ExtractorFixtureHarness.native(kind)).use { harness ->
                assertTrue(harness.sniff())
                harness.drain().audio()
            }
            val extractor = BoundedExtractorsFactory(ExtractorsFactory { arrayOf(ExtractorFixtureHarness.native(kind)) })
                .createExtractors(source, emptyMap()).single()
            ExtractorFixtureHarness(kind, bytes, extractor = extractor).use { harness ->
                assertTrue(harness.sniff())
                val output = harness.drain().audio()
                val format = output.formats.last()
                val metadata = checkNotNull(format.metadata)
                val entry = (0 until metadata.length()).map { metadata[it] }.filterIsInstance<InputAudioFormatObservation>().single()
                val parameters = checkNotNull(entry.forSource(source))
                assertEquals(AudioContainer.valueOf(kind.name), parameters.container)
                assertEquals(encoding, parameters.encoding)
                assertEquals(original.formats.last().sampleRate, parameters.sampleRate)
                assertEquals(original.formats.last().channelCount, parameters.channels)
                assertNull(entry.forSource(other))
                assertArrayEquals(original.data, output.data)
                assertEquals(original.sampleSizes, output.sampleSizes)
                assertEquals(original.sampleTimesUs, output.sampleTimesUs)
                if (kind == GuardedContainer.WAVE) {
                    assertEquals(AudioProfile.UNCOMPRESSED, parameters.profile)
                    assertEquals(16, parameters.bitsPerSample)
                    assertEquals(44_100, parameters.pcmSampleRate)
                    assertEquals(16, parameters.pcmBitsPerSample)
                }
            }
        }

        for (objectType in 1..4) {
            val bytes = AudioMetadataFixtures.adts().also { raw ->
                val frameBytes = 7 + AudioMetadataFixtures.aacSample.size
                for (offset in raw.indices step frameBytes) {
                    raw[offset + 2] = ((raw[offset + 2].toInt() and 63) or ((objectType - 1) shl 6)).toByte()
                }
            }
            val extractor = BoundedExtractorsFactory(ExtractorsFactory { arrayOf(ExtractorFixtureHarness.native(GuardedContainer.ADTS)) })
                .createExtractors(source, emptyMap()).single()
            ExtractorFixtureHarness(GuardedContainer.ADTS, bytes, extractor = extractor).use { harness ->
                assertTrue(harness.sniff())
                val audio = harness.drain().audio()
                val metadata = checkNotNull(audio.formats.last().metadata)
                val entry = (0 until metadata.length()).map { metadata[it] }.filterIsInstance<InputAudioFormatObservation>().single()
                val parameters = checkNotNull(entry.forSource(source))
                assertEquals(AudioProfile.UNSPECIFIED, parameters.profile)
                assertEquals(AudioFormatPathStatus.PARAMETERS_UNKNOWN,
                    checkNotNull(AudioFormatSupportCatalog.rule(parameters)).assess(parameters, PlaybackBackendKind.MEDIA3))
                assertEquals(List(40) { AudioMetadataFixtures.aacSample.size }, audio.sampleSizes)
            }
        }

        LocalPcmCodecs.open(MemoryCodecInput(CodecFixtures.apeOne()))!!.use { decoder ->
            val pcm = ByteArray(2)
            assertEquals(1, decoder.readFrames(pcm, 0, 1))
            assertArrayEquals(byteArrayOf(1, 0), pcm)
            val bytes = AudioMetadataFixtures.wave()
            val original = ExtractorFixtureHarness(GuardedContainer.WAVE, bytes,
                extractor = ExtractorFixtureHarness.native(GuardedContainer.WAVE)).use { harness ->
                assertTrue(harness.sniff())
                harness.drain().audio()
            }
            // 真实 APE 输出为 mono，而这份实际 WAVE 为 stereo；不借入原参数或原标签。
            val headers = CodecPcmResponseHeaders(source, decoder.format,
                Metadata(ApeReplayGainEntry("REPLAYGAIN_TRACK_GAIN", "-6 dB"))) { true }
            val extractor = BoundedExtractorsFactory(ExtractorsFactory { arrayOf(ExtractorFixtureHarness.native(GuardedContainer.WAVE)) })
                .createExtractors(source, headers).single()
            ExtractorFixtureHarness(GuardedContainer.WAVE, bytes, extractor = extractor).use { harness ->
                assertTrue(harness.sniff())
                val audio = harness.drain().audio()
                assertEquals(original.formats.last(), audio.formats.last())
                assertNull(audio.formats.last().metadata)
                assertArrayEquals(original.data, audio.data)
                assertEquals(original.sampleSizes, audio.sampleSizes)
                assertEquals(original.sampleTimesUs, audio.sampleTimesUs)
            }
        }

        val comments = AudioMetadataFixtures.comments(List(MetadataLimits.ENTRIES) { "FIELD$it=value" })
        val bytes = AudioMetadataFixtures.flac(AudioMetadataFixtures.block(4, comments))
        val extractor = BoundedExtractorsFactory(ExtractorsFactory { arrayOf(ExtractorFixtureHarness.native(GuardedContainer.FLAC)) })
            .createExtractors(source, emptyMap()).single()
        ExtractorFixtureHarness(GuardedContainer.FLAC, bytes, extractor = extractor).use { harness ->
            assertTrue(harness.sniff())
            val audio = harness.drain().audio()
            val metadata = checkNotNull(audio.formats.last().metadata)
            assertEquals(MetadataLimits.ENTRIES, metadata.length())
            assertTrue((0 until metadata.length()).none { metadata[it] is InputAudioFormatObservation })
            assertEquals(listOf(12, 12, 12), audio.sampleSizes)
        }
    }
}
