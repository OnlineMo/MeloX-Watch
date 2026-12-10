package io.github.onlinemo.meloxwatch.data.local

import io.github.onlinemo.meloxwatch.data.library.LibrarySource
import io.github.onlinemo.meloxwatch.data.library.LibrarySourceState
import io.github.onlinemo.meloxwatch.data.library.LocalAudioMetadata
import io.github.onlinemo.meloxwatch.data.library.LocalContentValidation
import io.github.onlinemo.meloxwatch.data.library.LocalReadDescriptor
import io.github.onlinemo.meloxwatch.data.queue.QueueStore
import io.github.onlinemo.meloxwatch.model.QueueEntry
import io.github.onlinemo.meloxwatch.model.TrackKey
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Direct playback metadata is an access snapshot, never an indexed Library entity. */
data class DirectPlaybackMetadata(val read: LocalReadDescriptor, val metadata: LocalAudioMetadata, val filename: String) {
    val title: String get() = metadata.title ?: filename
}

/** Two bounded selection snapshots; no observer, grant persistence or Library writes. */
internal class DirectPlaybackReadOwner(private val queues: QueueStore) {
    private class Binding(val entry: QueueEntry, val value: DirectPlaybackMetadata) {
        var accepted = false
    }
    private val lock = Any()
    private val bindings = LinkedHashMap<String, Binding>()

    fun register(entry: QueueEntry, observation: LocalSourceObservation, metadata: LocalAudioMetadata,
        verifiedContentToken: String?) {
        val location = requireNotNull(entry.location)
        require(entry.trackKey.providerId == TrackKey.LOCAL_PROVIDER && entry.cueReference == null &&
            location.uri == observation.root.uri && location.grantUri == observation.source.uri && !observation.root.directory)
        val source = LibrarySource(observation.source, observation.access, entry.queueEntryId,
            0L, 0L, LibrarySourceState.ACTIVE, null, null)
        val read = LocalReadDescriptor(entry.trackKey, source, "direct-v1:${entry.queueEntryId}", location,
            observation.root.objectId, observation.root.providerContentToken, observation.root.sizeBytes, verifiedContentToken)
        val binding = Binding(entry, DirectPlaybackMetadata(read, metadata, observation.root.displayName))
        synchronized(lock) {
            bindings.remove(entry.queueEntryId)
            while (bindings.size >= 2) bindings.remove(bindings.keys.first())
            bindings[entry.queueEntryId] = binding
        }
    }

    fun discard(entryId: String) = synchronized(lock) { bindings.remove(entryId); Unit }

    suspend fun resolve(key: TrackKey, locationId: String?, contentRevision: Long?): LocalReadDescriptor? =
        find(key, locationId, contentRevision)?.value?.read

    suspend fun metadata(entry: QueueEntry): DirectPlaybackMetadata? {
        val location = entry.location ?: return null
        val binding = find(entry.trackKey, location.locationId, location.contentRevision) ?: return null
        return binding.value.takeIf { sameEntry(entry, binding.entry) }
    }

    suspend fun isCurrent(read: LocalReadDescriptor): Boolean =
        resolve(read.trackKey, read.location.locationId, read.location.contentRevision)?.let {
            it == read.copy(contentValidation = LocalContentValidation.UNKNOWN)
        } == true

    private suspend fun find(key: TrackKey, locationId: String?, contentRevision: Long?): Binding? {
        // Indexed reads keep their original path without consulting the playback queue.
        val possible = synchronized(lock) {
            bindings.values.any { it.entry.trackKey == key &&
                (locationId == null || it.entry.location?.locationId == locationId) &&
                (contentRevision == null || it.entry.location?.contentRevision == contentRevision) }
        }
        if (!possible) return null
        val snapshot = queues.snapshot() ?: return null
        val candidate = synchronized(lock) {
            bindings.values.firstOrNull { it.entry.queueEntryId == snapshot.currentEntryId && it.entry.trackKey == key &&
                (locationId == null || it.entry.location?.locationId == locationId) &&
                (contentRevision == null || it.entry.location?.contentRevision == contentRevision) }
        } ?: return null
        val window = queues.window(snapshot.generationId, candidate.entry.queueEntryId)
        val latest = queues.snapshot() ?: return null
        currentCoroutineContext().ensureActive()
        if (latest.generationId != snapshot.generationId || latest.queueRevision != snapshot.queueRevision ||
            latest.currentEntryId != snapshot.currentEntryId || window.generationId != snapshot.generationId ||
            window.queueRevision != snapshot.queueRevision || !sameEntry(window.current, candidate.entry)) return null
        return synchronized(lock) {
            if (bindings[candidate.entry.queueEntryId] !== candidate) return@synchronized null
            candidate.accepted = true
            val stale = bindings.filter { (_, value) -> value.accepted && value !== candidate }.keys
            stale.forEach { bindings.remove(it) }
            candidate
        }
    }

    companion object {
        // This stamp selects a stricter current-queue gate; it never grants access by itself.
        fun isDirect(read: LocalReadDescriptor): Boolean = read.aliasId == "direct-v1:${read.source.grantId}"
    }

    private fun sameEntry(left: QueueEntry, right: QueueEntry): Boolean = left.queueEntryId == right.queueEntryId &&
        left.trackKey == right.trackKey && left.location == right.location && left.cueReference == right.cueReference
}
