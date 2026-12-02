package io.github.onlinemo.meloxwatch.data.playlists

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase

/** 10→11只新增原子撤销记录；旧回执没有可信前像，迁移不推测或补造历史撤销。 */
object PlaylistReferenceUndoMigrations {
    fun applyV10ToV11(database: SupportSQLiteDatabase) { statements.forEach(database::execSQL) }
    fun applyV10ToV11(connection: SQLiteConnection) {
        statements.forEach { sql -> connection.prepare(sql).use { it.step() } }
    }

    private val imageColumns = listOf(
        "referenceKey" to "TEXT NOT NULL", "providerId" to "TEXT", "trackId" to "TEXT",
        "placeholderId" to "TEXT", "issue" to "TEXT", "titleHint" to "TEXT", "artistHint" to "TEXT",
        "albumHint" to "TEXT", "relativePathHint" to "TEXT", "descriptionHint" to "TEXT",
        "durationMs" to "INTEGER", "cueReference" to "TEXT",
    )
    private val images = listOf("before_", "after_").flatMap { prefix ->
        imageColumns.map { (name, type) -> "`${prefix}${name}` $type" }
    }.joinToString(",\n")
    private val statements = listOf(
        """CREATE TABLE `playlist_reference_undo` (
            `operationId` TEXT NOT NULL, `playlistId` TEXT NOT NULL, `memberId` TEXT NOT NULL,
            `ordinal` INTEGER NOT NULL, `appliedRevision` INTEGER NOT NULL,
            $images,
            `undoOperationId` TEXT, `undoRevision` INTEGER, PRIMARY KEY(`operationId`),
            FOREIGN KEY(`operationId`) REFERENCES `playlist_receipts`(`operationId`)
                ON UPDATE NO ACTION ON DELETE RESTRICT,
            FOREIGN KEY(`undoOperationId`) REFERENCES `playlist_receipts`(`operationId`)
                ON UPDATE NO ACTION ON DELETE RESTRICT)""",
        "CREATE INDEX `index_playlist_reference_undo_playlistId_appliedRevision_operationId` " +
            "ON `playlist_reference_undo` (`playlistId`, `appliedRevision`, `operationId`)",
        "CREATE UNIQUE INDEX `index_playlist_reference_undo_undoOperationId` " +
            "ON `playlist_reference_undo` (`undoOperationId`)",
    )
}
