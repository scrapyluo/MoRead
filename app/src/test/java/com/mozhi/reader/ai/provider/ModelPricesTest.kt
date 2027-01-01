package com.mozhi.reader.ai.provider

import com.mozhi.reader.core.database.entity.AiModelEntity
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelPricesTest {
    private val model = AiModelEntity(
        id = 3,
        providerId = 1,
        modelName = "claude-haiku-5-5",
        createdAt = 1,
        inputPricePerMillion = 1.0,
        outputPricePerMillion = 5.0,
        cacheReadPricePerMillion = 0.1,
        cacheWriteShortPricePerMillion = 1.25,
        cacheWriteLongPricePerMillion = 2.0
    )

    @Test fun lookupPrefersModelIdThenFallsBackToName() {
        val lookup = ModelPriceLookup(listOf(model))
        val byId = ModelUsageRecord(
            createdAt = 1, callId = "c1", kind = ModelUsageKind.CHAT,
            modelId = 3, modelName = "renamed", inputTokens = 1_000_000
        )
        assertEquals(1.0, lookup.estimate(byId)!!, 1e-12)

        val byName = ModelUsageRecord(
            createdAt = 1, callId = "c2", kind = ModelUsageKind.CHAT,
            modelId = null, modelName = "CLAUDE-HAIKU-5-5", outputTokens = 1_000_000
        )
        assertEquals(5.0, lookup.estimate(byName)!!, 1e-12)
    }

    @Test fun missingModelOrNoPriceReturnsNull() {
        val lookup = ModelPriceLookup(listOf(model))
        val unknown = ModelUsageRecord(
            createdAt = 1, callId = "c1", kind = ModelUsageKind.CHAT,
            modelName = "other-model", inputTokens = 100
        )
        assertNull(lookup.estimate(unknown))

        val unpriced = model.copy(inputPricePerMillion = null, outputPricePerMillion = null)
        assertNull(ModelPriceLookup(listOf(unpriced)).estimate(
            ModelUsageRecord(createdAt = 1, callId = "c2", kind = ModelUsageKind.CHAT, modelId = 3, inputTokens = 100)
        ))
    }

    @Test fun costAmountFormatting() {
        assertEquals("$0.000165", formatCostAmount(0.0001647, "USD"))
        assertEquals("¥0.0123", formatCostAmount(0.0123, "CNY"))
        assertEquals("$0.5", formatCostAmount(0.5, "USD"))
    }
}
