package com.mozhi.reader.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.ui.components.MoReadSecondaryPage

/**
 * 云端仓库设置：收藏对话与未来的云端书籍共用的 GitHub 私有仓库连接。
 */
@Composable
fun CloudRepoSettingsScreen(
    onBack: () -> Unit,
    viewModel: CloudRepoSettingsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var owner by remember(state.settings) { mutableStateOf(state.settings.owner) }
    var repo by remember(state.settings) { mutableStateOf(state.settings.repo) }
    var branch by remember(state.settings) { mutableStateOf(state.settings.branch) }
    var rootDir by remember(state.settings) { mutableStateOf(state.settings.rootDir) }
    var token by remember { mutableStateOf("") }

    MoReadSecondaryPage(
        title = "云端仓库",
        onBack = onBack,
        subtitle = "收藏对话与未来云端书籍共用的私有 GitHub 仓库"
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "请准备一个专用私有仓库（不要放项目代码），并创建仅授权该仓库 Contents 读写的细粒度 Token。仓库需要已有初始提交和目标分支。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = owner,
                    onValueChange = { owner = it },
                    label = { Text("owner") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = repo,
                    onValueChange = { repo = it },
                    label = { Text("repo") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = branch,
                    onValueChange = { branch = it },
                    label = { Text("branch（留空用 main）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = rootDir,
                    onValueChange = { rootDir = it },
                    label = { Text("仓库数据根目录") },
                    supportingText = { Text("收藏写入 <根目录>/favorites/；未来书籍写入 <根目录>/books/") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(if (state.settings.hasToken) "Token（已保存；留空不修改）" else "Token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                state.status?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                state.result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                state.error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = { viewModel.saveAndTest(owner, repo, branch, rootDir, token) },
                        enabled = owner.isNotBlank() && repo.isNotBlank() && !state.working
                    ) { Text("保存并测试") }
                    TextButton(
                        onClick = { viewModel.save(owner, repo, branch, rootDir, token) },
                        enabled = owner.isNotBlank() && repo.isNotBlank() && !state.working
                    ) { Text("保存") }
                    TextButton(
                        onClick = { viewModel.clearToken() },
                        enabled = state.settings.hasToken && !state.working
                    ) {
                        Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("清除 Token")
                    }
                }
                Text(
                    "收藏的完整快照会包含书名、对话文字、工具过程、图片和附件，只应放在私有仓库。Token 保存在本机加密存储中，不会进入日志。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
