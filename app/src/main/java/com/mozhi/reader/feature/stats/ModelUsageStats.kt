package com.mozhi.reader.feature.stats

import com.mozhi.reader.ai.provider.ModelPriceLookup
import com.mozhi.reader.core.usage.ModelUsageDailyEntity
import com.mozhi.reader.core.usage.UsageBreakdown
import java.time.LocalDate

enum class ModelUsageSortField {
    COST, CACHE_HIT_RATE, INPUT_TOKENS;

    fun next(): ModelUsageSortField = entries[(ordinal + 1) % entries.size]
}

data class ModelUsageSort(
    val field: ModelUsageSortField = ModelUsageSortField.COST,
    val ascending: Boolean = false
)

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
    priceLookup: ModelPriceLookup? = null,
    sort: ModelUsageSort = ModelUsageSort()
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
    }.sortedWith { a, b ->
        val av = sortValue(a, sort.field)
        val bv = sortValue(b, sort.field)
        val primary = when {
            av == null && bv == null -> 0
            av == null -> 1
            bv == null -> -1
            else -> av.compareTo(bv).let { if (sort.ascending) it else -it }
        }
        if (primary != 0) primary else compareValuesBy(a, b,
            { -(it.totalTokenCount ?: 0L) }, { -it.calls }, { it.modelName }, { it.providerName })
    }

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

private fun sortValue(stat: ModelUsageStat, field: ModelUsageSortField): Double? = when (field) {
    ModelUsageSortField.COST -> stat.estimatedCost
    ModelUsageSortField.CACHE_HIT_RATE -> stat.cacheHitRate
    ModelUsageSortField.INPUT_TOKENS -> stat.tokens.inputTokens?.toDouble()
}

/** Fill ratio (0..1) of the row bar for the active sort field; 0 when the value is missing. */
internal fun modelUsageBarRatio(
    stat: ModelUsageStat,
    field: ModelUsageSortField,
    maxCost: Double?,
    maxInput: Long?
): Float = when (field) {
    ModelUsageSortField.COST -> {
        val value = stat.estimatedCost
        if (value == null || maxCost == null || maxCost <= 0.0) 0f
        else (value / maxCost).toFloat().coerceIn(0f, 1f)
    }
    ModelUsageSortField.CACHE_HIT_RATE -> (stat.cacheHitRate ?: 0.0).toFloat().coerceIn(0f, 1f)
    ModelUsageSortField.INPUT_TOKENS -> {
        val value = stat.tokens.inputTokens
        if (value == null || maxInput == null || maxInput <= 0L) 0f
        else (value.toDouble() / maxInput).toFloat().coerceIn(0f, 1f)
    }
}
