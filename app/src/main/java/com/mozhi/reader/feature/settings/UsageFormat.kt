package com.mozhi.reader.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.mozhi.reader.R
import com.mozhi.reader.ai.provider.ModelPriceLookup
import com.mozhi.reader.ai.provider.formatCostAmount
import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.diag.trace.TracePurpose
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecord
import com.mozhi.reader.core.usage.RelatedRoundIds
import java.util.Locale

/** 日志页与用量展示行共用的格式化工具（文案走字符串资源）。 */
@Composable
internal fun usagePurposeLabel(record: ModelUsageRecord): String = when (record.kind) {
    ModelUsageKind.EMBEDDING -> stringResource(R.string.usage_purpose_embedding)
    ModelUsageKind.RERANK -> stringResource(R.string.usage_purpose_rerank)
    else -> when (val purpose = record.purpose?.let { runCatching { TracePurpose.valueOf(it) }.getOrNull() }) {
        TracePurpose.MAIN_ANSWER -> stringResource(R.string.usage_purpose_companion)
        TracePurpose.TOOL_PLANNER -> stringResource(R.string.usage_purpose_tool_planner)
        null -> stringResource(R.string.usage_purpose_other)
        else -> purpose.label
    }
}

internal fun usageModelLabel(record: ModelUsageRecord): String {
    val request = record.modelName
    val response = record.responseModel?.takeIf {
        it.isNotBlank() && !it.equals(request, ignoreCase = true)
    }
    return if (response != null) "$request → $response" else request
}

internal fun formatUsageCount(value: Long): String = String.format(Locale.US, "%,d", value)

private fun sumBy(records: List<ModelUsageRecord>, selector: (ModelUsageRecord) -> Long?): Long? {
    val values = records.mapNotNull(selector)
    return if (values.isEmpty()) null else values.sum()
}

/** Compact token summary; only buckets the provider actually reported are listed. */
@Composable
internal fun usageTokenSummary(records: List<ModelUsageRecord>): String? {
    if (records.isEmpty()) return null
    val input = sumBy(records) { it.inputTokens }
    val output = sumBy(records) { it.outputTokens }
    val read = sumBy(records) { it.cacheReadTokens }
    val write = sumBy(records) { it.cacheWriteTokens }
    val short = sumBy(records) { it.cacheWriteShortTokens }
    val long = sumBy(records) { it.cacheWriteLongTokens }
    val reasoning = sumBy(records) { it.reasoningTokens }
    if (input == null && output == null && read == null && write == null && reasoning == null) return null
    val parts = mutableListOf<String>()
    input?.let { parts += stringResource(R.string.usage_token_input, formatUsageCount(it)) }
    output?.let { parts += stringResource(R.string.usage_token_output, formatUsageCount(it)) }
    read?.let { parts += stringResource(R.string.usage_token_cache_read, formatUsageCount(it)) }
    if (write != null) {
        val dialect = records.firstOrNull { it.cacheWriteTokens != null }?.dialect
        val shortLabel: String
        val longLabel: String
        when (dialect) {
            "CLAUDE" -> { shortLabel = "5m"; longLabel = "1h" }
            "OPENAI_RESPONSES" -> { shortLabel = "30m"; longLabel = "12h" }
            else -> {
                shortLabel = stringResource(R.string.usage_tier_short)
                longLabel = stringResource(R.string.usage_tier_long)
            }
        }
        val shortValue = short ?: write
        if (long != null && long > 0) {
            parts += stringResource(
                R.string.usage_token_cache_write_split,
                shortLabel,
                formatUsageCount(shortValue),
                longLabel,
                formatUsageCount(long)
            )
        } else {
            parts += stringResource(
                R.string.usage_token_cache_write_single,
                shortLabel,
                formatUsageCount(shortValue)
            )
        }
    }
    reasoning?.takeIf { it > 0 }?.let { parts += stringResource(R.string.usage_token_reasoning, formatUsageCount(it)) }
    return parts.joinToString(" · ")
}

internal fun usageHasTokens(record: ModelUsageRecord): Boolean =
    record.inputTokens != null || record.outputTokens != null || record.cacheReadTokens != null ||
        record.cacheWriteTokens != null || record.reasoningTokens != null

/** Sum of estimated costs; null when any priced record has tokens but no configured price. */
internal fun usageEstimatedCost(records: List<ModelUsageRecord>, lookup: ModelPriceLookup?): Double? {
    if (records.isEmpty() || lookup == null) return null
    var total = 0.0
    var any = false
    records.forEach { record ->
        if (!usageHasTokens(record)) return@forEach
        val cost = lookup.estimate(record) ?: return null
        total += cost
        any = true
    }
    return if (any) total else null
}

@Composable
internal fun usageCostText(
    records: List<ModelUsageRecord>,
    lookup: ModelPriceLookup?,
    currency: String
): String? {
    if (records.none(::usageHasTokens)) return null
    val cost = usageEstimatedCost(records, lookup)
    return if (cost != null) {
        stringResource(R.string.usage_label_estimated_cost, formatCostAmount(cost, currency))
    } else {
        stringResource(R.string.usage_label_price_missing)
    }
}

@Composable
internal fun usageCostTextFor(record: ModelUsageRecord, estimatedCost: Double?, currency: String): String? {
    if (!usageHasTokens(record)) return null
    return if (estimatedCost != null) {
        stringResource(R.string.usage_label_estimated_cost, formatCostAmount(estimatedCost, currency))
    } else {
        stringResource(R.string.usage_label_price_missing)
    }
}

/** Planner rounds carry their purpose label on the primary usage line, matching related rounds. */
internal fun usageMainLineShowsPurpose(records: List<ModelUsageRecord>): Boolean {
    val chat = records.firstOrNull { it.kind == ModelUsageKind.CHAT } ?: return false
    val purpose = chat.purpose?.let { runCatching { TracePurpose.valueOf(it) }.getOrNull() }
    return purpose == TracePurpose.TOOL_PLANNER
}

/** Extra model rounds attached to [message] (e.g. a planner round that only called no_tools_needed). */
internal fun usageGroupsForMessage(
    message: MessageEntity,
    usageByRound: Map<String, List<ModelUsageRecord>>
): List<List<ModelUsageRecord>> =
    RelatedRoundIds.decode(message.relatedRoundIdsJson)
        .mapNotNull { roundId ->
            usageByRound[roundId]
                ?.filter { it.kind == ModelUsageKind.CHAT }
                ?.takeIf { it.isNotEmpty() }
        }
