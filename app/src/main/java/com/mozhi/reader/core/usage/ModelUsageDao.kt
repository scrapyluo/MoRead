package com.mozhi.reader.core.usage

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelUsageDao {
    @Insert
    suspend fun insert(record: ModelUsageRecord): Long

    @Query("SELECT * FROM model_usage_records ORDER BY createdAt DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<ModelUsageRecord>>

    @Query("SELECT * FROM model_usage_records WHERE conversationId = :conversationId ORDER BY createdAt ASC, id ASC")
    fun observeByConversation(conversationId: Long): Flow<List<ModelUsageRecord>>

    @Query("SELECT * FROM model_usage_records WHERE correlationId = :correlationId ORDER BY createdAt ASC, id ASC")
    fun observeByCorrelation(correlationId: String): Flow<List<ModelUsageRecord>>

    @Query("SELECT * FROM model_usage_records WHERE correlationId IN (:correlationIds) ORDER BY createdAt ASC, id ASC")
    fun observeByCorrelations(correlationIds: List<String>): Flow<List<ModelUsageRecord>>

    @Query("SELECT COUNT(*) FROM model_usage_records")
    suspend fun count(): Int

    @Query("SELECT id FROM model_usage_records ORDER BY createdAt DESC, id DESC LIMIT 1 OFFSET :keep")
    suspend fun cutoffId(keep: Int): Long?

    @Query("DELETE FROM model_usage_records WHERE id <= :cutoffId")
    suspend fun deleteUpTo(cutoffId: Long)

    @Query("DELETE FROM model_usage_records")
    suspend fun clear()
}
