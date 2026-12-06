package io.github.onlinemo.meloxwatch.data.storage

import android.content.Context
import android.os.CancellationSignal
import android.os.OperationCanceledException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** One private bounded record, containing only fixed enums, numbers and nulls. Called on shared IO. */
internal class StorageClearJournal(private val context: Context, private val openStage: (File) -> FileOutputStream = ::FileOutputStream) {
    fun read(signal: CancellationSignal, confirmedRetry: Boolean = false): StorageClearRecord? = checked {
        val base = base()
        validateFiles(base)
        val backup = File(base.path + ".bak")
        val stage = File(base.path + ".new")
        val record = when {
            exists(backup) -> {
                if (exists(base)) decode(readBytes(base, signal))
                decode(readBytes(backup, signal))
            }
            exists(base) -> decode(readBytes(base, signal))
            else -> null
        }
        if (exists(stage)) {
            val pending = readBytes(stage, signal)
            val accepted = encode(StorageClearRecord(1L, StorageClearPhase.ACCEPTED, null))
            // An orphan can only be the supported first acceptance, including a partial header.
            val expected = if (record == null) accepted else accepted.copyOfRange(0, 8)
            val prefixSize = if (record == null) pending.size else minOf(pending.size, expected.size)
            if (prefixSize > expected.size || !pending.copyOfRange(0, prefixSize).contentEquals(expected.copyOfRange(0, prefixSize))) {
                throw StorageException(StorageIssue.RECOVERY_REQUIRED)
            }
            if (record == null && !confirmedRetry) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
            if (confirmedRetry) {
                signal.throwIfCanceled()
                Files.delete(stage.toPath())
            }
        }
        record
    }

    fun write(record: StorageClearRecord, signal: CancellationSignal) = checked {
        val base = base()
        validateFiles(base)
        val previous = read(signal)
        if (Math.addExact(previous?.revision ?: 0L, 1L) != record.revision) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
        val bytes = encode(record)
        val stage = File(base.path + ".new")
        val backup = File(base.path + ".bak")
        if (exists(stage)) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
        var created = false
        var output: FileOutputStream? = null
        try {
            signal.throwIfCanceled()
            Files.createFile(stage.toPath())
            created = true
            val stream = openStage(stage)
            output = stream
            stream.write(bytes)
            signal.throwIfCanceled()
            stream.fd.sync()
            stream.close()
            output = null
            signal.throwIfCanceled()
            Files.move(stage.toPath(), base.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            if (exists(backup)) Files.delete(backup.toPath())
        } catch (error: Throwable) {
            try { output?.close() }
            catch (closing: Throwable) { if (error !== closing) error.addSuppressed(closing) }
            if (created) try { Files.deleteIfExists(stage.toPath()) }
            catch (cleanup: Throwable) { if (error !== cleanup) error.addSuppressed(cleanup) }
            throw error
        }
        // Sync and close succeeded before atomic commit; readback additionally checks committed bytes.
        validateFiles(base)
        if (!bytes.contentEquals(readBytes(base, CancellationSignal()))) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
    }

    private fun base(): File {
        val directory = context.noBackupFilesDir
        if (!Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(directory.toPath())) {
            throw StorageException(StorageIssue.RECOVERY_REQUIRED)
        }
        return File(directory.canonicalFile, FILE_NAME)
    }

    private fun validateFiles(base: File) {
        for (file in listOf(base, File(base.path + ".bak"), File(base.path + ".new"))) {
            if (exists(file) && (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                    Files.isSymbolicLink(file.toPath()) || Files.size(file.toPath()) > MAX_BYTES)) {
                throw StorageException(StorageIssue.RECOVERY_REQUIRED)
            }
        }
    }

    private fun exists(file: File): Boolean = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun readBytes(base: File, signal: CancellationSignal): ByteArray = FileInputStream(base).use { input ->
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (true) {
            signal.throwIfCanceled()
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES - bytes.size() + 1))
            if (count < 0) break
            if (count == 0 || count > MAX_BYTES - bytes.size()) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
            bytes.write(buffer, 0, count)
        }
        bytes.toByteArray()
    }

    private inline fun <T> checked(action: () -> T): T = try { action() }
    catch (cancelled: OperationCanceledException) { throw cancelled }
    catch (failure: StorageException) { throw failure }
    catch (failure: Exception) { throw StorageException(StorageIssue.RECOVERY_REQUIRED, failure) }

    companion object {
        internal const val FILE_NAME = "cache-cleanup-v1.bin"
        internal const val MAX_BYTES = 8 * 1024
        private const val MAGIC = 0x4d534331
        private const val SCHEMA = 1
        private const val DIGEST_BYTES = 32

        internal fun encode(record: StorageClearRecord): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(SCHEMA)
                output.writeLong(record.revision)
                output.writeUTF(record.phase.name)
                output.writeByte(if (record.report == null) 0 else 1)
                record.report?.let { report ->
                    output.category(report.artworkBefore)
                    output.category(report.artworkAfter)
                    output.category(report.lyricsBefore)
                    output.category(report.lyricsAfter)
                    output.nullableLong(report.availableBefore)
                    output.nullableLong(report.availableAfter)
                    output.issue(report.issue)
                }
            }
            val payload = bytes.toByteArray()
            require(payload.size + DIGEST_BYTES <= MAX_BYTES)
            return payload + MessageDigest.getInstance("SHA-256").digest(payload)
        }

        private fun decode(bytes: ByteArray): StorageClearRecord {
            if (bytes.size !in DIGEST_BYTES + 16..MAX_BYTES) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
            val payload = bytes.copyOfRange(0, bytes.size - DIGEST_BYTES)
            val digest = bytes.copyOfRange(bytes.size - DIGEST_BYTES, bytes.size)
            if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(payload), digest)) {
                throw StorageException(StorageIssue.RECOVERY_REQUIRED)
            }
            DataInputStream(ByteArrayInputStream(payload)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != SCHEMA) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
                val revision = input.readLong()
                val phase = StorageClearPhase.valueOf(input.readUTF())
                val report = if (input.present()) StorageClearReport(input.category(), input.category(), input.category(), input.category(),
                    input.nullableLong(), input.nullableLong(), input.issue()) else null
                if (input.read() != -1) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
                return StorageClearRecord(revision, phase, report)
            }
        }

        private fun DataOutputStream.category(value: StorageCategory) {
            nullableLong(value.bytes)
            writeLong(value.files)
            writeLong(value.unknownFiles)
            issue(value.issue)
        }
        private fun DataInputStream.category() = StorageCategory(nullableLong(), nonnegativeLong(), nonnegativeLong(), issue())

        private fun DataOutputStream.nullableLong(value: Long?) {
            require(value == null || value >= 0L)
            writeByte(if (value == null) 0 else 1)
            value?.let(::writeLong)
        }
        private fun DataInputStream.nullableLong(): Long? = if (present()) nonnegativeLong() else null
        private fun DataInputStream.nonnegativeLong(): Long = readLong().also {
            if (it < 0L) throw StorageException(StorageIssue.RECOVERY_REQUIRED)
        }
        private fun DataOutputStream.issue(value: StorageIssue?) {
            writeByte(if (value == null) 0 else 1)
            value?.let { writeUTF(it.name) }
        }
        private fun DataInputStream.issue(): StorageIssue? = if (present()) StorageIssue.valueOf(readUTF()) else null
        private fun DataInputStream.present(): Boolean = when (readUnsignedByte()) {
            0 -> false
            1 -> true
            else -> throw StorageException(StorageIssue.RECOVERY_REQUIRED)
        }
    }
}
