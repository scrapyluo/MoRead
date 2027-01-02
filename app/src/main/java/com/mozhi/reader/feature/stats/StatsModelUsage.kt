package com.mozhi.reader.feature.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mozhi.reader.R
import com.mozhi.reader.ai.provider.formatCostAmount
import com.mozhi.reader.core.usage.UsageBreakdown
import com.mozhi.reader.feature.settings.formatUsageCount
import java.util.Locale

@Composable
internal fun StatsModelUsage(state: StatsUiState) {
    val usage = state.modelUsage
    val none = stringResource(R.string.stats_model_usage_none)
    StatsCard(
        title = stringResource(R.string.stats_model_usage_title),
        subtitle = stringResource(R.string.stats_model_usage_subtitle)
    ) {
        if (usage.isEmpty) {
            StatsEmpty(stringResource(R.string.stats_model_usage_empty))
            Text(
                stringResource(R.string.stats_model_usage_empty_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@StatsCard
        }
        val totalTokens = usage.totalTokenCount
        val costText = when {
            !usage.totalTokens.hasUsage -> none
            usage.estimatedCost != null -> formatCostAmount(usage.estimatedCost, state.currency)
            else -> stringResource(R.string.usage_label_price_missing)
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ModelUsageMetric(formatUsageCount(usage.totalCalls.toLong()), stringResource(R.string.stats_model_usage_calls), Modifier.weight(1f))
                ModelUsageMetric(totalTokens?.let(::formatUsageCount) ?: none, stringResource(R.string.stats_model_usage_tokens), Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ModelUsageMetric(usage.cacheHitRate?.let(::formatHitRate) ?: none, stringResource(R.string.stats_model_usage_cache_hit), Modifier.weight(1f))
                ModelUsageMetric(costText, stringResource(R.string.stats_model_usage_cost), Modifier.weight(1f))
            }
        }
        val maximum = usage.models.maxOfOrNull { it.totalTokenCount ?: 0L }?.coerceAtLeast(1L) ?: 1L
        usage.models.forEach { stat ->
            ModelUsageRow(stat, maximum, state.currency, none)
        }
        if (usage.usageMissingCalls > 0) {
            Text(
                stringResource(R.string.stats_model_usage_missing_usage, usage.usageMissingCalls),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        Text(
            stringResource(R.string.stats_model_usage_footnote),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ModelUsageRow(stat: ModelUsageStat, maximum: Long, currency: String, none: String) {
    val modelName = stat.modelName.ifBlank { stringResource(R.string.usage_log_unknown_model) }
    val subtitle = if (stat.providerName.isBlank()) {
        stringResource(R.string.stats_model_usage_calls_count, stat.calls)
    } else {
        stringResource(R.string.stats_model_usage_provider_calls, stat.providerName, stat.calls)
    }
    val hit = stat.cacheHitRate?.let { stringResource(R.string.stats_model_usage_hit_rate, formatHitRate(it)) }
    val tokenSummary = tokenSummary(stat.tokens)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                modelName,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            stat.estimatedCost?.let {
                Text(
                    formatCostAmount(it, currency),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            listOfNotNull(subtitle, hit).joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainer)) {
            val ratio = ((stat.totalTokenCount ?: 0L).toFloat() / maximum).coerceIn(.01f, 1f)
            Box(Modifier.fillMaxWidth(ratio).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        }
        Text(
            tokenSummary ?: none,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (stat.usageMissingCalls > 0) {
            Text(
                stringResource(R.string.stats_model_usage_missing_usage, stat.usageMissingCalls),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun ModelUsageMetric(value: String, label: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Only lists buckets the provider actually reported with a positive count. */
@Composable
private fun tokenSummary(tokens: UsageBreakdown): String? {
    val parts = mutableListOf<String>()
    tokens.inputTokens?.takeIf { it > 0 }?.let { parts += stringResource(R.string.usage_token_input, formatUsageCount(it)) }
    tokens.outputTokens?.takeIf { it > 0 }?.let { parts += stringResource(R.string.usage_token_output, formatUsageCount(it)) }
    tokens.cacheReadTokens?.takeIf { it > 0 }?.let { parts += stringResource(R.string.usage_token_cache_read, formatUsageCount(it)) }
    tokens.cacheWriteTokens?.takeIf { it > 0 }?.let { parts += stringResource(R.string.stats_model_usage_token_cache_write, formatUsageCount(it)) }
    tokens.reasoningTokens?.takeIf { it > 0 }?.let { parts += stringResource(R.string.usage_token_reasoning, formatUsageCount(it)) }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun formatHitRate(rate: Double): String {
    val percent = rate * 100
    return if (percent >= 10) String.format(Locale.ROOT, "%.0f%%", percent)
    else String.format(Locale.ROOT, "%.1f%%", percent)
}
