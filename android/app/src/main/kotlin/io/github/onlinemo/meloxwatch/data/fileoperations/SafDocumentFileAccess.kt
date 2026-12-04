package io.github.onlinemo.meloxwatch.data.fileoperations

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import io.github.onlinemo.meloxwatch.data.local.LocalInputLimits
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

internal data class SafFileDocument(val uri: Uri, val objectId: String, val name: String,
    val mime: String?, val bytes: Long?, val flags: Int)
internal data class CheckedFileRead<T>(val result: T, val proof: PhysicalFileProof)

/**
 * 仅已授权 SAF 树中的真实 regular、seekable 描述符进入此写路径。
 * 不由 content URI 猜磁盘路径；能力声明只准入请求，实际文档、FD 和字节结果才是证据。
 */
internal class SafDocumentFileAccess(private val context: Context) {
    private val resolver get() = context.contentResolver

    fun requireTree(treeText: String, write: Boolean) {
        val tree = treeText.toUri()
        if (tree.scheme != "content" || !DocumentsContract.isTreeUri(tree) || tree.authority.isNullOrBlank() ||
            tree.query != null || tree.fragment != null) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        val persisted = resolver.persistedUriPermissions.any {
            it.uri == tree && it.isReadPermission && (!write || it.isWritePermission)
        }
        if (!persisted && context.checkUriPermission(tree, Process.myPid(), Process.myUid(), flags) != PackageManager.PERMISSION_GRANTED) {
            fail(FileOperationIssue.PERMISSION_REVOKED)
        }
    }

    fun route(treeText: String, objectId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(treeText.toUri(), objectId)

    fun requireRoute(treeText: String, uriText: String, objectId: String) {
        val tree = treeText.toUri()
        val uri = uriText.toUri()
        if (uri.scheme != "content" || uri.authority != tree.authority || uri.query != null || uri.fragment != null ||
            !DocumentsContract.isDocumentUri(context, uri) || DocumentsContract.getDocumentId(uri) != objectId) {
            fail(FileOperationIssue.SOURCE_CHANGED)
        }
    }

    fun requireReadableDescendant(treeText: String, objectId: String, cancellation: CancellationSignal) {
        requireTree(treeText, write = false)
        cancellation.throwIfCanceled()
        val tree = treeText.toUri()
        if (!isDescendant(tree, objectId, cancellation)) fail(FileOperationIssue.SOURCE_CHANGED)
    }

    /** Older SDKs prove the tree-relative path through the public provider API, never URI prefixes. */
    private fun isDescendant(tree: Uri, objectId: String, cancellation: CancellationSignal): Boolean {
        cancellation.throwIfCanceled()
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        if (rootId == objectId) return true
        val child = DocumentsContract.buildDocumentUriUsingTree(tree, objectId)
        val contained = if (Build.VERSION.SDK_INT >= 29) {
            val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
            DocumentsContract.isChildDocument(resolver, root, child)
        } else {
            val path = DocumentsContract.findDocumentPath(resolver, child)?.path
            path != null && path.size in 2..FileOperationLimits.ANCESTRY_DOCUMENTS &&
                path.first() == rootId && path.last() == objectId
        }
        cancellation.throwIfCanceled()
        return contained
    }

    fun document(uri: Uri, cancellation: CancellationSignal): SafFileDocument {
        cancellation.throwIfCanceled()
        val projection = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_FLAGS)
        val cursor = resolver.query(uri, projection, null, null, null, cancellation)
            ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
        return cursor.use {
            if (!it.moveToFirst()) fail(FileOperationIssue.FILE_MISSING)
            val id = it.getString(0) ?: fail(FileOperationIssue.SOURCE_CHANGED)
            if (id != DocumentsContract.getDocumentId(uri)) fail(FileOperationIssue.SOURCE_CHANGED)
            val name = it.getString(1) ?: fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
            requireFileDisplayName(name)
            val row = SafFileDocument(uri, id, name, if (it.isNull(2)) null else it.getString(2),
                if (it.isNull(3)) null else it.getLong(3).also { size -> if (size < 0L) fail(FileOperationIssue.SOURCE_CHANGED) },
                if (it.isNull(4)) 0 else it.getInt(4))
            if (it.moveToNext()) fail(FileOperationIssue.SOURCE_CHANGED)
            row
        }
    }

