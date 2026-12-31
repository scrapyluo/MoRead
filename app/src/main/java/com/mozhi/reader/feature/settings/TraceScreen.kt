package com.mozhi.reader.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.core.diag.trace.GitHubTraceSettings
import com.mozhi.reader.core.diag.trace.TracePurpose
import com.mozhi.reader.ui.components.FrostedSurface
import com.mozhi.reader.ui.components.MoReadRow
import com.mozhi.reader.ui.components.MoReadSecondaryPage
import com.mozhi.reader.ui.components.MoReadSection
import com.mozhi.reader.ui.components.MoReadSwitchRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun TraceScreen(
    onBack: () -> Unit,
    viewModel: TraceViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var selected by remember { mutableStateOf<TraceItem?>(null) }
    var showGitHub by remember { mutableStateOf(false) }

    MoReadSecondaryPage(
        title = "会话追踪",
        onBack = onBack,
        subtitle = "完整记录一次会话的请求与响应，加密后上传私有仓库"
    ) {
        item {
            MoReadSection(
                title = "采集",
                icon = Icons.Outlined.Storage,
                footer = "开启后会保存完整请求、工具结果和流式响应，只存在本机；选中的会话需要你输入口令后才会加密上传。内容可能包含书籍正文、笔记和角色设定。"
            ) {
                MoReadSwitchRow(
                    title = "完整记录会话调用",
                    subtitle = if (state.enabled) "正在记录；关闭再开启会开始新的片段" else "默认关闭；旧日志无法补录",
                    checked = state.enabled,
                    onCheckedChange = viewModel::setEnabled
                )
                HorizontalDivider()
                MoReadRow(
                    title = "GitHub 上传设置",
                    subtitle = if (state.settings.configured) {
                        "${state.settings.owner}/${state.settings.repo} · ${state.settings.effectiveBranch} · ${if (state.hasToken) "已保存 Token" else "未保存 Token"}"
                    } else {
                        "未配置；只允许上传到专用私有仓库"
                    },
                    icon = Icons.Outlined.CloudUpload,
                    onClick = { showGitHub = true }
                )
            }
        }

        state.status?.let { message ->
            item { MessageCard(message, isError = false) }
        }
        state.result?.let { message ->
            item { MessageCard(message, isError = false) }
        }
        state.error?.let { message ->
            item { MessageCard(message, isError = true) }
        }

        item {
            Text(
                text = if (state.loading) "正在读取本地追踪…" else "已记录的会话（${state.traces.size}）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 6.dp, bottom = 2.dp)
            )
        }

        if (!state.loading && state.traces.isEmpty()) {
            item {
                Text(
                    text = if (state.enabled) "还没有记录。发一条 AI 消息后再回来。" else "开启「完整记录会话调用」后，新的 AI 调用会出现在这里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp)
                )
            }
        }

        items(state.traces.size, key = { state.traces[it].summary.traceId }) { index ->
            val item = state.traces[index]
            TraceCard(item, onClick = { selected = item })
        }
    }

    selected?.let { item ->
        TraceDetailDialog(
            item = item,
            state = state,
            onDismiss = { selected = null },
            onUpload = { passphrase -> viewModel.upload(item, passphrase) },
            onExport = { passphrase, uri -> viewModel.exportEncrypted(item, passphrase, uri) },
            onDelete = {
                viewModel.delete(item)
                selected = null
            }
        )
    }

    if (showGitHub) {
        GitHubSettingsDialog(
            state = state,
            onDismiss = { showGitHub = false },
            onSave = { settings, token ->
                viewModel.saveGitHub(settings, token)
                showGitHub = false
            },
            onTest = { settings, token -> viewModel.saveAndTestGitHub(settings, token) },
            onClearToken = viewModel::clearGitHubToken
        )
    }
}

