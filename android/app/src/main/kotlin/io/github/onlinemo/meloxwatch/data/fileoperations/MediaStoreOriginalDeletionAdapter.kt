package io.github.onlinemo.meloxwatch.data.fileoperations

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import io.github.onlinemo.meloxwatch.data.library.LibrarySource
import io.github.onlinemo.meloxwatch.data.local.LocalSourceKind
import java.io.FileNotFoundException
import java.security.MessageDigest

/** 只删除已索引 MediaStore 音频原件；不从 URI 或 DATA 列推导磁盘路径。 */
class MediaStoreOriginalDeletionAdapter(private val context: Context) : FileOperationPhysicalAdapter {
    private val resolver get() = context.contentResolver
    private data class Row(val objectId: String, val name: String, val mime: String?, val bytes: Long?)

    override fun inspect(target: FileOperationTarget, kind: FileOperationKind, cancellation: CancellationSignal): PhysicalFileProof =
        providerCall {
            if (kind != FileOperationKind.DELETE_ORIGINAL) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
            prove(target, cancellation)
        }

    override fun apply(item: FileOperationItem, command: FileOperationCommand, sourceDeletionConfirmed: Boolean,
        cancellation: CancellationSignal, save: (FileOperationItem) -> Unit): FileOperationItem = providerCall {
        requireDelete(item, command)
        if (sourceDeletionConfirmed || item.artifacts.systemDeletion != null) fail(FileOperationIssue.INVALID_INPUT)
        if (item.phase in setOf(FileItemPhase.EXTERNAL_APPLIED, FileItemPhase.INDEX_RECONCILED)) return@providerCall item
        if (item.phase != FileItemPhase.REQUESTED) fail(FileOperationIssue.RECOVERY_REQUIRED)
        validateSystemDeletion(item, cancellation)
        var current = item.copy(phase = FileItemPhase.APPLYING)
        save(current)
        cancellation.throwIfCanceled()
        if (Build.VERSION.SDK_INT >= 30) {
            // API30+ 的系统请求会直接删除；返回后只能观察，不能再调用 delete。
            val intent = MediaStore.createDeleteRequest(resolver, listOf(route(item.target)))
            throw FileSystemDeletionRequired(intent, FileSystemDeletionMode.EXECUTE_DELETE)
        }
        current = current.copy(artifacts = current.artifacts.copy(sourceDeletionStarted = true))
        save(current)
        if (Build.VERSION.SDK_INT == 29) Api29.deleteOrRequest { deleteExact(current, cancellation) }
        else deleteExact(current, cancellation)
        observe(current, cancellation, save)
    }

    override fun validateSystemDeletion(item: FileOperationItem, cancellation: CancellationSignal) = providerCall {
        val expected = item.target.proof ?: fail(FileOperationIssue.INVALID_INPUT)
        SafDocumentFileAccess.requireExact(expected, prove(item.target, cancellation))
    }

    override fun resolveSystemDeletion(item: FileOperationItem, allowAuthorizationRetry: Boolean,
        cancellation: CancellationSignal, save: (FileOperationItem) -> Unit): FileOperationItem = providerCall {
        val ticket = item.artifacts.systemDeletion ?: fail(FileOperationIssue.INVALID_INPUT)
        if (ticket.operationId != item.operationId || ticket.unitKey != item.target.unitKey) fail(FileOperationIssue.CONFIRMATION_REQUIRED)
        if (allowAuthorizationRetry) {
            if (Build.VERSION.SDK_INT != 29 || ticket.mode != FileSystemDeletionMode.AUTHORIZE_RETRY ||
                ticket.state != FileSystemDeletionState.ACCEPTED) fail(FileOperationIssue.CONFIRMATION_REQUIRED)
            validateSystemDeletion(item, cancellation)
            // 授权后的单次重试仍绑定原对象；再次拒绝不自动重发系统确认。
            deleteExact(item, cancellation)
        }
        observe(item, cancellation, save)
    }

    override fun recover(item: FileOperationItem, command: FileOperationCommand, cancellation: CancellationSignal,
        save: (FileOperationItem) -> Unit): FileOperationItem = providerCall {
        requireDelete(item, command)
        if (item.phase in setOf(FileItemPhase.REQUESTED, FileItemPhase.CANCELLED, FileItemPhase.FAILED, FileItemPhase.INDEX_RECONCILED)) {
            return@providerCall item
        }
        // 历史 ACCEPTED 也没有重试权；构造、观察和恢复均不执行系统请求或物理删除。
        observe(item, cancellation, save)
    }

