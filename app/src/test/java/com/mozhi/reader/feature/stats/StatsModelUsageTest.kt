package com.mozhi.reader.feature.stats

import com.mozhi.reader.ai.provider.ModelPriceLookup
import com.mozhi.reader.core.database.entity.AiModelEntity
import com.mozhi.reader.core.usage.ModelUsageDailyEntity
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.UsageBreakdown
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatsModelUsageTest {
    private val today = LocalDate.of(2026, 9, 13)
    private fun day(date: LocalDate) = date.toEpochDay()

    private val haiku = AiModelEntity(
        id = 3, providerId = 1, modelName = "claude-haiku-5-5", createdAt = 1,
        inputPricePerMillion = 1.0, outputPricePerMillion = 5.0, cacheReadPricePerMillion = 0.1
    )
    private val lookup = ModelPriceLookup(listOf(haiku))

    private val rows = listOf(
        // Today: chat + embedding of the same model merge into one model row.
        ModelUsageDailyEntity(
            epochDay = day(today), providerName = "P1", modelName = "claude-haiku-5-5", kind = ModelUsageKind.CHAT,
            modelId = 3, calls = 2, inputTokens = 1_000, outputTokens = 200, cacheReadTokens = 800,
            cacheWriteTokens = 0, reasoningTokens = 50, totalTokens = 2_050
        ),
        ModelUsageDailyEntity(
            epochDay = day(today), providerName = "P1", modelName = "claude-haiku-5-5", kind = ModelUsageKind.EMBEDDING,
            modelId = 3, calls = 1, inputTokens = 500
        ),
        // Yesterday (same week and month): unpriced model.
        ModelUsageDailyEntity(
            epochDay = day(today.minusDays(1)), providerName = "P2", modelName = "gpt-x", kind = ModelUsageKind.CHAT,
            calls = 1, usageMissingCalls = 0, inputTokens = 100, outputTokens = 100, cacheReadTokens = 300
        ),
        // Last month: older model.
        ModelUsageDailyEntity(
            epochDay = day(LocalDate.of(2026, 8, 20)), providerName = "P1", modelName = "old-model", kind = ModelUsageKind.CHAT,
            calls = 1, inputTokens = 50, outputTokens = 10
        )
    )

    private fun build(period: StatsPeriod, anchor: LocalDate = today, data: List<ModelUsageDailyEntity> = rows, prices: ModelPriceLookup? = lookup) =
        buildModelUsageStats(data, StatsSelection(period, anchor), today, prices)

    @Test fun periodsFilterByExistingStatsRange() {
        val dayStats = build(StatsPeriod.DAY)
        assertEquals(3, dayStats.totalCalls)
        assertEquals(listOf("claude-haiku-5-5"), dayStats.models.map { it.modelName })

        val weekStats = build(StatsPeriod.WEEK)
        assertEquals(setOf("claude-haiku-5-5", "gpt-x"), weekStats.models.map { it.modelName }.toSet())

        val monthStats = build(StatsPeriod.MONTH)
        assertEquals(setOf("claude-haiku-5-5", "gpt-x"), monthStats.models.map { it.modelName }.toSet())
        assertEquals(4, monthStats.totalCalls)

        val yearStats = build(StatsPeriod.YEAR)
        assertEquals(setOf("claude-haiku-5-5", "gpt-x", "old-model"), yearStats.models.map { it.modelName }.toSet())

        val totalStats = build(StatsPeriod.TOTAL)
        assertEquals(yearStats.totalCalls, totalStats.totalCalls)
        assertTrue(build(StatsPeriod.DAY, LocalDate.of(2026, 9, 10)).isEmpty)
    }

    @Test fun sameModelAcrossKindsMergesAndSortsByTotalTokens() {
        val stats = build(StatsPeriod.MONTH)
        val haikuStat = stats.models.first()
        assertEquals("claude-haiku-5-5", haikuStat.modelName)
        assertEquals("P1", haikuStat.providerName)
        assertEquals(3, haikuStat.calls)
        assertEquals(1_500L, haikuStat.tokens.inputTokens)
        assertEquals(200L, haikuStat.tokens.outputTokens)
        assertEquals(800L, haikuStat.tokens.cacheReadTokens)
        assertEquals(2_500L, haikuStat.totalTokenCount)
        assertEquals("gpt-x", stats.models[1].modelName)
        assertEquals(500L, stats.models[1].totalTokenCount)
        assertEquals(4, stats.totalCalls)
        assertEquals(3_000L, stats.totalTokenCount)
    }

    @Test fun cacheHitRateUsesNormalizedBucketsAndNullWhenUnreported() {
        val stats = build(StatsPeriod.DAY)
        val rate = stats.models.single().cacheHitRate
        assertNotNull(rate)
        assertEquals(800.0 / 2_300.0, rate!!, 1e-9)
        assertEquals(800.0 / 2_300.0, stats.cacheHitRate!!, 1e-9)

        val merged = build(StatsPeriod.MONTH)
        // Merged buckets: input 1600, cacheRead 1100, cacheWrite 0 -> not the average of model rates.
        assertEquals(1_100.0 / 2_700.0, merged.cacheHitRate!!, 1e-9)

        val noCache = UsageBreakdown(inputTokens = 100, outputTokens = 20)
        assertEquals(0.0, cacheHitRate(noCache)!!, 0.0)
        assertNull(cacheHitRate(UsageBreakdown(outputTokens = 20, totalTokens = 20)))
        assertNull(cacheHitRate(UsageBreakdown(inputTokens = 0, cacheReadTokens = 0, cacheWriteTokens = 0)))
    }

    @Test fun estimatedCostPerModelAndTotalOnlyWhenAllPriced() {
        val dayStats = build(StatsPeriod.DAY)
        val expected = 1_500 * 1.0 / 1_000_000 + 200 * 5.0 / 1_000_000 + 800 * 0.1 / 1_000_000
        assertEquals(expected, dayStats.models.single().estimatedCost!!, 1e-12)
        assertEquals(expected, dayStats.estimatedCost!!, 1e-12)

        val monthStats = build(StatsPeriod.MONTH)
        assertEquals(expected, monthStats.models.first().estimatedCost!!, 1e-12)
        assertNull(monthStats.models[1].estimatedCost)
        assertNull(monthStats.estimatedCost)

        val unpriced = build(StatsPeriod.DAY, prices = null)
        assertNull(unpriced.models.single().estimatedCost)
        assertNull(unpriced.estimatedCost)
    }

    @Test fun sortFieldAndDirectionPlaceMissingValuesLast() {
        val sortRows = listOf(
            ModelUsageDailyEntity(
                epochDay = day(today), providerName = "P", modelName = "m1", kind = ModelUsageKind.CHAT,
                modelId = 3, calls = 1, inputTokens = 1_000, outputTokens = 100, cacheReadTokens = 100
            ),
            ModelUsageDailyEntity(
                epochDay = day(today), providerName = "P", modelName = "m2", kind = ModelUsageKind.CHAT,
                modelId = 3, calls = 1, inputTokens = 100, outputTokens = 1_000, cacheReadTokens = 100
            ),
            ModelUsageDailyEntity(
                epochDay = day(today), providerName = "P", modelName = "m3", kind = ModelUsageKind.CHAT,
                calls = 1, outputTokens = 50
            ),
            ModelUsageDailyEntity(
                epochDay = day(today), providerName = "P", modelName = "m4", kind = ModelUsageKind.CHAT,
                modelId = 3, calls = 1, inputTokens = 500
            )
        )
        fun names(field: ModelUsageSortField, ascending: Boolean) = buildModelUsageStats(
            sortRows, StatsSelection(StatsPeriod.DAY, today), today, lookup, ModelUsageSort(field, ascending)
        ).models.map { it.modelName }

        assertEquals(listOf("m2", "m1", "m4", "m3"), names(ModelUsageSortField.COST, false))
        assertEquals(listOf("m4", "m1", "m2", "m3"), names(ModelUsageSortField.COST, true))
        assertEquals(listOf("m2", "m1", "m4", "m3"), names(ModelUsageSortField.CACHE_HIT_RATE, false))
        assertEquals(listOf("m4", "m1", "m2", "m3"), names(ModelUsageSortField.CACHE_HIT_RATE, true))
        assertEquals(listOf("m1", "m4", "m2", "m3"), names(ModelUsageSortField.INPUT_TOKENS, false))
        assertEquals(listOf("m2", "m4", "m1", "m3"), names(ModelUsageSortField.INPUT_TOKENS, true))
    }

    @Test fun sortFieldCyclesAndBarRatioFollowsSortField() {
        assertEquals(
            listOf(ModelUsageSortField.CACHE_HIT_RATE, ModelUsageSortField.INPUT_TOKENS, ModelUsageSortField.COST),
            ModelUsageSortField.entries.map { it.next() }
        )
        val stat = ModelUsageStat(
            modelName = "m", providerName = "P", calls = 1, usageMissingCalls = 0,
            tokens = UsageBreakdown(inputTokens = 500, outputTokens = 100),
            estimatedCost = 0.25, cacheHitRate = 0.4
        )
        val missing = stat.copy(
            tokens = UsageBreakdown(), estimatedCost = null, cacheHitRate = null
        )
        assertEquals(0.5f, modelUsageBarRatio(stat, ModelUsageSortField.COST, maxCost = 0.5, maxInput = 1_000), 1e-6f)
        assertEquals(0.4f, modelUsageBarRatio(stat, ModelUsageSortField.CACHE_HIT_RATE, maxCost = 0.5, maxInput = 1_000), 1e-6f)
        assertEquals(0.5f, modelUsageBarRatio(stat, ModelUsageSortField.INPUT_TOKENS, maxCost = 0.5, maxInput = 1_000), 1e-6f)
        assertEquals(0f, modelUsageBarRatio(missing, ModelUsageSortField.COST, 0.5, 1_000), 0f)
        assertEquals(0f, modelUsageBarRatio(missing, ModelUsageSortField.CACHE_HIT_RATE, 0.5, 1_000), 0f)
        assertEquals(0f, modelUsageBarRatio(missing, ModelUsageSortField.INPUT_TOKENS, 0.5, 1_000), 0f)
        assertEquals(0f, modelUsageBarRatio(stat, ModelUsageSortField.COST, maxCost = 0.0, maxInput = 1_000), 0f)
        assertEquals(0f, modelUsageBarRatio(stat, ModelUsageSortField.INPUT_TOKENS, maxCost = 0.5, maxInput = 0L), 0f)
    }

    @Test fun missingUsageCountsAndTotalTokenFallback() {
        val data = listOf(
            ModelUsageDailyEntity(
                epochDay = day(today), providerName = "P", modelName = "m1", kind = ModelUsageKind.CHAT,
                calls = 2, usageMissingCalls = 1, totalTokens = 500
            ),
            ModelUsageDailyEntity(
                epochDay = day(today), providerName = "P", modelName = "m2", kind = ModelUsageKind.CHAT,
                calls = 1, usageMissingCalls = 1
            )
        )
        val stats = build(StatsPeriod.DAY, data = data, prices = null)
        assertEquals(3, stats.totalCalls)
        assertEquals(2, stats.usageMissingCalls)
        val m1 = stats.models.first { it.modelName == "m1" }
        assertEquals(500L, m1.totalTokenCount)
        assertEquals(1, m1.usageMissingCalls)
        val m2 = stats.models.first { it.modelName == "m2" }
        assertNull(m2.totalTokenCount)
        assertNull(m2.cacheHitRate)
        assertNull(m2.estimatedCost)
        assertEquals(500L, stats.totalTokenCount)
        assertNull(stats.estimatedCost)
    }
}
