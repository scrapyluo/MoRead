package com.mozhi.reader.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.R
import com.mozhi.reader.core.usage.ModelUsageKind
import com.mozhi.reader.core.usage.ModelUsageRecord
import com.mozhi.reader.ui.components.FrostedSurface
import com.mozhi.reader.ui.components.MoReadBackdrop
import com.mozhi.reader.ui.components.MoReadSegmented
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 设置 → 模型用量：每次模型调用的模型、token 明细、估算花费与提示词预览。 */
@Composable
fun UsageLogScreen(
    onBack: () -> Unit,
    viewModel: UsageLogViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var confirmClear by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("ALL") }
    val filtered = remember(state.items, filter) {
        when (filter) {
            "CHAT" -> state.items.filter { it.record.kind == ModelUsageKind.CHAT }
            "EMBEDDING" -> state.items.filter { it.record.kind == ModelUsageKind.EMBEDDING }
            "RERANK" -> state.items.filter { it.record.kind == ModelUsageKind.RERANK }
            else -> state.items
        }
    }

    MoReadBackdrop {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = stringResource(R.string.usage_log_back)
                    )
                }
                Text(
                    stringResource(R.string.usage_log_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                if (state.items.isNotEmpty()) {
                    IconButton(onClick = { confirmClear = true }) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = stringResource(R.string.usage_log_clear_cd)
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item {
                    FrostedSurface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.usage_log_record_switch),
                                    style = MaterialTheme.typography.bodyLarge
                                )
                                Text(
                                    stringResource(R.string.usage_log_record_summary),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = state.enabled, onCheckedChange = viewModel::setEnabled)
                        }
                    }
                }

                item {
                    val filterLabels = mapOf(
                        "ALL" to stringResource(R.string.usage_log_filter_all),
                        "CHAT" to stringResource(R.string.usage_log_filter_chat),
                        "EMBEDDING" to stringResource(R.string.usage_purpose_embedding),
                        "RERANK" to stringResource(R.string.usage_purpose_rerank)
                    )
                    MoReadSegmented(
                        options = listOf("ALL", "CHAT", "EMBEDDING", "RERANK"),
                        selected = filter,
                        onSelect = { filter = it },
                        label = { filterLabels.getValue(it) }
                    )
                }

                if (filtered.isEmpty()) {
                    item {
                        Text(
                            text = stringResource(
                                if (state.enabled) R.string.usage_log_empty_enabled
                                else R.string.usage_log_empty_disabled
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp)
                        )
                    }
                } else {
                    item {
                        Text(
                            stringResource(R.string.usage_log_list_summary, filtered.size),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                    items(filtered, key = { it.record.id }) { item ->
                        UsageLogCard(item, state.currency)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.usage_log_clear_title)) },
            text = { Text(stringResource(R.string.usage_log_clear_message, state.items.size)) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.clear()
                    confirmClear = false
                }) { Text(stringResource(R.string.usage_log_clear_confirm), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.usage_log_cancel))
                }
            }
        )
    }
}

@Composable
private fun UsageLogCard(item: UsageLogItem, currency: String) {
    val record = item.record
    var expanded by rememberSaveable(record.id) { mutableStateOf(false) }
    val costText = usageCostTextFor(record, item.estimatedCost, currency)
    val tokenText = usageTokenSummary(listOf(record))
    val timeText = remember(record.createdAt) {
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(record.createdAt))
    }
    val notReturned = stringResource(R.string.usage_log_not_returned)

    FrostedSurface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    timeText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    usagePurposeLabel(record),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.weight(1f))
                if (record.streaming) {
                    Text(
                        stringResource(R.string.usage_log_streaming),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                usageModelLabel(record).ifBlank { stringResource(R.string.usage_log_unknown_model) },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            val summary = listOfNotNull(costText, tokenText).joinToString(" · ")
            if (summary.isNotBlank()) {
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (record.usageMissing) {
                Text(
                    stringResource(R.string.usage_log_usage_missing),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (record.incomplete) {
                Text(
                    stringResource(R.string.usage_log_incomplete),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            promptPreviewText(record)?.let { preview ->
                Text(
                    preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) Int.MAX_VALUE else 2
                )
            }
            if (expanded) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                DetailLine(
                    stringResource(R.string.usage_log_provider),
                    listOf(record.providerName, record.adapter, record.dialect)
                        .filter { it.isNotBlank() }.joinToString(" · ")
                )
                DetailLine(
                    stringResource(R.string.usage_log_input_tokens),
                    record.inputTokens?.let(::formatUsageCount) ?: notReturned
                )
                DetailLine(
                    stringResource(R.string.usage_log_output_tokens),
                    record.outputTokens?.let(::formatUsageCount) ?: notReturned
                )
                DetailLine(
                    stringResource(R.string.usage_log_cache_read_tokens),
                    record.cacheReadTokens?.let(::formatUsageCount) ?: notReturned
                )
                DetailLine(
                    stringResource(R.string.usage_log_cache_write_tokens),
                    if (record.cacheWriteTokens == null) {
                        notReturned
                    } else {
                        val short = record.cacheWriteShortTokens?.let(::formatUsageCount) ?: "—"
                        val long = record.cacheWriteLongTokens?.let(::formatUsageCount) ?: "—"
                        stringResource(R.string.usage_log_cache_write_split, short, long)
                    }
                )
                DetailLine(
                    stringResource(R.string.usage_log_reasoning_tokens),
                    record.reasoningTokens?.let(::formatUsageCount) ?: notReturned
                )
                DetailLine(
                    stringResource(R.string.usage_log_total_tokens),
                    record.totalTokens?.let(::formatUsageCount) ?: notReturned
                )
                DetailLine(stringResource(R.string.usage_log_estimated_cost), costText ?: "—")
                val speed = record.outputTokens
                    ?.takeIf { it > 0 && (record.durationMs ?: 0) > 0 }
                    ?.let { String.format(Locale.US, "%.1f tok/s", it * 1000.0 / record.durationMs!!) }
                DetailLine(
                    stringResource(R.string.usage_log_duration),
                    listOfNotNull(
                        record.durationMs?.let { "${it} ms" },
                        record.ttftMs?.let { stringResource(R.string.usage_log_first_token, it.toInt()) },
                        speed
                    ).joinToString(" · ").ifBlank { "—" }
                )
                record.finishReason?.let { DetailLine(stringResource(R.string.usage_log_finish_reason), it) }
                record.responseId?.let { DetailLine(stringResource(R.string.usage_log_response_id), it) }
                record.requestId?.let { DetailLine(stringResource(R.string.usage_log_request_id), it) }
                record.callSite?.let { DetailLine(stringResource(R.string.usage_log_call_site), it) }
                record.requestParamsJson?.let { DetailLine(stringResource(R.string.usage_log_request_params), it) }
                record.error?.let { DetailLine(stringResource(R.string.usage_log_error), it) }
                record.rawUsageJson?.let { raw ->
                    Text(
                        stringResource(R.string.usage_log_raw_usage),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                    Text(
                        raw,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(92.dp)
        )
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun promptPreviewText(record: ModelUsageRecord): String? {
    val preview = record.promptPreview?.takeIf { it.isNotBlank() } ?: return null
    val system = record.systemPromptChars ?: 0
    val user = record.userPromptChars ?: 0
    return stringResource(
        R.string.usage_log_prompt_note,
        preview,
        formatUsageCount((system + user).toLong()),
        system,
        user
    )
}
