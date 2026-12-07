package io.github.onlinemo.meloxwatch.playback.resources.metadata

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.BundledExtractorsAdapter
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.PositionHolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class BoundedExtractorDiscoveryTest {
    @Test fun defaultFactoryDiscoversId3MpegFromAnExtensionlessContentUri() {
        val bytes = AudioMetadataFixtures.mp3(AudioMetadataFixtures.id3Title(version = 4))
        for (unknownLength in listOf(false, true)) {
            val audio = discover(bytes, unknownLength)
            assertEquals(MimeTypes.AUDIO_MPEG, audio.formats.last().sampleMimeType)
            assertEquals(44_100, audio.formats.last().sampleRate)
            assertEquals(8, audio.sampleSizes.size)
            assertEquals(8 * 417, audio.data.size)
            assertNotNull(audio.formats.last().metadata)
        }
    }

    @Test fun nonMp4ContainersKeepTheirRealFactorySniffAndSamplePath() {
        val cases = listOf(
            AudioMetadataFixtures.wave() to MimeTypes.AUDIO_RAW,
            AudioMetadataFixtures.flac() to MimeTypes.AUDIO_FLAC,
            AudioMetadataFixtures.opusPackets() to MimeTypes.AUDIO_OPUS,
            AudioMetadataFixtures.adts() to MimeTypes.AUDIO_AAC,
        )
        for ((bytes, mimeType) in cases) {
            val audio = discover(bytes, unknownLength = false)
            assertEquals(mimeType, audio.formats.last().sampleMimeType)
            assertTrue(audio.sampleSizes.isNotEmpty())
        }
    }

    @Test fun aQuickTimeMarkerCannotApproveAnAtomBeyondTheKnownInputExtent() {
        val bytes = AudioMetadataFixtures.be32(64) + "mdat".toByteArray(Charsets.US_ASCII)
        ExtractorFixtureHarness(GuardedContainer.MP4, bytes).use { harness ->
            assertFalse(harness.sniff())
        }
    }

    private fun discover(bytes: ByteArray, unknownLength: Boolean): CapturedTrack {
        val adapter = BundledExtractorsAdapter(BoundedExtractorsFactory())
        val output = CapturedExtractorOutput()
        val uri = Uri.parse("content://codec.example/audio/opaque")
        val length = if (unknownLength) C.LENGTH_UNSET.toLong() else bytes.size.toLong()
        val position = PositionHolder()
        try {
            // The actual adapter resets the shared peek position between its factory trials.
            adapter.init(FixtureReader(bytes, 31), uri, emptyMap(), 0L, length, output)
            repeat(20_000) {
                when (adapter.read(position)) {
                    Extractor.RESULT_END_OF_INPUT -> return output.audio()
                    Extractor.RESULT_SEEK -> {
                        assertTrue(position.position in 0L..bytes.size.toLong())
                        val reader = FixtureReader(bytes, 31).also { it.position = position.position.toInt() }
                        adapter.init(reader, uri, emptyMap(), position.position, length, output)
                    }
                }
            }
            error("Generated audio extraction exceeded its step bound")
        } finally {
            adapter.release()
        }
    }
}
