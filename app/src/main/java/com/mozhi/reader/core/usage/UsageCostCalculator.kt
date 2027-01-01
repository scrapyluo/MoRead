package com.mozhi.reader.core.usage

/** Manual per-model prices, entered per 1M tokens in the user's chosen currency. */
data class ModelPrice(
    val inputPerMillion: Double? = null,
    val outputPerMillion: Double? = null,
    val cacheReadPerMillion: Double? = null,
    val cacheWriteShortPerMillion: Double? = null,
    val cacheWriteLongPerMillion: Double? = null
)

/**
 * Estimated cost from the current manual price table. Returns null when there is nothing to
 * price or when a non-zero token bucket has no configured price (never guesses).
 */
object UsageCostCalculator {
    fun estimate(record: ModelUsageRecord, price: ModelPrice?): Double? = compute(
        input = record.inputTokens,
        output = record.outputTokens,
        cacheRead = record.cacheReadTokens,
        cacheWriteTotal = record.cacheWriteTokens,
        cacheWriteShort = record.cacheWriteShortTokens,
        cacheWriteLong = record.cacheWriteLongTokens,
        price = price
    )

    fun estimate(breakdown: UsageBreakdown?, price: ModelPrice?): Double? {
        if (breakdown == null) return null
        return compute(
            input = breakdown.inputTokens,
            output = breakdown.outputTokens,
            cacheRead = breakdown.cacheReadTokens,
            cacheWriteTotal = breakdown.cacheWriteTokens,
            cacheWriteShort = breakdown.cacheWriteShortTokens,
            cacheWriteLong = breakdown.cacheWriteLongTokens,
            price = price
        )
    }

    private fun compute(
        input: Long?,
        output: Long?,
        cacheRead: Long?,
        cacheWriteTotal: Long?,
        cacheWriteShort: Long?,
        cacheWriteLong: Long?,
        price: ModelPrice?
    ): Double? {
        if (price == null) return null
        // Older/relay responses may only report a single write-cache bucket; treat it as short TTL.
        val short = cacheWriteShort ?: if (cacheWriteLong == null) cacheWriteTotal else null
        val long = cacheWriteLong
        var total = 0.0
        var priced = false

        fun add(tokens: Long?, rate: Double?) {
            if (tokens == null || tokens <= 0L) return
            if (rate == null) throw MissingPrice
            total += tokens * rate / 1_000_000.0
            priced = true
        }

        return try {
            add(input, price.inputPerMillion)
            add(output, price.outputPerMillion)
            add(cacheRead, price.cacheReadPerMillion)
            add(short, price.cacheWriteShortPerMillion)
            add(long, price.cacheWriteLongPerMillion ?: price.cacheWriteShortPerMillion)
            if (priced) total else null
        } catch (_: MissingPrice) {
            null
        }
    }

    private object MissingPrice : RuntimeException()
}
