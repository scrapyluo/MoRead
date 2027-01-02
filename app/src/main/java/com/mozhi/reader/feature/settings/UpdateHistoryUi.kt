package com.mozhi.reader.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.BuildConfig
import com.mozhi.reader.core.update.ReleaseHistoryEntry
import com.mozhi.reader.core.update.compareVersionNames
import com.mozhi.reader.feature.reader.AiMarkdown
import com.mozhi.reader.ui.components.MoReadSecondaryPage
import com.mozhi.reader.ui.components.MoReadSection

/**
 * 更新历史：列出更新源 feed 里的全部版本及各自的更新说明/使用说明（Markdown 渲染）。
 * 数据来自与「检查更新」相同的 feed，进入页面时强制刷新；离线时展示上次缓存。
 */
@Composable
fun UpdateHistoryScreen(
    onBack: () -> Unit,
    viewModel: AppUpdateViewModel = hiltViewModel()
) {
    val state by viewModel.history.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.loadHistory() }
    MoReadSecondaryPage(title = "更新历史", onBack = onBack) {
        val entries = state.entries
        when {
            entries == null && state.loading -> item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator()
                }
            }
            entries == null -> item {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        state.error ?: "加载更新历史失败",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(onClick = viewModel::loadHistory) { Text("重试") }
                }
            }
            entries.isEmpty() -> item {
                Text(
                    "暂无更新记录",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
            else -> {
                if (state.error != null) {
                    item(key = "history-stale") {
                        Text(
                            "当前显示的是缓存记录，刷新失败：${state.error}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                items(entries, key = { it.tag }) { entry ->
                    UpdateHistoryCard(
                        entry = entry,
                        current = compareVersionNames(entry.tag, BuildConfig.VERSION_NAME) == 0
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdateHistoryCard(entry: ReleaseHistoryEntry, current: Boolean) {
    MoReadSection {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    entry.tag,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f)
                )
                if (current) {
                    Text(
                        "当前版本",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            val subtitle = listOfNotNull(
                entry.title.takeIf { it.isNotBlank() && it != entry.tag },
                formatHistoryDate(entry.publishedAt)
            ).joinToString(" · ")
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (entry.notes.isNotBlank()) {
                AiMarkdown(entry.notes, Modifier.fillMaxWidth())
            }
        }
    }
}

/** 更新源的 published_at 是 ISO-8601（如 2027-01-02T08:30:21Z），只取日期展示。 */
internal fun formatHistoryDate(publishedAt: String): String? {
    val date = publishedAt.trim().take(10)
    return date.takeIf { it.matches(Regex("\\d{4}-\\d{2}-\\d{2}")) }
}
