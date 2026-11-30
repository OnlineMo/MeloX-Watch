package io.github.onlinemo.meloxwatch.data.library.relink

import io.github.onlinemo.meloxwatch.data.library.LocalAudioMetadata
import io.github.onlinemo.meloxwatch.data.local.LocalSourceObservation
import io.github.onlinemo.meloxwatch.model.TrackKey

enum class LocalRelinkMatch { VERIFIED_MATCH, DIFFERENT_CONTENT, UNKNOWN_CONTENT }

/** A selected file is an access observation; accepting it never retains a URI grant. */
data class LocalRelinkInput(val observation: LocalSourceObservation, val metadata: LocalAudioMetadata,
    val verifiedContentToken: String?) {
    override fun toString(): String = "LocalRelinkInput(selectedFile=true)"
}

@ConsistentCopyVisibility
data class LocalRelinkPreview internal constructor(
    val token: String,
    val trackKey: TrackKey,
    val originalTitle: String,
    val targetTitle: String,
    val match: LocalRelinkMatch,
    val oldLocations: Long,
    val otherTargetTracks: Long,
    val queueEntries: Long,
    val playlistReferences: Long,
    val favoriteReferences: Long,
    val historyReferences: Long,
) {
    override fun toString(): String = "LocalRelinkPreview(match=$match, oldLocations=$oldLocations, queueEntries=$queueEntries)"
}

@ConsistentCopyVisibility
data class LocalRelinkUndoPreview internal constructor(
    val token: String,
    val operationId: String,
    val trackKey: TrackKey,
    val originalTitle: String,
    val targetTitle: String,
    val oldLocations: Long,
    val queueEntries: Long,
) {
    override fun toString(): String = "LocalRelinkUndoPreview(oldLocations=$oldLocations, queueEntries=$queueEntries)"
}

data class LocalRelinkReceipt(val operationId: String, val trackKey: TrackKey, val libraryRevision: Long,
    val repairedQueueEntries: Long, val undone: Boolean) {
    override fun toString(): String = "LocalRelinkReceipt(repairedQueueEntries=$repairedQueueEntries, undone=$undone)"
}

data class LocalRelinkHistoryPage(val receipts: List<LocalRelinkReceipt>, val nextOperationId: String?)