    fun requireParent(treeText: String, parentId: String, cancellation: CancellationSignal, create: Boolean): SafFileDocument {
        requireTree(treeText, write = true)
        val tree = treeText.toUri()
        val parentUri = route(treeText, parentId)
        if (!isDescendant(tree, parentId, cancellation)) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
        val parent = document(parentUri, cancellation)
        if (parent.mime != DocumentsContract.Document.MIME_TYPE_DIR ||
            create && parent.flags and DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE == 0) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
        return parent
    }

    /** 只持一个游标；不物化完整目录，也不设产品条数上限。 */
    private fun <T> children(treeText: String, parentId: String, cancellation: CancellationSignal, maximum: Int? = null,
        action: (String, String?) -> T?): T? {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(treeText.toUri(), parentId)
        val cursor = resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null, cancellation)
            ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
        return cursor.use {
            var count = 0
            while (it.moveToNext()) {
                cancellation.throwIfCanceled()
                if (maximum != null && ++count > maximum) fail(FileOperationIssue.INCOMPLETE_SCOPE)
                val id = it.getString(0) ?: fail(FileOperationIssue.SOURCE_CHANGED)
                action(id, if (it.isNull(1)) null else it.getString(1))?.let { result -> return@use result }
            }
            null
        }
    }

    fun requireChild(treeText: String, parentId: String, objectId: String, cancellation: CancellationSignal, maximum: Int? = null) {
        if (children(treeText, parentId, cancellation, maximum) { id, _ -> true.takeIf { id == objectId } } != true) {
            fail(FileOperationIssue.SOURCE_CHANGED)
        }
    }

    fun absent(treeText: String, parentId: String, objectId: String, cancellation: CancellationSignal): Boolean {
        requireParent(treeText, parentId, cancellation, create = false)
        return children(treeText, parentId, cancellation) { id, _ -> true.takeIf { id == objectId } } != true
    }
    fun absentBounded(treeText: String, parentId: String, objectId: String, cancellation: CancellationSignal, maximum: Int): Boolean {
        requireParent(treeText, parentId, cancellation, create = false)
        return children(treeText, parentId, cancellation, maximum) { id, _ -> true.takeIf { id == objectId } } != true
    }

    /** 完整父目录仍只有冻结名称和对象才可删附属项；新增大小写/NFC 歧义不继承旧确认。 */
    fun requireUniqueNameBounded(resource: WrittenDocument, cancellation: CancellationSignal, maximum: Int) {
        var found = false
        val expected = canonicalRelatedName(resource.proof.displayName)
        children<Unit>(resource.treeUri, resource.parentObjectId, cancellation, maximum) { id, name ->
            if (name == null || name.length >= LocalInputLimits.NAME_CHARACTERS) fail(FileOperationIssue.INCOMPLETE_SCOPE)
            if (id == resource.proof.objectId && name != resource.proof.displayName) fail(FileOperationIssue.SOURCE_CHANGED)
            if (canonicalRelatedName(name) == expected) {
                if (id != resource.proof.objectId) fail(FileOperationIssue.SOURCE_CHANGED)
                found = true
            }
            null
        }
        if (!found) fail(FileOperationIssue.SOURCE_CHANGED)
    }

    fun requireNameFree(treeText: String, parentId: String, name: String, cancellation: CancellationSignal, exceptId: String? = null) {
        requireFileDisplayName(name)
        if (children(treeText, parentId, cancellation) { id, actual ->
                true.takeIf { id != exceptId && actual != null && equivalentName(actual, name) }
            } == true) fail(FileOperationIssue.TARGET_EXISTS)
    }

    fun requireWritableAccess(resource: WrittenDocument, cancellation: CancellationSignal) {
        val descriptor = resolver.openFileDescriptor(resource.proof.uri.toUri(), "rw", cancellation)
            ?: fail(FileOperationIssue.PERMISSION_DENIED)
        descriptor.use {
            val stat = regular(it)
            if (!hasReadWriteAccess(it)) fail(FileOperationIssue.PERMISSION_DENIED)
            if (stat.st_dev != resource.proof.device || stat.st_ino != resource.proof.inode || stat.st_size != resource.proof.bytes ||
                stat.st_ctime != resource.proof.changedTime) fail(FileOperationIssue.SOURCE_CHANGED)
        }
    }

    /** Zero-count native I/O checks both access modes without reading, writing or seeking bytes. */
    private fun hasReadWriteAccess(descriptor: ParcelFileDescriptor): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            return Os.fcntlInt(descriptor.fileDescriptor, OsConstants.F_GETFL, 0) and
                OsConstants.O_ACCMODE == OsConstants.O_RDWR
        }
        // A nonempty buffer avoids the JNI empty-array pointer edge; each native count stays zero.
        val probe = ByteArray(1)
        return try {
            Os.read(descriptor.fileDescriptor, probe, 0, 0) == 0 &&
                Os.write(descriptor.fileDescriptor, probe, 0, 0) == 0
        } catch (failure: ErrnoException) {
            if (failure.errno == OsConstants.EBADF) false else throw failure
        }
    }

    fun requireFlags(document: SafFileDocument, vararg flags: Int) {
        if (flags.any { document.flags and it == 0 }) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
    }

    fun proof(treeText: String, parentId: String, uriText: String, cancellation: CancellationSignal): PhysicalFileProof =
        read(treeText, parentId, uriText, cancellation) { input ->
            val buffer = ByteArray(FileOperationLimits.BUFFER_BYTES)
            while (true) {
                cancellation.throwIfCanceled()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) fail(FileOperationIssue.SOURCE_UNAVAILABLE)
            }
        }.proof

    /** 回调须消耗完整文件；证明来自同一打开的描述符，不是前缀摘要。 */
    fun <T> read(treeText: String, parentId: String, uriText: String, cancellation: CancellationSignal,
        action: (InputStream) -> T): CheckedFileRead<T> = readChecked(treeText, parentId, uriText, cancellation, null, Long.MAX_VALUE, action)

    fun boundedProof(treeText: String, parentId: String, uriText: String, cancellation: CancellationSignal,
        maximumChildren: Int, maximumBytes: Long): PhysicalFileProof =
        readChecked(treeText, parentId, uriText, cancellation, maximumChildren, maximumBytes) { input ->
            val buffer = ByteArray(FileOperationLimits.BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                if (read <= 0) fail(FileOperationIssue.INTEGRITY_FAILED)
                cancellation.throwIfCanceled()
            }
        }.proof

    private fun <T> readChecked(treeText: String, parentId: String, uriText: String, cancellation: CancellationSignal,
        maximumChildren: Int?, maximumBytes: Long, action: (InputStream) -> T): CheckedFileRead<T> {
        requireTree(treeText, write = false)
        val uri = uriText.toUri()
        val row = document(uri, cancellation)
        requireRoute(treeText, uriText, row.objectId)
        requireChild(treeText, parentId, row.objectId, cancellation, maximumChildren)
        val descriptor = resolver.openFileDescriptor(uri, "r", cancellation) ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
        val observed = ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { raw ->
            val before = regular(descriptor)
            if (before.st_size > maximumBytes) fail(FileOperationIssue.UNSUPPORTED_FORMAT)
            val hash = MessageDigest.getInstance("SHA-256")
            val counted = CountingFileInput(DigestInputStream(raw, hash), cancellation, maximumBytes)
            val result = action(counted)
            if (counted.read() != -1) fail(FileOperationIssue.INTEGRITY_FAILED)
            val after = regular(descriptor)
            if (!sameStat(before, after) || counted.count != before.st_size || row.bytes != null && row.bytes != counted.count) {
                fail(FileOperationIssue.SOURCE_CHANGED)
            }
            CheckedFileRead(result, PhysicalFileProof(uriText, row.objectId, row.name, row.mime,
                before.st_dev, before.st_ino, before.st_ctime, counted.count, fileOperationHex(hash.digest())))
        }
        val after = document(uri, cancellation)
        if (after.objectId != row.objectId || after.name != row.name || after.bytes != null && after.bytes != observed.proof.bytes) {
            fail(FileOperationIssue.SOURCE_CHANGED)
        }
        requireChild(treeText, parentId, row.objectId, cancellation, maximumChildren)
        return observed
    }

    fun create(sourceId: String, treeText: String, parentId: String, name: String, mime: String?, cancellation: CancellationSignal): WrittenDocument {
        val parent = requireParent(treeText, parentId, cancellation, create = true)
        requireNameFree(treeText, parentId, name, cancellation)
        cancellation.throwIfCanceled()
        val uri = DocumentsContract.createDocument(resolver, parent.uri, mime ?: "application/octet-stream", name)
            ?: fail(FileOperationIssue.RECOVERY_REQUIRED)
        val proof = proof(treeText, parentId, uri.toString(), cancellation)
        if (proof.displayName != name || proof.bytes != 0L) fail(FileOperationIssue.RECOVERY_REQUIRED)
        return WrittenDocument(sourceId, treeText, parentId, proof)
    }

    /** 唯一可写 FD 是已经记录的确切空候选，原件不能进入此写方法。 */
    fun <T> writeEmpty(candidate: WrittenDocument, cancellation: CancellationSignal, action: (OutputStream, () -> Unit, (Int) -> Unit) -> T): T {
        if (candidate.proof.bytes != 0L) fail(FileOperationIssue.INTEGRITY_FAILED)
        requireTree(candidate.treeUri, write = true)
        val descriptor = resolver.openFileDescriptor(candidate.proof.uri.toUri(), "rw", cancellation)
            ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
        return ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
            val before = regular(descriptor)
            if (before.st_dev != candidate.proof.device || before.st_ino != candidate.proof.inode ||
                before.st_ctime != candidate.proof.changedTime || before.st_size != 0L) fail(FileOperationIssue.SOURCE_CHANGED)
            Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_SET)
            val result = action(output, { Os.fsync(descriptor.fileDescriptor) }, { next -> requireRoom(descriptor, next.toLong()) })
            cancellation.throwIfCanceled()
            output.flush()
            Os.fsync(descriptor.fileDescriptor)
            val after = regular(descriptor)
            if (before.st_dev != after.st_dev || before.st_ino != after.st_ino) fail(FileOperationIssue.SOURCE_CHANGED)
            result
        }
    }

    fun rename(resource: WrittenDocument, name: String, cancellation: CancellationSignal): WrittenDocument {
        requireParent(resource.treeUri, resource.parentObjectId, cancellation, create = false)
        val current = proof(resource.treeUri, resource.parentObjectId, resource.proof.uri, cancellation)
        requireExact(resource.proof, current)
        val row = document(current.uri.toUri(), cancellation)
        requireFlags(row, DocumentsContract.Document.FLAG_SUPPORTS_RENAME)
        requireNameFree(resource.treeUri, resource.parentObjectId, name, cancellation, current.objectId)
        cancellation.throwIfCanceled()
        val uri = DocumentsContract.renameDocument(resolver, row.uri, name) ?: fail(FileOperationIssue.RECOVERY_REQUIRED)
        val renamed = proof(resource.treeUri, resource.parentObjectId, uri.toString(), cancellation)
        requireSameObjectContents(current, renamed)
        return resource.copy(proof = renamed)
    }

    fun move(resource: WrittenDocument, destination: FileOperationDestination, cancellation: CancellationSignal): WrittenDocument {
        val oldParent = requireParent(resource.treeUri, resource.parentObjectId, cancellation, create = false)
        val newParent = requireParent(destination.treeUri, destination.parentObjectId, cancellation, create = true)
        if (oldParent.uri.authority != newParent.uri.authority) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
        val current = proof(resource.treeUri, resource.parentObjectId, resource.proof.uri, cancellation)
        requireExact(resource.proof, current)
        val row = document(current.uri.toUri(), cancellation)
        requireFlags(row, DocumentsContract.Document.FLAG_SUPPORTS_MOVE)
        requireNameFree(destination.treeUri, destination.parentObjectId, checkNotNull(destination.displayName), cancellation)
        requireNameFree(destination.treeUri, destination.parentObjectId, current.displayName, cancellation)
        cancellation.throwIfCanceled()
        val uri = DocumentsContract.moveDocument(resolver, row.uri, oldParent.uri, newParent.uri)
            ?: fail(FileOperationIssue.RECOVERY_REQUIRED)
        val moved = proof(destination.treeUri, destination.parentObjectId, uri.toString(), cancellation)
        requireSameObjectContents(current, moved)
        return WrittenDocument(destination.sourceId, destination.treeUri, destination.parentObjectId, moved)
    }

    fun delete(resource: WrittenDocument, cancellation: CancellationSignal) {
        requireParent(resource.treeUri, resource.parentObjectId, cancellation, create = false)
        val current = proof(resource.treeUri, resource.parentObjectId, resource.proof.uri, cancellation)
        requireExact(resource.proof, current)
        requireFlags(document(current.uri.toUri(), cancellation), DocumentsContract.Document.FLAG_SUPPORTS_DELETE)
        cancellation.throwIfCanceled()
        if (!DocumentsContract.deleteDocument(resolver, current.uri.toUri())) fail(FileOperationIssue.RECOVERY_REQUIRED)
        // API 成功回应不证明实际删除，也不能授权删除另一同名对象。
        if (!absent(resource.treeUri, resource.parentObjectId, current.objectId, cancellation)) fail(FileOperationIssue.RECOVERY_REQUIRED)
    }

    fun deleteBounded(resource: WrittenDocument, cancellation: CancellationSignal, maximumChildren: Int, maximumBytes: Long) {
        requireParent(resource.treeUri, resource.parentObjectId, cancellation, create = false)
        val current = boundedProof(resource.treeUri, resource.parentObjectId, resource.proof.uri, cancellation, maximumChildren, maximumBytes)
        requireExact(resource.proof, current)
        requireFlags(document(current.uri.toUri(), cancellation), DocumentsContract.Document.FLAG_SUPPORTS_DELETE)
        requireUniqueNameBounded(resource, cancellation, maximumChildren)
        cancellation.throwIfCanceled()
        if (!DocumentsContract.deleteDocument(resolver, current.uri.toUri())) fail(FileOperationIssue.RECOVERY_REQUIRED)
        if (!absentBounded(resource.treeUri, resource.parentObjectId, current.objectId, cancellation, maximumChildren)) fail(FileOperationIssue.RECOVERY_REQUIRED)
        if (containsKnownObjectBounded(resource, cancellation, maximumChildren)) fail(FileOperationIssue.SOURCE_CHANGED)
    }

    /** DocID 缺失仍须排除同父目录中的原 native 对象；只观察，不把新名称授予删除。 */
    fun containsKnownObjectBounded(resource: WrittenDocument, cancellation: CancellationSignal, maximumChildren: Int): Boolean {
        requireParent(resource.treeUri, resource.parentObjectId, cancellation, create = false)
        return children(resource.treeUri, resource.parentObjectId, cancellation, maximumChildren) { id, _ ->
            val uri = route(resource.treeUri, id)
            val row = document(uri, cancellation)
            if (row.mime == DocumentsContract.Document.MIME_TYPE_DIR) null else {
                val descriptor = resolver.openFileDescriptor(uri, "r", cancellation) ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
                descriptor.use {
                    val stat = regular(it)
                    true.takeIf { stat.st_dev == resource.proof.device && stat.st_ino == resource.proof.inode }
                }
            }
        } == true
    }

    /** 仅在原授权且已证明的父对象中查找改名后的已知 inode。 */
    fun findRetained(resource: WrittenDocument, cancellation: CancellationSignal): WrittenDocument? {
        requireParent(resource.treeUri, resource.parentObjectId, cancellation, create = false)
        var foundId: String? = null
        children<Unit>(resource.treeUri, resource.parentObjectId, cancellation) { id, _ ->
            val uri = route(resource.treeUri, id)
            val row = document(uri, cancellation)
            if (row.mime != DocumentsContract.Document.MIME_TYPE_DIR) {
                val descriptor = resolver.openFileDescriptor(uri, "r", cancellation)
                    ?: fail(FileOperationIssue.SOURCE_UNAVAILABLE)
                val same = descriptor.use {
                    val stat = regular(it)
                    stat.st_dev == resource.proof.device && stat.st_ino == resource.proof.inode
                }
                if (same) {
                    if (foundId != null) fail(FileOperationIssue.CONFLICT)
                    foundId = id
                }
            }
            null
        }
        val id = foundId ?: return null
        val proof = proof(resource.treeUri, resource.parentObjectId, route(resource.treeUri, id).toString(), cancellation)
        requireSameObjectContents(resource.proof, proof)
        return resource.copy(proof = proof)
    }

    private fun regular(descriptor: ParcelFileDescriptor): StructStat {
        val stat = Os.fstat(descriptor.fileDescriptor)
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_ino <= 0L || stat.st_size < 0L || stat.st_ctime < 0L) {
            fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
        }
        Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_CUR)
        return stat
    }

    private fun requireRoom(descriptor: ParcelFileDescriptor, next: Long) {
        val stats = Os.fstatvfs(descriptor.fileDescriptor)
        if (stats.f_frsize <= 0L || stats.f_bavail < 0L) fail(FileOperationIssue.UNSUPPORTED_PROVIDER)
        val available = if (stats.f_bavail > Long.MAX_VALUE / stats.f_frsize) Long.MAX_VALUE else stats.f_bavail * stats.f_frsize
        if (next < 0L || available < FileOperationLimits.FREE_RESERVE_BYTES ||
            next > available - FileOperationLimits.FREE_RESERVE_BYTES) fail(FileOperationIssue.STORAGE_FULL)
    }

    companion object {
        fun requireExact(expected: PhysicalFileProof, current: PhysicalFileProof) {
            if (expected.uri != current.uri || expected.objectId != current.objectId || expected.displayName != current.displayName ||
                expected.device != current.device || expected.inode != current.inode || expected.changedTime != current.changedTime ||
                expected.bytes != current.bytes || expected.sha256 != current.sha256) fail(FileOperationIssue.SOURCE_CHANGED)
        }

        fun requireSameObjectContents(expected: PhysicalFileProof, current: PhysicalFileProof) {
            // 获准改名/移动可改变 URI、DocID 或 ctime；完整字节和原生身份仍须相同。
            if (expected.device != current.device || expected.inode != current.inode || expected.bytes != current.bytes ||
                expected.sha256 != current.sha256) fail(FileOperationIssue.INTEGRITY_FAILED)
        }

        private fun sameStat(left: StructStat, right: StructStat) = left.st_dev == right.st_dev && left.st_ino == right.st_ino &&
            left.st_size == right.st_size && left.st_ctime == right.st_ctime && left.st_mtime == right.st_mtime
        private fun fail(issue: FileOperationIssue): Nothing = throw FileOperationException(issue)
        private fun equivalentName(left: String, right: String) = Normalizer.normalize(left, Normalizer.Form.NFC).lowercase(Locale.ROOT) ==
            Normalizer.normalize(right, Normalizer.Form.NFC).lowercase(Locale.ROOT)
        private fun canonicalRelatedName(name: String) = Normalizer.normalize(
            Normalizer.normalize(name, Normalizer.Form.NFC).lowercase(Locale.ROOT), Normalizer.Form.NFC)

        fun <T> providerCall(action: () -> T): T = try { action() }
        catch (failure: FileOperationException) { throw failure }
        catch (failure: SecurityException) { throw FileOperationException(FileOperationIssue.PERMISSION_DENIED, failure) }
        catch (failure: FileNotFoundException) { throw FileOperationException(FileOperationIssue.SOURCE_UNAVAILABLE, failure) }
        catch (failure: ErrnoException) {
            throw FileOperationException(when (failure.errno) {
                OsConstants.ENOSPC, OsConstants.EDQUOT -> FileOperationIssue.STORAGE_FULL
                OsConstants.EACCES, OsConstants.EPERM -> FileOperationIssue.PERMISSION_DENIED
                OsConstants.ENOENT -> FileOperationIssue.FILE_MISSING
                OsConstants.ESPIPE, OsConstants.EINVAL -> FileOperationIssue.UNSUPPORTED_PROVIDER
                else -> FileOperationIssue.SOURCE_UNAVAILABLE
            }, failure)
        }
        catch (failure: UnsupportedOperationException) { throw FileOperationException(FileOperationIssue.UNSUPPORTED_PROVIDER, failure) }
        catch (failure: java.io.IOException) { throw FileOperationException(FileOperationIssue.SOURCE_UNAVAILABLE, failure) }
    }
}

private class CountingFileInput(private val input: InputStream, private val cancellation: CancellationSignal,
    private val maximumBytes: Long = Long.MAX_VALUE) : InputStream() {
    var count = 0L
        private set
    override fun read(): Int {
        cancellation.throwIfCanceled()
        return input.read().also { if (it >= 0) record(1L) }
    }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        cancellation.throwIfCanceled()
        // 有界路径最多读预算再加一个 EOF 探测字节，增长中的文件也不能持续读过上限。
        val requested = if (maximumBytes == Long.MAX_VALUE) length else minOf(length.toLong(), maximumBytes - count + 1L).toInt()
        return input.read(bytes, offset, requested).also { if (it > 0) record(it.toLong()) }
    }
    private fun record(bytes: Long) {
        count = Math.addExact(count, bytes)
        if (count > maximumBytes) throw FileOperationException(FileOperationIssue.UNSUPPORTED_FORMAT)
    }
}
