package com.mozhi.reader.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mozhi.reader.R
import com.mozhi.reader.ai.provider.ModelPriceLookup
import com.mozhi.reader.core.datastore.UsageDisplayContext
import com.mozhi.reader.core.datastore.UsageDisplaySettings
import com.mozhi.reader.core.datastore.UsageFieldSelection
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecord
import com.mozhi.reader.feature.settings.usageCostText
import com.mozhi.reader.feature.settings.usageMainLineShowsPurpose
import com.mozhi.reader.feature.settings.usageModelLabel
import com.mozhi.reader.feature.settings.usagePurposeLabel
import com.mozhi.reader.feature.settings.usageTokenSummary

internal val LocalUsageDisplaySettings = staticCompositionLocalOf { UsageDisplaySettings() }
internal val LocalUsagePriceLookup = staticCompositionLocalOf<ModelPriceLookup?> { null }
internal val LocalUsageCurrency = staticCompositionLocalOf { "USD" }

/**
 * One per-round usage line controlled by the per-context field selection: model / estimated cost
 * / token details. [nested] holds model calls made inside the round (embedding / rerank) and is
 * rendered as compact secondary lines. [related] holds extra rounds attached to the message
 * (e.g. a planner round that ended with no_tools_needed and persisted no message of its own).
 */
@Composable
internal fun UsageLine(
    records: List<ModelUsageRecord>,
    context: UsageDisplayContext,
    modifier: Modifier = Modifier,
    nested: List<ModelUsageRecord> = emptyList(),
    related: List<List<ModelUsageRecord>> = emptyList()
) {
    if (records.isEmpty() && nested.isEmpty() && related.isEmpty()) return
    val selection = LocalUsageDisplaySettings.current.selectionFor(context)
    val lookup = LocalUsagePriceLookup.current
    val currency = LocalUsageCurrency.current
    val mainPrefix = if (usageMainLineShowsPurpose(records)) {
        val first = records.first { it.kind == ModelUsageKind.CHAT }
        "${usagePurposeLabel(first)} · "
    } else {
        ""
    }
    val main = records.takeIf { it.isNotEmpty() }?.let {
        usageLineText(it, selection, lookup, currency, prefix = mainPrefix)
    }
    val nestedLines = nested.mapNotNull { record ->
        usageLineText(
            records = listOf(record),
            selection = selection,
            lookup = lookup,
            currency = currency,
            prefix = when (record.kind) {
                ModelUsageKind.EMBEDDING -> stringResource(R.string.usage_label_vector_prefix)
                ModelUsageKind.RERANK -> stringResource(R.string.usage_label_rerank_prefix)
                else -> ""
            }
        )
    }
    val relatedLines = related.mapNotNull { group ->
        val first = group.firstOrNull() ?: return@mapNotNull null
        usageLineText(
            records = group,
            selection = selection,
            lookup = lookup,
            currency = currency,
            prefix = "${usagePurposeLabel(first)} · "
        )
    }
    if (main == null && nestedLines.isEmpty() && relatedLines.isEmpty()) return
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        main?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        nestedLines.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        relatedLines.forEach {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun usageLineText(
    records: List<ModelUsageRecord>,
    selection: UsageFieldSelection,
    lookup: ModelPriceLookup?,
    currency: String,
    prefix: String = ""
): String? {
    val parts = mutableListOf<String>()
    if (selection.model) {
        val models = records.map(::usageModelLabel).filter { it.isNotBlank() }.distinct()
        if (models.isNotEmpty()) {
            parts += stringResource(R.string.usage_label_model_prefix, models.joinToString("、"))
        }
    }
    if (selection.cost) {
        usageCostText(records, lookup, currency)?.let { parts += it }
    }
    if (selection.tokens) {
        usageTokenSummary(records)?.let { parts += it }
    }
    if (records.any { it.usageMissing }) parts += stringResource(R.string.usage_label_usage_missing)
    if (records.any { it.incomplete }) parts += stringResource(R.string.usage_label_incomplete)
    if (parts.isEmpty()) return null
    return prefix + parts.joinToString(" · ")
}
