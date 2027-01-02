package com.mozhi.reader.core.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 云端收藏对话的本地索引与缓存元数据。快照/资源文件放在 filesDir/favorites/<favoriteId>/。
 * [sourceConversationId] 只记录本机来源会话，用于历史列表的收藏状态与「更新收藏」；
 * 远程来源的收藏此列为空。
 */
@Entity(tableName = "favorite_conversations")
data class FavoriteConversationEntity(
    @PrimaryKey val favoriteId: String,
    val sourceConversationId: Long? = null,
    val bookKey: String? = null,
    val bookTitle: String? = null,
    val title: String,
    val personaName: String = "",
    val conversationType: String = "",
    val sourceUpdatedAt: Long? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val remotePath: String = "",
    val metaSha: String? = null,
    val snapshotSha: String? = null,
    /** SYNCED | PENDING_UPLOAD | FAILED | PENDING_DELETE */
    val syncState: String = STATE_SYNCED,
    val lastError: String? = null,
    val source: String = "local",
    val messageCount: Int = 0,
    val assetCount: Int = 0,
    val complete: Boolean = true,
    val missingJson: String = "[]"
) {
    companion object {
        const val STATE_SYNCED = "SYNCED"
        const val STATE_PENDING_UPLOAD = "PENDING_UPLOAD"
        const val STATE_FAILED = "FAILED"
        const val STATE_PENDING_DELETE = "PENDING_DELETE"
    }
}
