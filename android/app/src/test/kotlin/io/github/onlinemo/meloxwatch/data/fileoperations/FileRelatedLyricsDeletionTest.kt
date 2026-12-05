package io.github.onlinemo.meloxwatch.data.fileoperations

import android.content.Intent
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.Process
import androidx.core.net.toUri
import io.github.onlinemo.meloxwatch.data.fileoperations.fixture.AudioWriteFixtures
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 当前 Room、真实 provider/FD 和私有 journal；四项定义不构成云端或设备验收。 */
class FileRelatedLyricsDeletionTest : FileOperationRoomTestFixture() {
    private val lyricsBytes = "[00:01.00]Frozen sibling\n".toByteArray(Charsets.UTF_8)

    @Test fun confirmedUniquePairDeletesOnlyFrozenAudioAndSiblingWithSeparateDurableResults() = runBlocking {
        val audioId = tree.putAudio("pair.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
        val lyricsId = tree.putAudio("pair.lrc", lyricsBytes, "text/plain")
        val retainedId = tree.putAudio("other-copy.lrc", lyricsBytes, "text/plain")
        scan(audioId)
        val port = repository()
        val preview = prepare(port, selected(audioId), FileOperationCommand.deleteOriginal(offerSameNameLyrics = true))
        val offered = port.items(preview.operationId).single()
        val candidate = checkNotNull(offered.artifacts.relatedLyrics).candidate
        assertEquals(lyricsId, candidate.document.proof.objectId)
        assertEquals("pair.lrc", candidate.document.proof.displayName)
        assertEquals(lyricsBytes.size.toLong(), candidate.document.proof.bytes)
        assertEquals(source.authEpoch, candidate.source.authEpoch)
        assertEquals(source.grantId, candidate.source.grantId)
        assertEquals(FileRelatedLyricsPhase.OFFERED, offered.artifacts.relatedLyrics?.phase)
        tree.beforeDelete = {
            val current = checkNotNull(journal.unit(preview.operationId, offered.target.unitKey))
            assertEquals(FileOperationPhase.RUNNING, journal.record(preview.operationId)?.phase)
            assertEquals(if (tree.deletes.get() == 0) FileRelatedLyricsPhase.PENDING else FileRelatedLyricsPhase.DELETE_STARTED,
                current.artifacts.relatedLyrics?.phase)
        }
        val result = port.confirm(confirmation(preview).copy(deleteRelatedLyrics = true))
        tree.beforeDelete = null
        assertEquals(FileOperationPhase.COMPLETED, result.phase)
        assertEquals(1L, result.completed)
        assertEquals(1L, result.relatedLyricsCompleted)
        assertEquals(0L, result.relatedLyricsFailed)
        val completed = port.items(preview.operationId).single()
        assertEquals(FileItemPhase.INDEX_RECONCILED, completed.phase)
        assertTrue(completed.artifacts.originalDeleted)
        assertEquals(FileRelatedLyricsPhase.DELETED, completed.artifacts.relatedLyrics?.phase)
        assertEquals(FileOperationCodec.relatedLyricsCandidate(candidate),
            FileOperationCodec.relatedLyricsCandidate(checkNotNull(completed.artifacts.relatedLyrics).candidate))
        assertNull(tree.idNamed("pair.mp3"))
        assertNull(tree.idNamed("pair.lrc"))
        assertArrayEquals(lyricsBytes, tree.bytes(retainedId))
        assertEquals(2, tree.deletes.get())
        assertEquals(result, port.recover(preview.operationId))
        assertEquals(2, tree.deletes.get())
        tree.assertClosed()
    }

    @Test fun defaultRetainIgnoresLaterSiblingChangesAndPreservesLegacyEncodingBytes() = runBlocking {
        val legacyCommand = "{\"schema\":1,\"kind\":\"DELETE_ORIGINAL\"}"
        val legacyArtifacts = "{\"schema\":1,\"deleted\":false,\"differentName\":false,\"restoredOriginal\":false,\"sourceDeletionStarted\":false}"
        val schemaTwoCommand = "{\"schema\":2,\"kind\":\"WRITE_TAGS\",\"tags\":{\"YEAR\":[\"2026\"]}}"
        val schemaTwoArtifacts = "{\"schema\":2,\"tags\":{\"TITLE\":null,\"ARTISTS\":null,\"ALBUM\":null,\"ALBUM_ARTIST\":null,\"TRACK_NUMBER\":null,\"DISC_NUMBER\":null,\"YEAR\":[\"2026\"],\"GENRE\":null},\"deleted\":false,\"differentName\":false,\"restoredOriginal\":false,\"sourceDeletionStarted\":false}"
        assertEquals(legacyCommand, FileOperationCodec.command(FileOperationCommand.deleteOriginal()))
        assertEquals(legacyArtifacts, FileOperationCodec.artifacts(FileOperationArtifacts()))
        assertEquals(schemaTwoCommand, FileOperationCodec.command(FileOperationCodec.command(schemaTwoCommand)))
        assertEquals(schemaTwoArtifacts, FileOperationCodec.artifacts(FileOperationCodec.artifacts(schemaTwoArtifacts)))
        val audioId = tree.putAudio("keep.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
        val lyricsId = tree.putAudio("keep.lrc", lyricsBytes, "text/plain")
        scan(audioId)
        val port = repository()
        val preview = prepare(port, selected(audioId), FileOperationCommand.deleteOriginal(offerSameNameLyrics = true))
        assertNotNull(port.items(preview.operationId).single().artifacts.relatedLyrics)
        val edited = "[00:02.00]Retain the edited file\n".toByteArray(Charsets.UTF_8)
        Files.write(tree.file(lyricsId).toPath(), edited)
        val result = port.confirm(confirmation(preview))
        assertEquals(FileOperationPhase.COMPLETED, result.phase)
        assertEquals(1L, result.completed)
        assertEquals(0L, result.relatedLyricsCompleted)
        assertEquals(FileRelatedLyricsPhase.KEPT, port.items(preview.operationId).single().artifacts.relatedLyrics?.phase)
        assertArrayEquals(edited, tree.bytes(lyricsId))
        assertEquals(1, tree.deletes.get())
        port.recover(preview.operationId)
        assertEquals(1, tree.deletes.get())
    }

    @Test fun normalizationAmbiguityRevocationAndSameIdReplacementNeverAuthorizeAnUnprovenSibling() = runBlocking {
        val ambiguousAudio = tree.putAudio("Écho.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
        val first = tree.putAudio("Écho.lrc", lyricsBytes, "text/plain")
        val second = tree.putAudio("E\u0301CHO.LRC", lyricsBytes, "text/plain")
        scan(ambiguousAudio)
        var port = repository()
        val ambiguous = prepare(port, selected(ambiguousAudio), FileOperationCommand.deleteOriginal(offerSameNameLyrics = true))
        assertNull(port.items(ambiguous.operationId).single().artifacts.relatedLyrics)
        assertEquals(FileOperationPhase.COMPLETED, port.confirm(confirmation(ambiguous)).phase)
        assertArrayEquals(lyricsBytes, tree.bytes(first))
        assertArrayEquals(lyricsBytes, tree.bytes(second))

        val laterAudio = tree.putAudio("LaterÉcho.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
        val laterLyrics = tree.putAudio("LaterÉcho.lrc", lyricsBytes, "text/plain")
        scan(laterAudio)
        port = repository()
        val later = prepare(port, selected(laterAudio), FileOperationCommand.deleteOriginal(offerSameNameLyrics = true))
        assertNotNull(port.items(later.operationId).single().artifacts.relatedLyrics)
        val laterAmbiguity = tree.putAudio("LaterE\u0301CHO.LRC", lyricsBytes, "text/plain")
        assertEquals(FileOperationPhase.FAILED, port.confirm(confirmation(later).copy(deleteRelatedLyrics = true)).phase)
        assertEquals(FileOperationIssue.SOURCE_CHANGED, port.items(later.operationId).single().issue)
        assertNotNull(tree.idNamed("LaterÉcho.mp3"))
        assertArrayEquals(lyricsBytes, tree.bytes(laterLyrics))
        assertArrayEquals(lyricsBytes, tree.bytes(laterAmbiguity))

        val revokedAudio = tree.putAudio("revoked.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
        val revokedLyrics = tree.putAudio("revoked.lrc", lyricsBytes, "text/plain")
        scan(laterAudio, revokedAudio)
        val permissionUri = source.spec.uri.toUri()
        val permissionFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val permissionDenied = AtomicBoolean(false)
        // 本次 TREE 的权限返回显式改变；主机空 ActivityManager 代理不能证明真实撤权。
        val permissionContext = object : ContextWrapper(context) {
            override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
                if (uri == permissionUri && permissionDenied.get()) PackageManager.PERMISSION_DENIED
                else super.checkUriPermission(uri, pid, uid, modeFlags)
        }
        assertTrue(permissionContext.contentResolver.persistedUriPermissions.none { it.uri == permissionUri })
        assertEquals(PackageManager.PERMISSION_GRANTED,
            permissionContext.checkUriPermission(permissionUri, Process.myPid(), Process.myUid(), permissionFlags))
        port = repository(physicalPort = SafOriginalFileAdapter(permissionContext))
        val revoked = prepare(port, selected(revokedAudio), FileOperationCommand.deleteOriginal(offerSameNameLyrics = true))
        assertNotNull(port.items(revoked.operationId).single().artifacts.relatedLyrics)
        val deletesBeforeRevocation = tree.deletes.get()
        permissionDenied.set(true)
        assertEquals(PackageManager.PERMISSION_DENIED,
            permissionContext.checkUriPermission(permissionUri, Process.myPid(), Process.myUid(), permissionFlags))
        val revocation = try { port.confirm(confirmation(revoked).copy(deleteRelatedLyrics = true)) }
        finally { permissionDenied.set(false) }
        assertEquals(FileOperationPhase.FAILED, revocation.phase)
        assertEquals(FileOperationIssue.PERMISSION_REVOKED, port.items(revoked.operationId).single().issue)
        assertArrayEquals(lyricsBytes, tree.bytes(revokedLyrics))
        assertNotNull(tree.idNamed("revoked.mp3"))
        assertEquals(deletesBeforeRevocation, tree.deletes.get())

        val replacedAudio = tree.putAudio("replaced.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
        val replacedLyrics = tree.putAudio("replaced.lrc", lyricsBytes, "text/plain")
        scan(laterAudio, revokedAudio, replacedAudio)
        port = repository()
        val replaced = prepare(port, selected(replacedAudio), FileOperationCommand.deleteOriginal(offerSameNameLyrics = true))
        val candidate = checkNotNull(port.items(replaced.operationId).single().artifacts.relatedLyrics).candidate
        val replacement = File(temporaryFolder.root, "replacement-lrc").toPath()
        Files.write(replacement, lyricsBytes)
        Files.move(replacement, tree.file(replacedLyrics).toPath(), StandardCopyOption.REPLACE_EXISTING)
        val newProof = SafDocumentFileAccess(context).boundedProof(candidate.document.treeUri, candidate.document.parentObjectId,
            candidate.document.proof.uri, CancellationSignal(), 4096, 1024L * 1024L)
        assertEquals(candidate.document.proof.objectId, newProof.objectId)
        assertNotEquals(candidate.document.proof.inode, newProof.inode)
        assertEquals(FileOperationPhase.FAILED, port.confirm(confirmation(replaced).copy(deleteRelatedLyrics = true)).phase)
        assertEquals(FileOperationIssue.SOURCE_CHANGED, port.items(replaced.operationId).single().issue)
        assertNotNull(tree.idNamed("replaced.mp3"))
        assertArrayEquals(lyricsBytes, tree.bytes(replacedLyrics))
        assertEquals(1, tree.deletes.get())
    }

    @Test fun partialFailureAndJournalReopenObserveOnlyStartedLyricsThenRetryTheFrozenSibling() = runBlocking {
        for (started in listOf(false, true)) {
            val label = if (started) "started" else "unstarted"
            val audioId = tree.putAudio("$label.mp3", AudioWriteFixtures.mp3(), "audio/mpeg")
            val lyricsId = tree.putAudio("$label.lrc", lyricsBytes, "text/plain")
            scan(audioId)
            val deletesBefore = tree.deletes.get()
            var reject = true
            val physical = object : FileOperationPhysicalAdapter by adapter {
                override fun validateRelatedLyrics(candidate: FileRelatedLyricsCandidate, cancellation: CancellationSignal) {
                    if (!started && reject && tree.idNamed("$label.mp3") == null) {
                        reject = false
                        throw FileOperationException(FileOperationIssue.PERMISSION_DENIED)
                    }
                    adapter.validateRelatedLyrics(candidate, cancellation)
                }
            }
            var port = repository(physicalPort = physical)
            val preview = prepare(port, selected(audioId), FileOperationCommand.deleteOriginal(offerSameNameLyrics = true))
            val frozen = checkNotNull(port.items(preview.operationId).single().artifacts.relatedLyrics).candidate
            if (started) tree.beforeDelete = {
                if (reject && tree.deletes.get() == deletesBefore + 1) {
                    reject = false
                    tree.readable = false
                    throw SecurityException("Fixture refuses the frozen sibling deletion")
                }
            }
            val partial = port.confirm(confirmation(preview).copy(deleteRelatedLyrics = true))
            assertEquals(if (started) FileOperationPhase.NEEDS_RECOVERY else FileOperationPhase.PARTIAL, partial.phase)
            assertEquals(1L, partial.completed)
            assertEquals(if (started) 1L else 0L, partial.relatedLyricsNeedsObservation)
            assertEquals(if (started) 0L else 1L, partial.relatedLyricsFailed)
            assertEquals(deletesBefore + 1, tree.deletes.get())
            val durable = port.items(preview.operationId).single()
            assertEquals(FileItemPhase.INDEX_RECONCILED, durable.phase)
            assertTrue(durable.artifacts.originalDeleted)
            assertEquals(if (started) FileRelatedLyricsPhase.NEEDS_OBSERVATION else FileRelatedLyricsPhase.FAILED,
                durable.artifacts.relatedLyrics?.phase)
            assertTrue(port.pending().any { it.operationId == preview.operationId })
            tree.beforeDelete = null
            tree.readable = true
            io.awaitIdle()
            io.read { journal.close() }
            journal = io.read { SqliteFileOperationJournal.open(File(temporaryFolder.root, "file-operation-journal.db")) }
            guard = FileOperationMutationGuard(journal, io)
            port = repository()
            assertEquals(durable, port.items(preview.operationId).single())
            val observed = port.recover(preview.operationId)
            assertEquals(FileOperationPhase.PARTIAL, observed.phase)
            assertEquals(1L, observed.completed)
            assertEquals(1L, observed.relatedLyricsFailed)
            assertEquals(deletesBefore + 1, tree.deletes.get())
            assertArrayEquals(lyricsBytes, tree.bytes(lyricsId))
            assertFalse(tree.root.resolve("$label.mp3").exists())
            expectSuspendIssue(FileOperationIssue.CONFIRMATION_REQUIRED) { port.retry(confirmation(preview)) }
            assertEquals(FileOperationPhase.COMPLETED, port.retry(confirmation(preview).copy(deleteRelatedLyrics = true)).phase)
            assertEquals(FileOperationCodec.relatedLyricsCandidate(frozen), FileOperationCodec.relatedLyricsCandidate(
                checkNotNull(port.items(preview.operationId).single().artifacts.relatedLyrics).candidate))
            assertEquals(deletesBefore + 2, tree.deletes.get())
            assertNull(tree.idNamed("$label.lrc"))
            port.recover(preview.operationId)
            assertEquals(deletesBefore + 2, tree.deletes.get())
        }
        tree.assertClosed()
    }
}
