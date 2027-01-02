package com.mozhi.reader.core.usage

import androidx.room.Entity
import androidx.room.Index

/**
 * Long-lived daily rollup of the model usage ledger, one row per local day, provider, model and
 * kind. Token buckets stay nullable so "provider did not return this bucket" remains distinct
 * from zero, matching [UsageBreakdown]. Survives pruning of [ModelUsageRecord].
 */
@Entity(
    tableName = "model_usage_daily",
    primaryKeys = ["epochDay", "providerName", "modelName", "kind"],
    indices = [Index("epochDay")]
)
data class ModelUsageDailyEntity(
    val epochDay: Long,
    val providerName: String,
    val modelName: String,
    val kind: String,
    val modelId: Long? = null,
    val calls: Int = 0,
    val usageMissingCalls: Int = 0,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
    val cacheReadTokens: Long? = null,
    val cacheWriteTokens: Long? = null,
    val cacheWriteShortTokens: Long? = null,
    val cacheWriteLongTokens: Long? = null,
    val reasoningTokens: Long? = null,
    val totalTokens: Long? = null
) {
    val breakdown: UsageBreakdown
        get() = UsageBreakdown(
            inputTokens = inputTokens,
            outputTokens = outputTokens,
            cacheReadTokens = cacheReadTokens,
            cacheWriteTokens = cacheWriteTokens,
            cacheWriteShortTokens = cacheWriteShortTokens,
            cacheWriteLongTokens = cacheWriteLongTokens,
            reasoningTokens = reasoningTokens,
            totalTokens = totalTokens
        )
}

/** Adds one ledger record into the daily rollup row for [epochDay]; nulls never become zero. */
internal fun mergeModelUsageDaily(
    existing: ModelUsageDailyEntity?,
    record: ModelUsageRecord,
    epochDay: Long
): ModelUsageDailyEntity = ModelUsageDailyEntity(
    epochDay = epochDay,
    providerName = record.providerName,
    modelName = record.modelName,
    kind = record.kind,
    modelId = record.modelId ?: existing?.modelId,
    calls = (existing?.calls ?: 0) + 1,
    usageMissingCalls = (existing?.usageMissingCalls ?: 0) + if (record.usageMissing) 1 else 0,
    inputTokens = addNullable(existing?.inputTokens, record.inputTokens),
    outputTokens = addNullable(existing?.outputTokens, record.outputTokens),
    cacheReadTokens = addNullable(existing?.cacheReadTokens, record.cacheReadTokens),
    cacheWriteTokens = addNullable(existing?.cacheWriteTokens, record.cacheWriteTokens),
    cacheWriteShortTokens = addNullable(existing?.cacheWriteShortTokens, record.cacheWriteShortTokens),
    cacheWriteLongTokens = addNullable(existing?.cacheWriteLongTokens, record.cacheWriteLongTokens),
    reasoningTokens = addNullable(existing?.reasoningTokens, record.reasoningTokens),
    totalTokens = addNullable(existing?.totalTokens, record.totalTokens)
)

/** Same null-preserving addition as [UsageBreakdown.plus]. */
internal fun addNullable(a: Long?, b: Long?): Long? = when {
    a == null -> b
    b == null -> a
    else -> a + b
}
