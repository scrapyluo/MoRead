package com.mozhi.reader.ai.provider

import com.mozhi.reader.core.database.entity.AiModelEntity
import com.mozhi.reader.core.usage.ModelPrice
import com.mozhi.reader.core.usage.ModelUsageRecord
import com.mozhi.reader.core.usage.UsageBreakdown
import com.mozhi.reader.core.usage.UsageCostCalculator

/** Maps persisted model rows to the manual price table used for cost estimates. */
fun AiModelEntity.toModelPrice(): ModelPrice = ModelPrice(
    inputPerMillion = inputPricePerMillion,
    outputPerMillion = outputPricePerMillion,
    cacheReadPerMillion = cacheReadPricePerMillion,
    cacheWriteShortPerMillion = cacheWriteShortPricePerMillion,
    cacheWriteLongPerMillion = cacheWriteLongPricePerMillion
)

fun AiModelEntity.hasAnyPrice(): Boolean =
    inputPricePerMillion != null || outputPricePerMillion != null || cacheReadPricePerMillion != null ||
        cacheWriteShortPricePerMillion != null || cacheWriteLongPricePerMillion != null

/** Looks up a record's model price by id first, then by model name (survives re-creation). */
class ModelPriceLookup(private val models: List<AiModelEntity>) {
    fun priceFor(record: ModelUsageRecord): ModelPrice? = priceFor(record.modelId, record.modelName)

    fun priceFor(modelId: Long?, modelName: String): ModelPrice? {
        val model = modelId?.let { id -> models.firstOrNull { it.id == id } }
            ?: models.firstOrNull { it.modelName.equals(modelName, ignoreCase = true) }
        return model?.takeIf { it.hasAnyPrice() }?.toModelPrice()
    }

    fun estimate(record: ModelUsageRecord): Double? = UsageCostCalculator.estimate(record, priceFor(record))

    fun estimate(breakdown: UsageBreakdown?, modelId: Long?, modelName: String): Double? =
        UsageCostCalculator.estimate(breakdown, priceFor(modelId, modelName))
}

fun formatCostAmount(amount: Double, currency: String): String {
    val symbol = if (currency == "CNY") "¥" else "$"
    val body = if (amount != 0.0 && kotlin.math.abs(amount) < 0.01) {
        "%.6f".format(java.util.Locale.US, amount).trimEnd('0').trimEnd('.')
    } else {
        "%.4f".format(java.util.Locale.US, amount).trimEnd('0').trimEnd('.')
    }
    return "$symbol$body"
}
