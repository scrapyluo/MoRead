package com.mozhi.reader.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.mozhi.reader.core.database.entity.FavoriteConversationEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorite_conversations WHERE syncState != 'PENDING_DELETE' ORDER BY updatedAt DESC, favoriteId ASC")
    fun observeVisible(): Flow<List<FavoriteConversationEntity>>

    @Query("SELECT * FROM favorite_conversations ORDER BY updatedAt DESC, favoriteId ASC")
    suspend fun getAll(): List<FavoriteConversationEntity>

    @Query("SELECT * FROM favorite_conversations WHERE favoriteId = :favoriteId")
    suspend fun get(favoriteId: String): FavoriteConversationEntity?

    @Query("SELECT * FROM favorite_conversations WHERE sourceConversationId = :conversationId AND syncState != 'PENDING_DELETE' LIMIT 1")
    suspend fun findBySourceConversation(conversationId: Long): FavoriteConversationEntity?

    @Upsert
    suspend fun upsert(entity: FavoriteConversationEntity)

    @Query("DELETE FROM favorite_conversations WHERE favoriteId = :favoriteId")
    suspend fun delete(favoriteId: String)

    @Query("UPDATE favorite_conversations SET syncState = :state, lastError = :error WHERE favoriteId = :favoriteId")
    suspend fun updateSyncState(favoriteId: String, state: String, error: String? = null)

    @Query(
        "UPDATE favorite_conversations SET syncState = :state, metaSha = :metaSha, snapshotSha = :snapshotSha, " +
            "remotePath = :remotePath, lastError = :error WHERE favoriteId = :favoriteId"
    )
    suspend fun updateSynced(
        favoriteId: String,
        state: String,
        metaSha: String?,
        snapshotSha: String?,
        remotePath: String,
        error: String? = null
    )
}
