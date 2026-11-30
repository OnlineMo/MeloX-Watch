package io.github.onlinemo.meloxwatch.data.library.relink

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase

internal object LocalRelinkMigrations {
    fun applyV9ToV10(database: SupportSQLiteDatabase) = statements.forEach(database::execSQL)
    fun applyV9ToV10(connection: SQLiteConnection) = statements.forEach { sql -> connection.prepare(sql).use { it.step() } }

    private val statements = listOf(
        """CREATE TABLE IF NOT EXISTS `local_relink_operations` (
            `operationId` TEXT NOT NULL, `trackId` TEXT NOT NULL, `state` TEXT NOT NULL,
            `committedRevision` INTEGER NOT NULL, `undoRevision` INTEGER,
            `beforeMetadata` TEXT NOT NULL, `beforeFilename` TEXT NOT NULL, `beforeDisplayTitle` TEXT NOT NULL,
            `beforeMetadataIssue` TEXT, `beforeMember` INTEGER NOT NULL, `beforeDefaultLocationId` TEXT,
            `afterMetadataDigest` TEXT NOT NULL, `targetSourceId` TEXT NOT NULL, `targetAliasId` TEXT NOT NULL,
            `targetLocationId` TEXT NOT NULL, `targetRelationId` TEXT NOT NULL, `targetContentRevision` INTEGER NOT NULL,
            `targetProviderContentToken` TEXT, `targetVerifiedContentToken` TEXT, `targetSizeBytes` INTEGER,
            `targetUri` TEXT NOT NULL, `targetGrantUri` TEXT NOT NULL, `targetGrantFlags` INTEGER NOT NULL,
            `targetAccess` TEXT NOT NULL, `targetDurationMs` INTEGER, `targetDisplayTitle` TEXT NOT NULL,
            `oldLocations` INTEGER NOT NULL, `affectedQueueEntries` INTEGER NOT NULL,
            `beforeQueueGenerationId` TEXT, `beforeQueueRevision` INTEGER NOT NULL, `beforeCurrentEntryId` TEXT,
            `beforePositionMs` INTEGER NOT NULL, `beforeCurrentWasTarget` INTEGER NOT NULL,
            `afterQueueRevision` INTEGER NOT NULL, `afterCheckpointRevision` INTEGER NOT NULL, `undoneQueueEntries` INTEGER NOT NULL,
            PRIMARY KEY(`operationId`))""".trimIndent(),
        "CREATE INDEX IF NOT EXISTS `index_local_relink_operations_trackId_state_committedRevision` ON `local_relink_operations` (`trackId`, `state`, `committedRevision`)",
        """CREATE TABLE IF NOT EXISTS `local_relink_locations_before` (
            `operationId` TEXT NOT NULL, `relationId` TEXT NOT NULL, `locationId` TEXT NOT NULL,
            `identityKey` TEXT NOT NULL, `contentRevision` INTEGER NOT NULL, `contentToken` TEXT,
            `verifiedContentToken` TEXT, `previousVerifiedContentToken` TEXT, `sizeBytes` INTEGER,
            `routeDigest` TEXT NOT NULL, PRIMARY KEY(`operationId`, `relationId`),
            FOREIGN KEY(`operationId`) REFERENCES `local_relink_operations`(`operationId`) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
        """CREATE TABLE IF NOT EXISTS `local_relink_queue_before` (
            `operationId` TEXT NOT NULL, `generationId` TEXT NOT NULL, `queueEntryId` TEXT NOT NULL,
            `previousLocationId` TEXT, `previousLocationUri` TEXT, `previousGrantUri` TEXT,
            `previousGrantFlags` INTEGER, `previousAccess` TEXT, `previousContentRevision` INTEGER,
            `previousDurationMs` INTEGER, `previousDisplayName` TEXT,
            PRIMARY KEY(`operationId`, `generationId`, `queueEntryId`),
            FOREIGN KEY(`operationId`) REFERENCES `local_relink_operations`(`operationId`) ON UPDATE NO ACTION ON DELETE CASCADE)""".trimIndent(),
    )
}
