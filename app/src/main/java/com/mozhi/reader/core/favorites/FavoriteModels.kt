package com.mozhi.reader.core.favorites

import com.mozhi.reader.core.cloud.BookDescriptor
import kotlinx.serialization.Serializable

const val FAVORITE_SCHEMA_VERSION = 1

@Serializable
data class FavoriteMeta(
    val schema: Int = FAVORITE_SCHEMA_VERSION,
    val favoriteId: String,
    val title: String,
    val conversationType: String,
    val book: BookDescriptor? = null,
    val personaName: String = "",
    val createdAt: Long,
    val updatedAt: Long,
    val sourceUpdatedAt: Long? = null,
    val messageCount: Int = 0,
    val assetCount: Int = 0,
    /** local | official-markdown */
    val source: String = "local",
    val complete: Boolean = true,
    val missing: List<String> = emptyList()
)

@Serializable
data class FavoriteSnapshot(
    val schema: Int = FAVORITE_SCHEMA_VERSION,
    val conversation: FavoriteConversation,
    val messages: List<FavoriteMessage> = emptyList(),
    val assets: List<FavoriteAsset> = emptyList(),
    val missingAssets: List<String> = emptyList()
)

@Serializable
data class FavoriteConversation(
    val title: String,
    val type: String,
    val book: BookDescriptor? = null,
    val persona: FavoritePersona = FavoritePersona(),
    val bookScopes: List<FavoriteBookScope> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long
)

@Serializable
data class FavoritePersona(
    val name: String = "",
    val avatarAsset: String? = null,
    /** 本地角色聊天外观（PersonaChatAppearance JSON）；官方导出没有则为 null。 */
    val appearanceJson: String? = null
)

@Serializable
data class FavoriteBookScope(
    val bookKey: String? = null,
    val title: String,
    val sourceRevision: String = "",
    val maxChapterIndex: Int = 0,
    val maxCharOffset: Int = 0
)

@Serializable
data class FavoriteMessage(
    val role: String,
    val content: String,
    val createdAt: Long,
    val editedAt: Long? = null,
    val reasoningContent: String? = null,
    val toolCallsJson: String? = null,
    val toolCallId: String? = null,
    val attachments: List<FavoriteAttachment> = emptyList(),
    val uiStateJson: String? = null,
    val uiContextJson: String? = null,
    val clientRoundId: String? = null,
    val sourceBookIdsJson: String? = null,
    val tokenUsage: Int? = null,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val generationTimeMs: Long? = null,
    val relatedRoundIdsJson: String? = null,
    val sourceScopeChapterIndex: Int = -1,
    val sourceScopeCharOffset: Int = -1
)

@Serializable
data class FavoriteAttachment(
    /** image | text_file */
    val type: String,
    /** asset:<assetId>，或资源缺失时为空。 */
    val asset: String = "",
    val mime: String = "",
    val name: String? = null
)

@Serializable
data class FavoriteAsset(
    val id: String,
    /** 相对收藏目录的路径，如 assets/<id>.<ext>。 */
    val file: String,
    val mime: String,
    val sha256: String,
    val size: Long,
    /** 原始本地路径（仅调试/缺失诊断，不用于还原）。 */
    val originalPath: String? = null
)

data class FavoriteAssetBytes(
    val asset: FavoriteAsset,
    val bytes: ByteArray
)

data class BuiltFavorite(
    val meta: FavoriteMeta,
    val snapshot: FavoriteSnapshot,
    val assets: List<FavoriteAssetBytes>
)

fun assetToken(assetId: String): String = "asset:$assetId"
