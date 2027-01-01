package com.mozhi.reader.core.usage

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object ModelUsageKind {
    const val CHAT = "CHAT"
    const val EMBEDDING = "EMBEDDING"
    const val RERANK = "RERANK"
}

/**
 * One logical model call: metadata only (plus a ≤100-char prompt preview and char counts).
 * Never stores full prompts or responses. Estimated cost is computed on read from the current
 * price table, so it is not persisted here.
 */
@Entity(
    tableName = "model_usage_records",
    indices = [
        Index("roundId"),
        Index("conversationId"),
        Index("correlationId"),
        Index("createdAt")
    ]
)
data class ModelUsageRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAt: Long,
    val callId: String,
    val conversationId: Long? = null,
    val roundId: String? = null,
    val correlationId: String? = null,
    val purpose: String? = null,
    val callSite: String? = null,
    val role: String? = null,
    val kind: String = ModelUsageKind.CHAT,
    val providerId: Long? = null,
    val providerName: String = "",
    val adapter: String = "",
    val apiKeyAlias: String? = null,
    val modelId: Long? = null,
    val modelName: String = "",
    val responseModel: String? = null,
    val dialect: String = "",
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
    val cacheWriteShortTokens: Long? = null,
    val cacheWriteLongTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val totalTokens: Long? = null,
    val rawUsageJson: String? = null,
    val promptPreview: String? = null,
    val systemPromptChars: Int? = null,
    val userPromptChars: Int? = null,
    val streaming: Boolean = false,
    val durationMs: Long? = null,
    val ttftMs: Long? = null,
    val finishReason: String? = null,
    val responseId: String? = null,
    val requestId: String? = null,
    val requestParamsJson: String? = null,
    val usageMissing: Boolean = false,
    val incomplete: Boolean = false,
    val error: String? = null
)
