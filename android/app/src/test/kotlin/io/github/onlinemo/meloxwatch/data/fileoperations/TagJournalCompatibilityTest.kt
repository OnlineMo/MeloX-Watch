package io.github.onlinemo.meloxwatch.data.fileoperations

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 固定旧编码来自 schema1 字段与写入顺序；复读不得补入新字段或重解释旧确认。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], manifest = Config.NONE)
class TagJournalCompatibilityTest {
    private val legacyCommand = """{"schema":1,"kind":"WRITE_TAGS","tags":{"TITLE":["After"],"DISC_NUMBER":["2"]}}"""
    private val legacyArtifacts = """{"schema":1,"tags":{"TITLE":["After"],"ARTISTS":["A"],"ALBUM":["Keep"],"ALBUM_ARTIST":null,"TRACK_NUMBER":["8\/16"],"DISC_NUMBER":["2"]},"audioHash":"${"1".repeat(64)}","deleted":false,"differentName":false,"restoredOriginal":false,"sourceDeletionStarted":false}"""

    @Test fun oldSixFieldCommandAndCandidateEncodeToTheirExactOriginalBytes() {
        assertEquals(legacyCommand, FileOperationCodec.command(FileOperationCodec.command(legacyCommand)))
        val restored = FileOperationCodec.artifacts(legacyArtifacts)
        val stored = checkNotNull(restored.tagValues)
        assertEquals(LEGACY_AUDIO_TAG_FIELDS, stored.keys)
        assertEquals(legacyArtifacts, FileOperationCodec.artifacts(restored))
        val current = stored + mapOf(AudioTagField.YEAR to listOf("2001"), AudioTagField.GENRE to listOf("Opaque before"))
        assertTrue(matchesStoredTagFields(stored, current))
        assertTrue(matchesStoredTagFields(stored, stored))
        assertFalse(matchesStoredTagFields(stored, current + (AudioTagField.DISC_NUMBER to listOf("3"))))
        assertFalse(matchesStoredTagFields(current, stored))
        assertFalse(matchesStoredTagFields(stored - AudioTagField.DISC_NUMBER, current))
    }

    @Test fun newDateAndGenreCommandsAndCompleteCandidatesRoundTripWithoutLosingDisc() {
        val command = FileOperationCommand.writeTags(AudioTagPatch(mapOf(AudioTagField.DISC_NUMBER to listOf("2/3"),
            AudioTagField.YEAR to listOf("2026-12-05T23:59:60"), AudioTagField.GENRE to listOf("Vocal", "声乐"))))
        val raw = FileOperationCodec.command(command)
        assertEquals(2, JSONObject(raw).getInt("schema"))
        val patch = checkNotNull(command.tags)
        assertEquals(patch.values, FileOperationCodec.command(raw).tags!!.values)
        assertEquals(raw, FileOperationCodec.command(FileOperationCodec.command(raw)))
        val fields = AudioTagField.entries.associateWith { patch.values[it] }
        val artifacts = FileOperationArtifacts(tagValues = fields, audioSha256 = "2".repeat(64))
        val encoded = FileOperationCodec.artifacts(artifacts)
        assertEquals(2, JSONObject(encoded).getInt("schema"))
        assertEquals(artifacts, FileOperationCodec.artifacts(encoded))
        assertEquals(encoded, FileOperationCodec.artifacts(FileOperationCodec.artifacts(encoded)))
        assertThrows(IllegalArgumentException::class.java) { FileOperationCodec.artifacts(
            JSONObject(encoded).apply { getJSONObject("tags").remove("GENRE") }.toString()) }
        assertThrows(IllegalArgumentException::class.java) { FileOperationCodec.command(
            JSONObject(raw).apply { put("schema", 1) }.toString()) }
        for (date in listOf("2026-02-29", "2026-13", "2026-12-05T24", "2026x", "2026-12-05T23:59:61")) {
            assertThrows(IllegalArgumentException::class.java) { AudioTagPatch(mapOf(AudioTagField.YEAR to listOf(date))) }
        }
    }
}
