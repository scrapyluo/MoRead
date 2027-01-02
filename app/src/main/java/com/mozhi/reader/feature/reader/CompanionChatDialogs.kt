package com.mozhi.reader.feature.reader

import com.mozhi.reader.ui.components.MoReadBottomSheet
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.widget.Toast
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.mozhi.reader.R
import com.mozhi.reader.core.database.entity.ConversationEntity
import com.mozhi.reader.core.database.entity.FavoriteConversationEntity
import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.favorites.FavoriteEvent
import com.mozhi.reader.feature.companion.FavoritesViewModel
import com.mozhi.reader.ui.components.blockSheetDrag
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompanionConversationSheet(
    conversations: List<ConversationEntity>,
    activeConversationId: Long?,
    isStreaming: Boolean,
    onDismiss: () -> Unit,
    onNewConversation: () -> Unit,
    onSelectConversation: (Long) -> Unit,
    onRenameConversation: (ConversationEntity) -> Unit,
    onDeleteConversation: (ConversationEntity) -> Unit,
    onOpenFavorite: (String) -> Unit = {},
    favoritesViewModel: FavoritesViewModel = hiltViewModel()
) {
    // 存 id 而非实体：系统文件选择器期间若发生配置变更，弹窗要能按 id 原样恢复并接住回传结果。
    var exportingId by rememberSaveable { mutableStateOf<Long?>(null) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var menuForId by remember { mutableStateOf<Long?>(null) }
    var actionConversation by remember { mutableStateOf<ConversationEntity?>(null) }
    var unfavoriteTarget by remember { mutableStateOf<FavoriteConversationEntity?>(null) }
    val favoritesState by favoritesViewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(favoritesViewModel) {
        favoritesViewModel.events.collect { event ->
            if (event is FavoriteEvent.Message) {
                Toast.makeText(context, event.text, Toast.LENGTH_SHORT).show()
            }
        }
    }
    MoReadBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "会话历史",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onNewConversation, enabled = !isStreaming) {
                    Text("新会话")
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    label = { Text("本地") }
                )
                FilterChip(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    label = { Text("收藏") }
                )
            }
            val formatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
            val conversationListState = rememberLazyListState()
            LazyColumn(
                state = conversationListState,
                modifier = Modifier
                    .blockSheetDrag(conversationListState)
                    .padding(bottom = 24.dp)
            ) {
                if (tab == 0) {
                    items(conversations, key = { it.id }) { conversation ->
                        val favorite = favoritesState.byConversation[conversation.id]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectConversation(conversation.id) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    conversation.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (conversation.id == activeConversationId) {
                                        FontWeight.Bold
                                    } else {
                                        FontWeight.Normal
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    formatter.format(Date(conversation.updatedAt)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { actionConversation = conversation }) {
                                Icon(
                                    if (favorite != null) Icons.Outlined.Star else Icons.Outlined.StarBorder,
                                    contentDescription = if (favorite != null) "已收藏" else "收藏",
                                    tint = if (favorite != null) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Box {
                                IconButton(onClick = { menuForId = conversation.id }) {
                                    Icon(
                                        Icons.Outlined.MoreVert,
                                        contentDescription = "更多",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                DropdownMenu(
                                    expanded = menuForId == conversation.id,
                                    onDismissRequest = { menuForId = null }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("导出") },
                                        onClick = {
                                            menuForId = null
                                            exportingId = conversation.id
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("重命名") },
                                        onClick = {
                                            menuForId = null
                                            onRenameConversation(conversation)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("删除") },
                                        onClick = {
                                            menuForId = null
                                            onDeleteConversation(conversation)
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    item(key = "favorites-toolbar") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (favoritesState.configured && favoritesState.hasToken) "远程收藏（按书籍分组）"
                                else "请先在 设置 → 云端仓库 配置私有仓库",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = favoritesViewModel::refresh,
                                enabled = !favoritesState.refreshing && favoritesState.configured && favoritesState.hasToken
                            ) {
                                Icon(Icons.Outlined.Refresh, contentDescription = "刷新收藏", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                    val favorites = favoritesState.favorites
                    if (favorites.isEmpty() && !favoritesState.refreshing) {
                        item(key = "favorites-empty") {
                            Text(
                                "还没有收藏的对话。点本地会话右侧的星标即可收藏。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        }
                    }
                    val groups = favorites.groupBy { it.bookKey ?: "__library__" }.toList()
                    groups.forEach { (bookKey, list) ->
                        item(key = "favorite-header-$bookKey") {
                            Text(
                                if (bookKey == "__library__") "书库伴读" else list.firstOrNull()?.bookTitle ?: "未关联书籍",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
                            )
                        }
                        items(list, key = { "favorite-${it.favoriteId}" }) { favorite ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenFavorite(favorite.favoriteId) }
                                    .padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        favorite.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val meta = buildString {
                                        append(favorite.personaName.ifBlank { "伴读" })
                                        append(" · ").append(favorite.messageCount).append(" 条")
                                        if (favorite.source == "official-markdown") append(" · 官方导出")
                                        if (favorite.syncState == FavoriteConversationEntity.STATE_FAILED) append(" · 同步失败")
                                        if (favorite.syncState == FavoriteConversationEntity.STATE_PENDING_UPLOAD) append(" · 待同步")
                                    }
                                    Text(
                                        meta,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Icon(
                                    Icons.Outlined.ChevronRight,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    conversations.firstOrNull { it.id == exportingId }?.let { conversation ->
        ConversationExportDialog(conversation, onDismiss = { exportingId = null })
    }
    actionConversation?.let { conversation ->
        val favorite = favoritesState.byConversation[conversation.id]
        FavoriteActionDialog(
            conversation = conversation,
            favorite = favorite,
            configured = favoritesState.configured && favoritesState.hasToken,
            onDismiss = { actionConversation = null },
            onFavorite = {
                favoritesViewModel.favorite(conversation.id)
                actionConversation = null
            },
            onUpdate = {
                favorite?.let { favoritesViewModel.update(it.favoriteId) }
                actionConversation = null
            },
            onRetry = {
                favorite?.let { favoritesViewModel.retry(it.favoriteId) }
                actionConversation = null
            },
            onUnfavorite = {
                actionConversation = null
                unfavoriteTarget = favorite
            },
            onOpenFavorite = {
                actionConversation = null
                favorite?.let { onOpenFavorite(it.favoriteId) }
            }
        )
    }
    unfavoriteTarget?.let { favorite ->
        AlertDialog(
            onDismissRequest = { unfavoriteTarget = null },
            title = { Text("取消收藏？") },
            text = { Text("确认后会删除私有仓库里的这条收藏快照，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    unfavoriteTarget = null
                    favoritesViewModel.unfavorite(favorite.favoriteId)
                }) { Text("取消收藏", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { unfavoriteTarget = null }) { Text("再想想") }
            }
        )
    }
}

@Composable
private fun FavoriteActionDialog(
    conversation: ConversationEntity,
    favorite: FavoriteConversationEntity?,
    configured: Boolean,
    onDismiss: () -> Unit,
    onFavorite: () -> Unit,
    onUpdate: () -> Unit,
    onRetry: () -> Unit,
    onUnfavorite: () -> Unit,
    onOpenFavorite: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (favorite == null) "收藏对话" else "已收藏") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    conversation.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (favorite == null) {
                    Text(
                        if (configured) "将把这条对话的完整快照上传到私有仓库，包含文字、思考过程、工具卡片、图片和附件。"
                        else "请先在 设置 → 云端仓库 配置私有仓库和 Token。",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    val status = when (favorite.syncState) {
                        FavoriteConversationEntity.STATE_PENDING_UPLOAD -> "正在同步到云端"
                        FavoriteConversationEntity.STATE_FAILED -> "上次同步失败：${favorite.lastError ?: "网络错误"}"
                        else -> "已同步到云端"
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall)
                    if (favorite.sourceUpdatedAt != null && favorite.sourceUpdatedAt < conversation.updatedAt) {
                        Text(
                            "本地会话有新的内容，可以更新收藏快照。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (favorite == null) {
                TextButton(onClick = onFavorite, enabled = configured) { Text("收藏") }
            } else {
                Row {
                    if (favorite.syncState == FavoriteConversationEntity.STATE_FAILED) {
                        TextButton(onClick = onRetry) { Text("重试") }
                    } else {
                        TextButton(onClick = onUpdate) { Text("更新收藏") }
                    }
                    TextButton(onClick = onOpenFavorite) { Text("查看") }
                }
            }
        },
        dismissButton = {
            if (favorite == null) {
                TextButton(onClick = onDismiss) { Text("取消") }
            } else {
                Row {
                    TextButton(onClick = onUnfavorite) {
                        Text("取消收藏", color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }
        }
    )
}

@Composable
internal fun RenameConversationDialog(
    conversationId: Long?,
    title: String,
    onTitleChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (Long, String) -> Unit
) {
    conversationId ?: return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("重命名会话") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = onTitleChange,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(conversationId, title) }, enabled = title.isNotBlank()) {
                Text("保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun DeleteConversationDialog(
    conversationId: Long?,
    title: String,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    conversationId ?: return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除会话？") },
        text = { Text("“$title”中的全部消息都会删除，此操作无法撤销。") },
        confirmButton = {
            TextButton(onClick = { onConfirm(conversationId) }) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun EditCompanionMessageDialog(
    message: MessageEntity?,
    text: String,
    onTextChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (MessageEntity, String) -> Unit
) {
    message ?: return
    // A bounded editor avoids AlertDialog's intrinsic text measurement competing with a
    // multiline text field. It also leaves a predictable scrollable area when the IME opens.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(0.9f), shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(if (message.role == "user") "编辑并重新发送" else "编辑 AI 消息", style = MaterialTheme.typography.headlineSmall)
                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    modifier = Modifier.fillMaxWidth().height(180.dp)
                )
                if (message.role == "user") {
                    Text(
                        "保存后会从这条消息重新生成，当前分支中它后面的内容会移除。需要保留时请先开分支。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    TextButton(onClick = { onConfirm(message, text) }, enabled = text.isNotBlank()) { Text("保存") }
                }
            }
        }
    }
}

@Composable
internal fun CompanionImagePreviewDialog(path: String?, onDismiss: () -> Unit) {
    path ?: return
    Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 720.dp)) {
        AsyncImage(
            model = File(path),
            contentDescription = "插图预览",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .clickable(onClick = onDismiss)
        )
        com.mozhi.reader.ui.components.ImageExportActions(path, Modifier.padding(horizontal = 12.dp))
        TextButton(onClick = onDismiss) { Text("关闭") }
        }
        }
    }
}