    private fun observe(item: FileOperationItem, cancellation: CancellationSignal,
        save: (FileOperationItem) -> Unit): FileOperationItem {
        val uri = route(item.target)
        val observedRow = row(item.target, uri, cancellation)
        val ticket = item.artifacts.systemDeletion
        if (observedRow == null) {
            // 空游标和确切路由的 FILE_NOT_FOUND 共同证明消失；权限失败或 null FD 保留未知。
            val absent = try {
                resolver.openFileDescriptor(uri, "r", cancellation)?.use { false }
                    ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
            } catch (_: FileNotFoundException) { true }
            if (!absent || !item.artifacts.sourceDeletionStarted) fail(FileOperationIssue.RECOVERY_REQUIRED)
            val observedTicket = ticket?.takeIf { it.state in setOf(FileSystemDeletionState.LAUNCHED, FileSystemDeletionState.CALLER_LOST) }
                ?.copy(state = FileSystemDeletionState.REMOVAL_OBSERVED) ?: ticket
            return item.copy(phase = FileItemPhase.EXTERNAL_APPLIED,
                artifacts = item.artifacts.copy(originalDeleted = true, systemDeletion = observedTicket), issue = null).also(save)
        }
        validateSystemDeletion(item, cancellation)
        val uncertain = ticket?.state in setOf(FileSystemDeletionState.LAUNCHED, FileSystemDeletionState.CALLER_LOST)
        val failed = ticket?.state == FileSystemDeletionState.ACCEPTED && ticket.mode == FileSystemDeletionMode.EXECUTE_DELETE
        return item.copy(phase = if (uncertain || failed) FileItemPhase.NEEDS_RECOVERY else FileItemPhase.CANCELLED,
            issue = when { uncertain -> FileOperationIssue.RECOVERY_REQUIRED
                failed -> FileOperationIssue.PARTIAL_RESULT
                ticket?.state == FileSystemDeletionState.REJECTED || ticket?.state == FileSystemDeletionState.LAUNCH_FAILED -> FileOperationIssue.CANCELLED
                else -> item.issue?.takeUnless { it == FileOperationIssue.RECOVERY_REQUIRED } ?: FileOperationIssue.CANCELLED }).also(save)
    }

    private fun deleteExact(item: FileOperationItem, cancellation: CancellationSignal) {
        validateSystemDeletion(item, cancellation)
        cancellation.throwIfCanceled()
        val changed = resolver.delete(route(item.target), null, null)
        if (changed !in 0..1) fail(FileOperationIssue.RECOVERY_REQUIRED)
        // 返回数量不证明原件已删除；调用方必须继续读取真实路由。
    }

    private fun route(target: FileOperationTarget): Uri {
        val descriptor = target.descriptor ?: fail(FileOperationIssue.INVALID_INPUT)
        if (target.ownership != FileResourceOwnership.EXTERNAL_ORIGINAL || descriptor.source.spec.kind != LocalSourceKind.MEDIA_STORE) {
            fail(FileOperationIssue.INVALID_INPUT)
        }
        val uri = descriptor.location.uri.toUri()
        val path = uri.pathSegments
        if (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY || uri.query != null || uri.fragment != null ||
            path.size != 4 || path[1] != "audio" || path[2] != "media" || path[0] != descriptor.source.spec.mediaVolume) {
            fail(FileOperationIssue.SOURCE_CHANGED)
        }
        val id = path[3].toLongOrNull()?.takeIf { it >= 0L } ?: fail(FileOperationIssue.SOURCE_CHANGED)
        val collection = MediaStore.Audio.Media.getContentUri(path[0])
        if (uri != ContentUris.withAppendedId(collection, id) || descriptor.source.spec.uri.toUri() !in setOf(uri, collection)) {
            fail(FileOperationIssue.SOURCE_CHANGED)
        }
        return uri
    }

