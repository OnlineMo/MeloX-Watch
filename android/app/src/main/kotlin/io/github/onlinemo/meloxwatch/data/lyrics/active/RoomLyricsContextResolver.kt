package io.github.onlinemo.meloxwatch.data.lyrics.active

import io.github.onlinemo.meloxwatch.data.database.MeloXDatabase
import io.github.onlinemo.meloxwatch.data.database.withPreservedTransaction
import io.github.onlinemo.meloxwatch.data.library.LibraryException
import io.github.onlinemo.meloxwatch.data.library.LibraryIssue
import io.github.onlinemo.meloxwatch.data.library.LibrarySql
import io.github.onlinemo.meloxwatch.data.library.RoomLocalLibraryRepository
import io.github.onlinemo.meloxwatch.data.library.LocalReadDescriptor
import io.github.onlinemo.meloxwatch.data.library.LocalContentValidation
import io.github.onlinemo.meloxwatch.data.library.LibraryTrack
import io.github.onlinemo.meloxwatch.data.local.LocalInputLimits
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import io.github.onlinemo.meloxwatch.data.lyrics.load.LyricsSiblingScope
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.TrackKey
import io.github.onlinemo.meloxwatch.model.LocalCueReference
import io.github.onlinemo.meloxwatch.data.local.SourceReadException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

data class LocalLyricsContext(
    val audio: LocalReadDescriptor,
    val siblingScope: LyricsSiblingScope?,
    val cueReference: LocalCueReference? = null,
    val directPlayback: Boolean = false,
)

data class LibraryLyricsContext(val local: LocalLyricsContext, val trackVersionId: String)

