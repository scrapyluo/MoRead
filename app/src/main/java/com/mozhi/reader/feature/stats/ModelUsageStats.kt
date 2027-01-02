package com.mozhi.reader.feature.stats

import com.mozhi.reader.ai.provider.ModelPriceLookup
import com.mozhi.reader.core.usage.ModelUsageDailyEntity
import com.mozhi.reader.core.usage.UsageBreakdown
import java.time.LocalDate

data class ModelUsageStat(
    val modelName: String,
    val providerName: String,
    val calls: Int,
    val usageMissingCalls: Int,
    val tokens: UsageBreakdown,
    val estimatedCost: Double?,
    val cacheHitRate: Double?
) {
    /** Normalized input + output + cache read/write; falls back to reported total. */
    val totalTokenCount: Long?
        get() = tokens.summedTokenCount()
}

data class ModelUsageStats(
    val totalCalls: Int = 0,
    val totalTokens: UsageBreakdown = UsageBreakdown.Empty,
    val estimatedCost: Double? = null,
    val cacheHitRate: Double? = null,
    val models: List<ModelUsageStat> = emptyList(),
    val usageMissingCalls: Int = 0
) {
    val totalTokenCount: Long? get() = totalTokens.summedTokenCount()
    val isEmpty: Boolean get() = totalCalls == 0
}

internal fun buildModelUsageStats(
    daily: List<ModelUsageDailyEntity>,
    selection: StatsSelection,
    today: LocalDate = LocalDate.now(),
    priceLookup: ModelPriceLookup? = null
): ModelUsageStats {
    val range = statsPeriodRange(selection.period, selection.anchorDate)
    val rows = daily.filter {
        it.epochDay in range.startEpochDay until range.endEpochDayExclusive && it.epochDay <= today.toEpochDay()
    }
    if (rows.isEmpty()) return ModelUsageStats()

    val models = rows.groupBy { it.providerName to it.modelName }.map { (key, group) ->
        val tokens = group.fold(UsageBreakdown.Empty) { acc, row -> acc.plus(row.breakdown) }
        val modelId = group.mapNotNull { it.modelId }.lastOrNull()
        ModelUsageStat(
            modelName = key.second,
            providerName = key.first,
            calls = group.sumOf { it.calls },
            usageMissingCalls = group.sumOf { it.usageMissingCalls },
            tokens = tokens,
            estimatedCost = priceLookup?.estimate(tokens, modelId, key.second),
            cacheHitRate = cacheHitRate(tokens)
        )
    }.sortedWith(
        compareByDescending<ModelUsageStat> { it.totalTokenCount ?: 0L }
            .thenByDescending { it.calls }
            .thenBy { it.modelName }
            .thenBy { it.providerName }
    )

    val totalTokens = rows.fold(UsageBreakdown.Empty) { acc, row -> acc.plus(row.breakdown) }
    val priced = models.filter { it.tokens.hasUsage }
    val totalCost = if (priced.isEmpty()) null else {
        val costs = priced.map { it.estimatedCost }
        if (costs.any { it == null }) null else costs.filterNotNull().sum()
    }
    return ModelUsageStats(
        totalCalls = rows.sumOf { it.calls },
        totalTokens = totalTokens,
        estimatedCost = totalCost,
        cacheHitRate = cacheHitRate(totalTokens),
        models = models,
        usageMissingCalls = rows.sumOf { it.usageMissingCalls }
    )
}

/**
 * Cache hit rate over normalized buckets: cacheRead / (input + cacheRead + cacheWrite).
 * `UsageBreakdown.inputTokens` already excludes cache reads/writes. Null when the provider never
 * reported any prompt-side bucket, so the UI can show a dash instead of a fake 0%.
 */
internal fun cacheHitRate(tokens: UsageBreakdown): Double? {
    val input = tokens.inputTokens
    val read = tokens.cacheReadTokens
    val write = tokens.cacheWriteTokens
    if (input == null && read == null && write == null) return null
    val prompt = (input ?: 0L) + (read ?: 0L) + (write ?: 0L)
    if (prompt <= 0L) return null
    return ((read ?: 0L).toDouble() / prompt).coerceIn(0.0, 1.0)
}

internal fun UsageBreakdown.summedTokenCount(): Long? {
    val buckets = listOfNotNull(inputTokens, outputTokens, cacheReadTokens, cacheWriteTokens)
    return if (buckets.isNotEmpty()) buckets.sum() else totalTokens
}