@Composable
private fun MessageCard(message: String, isError: Boolean) {
    FrostedSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun TraceCard(item: TraceItem, onClick: () -> Unit) {
    val summary = item.summary
    FrostedSurface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatTime(summary.lastCallAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(
                modifier = Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("${summary.callCount} 次调用", style = MaterialTheme.typography.labelSmall)
                Text(formatTraceBytes(summary.bytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (summary.usageMissingCalls > 0) {
                    Text("${summary.usageMissingCalls} 缺 usage", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                if (summary.incompleteCalls > 0) {
                    Text("${summary.incompleteCalls} 不完整", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = when {
                        summary.uploadedPath != null -> "已上传"
                        summary.captureComplete -> "已结束"
                        else -> "记录中/快照"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (summary.uploadedPath != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (summary.purposes.isNotEmpty()) {
                Text(
                    text = summary.purposes.entries.joinToString(" · ") { "${it.key.label} ${it.value}" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

@Composable
private fun TraceDetailDialog(
    item: TraceItem,
    state: TraceUiState,
    onDismiss: () -> Unit,
    onUpload: (String) -> Unit,
    onExport: (String, android.net.Uri) -> Unit,
    onDelete: () -> Unit
) {
    // 口令不放进 rememberSaveable：避免配置变更/进程恢复时被系统 Bundle 持久化。
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }
    val summary = item.summary
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri -> if (uri != null) onExport(passphrase, uri) }
    val canSubmit = passphrase.length >= 8 && passphrase == confirm && !state.working

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("上传会话追踪") },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(item.title, style = MaterialTheme.typography.titleSmall)
                Text(
                    "traceId: ${summary.traceId}",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "调用 ${summary.callCount} 次 · ${formatTraceBytes(summary.bytes)} · 缺失 usage ${summary.usageMissingCalls} 次",
                    style = MaterialTheme.typography.bodySmall
                )
                summary.uploadedPath?.let { path ->
                    Text(
                        "上次上传：$path",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    "input ${summary.usage.inputTokens ?: "—"} · output ${summary.usage.outputTokens ?: "—"} · " +
                        "cached ${summary.usage.cachedTokens ?: "—"} · reasoning ${summary.usage.reasoningTokens ?: "—"}",
                    style = MaterialTheme.typography.bodySmall
                )
                if (summary.redactions > 0) {
                    Text(
                        "已移除 ${summary.redactions} 处疑似密钥",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    "整包会用你的口令加密后上传。内容可能包含书籍正文、笔记和角色设定；口令不会保存、不会上传，忘记后只能从本机重新加密。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("加密口令（至少 8 位，建议 12 位以上）") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = confirm,
                    onValueChange = { confirm = it },
                    label = { Text("再输入一次口令") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    isError = confirm.isNotEmpty() && passphrase != confirm,
                    modifier = Modifier.fillMaxWidth()
                )
                state.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                state.result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("删除本地记录", color = MaterialTheme.colorScheme.error)
                    }
                }
                Text(
                    "上传前请确认已配置专用私有仓库；公开仓库会被拒绝。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    onClick = { launcher.launch("${summary.traceId}.enc") },
                    enabled = canSubmit
                ) { Text("保存加密包") }
                TextButton(
                    onClick = { onUpload(passphrase) },
                    enabled = canSubmit && state.settings.configured && state.hasToken
                ) { Text("上传到 GitHub") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("删除本地追踪") },
            text = { Text("将删除这个会话片段的完整请求和响应，且不可恢复。已上传的密文不受影响。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun GitHubSettingsDialog(
    state: TraceUiState,
    onDismiss: () -> Unit,
    onSave: (GitHubTraceSettings, String) -> Unit,
    onTest: (GitHubTraceSettings, String) -> Unit,
    onClearToken: () -> Unit
) {
    var owner by remember { mutableStateOf(state.settings.owner) }
    var repo by remember { mutableStateOf(state.settings.repo) }
    var branch by remember { mutableStateOf(state.settings.branch) }
    var prefix by remember { mutableStateOf(state.settings.pathPrefix) }
    var token by remember { mutableStateOf("") }

    fun settings() = GitHubTraceSettings(owner, repo, branch, prefix)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("GitHub 上传设置") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).heightIn(max = 520.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "请新建一个专用私有仓库（不要放项目代码），并创建仅授权该仓库 Contents 读写的细粒度 Token。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(owner, { owner = it }, label = { Text("owner") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(repo, { repo = it }, label = { Text("repo") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(branch, { branch = it }, label = { Text("branch（留空用默认分支）") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(prefix, { prefix = it }, label = { Text("路径前缀") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(if (state.hasToken) "Token（已保存；留空不修改）" else "Token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                state.status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
                state.result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Row {
                    TextButton(onClick = onClearToken, enabled = state.hasToken && !state.working) {
                        Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(16.dp))
                        Text("清除 Token")
                    }
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(
                    onClick = { onTest(settings(), token) },
                    enabled = owner.isNotBlank() && repo.isNotBlank() && !state.working
                ) { Text("保存并测试") }
                TextButton(
                    onClick = { onSave(settings(), token) },
                    enabled = owner.isNotBlank() && repo.isNotBlank() && !state.working
                ) { Text("保存") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

private fun formatTime(timestamp: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(timestamp))

private fun formatTraceBytes(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> String.format(Locale.ROOT, "%.1f MB", bytes / 1024f / 1024f)
    bytes >= 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024f)
    else -> "$bytes B"
}
