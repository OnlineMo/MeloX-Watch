package io.github.onlinemo.meloxwatch.data.library.relink

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update

@Dao
interface LocalRelinkDao {
    @Query("SELECT * FROM local_relink_operations WHERE operationId = :id")
    suspend fun operation(id: String): LocalRelinkOperationEntity?
    @Query("SELECT * FROM local_relink_operations WHERE trackId = :trackId AND state = 'APPLIED' ORDER BY committedRevision DESC LIMIT 1")
    suspend fun latestApplied(trackId: String): LocalRelinkOperationEntity?
    @Query("SELECT * FROM local_relink_operations WHERE trackId = :trackId AND (:after IS NULL OR operationId > :after) ORDER BY operationId LIMIT :limit")
    suspend fun history(trackId: String, after: String?, limit: Int): List<LocalRelinkOperationEntity>
    @Insert suspend fun insertOperation(operation: LocalRelinkOperationEntity)
    @Update suspend fun updateOperation(operation: LocalRelinkOperationEntity): Int
    @Insert suspend fun insertLocationBefore(location: LocalRelinkLocationBeforeEntity)
    @Query("SELECT * FROM local_relink_locations_before WHERE operationId = :operationId AND (:after IS NULL OR relationId > :after) ORDER BY relationId LIMIT 100")
    suspend fun locationsBefore(operationId: String, after: String?): List<LocalRelinkLocationBeforeEntity>
    @Query("SELECT * FROM local_relink_queue_before WHERE operationId = :operationId AND generationId = :generationId AND queueEntryId = :entryId")
    suspend fun queueBefore(operationId: String, generationId: String, entryId: String): LocalRelinkQueueBeforeEntity?
}
