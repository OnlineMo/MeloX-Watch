package io.github.onlinemo.meloxwatch.data.fileoperations

import android.os.CancellationSignal
import android.os.OperationCanceledException
import io.github.onlinemo.meloxwatch.data.fileoperations.fixture.WaveWriteFixtures
import java.io.FileOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class WaveCandidateFailureTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun cancelledOrFullCandidateAfterItsHeaderLeavesOriginalBytesAndCannotReturnAProof() {
        for (cancel in listOf(true, false)) {
            val original = temporary.newFile("original-$cancel.wav").apply { writeBytes(WaveWriteFixtures.pcm()) }
            val before = original.readBytes()
            val candidate = temporary.newFile("candidate-$cancel.wav")
            val signal = CancellationSignal()
            var written = 0L
            try {
                original.inputStream().use { input -> FileOutputStream(candidate).use { output ->
                    AudioTagFileCodec().rewrite(input, output, AudioTagPatch(mapOf(AudioTagField.GENRE to listOf("Vocal"))), signal) { count ->
                        if (written >= 12L) {
                            if (cancel) { signal.cancel(); signal.throwIfCanceled() }
                            else throw FileOperationException(FileOperationIssue.STORAGE_FULL)
                        }
                        written += count
                    }
                } }
                throw AssertionError("Interrupted candidate must not return a verified file")
            } catch (_: OperationCanceledException) { assertTrue(cancel) }
            catch (failure: FileOperationException) { assertTrue(!cancel); assertEquals(FileOperationIssue.STORAGE_FULL, failure.issue) }
            assertTrue(candidate.length() >= 12L && candidate.length() < before.size)
            assertArrayEquals(before, original.readBytes())
        }
    }
}