/** Indexed parent edges grant no access; the loader independently observes and opens each input. */
class RoomLyricsContextResolver(
    private val database: MeloXDatabase,
    private val library: RoomLocalLibraryRepository,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val cueReadValidator: (suspend (LocalReadDescriptor) -> LocalReadDescriptor)? = null,
    private val directRead: suspend (QueueEntry) -> LocalReadDescriptor? = { null },
    private val directCurrent: suspend (LocalReadDescriptor) -> Boolean = { false },
) {
    fun sourceChanges(): Flow<Unit> = database.libraryDao()
        .observeLyricsSourceChanges(LibrarySql.raw("SELECT 1")).map { Unit }

    suspend fun resolve(entry: QueueEntry): LocalLyricsContext = resolveEntry(entry, verifyPhysicalCue = true)

    /** A cheap registered-state comparison; actual loading and commands still validate physical inputs. */
    suspend fun resolveRegistered(entry: QueueEntry): LocalLyricsContext = resolveEntry(entry, verifyPhysicalCue = false)

    private suspend fun resolveEntry(entry: QueueEntry, verifyPhysicalCue: Boolean): LocalLyricsContext {
        val direct = directRead(entry)
        if (direct != null) {
            if (direct.trackKey != entry.trackKey || direct.location != entry.location || entry.cueReference != null) {
                fail(LibraryIssue.SOURCE_CHANGED)
            }
            // A granted single document has no parent-directory authorization or indexed relationships.
            return LocalLyricsContext(direct, null, directPlayback = true)
        }
        return resolve(entry.trackKey, entry.location, entry.cueReference, verifyPhysicalCue)
    }

    /** A Library selection proves its own row; it never borrows or creates a playback instance. */
    suspend fun resolveLibrary(track: LibraryTrack): LibraryLyricsContext {
        val local = resolve(track.trackKey, track.location, track.cueReference)
        return database.withPreservedTransaction {
            val row = database.libraryDao().currentTrack(track.trackKey.trackId) ?: fail(LibraryIssue.SOURCE_CHANGED)
            if (!row.member || row.providerId != track.trackKey.providerId ||
                track.aliasId != local.audio.aliasId || !database.libraryDao().hasTrackLocationRelation(
                    track.trackKey.trackId, local.audio.location.locationId)) fail(LibraryIssue.SOURCE_CHANGED)
            LibraryLyricsContext(local, row.versionId)
        }
    }

    private suspend fun resolve(key: TrackKey, selectedLocation: io.github.onlinemo.meloxwatch.model.LocalLocationReference?,
        selectedCue: LocalCueReference?, verifyPhysicalCue: Boolean = true): LocalLyricsContext = withContext(dispatcher) {
        if (key.providerId != TrackKey.LOCAL_PROVIDER) fail(LibraryIssue.INVALID_INPUT)
        if (key.trackId.startsWith("cue-v1-") && selectedCue == null) fail(LibraryIssue.SOURCE_UNAVAILABLE)
        val location = selectedLocation ?: fail(LibraryIssue.SOURCE_UNAVAILABLE)
        val cue = selectedCue?.let { expected ->
            library.resolveCueRead(key, expected).also { read ->
                if (verifyPhysicalCue) {
                    validateCueRead(read.cue)
                    validateCueRead(read.audio)
                }
                if (library.resolveCueRead(key, expected) != read) fail(LibraryIssue.SOURCE_CHANGED)
            }
        }
        val audio = cue?.audio ?: library.resolveLocalRead(key, location.locationId, location.contentRevision)
        if (audio.location != location) fail(LibraryIssue.SOURCE_CHANGED)
        database.withPreservedTransaction {
            val dao = database.libraryDao()
            val source = dao.source(audio.source.spec.sourceId) ?: fail(LibraryIssue.SOURCE_CHANGED)
            if (source.revision != audio.source.revision || source.authEpoch != audio.source.authEpoch) {
                fail(LibraryIssue.SOURCE_CHANGED)
            }
            val alias = dao.currentAlias(audio.aliasId) ?: fail(LibraryIssue.SOURCE_CHANGED)
            if (alias.sourceId != source.sourceId || alias.locationId != location.locationId ||
                alias.contentRevision != location.contentRevision || alias.uri != audio.location.uri) {
                fail(LibraryIssue.SOURCE_CHANGED)
            }
            val physicalNode = dao.nodeById(alias.nodeId) ?: fail(LibraryIssue.SOURCE_CHANGED)
            if (physicalNode.sourceId != source.sourceId || physicalNode.objectId != audio.objectId) {
                fail(LibraryIssue.SOURCE_CHANGED)
            }
            val scope = if (audio.source.spec.kind == LocalSourceKind.TREE) {
                val node = dao.currentNode(alias.nodeId)
                val parentId = node?.parentNodeId
                if (node == null || node.sourceId != source.sourceId || node.directory ||
                    node.uri != alias.uri || parentId == null || alias.filename.isBlank() ||
                    alias.filename.length >= LocalInputLimits.NAME_CHARACTERS) null
                else {
                    val parent = dao.currentNode(parentId)
                    val parentIdentity = dao.nodeById(parentId)
                    val revision = dao.meta()?.revision ?: fail(LibraryIssue.RECOVERY_REQUIRED)
                    // This root-bounded query uses saved physical edges, never URI/name splitting.
                    val insideRoot = dao.text(LibrarySql.relativePath(revision, source.sourceId, parentId)) != null
                    if (parent == null || parent.sourceId != source.sourceId || !parent.directory ||
                        parentIdentity == null || parentIdentity.sourceId != source.sourceId || !insideRoot) null
                    else LyricsSiblingScope(parentIdentity.objectId, alias.filename)
                }
            } else null
            LocalLyricsContext(audio, scope, cue?.reference)
        }
    }

    /** Re-resolve the registered source fence; physical access/content still needs Android validation. */
    suspend fun isCurrent(context: LocalLyricsContext): Boolean {
        val expected = context.audio
        if (context.cueReference == null && directCurrent(expected)) return true
        val observed = try {
            if (context.cueReference != null) {
                val read = library.resolveCueRead(expected.trackKey, context.cueReference)
                validateCueRead(read.cue);
                validateCueRead(read.audio)
                if (read.reference != context.cueReference || library.resolveCueRead(expected.trackKey, context.cueReference) != read) return false
                read.audio
            } else library.resolveLocalRead(expected.trackKey, expected.location.locationId, expected.location.contentRevision)
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: LibraryException) {
            return false
        } catch (_: SourceReadException) {
            return false
        }
        return observed.source == expected.source && observed.aliasId == expected.aliasId &&
            observed.location == expected.location && observed.objectId == expected.objectId &&
            observed.providerContentToken == expected.providerContentToken &&
            observed.verifiedContentToken == expected.verifiedContentToken
    }

    private suspend fun validateCueRead(expected: LocalReadDescriptor) {
        val validator = cueReadValidator ?: fail(LibraryIssue.SOURCE_UNAVAILABLE)
        val observed = validator(expected)
        if (observed.contentValidation != LocalContentValidation.VERIFIED ||
            observed.copy(contentValidation = expected.contentValidation) != expected) fail(LibraryIssue.SOURCE_CHANGED)
    }

    private fun fail(issue: LibraryIssue): Nothing = throw LibraryException(issue)
}
