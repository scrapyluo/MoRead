package com.mozhi.reader.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.core.diag.trace.TraceCallBody
import com.mozhi.reader.core.diag.trace.TraceCallEntry
import com.mozhi.reader.core.diag.trace.TraceCallMeta
import com.mozhi.reader.core.diag.trace.TraceSummary
import com.mozhi.reader.core.diag.trace.TraceUsageParser
import com.mozhi.reader.core.diag.trace.displayPurpose
import com.mozhi.reader.ui.components.FrostedSurface
import com.mozhi.reader.ui.components.MoReadSecondaryPage

@Composable
fun TraceCallsScreen(
    onBack: () -> Unit,
    viewModel: TraceCallsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    MoReadSecondaryPage(
        title = "会话 API 调用日志",
        onBack = onBack,
        subtitle = "点击调用查看完整请求体与响应体"
    ) {
        if (state.loading) {
            item {
                Text(
                    "正在读取会话追踪…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(4.dp)
                )
            }
            return@MoReadSecondaryPage
        }

        item {
            TraceCallsHeader(
                title = state.title,
                summary = state.summary,
                callCount = state.calls.size
            )
        }

        state.error?.let { error ->
            item {
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
                )
            }
        }

        items(state.calls.size, key = { state.calls[it].dirName }) { index ->
            val call = state.calls[index]
            TraceCallCard(
                index = index + 1,
                call = call,
                body = state.bodies[call.dirName],
                loadingBody = call.dirName in state.loadingBodies,
                onExpand = { viewModel.loadBody(call.dirName) }
            )
        }
    }
}

@Composable
private fun TraceCallsHeader(title: String, summary: TraceSummary?, callCount: Int) {
    FrostedSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            summary?.let { s ->
                Text(
                    "traceId: ${s.traceId}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    "调用 $callCount 次 · ${formatCallBytes(s.bytes)} · 缺失 usage ${s.usageMissingCalls} 次" +
                        if (s.incompleteCalls > 0) " · 不完整 ${s.incompleteCalls} 次" else "",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp)
                )
                Text(
                    "input ${s.usage.inputTokens ?: "—"} · output ${s.usage.outputTokens ?: "—"} · " +
                        "cached ${s.usage.cachedTokens ?: "—"} · reasoning ${s.usage.reasoningTokens ?: "—"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun TraceCallCard(
    index: Int,
    call: TraceCallEntry,
    body: TraceCallBody?,
    loadingBody: Boolean,
    onExpand: () -> Unit
) {
    var expanded by rememberSaveable(call.dirName) { mutableStateOf(false) }
    val meta = call.meta

    LaunchedEffect(expanded) {
        if (expanded && body == null) onExpand()
    }

    FrostedSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "#$index ${meta.displayPurpose().label}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        listOfNotNull(
                            meta.model,
                            meta.callSite,
                            meta.status.takeIf { it > 0 }?.let { "HTTP $it" }
                        ).joinToString(" · ").ifBlank { meta.url },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2
                    )
                }
                Text(if (expanded) "收起" else "展开", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }

            TraceCallSummary(meta)

            if (expanded) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 9.dp))
                TraceCallMetaBlock(meta)
                if (loadingBody) {
                    Text(
                        "正在读取完整请求/响应…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                } else {
                    body?.let { TraceCallBodies(it) }
                }
            }
        }
    }
}

@Composable
private fun TraceCallSummary(meta: TraceCallMeta) {
    val usage = TraceUsageParser.summarize(meta.usage)
    Row(
        modifier = Modifier.padding(top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(meta.durationMs?.let { "${it} ms" } ?: "—", style = MaterialTheme.typography.labelSmall)
        Text("TTFT ${meta.ttftMs?.let { "$it ms" } ?: "—"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("↑ ${formatCallBytes(meta.requestBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("↓ ${formatCallBytes(meta.responseBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(
        "input ${usage.inputTokens ?: "—"} · output ${usage.outputTokens ?: "—"} · " +
            "cached ${usage.cachedTokens ?: "—"} · reasoning ${usage.reasoningTokens ?: "—"}",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 2.dp)
    )
    val flags = buildList {
        if (meta.usageMissing) add("usage 缺失")
        if (meta.requestTruncated) add("请求截断")
        if (meta.responseTruncated) add("响应截断")
        if (meta.responseIncomplete) add("响应不完整")
        if (meta.error != null) add("错误")
    }
    if (flags.isNotEmpty()) {
        Text(
            flags.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun TraceCallMetaBlock(meta: TraceCallMeta) {
    val rows = buildList {
        meta.callSite?.let { add("调用入口" to it) }
        meta.roundId?.let { add("roundId" to it) }
        meta.responseId?.let { add("responseId" to it) }
        meta.providerRequestId?.let { add("providerRequestId" to it) }
        meta.finishReason?.let { add("finishReason" to it) }
        meta.error?.let { add("错误" to it) }
    }
    if (rows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        rows.forEach { (label, value) ->
            Text(
                "$label: $value",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TraceCallBodies(body: TraceCallBody) {
    Text(
        "请求体",
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
    )
    if (body.requestText == null) {
        Text("无请求体（一次性/二进制请求体未记录）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else {
        SelectionContainer {
            Text(
                body.requestText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    Text(
        "响应体" + when {
            body.responseFileName?.endsWith(".sse", ignoreCase = true) == true -> "（SSE 原文）"
            body.responseFileName?.endsWith(".json", ignoreCase = true) == true -> "（JSON）"
            else -> ""
        },
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
    )
    if (body.responseText == null) {
        Text(
            "无响应体（未完成或网络失败）",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        SelectionContainer {
            Text(
                body.responseText,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

private fun formatCallBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1024f / 1024f)
    bytes >= 1024 -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024f)
    else -> "$bytes B"
}