    private fun row(target: FileOperationTarget, uri: Uri, cancellation: CancellationSignal): Row? {
        cancellation.throwIfCanceled()
        val projection = mutableListOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_ADDED)
        if (Build.VERSION.SDK_INT >= 30) projection += MediaStore.MediaColumns.GENERATION_ADDED
        val cursor = resolver.query(uri, projection.toTypedArray(), null, null, null, cancellation)
            ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
        return cursor.use {
            if (!it.moveToFirst()) return@use null
            if (it.isNull(0) || it.getLong(0) != ContentUris.parseId(uri)) fail(FileOperationIssue.SOURCE_CHANGED)
            val added = if (it.isNull(4)) null else it.getLong(4).takeIf { value -> value >= 0L }
            val generation = if (Build.VERSION.SDK_INT >= 30 && !it.isNull(5)) it.getLong(5).takeIf { value -> value >= 0L } else null
            val objectId = "media:${uri.pathSegments[0]}:${it.getLong(0)}:${generation ?: added ?: "unknown"}"
            if (objectId != target.descriptor?.objectId || it.isNull(1)) fail(FileOperationIssue.SOURCE_CHANGED)
            val name = it.getString(1).also(::requireFileDisplayName)
            val bytes = if (it.isNull(3)) null else it.getLong(3).also { value -> if (value < 0L) fail(FileOperationIssue.SOURCE_CHANGED) }
            val result = Row(objectId, name, if (it.isNull(2)) null else it.getString(2), bytes)
            if (it.moveToNext()) fail(FileOperationIssue.SOURCE_CHANGED)
            result
        }
    }

    private fun prove(target: FileOperationTarget, cancellation: CancellationSignal): PhysicalFileProof {
        val uri = route(target)
        val beforeRow = row(target, uri, cancellation) ?: fail(FileOperationIssue.FILE_MISSING)
        val descriptor = resolver.openFileDescriptor(uri, "r", cancellation) ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
        val proof = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val before = Os.fstat(descriptor.fileDescriptor)
            if (!OsConstants.S_ISREG(before.st_mode) || before.st_ino <= 0L || before.st_size < 0L) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
            if (Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_SET) != 0L) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(FileOperationLimits.BUFFER_BYTES)
            var total = 0L
            while (true) {
                cancellation.throwIfCanceled()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) fail(FileOperationIssue.SOURCE_UNAVAILABLE)
                digest.update(buffer, 0, read)
                total = Math.addExact(total, read.toLong())
            }
            val after = Os.fstat(descriptor.fileDescriptor)
            if (before.st_dev != after.st_dev || before.st_ino != after.st_ino || before.st_ctime != after.st_ctime ||
                before.st_mtime != after.st_mtime || before.st_size != after.st_size || total != before.st_size ||
                beforeRow.bytes != null && beforeRow.bytes != total) fail(FileOperationIssue.SOURCE_CHANGED)
            PhysicalFileProof(uri.toString(), beforeRow.objectId, beforeRow.name, beforeRow.mime,
                before.st_dev, before.st_ino, before.st_ctime, total, fileOperationHex(digest.digest()))
        }
        if (row(target, uri, cancellation) != beforeRow) fail(FileOperationIssue.SOURCE_CHANGED)
        return proof
    }

    private fun requireDelete(item: FileOperationItem, command: FileOperationCommand) {
        if (command.kind != FileOperationKind.DELETE_ORIGINAL) fail(FileOperationIssue.INVALID_INPUT)
        route(item.target)
    }

    override fun restoreRetainedOriginal(item: FileOperationItem, command: FileOperationCommand, cancellation: CancellationSignal,
        save: (FileOperationItem) -> Unit): FileOperationItem = fail(FileOperationIssue.INVALID_INPUT)
    override fun discardStaging(item: FileOperationItem, command: FileOperationCommand, cancellation: CancellationSignal,
        save: (FileOperationItem) -> Unit): FileOperationItem = fail(FileOperationIssue.INVALID_INPUT)
    override fun verifyPublishedRoute(source: LibrarySource, document: WrittenDocument, cancellation: CancellationSignal): FilePublishedRoute =
        fail(FileOperationIssue.INVALID_INPUT)
    override fun finishArtifacts(item: FileOperationItem, cancellation: CancellationSignal): FileOperationItem {
        if (item.phase != FileItemPhase.INDEX_RECONCILED || !item.artifacts.originalDeleted) fail(FileOperationIssue.RECOVERY_REQUIRED)
        return item
    }

    private fun <T> providerCall(action: () -> T): T = SafDocumentFileAccess.providerCall(action)
    private fun fail(issue: FileOperationIssue): Nothing = throw FileOperationException(issue)

    @androidx.annotation.RequiresApi(29)
    private object Api29 {
        fun deleteOrRequest(action: () -> Unit) {
            try { action() } catch (recoverable: RecoverableSecurityException) {
                throw FileSystemDeletionRequired(recoverable.userAction.actionIntent, FileSystemDeletionMode.AUTHORIZE_RETRY)
            }
        }
    }
}
