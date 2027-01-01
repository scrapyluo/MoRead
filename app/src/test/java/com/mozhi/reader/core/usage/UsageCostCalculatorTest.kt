package com.mozhi.reader.core.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsageCostCalculatorTest {
    private val price = ModelPrice(
        inputPerMillion = 0.15,
        outputPerMillion = 0.6,
        cacheReadPerMillion = 0.03,
        cacheWriteShortPerMillion = 0.15,
        cacheWriteLongPerMillion = 0.6
    )

    @Test fun openAiCompatSampleMatchesExpectedEstimate() {
        val record = ModelUsageRecord(
            createdAt = 1,
            callId = "c1",
            kind = ModelUsageKind.CHAT,
            inputTokens = 82,
            outputTokens = 254,
            reasoningTokens = 239
        )
        val cost = UsageCostCalculator.estimate(record, price)!!
        assertEquals(0.0001647, cost, 1e-12)
    }

    @Test fun claudeUsesShortAndLongCacheWriteRates() {
        val record = ModelUsageRecord(
            createdAt = 1,
            callId = "c1",
            kind = ModelUsageKind.CHAT,
            inputTokens = 2,
            outputTokens = 702,
            cacheWriteTokens = 5290,
            cacheWriteShortTokens = 5290,
            cacheWriteLongTokens = 0,
            reasoningTokens = 409
        )
        val expected = (2 * 0.15 + 702 * 0.6 + 5290 * 0.15) / 1_000_000.0
        assertEquals(expected, UsageCostCalculator.estimate(record, price)!!, 1e-12)

        val longOnly = record.copy(
            cacheWriteShortTokens = 0,
            cacheWriteLongTokens = 5158,
            cacheWriteTokens = 5158
        )
        val expectedLong = (2 * 0.15 + 702 * 0.6 + 5158 * 0.6) / 1_000_000.0
        assertEquals(expectedLong, UsageCostCalculator.estimate(longOnly, price)!!, 1e-12)
    }

    @Test fun longTtlFallsBackToShortRate() {
        val record = ModelUsageRecord(
            createdAt = 1,
            callId = "c1",
            kind = ModelUsageKind.CHAT,
            cacheWriteTokens = 1000,
            cacheWriteShortTokens = 0,
            cacheWriteLongTokens = 1000
        )
        val shortOnly = price.copy(cacheWriteLongPerMillion = null)
        assertEquals(1000 * 0.15 / 1_000_000.0, UsageCostCalculator.estimate(record, shortOnly)!!, 1e-12)
    }

    @Test fun missingPriceForNonZeroBucketReturnsNull() {
        val record = ModelUsageRecord(
            createdAt = 1,
            callId = "c1",
            kind = ModelUsageKind.CHAT,
            inputTokens = 100,
            cacheReadTokens = 50
        )
        assertNull(UsageCostCalculator.estimate(record, price.copy(cacheReadPerMillion = null)))
        assertNull(UsageCostCalculator.estimate(record, null))
    }

    @Test fun zeroTokensDoNotRequirePrice() {
        val record = ModelUsageRecord(
            createdAt = 1,
            callId = "c1",
            kind = ModelUsageKind.RERANK,
            inputTokens = 4998,
            outputTokens = 0,
            cacheReadTokens = 0,
            cacheWriteTokens = 0,
            cacheWriteShortTokens = 0,
            cacheWriteLongTokens = 0,
            reasoningTokens = 0
        )
        val inputOnly = ModelPrice(inputPerMillion = 0.1)
        assertEquals(4998 * 0.1 / 1_000_000.0, UsageCostCalculator.estimate(record, inputOnly)!!, 1e-12)
    }

    @Test fun noTokensReturnsNull() {
        val empty = ModelUsageRecord(createdAt = 1, callId = "c1", kind = ModelUsageKind.CHAT)
        assertNull(UsageCostCalculator.estimate(empty, price))
    }

    @Test fun legacyWriteTotalWithoutSplitTreatedAsShort() {
        val record = ModelUsageRecord(
            createdAt = 1,
            callId = "c1",
            kind = ModelUsageKind.CHAT,
            cacheWriteTokens = 1000
        )
        val shortOnly = ModelPrice(cacheWriteShortPerMillion = 0.2)
        assertEquals(1000 * 0.2 / 1_000_000.0, UsageCostCalculator.estimate(record, shortOnly)!!, 1e-12)
    }
}
