package com.mozhi.reader.core.usage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelUsageDailyMergeTest {
    private fun record(
        providerName: String = "P",
        modelName: String = "m",
        kind: String = ModelUsageKind.CHAT,
        modelId: Long? = 7,
        input: Long? = null,
        output: Long? = null,
        cacheRead: Long? = null,
        cacheWrite: Long? = null,
        cacheWriteShort: Long? = null,
        cacheWriteLong: Long? = null,
        reasoning: Long? = null,
        total: Long? = null,
        usageMissing: Boolean = false
    ) = ModelUsageRecord(
        createdAt = 1, callId = "c", providerName = providerName, modelName = modelName, kind = kind,
        modelId = modelId, inputTokens = input, outputTokens = output, cacheReadTokens = cacheRead,
        cacheWriteTokens = cacheWrite, cacheWriteShortTokens = cacheWriteShort, cacheWriteLongTokens = cacheWriteLong,
        reasoningTokens = reasoning, totalTokens = total, usageMissing = usageMissing
    )

    @Test fun firstRecordCreatesRowWithItsBuckets() {
        val row = mergeModelUsageDaily(null, record(input = 100, output = 20, total = 120), epochDay = 20_000)
        assertEquals(20_000, row.epochDay)
        assertEquals("P", row.providerName)
        assertEquals("m", row.modelName)
        assertEquals(ModelUsageKind.CHAT, row.kind)
        assertEquals(7L, row.modelId)
        assertEquals(1, row.calls)
        assertEquals(0, row.usageMissingCalls)
        assertEquals(100L, row.inputTokens)
        assertEquals(20L, row.outputTokens)
        assertEquals(120L, row.totalTokens)
        assertNull(row.cacheReadTokens)
        assertNull(row.cacheWriteTokens)
    }

    @Test fun mergeKeepsMissingBucketsNullAndSumsReportedOnes() {
        val existing = ModelUsageDailyEntity(
            epochDay = 20_000, providerName = "P", modelName = "m", kind = ModelUsageKind.CHAT,
            modelId = 7, calls = 2, usageMissingCalls = 1,
            inputTokens = 100, outputTokens = null, cacheReadTokens = 50,
            cacheWriteTokens = null, cacheWriteShortTokens = 10, cacheWriteLongTokens = null,
            reasoningTokens = null, totalTokens = 100
        )
        val row = mergeModelUsageDaily(
            existing,
            record(input = null, output = 30, cacheRead = 25, cacheWrite = 40, cacheWriteShort = null,
                cacheWriteLong = 30, reasoning = 5, total = null, usageMissing = true),
            epochDay = 20_000
        )
        assertEquals(3, row.calls)
        assertEquals(2, row.usageMissingCalls)
        assertEquals(100L, row.inputTokens)
        assertEquals(30L, row.outputTokens)
        assertEquals(75L, row.cacheReadTokens)
        assertEquals(40L, row.cacheWriteTokens)
        assertEquals(10L, row.cacheWriteShortTokens)
        assertEquals(30L, row.cacheWriteLongTokens)
        assertEquals(5L, row.reasoningTokens)
        assertEquals(100L, row.totalTokens)
    }

    @Test fun modelIdFallsBackToExistingWhenNewRecordHasNone() {
        val existing = ModelUsageDailyEntity(
            epochDay = 1, providerName = "P", modelName = "m", kind = ModelUsageKind.CHAT, modelId = 9, calls = 1
        )
        assertEquals(9L, mergeModelUsageDaily(existing, record(modelId = null), 1).modelId)
        assertEquals(11L, mergeModelUsageDaily(existing, record(modelId = 11), 1).modelId)
    }
}
