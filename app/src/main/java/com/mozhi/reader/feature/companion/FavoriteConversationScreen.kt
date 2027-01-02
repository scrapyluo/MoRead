package com.mozhi.reader.feature.companion

import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.core.database.entity.PersonaChatAppearance
import com.mozhi.reader.core.database.entity.PersonaChatAppearanceCodec
import com.mozhi.reader.core.favorites.FavoriteEvent
import com.mozhi.reader.feature.reader.ChatEntry
import com.mozhi.reader.feature.reader.CompanionChartCard
import com.mozhi.reader.feature.reader.CompanionChatBubble
import com.mozhi.reader.feature.reader.CompanionChatMessageList
import com.mozhi.reader.feature.reader.CompanionDocumentCard
import com.mozhi.reader.feature.reader.CompanionImagePreviewDialog
import com.mozhi.reader.feature.reader.CompanionMediaBubble
import com.mozhi.reader.feature.reader.CompanionProcessCard
import com.mozhi.reader.feature.reader.buildCompanionChatEntries
import com.mozhi.reader.feature.reader.buildCompanionTimeline
import com.mozhi.reader.feature.reader.companionChatPalette
import com.mozhi.reader.feature.reader.rememberCompanionChatScrollState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoriteConversationScreen(
    favoriteId: String,
    onBack: () -> Unit,
    viewModel: FavoriteConversationViewModel = hiltViewModel(),
    favoritesViewModel: FavoritesViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val favoritesState by favoritesViewModel.uiState.collectAsStateWithLifecycle()
    val entity = favoritesState.favorites.firstOrNull { it.favoriteId == favoriteId }
    val context = LocalContext.current
    var previewImagePath by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var unfavoriteRequested by remember { mutableStateOf(false) }

    LaunchedEffect(favoriteId) { viewModel.load(favoriteId) }
    LaunchedEffect(favoritesViewModel) {
        favoritesViewModel.events.collect { event ->
            if (event is FavoriteEvent.Message) {
                Toast.makeText(context, event.text, Toast.LENGTH_SHORT).show()
            }
        }
    }
    LaunchedEffect(unfavoriteRequested, entity) {
        if (unfavoriteRequested && entity == null) onBack()
    }

    val entries = remember(state.messages) {
        if (state.messages.isEmpty()) emptyList()
        else buildCompanionChatEntries(
            timeline = buildCompanionTimeline(state.messages),
            liveSteps = emptyList(),
            liveReasoning = null,
            streamingText = null,
            isStreaming = false,
            toolStatus = null,
            thinkingLabel = "思考中",
            error = null,
            greeting = null,
            embeddingProgress = null,
            sceneQuote = "",
            multiBubble = true
        ).filterNot { it is ChatEntry.Scene }
    }
    val scrollState = rememberCompanionChatScrollState(
        sessionKey = "favorite-$favoriteId",
        entries = entries,
        isLoadingMessages = state.loading
    )
    val palette = companionChatPalette()
    val appearance = remember(state.snapshot?.conversation?.persona?.appearanceJson) {
        PersonaChatAppearanceCodec.decode(state.snapshot?.conversation?.persona?.appearanceJson)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = state.snapshot?.conversation?.title ?: entity?.title ?: "收藏对话",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val subtitle = buildString {
                            val book = state.snapshot?.conversation?.book?.title
                            if (!book.isNullOrBlank()) append("《").append(book).append("》 · ")
                            append(state.personaName)
                            append(" · 只读收藏")
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    if (entity?.sourceConversationId != null) {
                        IconButton(onClick = { favoritesViewModel.update(favoriteId) }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "更新收藏")
                        }
                    }
                    IconButton(onClick = { confirmDelete = true }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "取消收藏")
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when {
                state.loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                state.error != null -> Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(state.error ?: "加载失败", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { viewModel.load(favoriteId) }) { Text("重试") }
                }
                else -> CompanionChatMessageList(
                    entries = entries,
                    scrollState = scrollState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp)
                ) { entry ->
                    when (entry) {
                        is ChatEntry.Process -> CompanionProcessCard(
                            steps = entry.steps,
                            reasoning = entry.reasoning,
                            palette = palette,
                            isLive = false,
                            stateKey = entry.key
                        )
                        is ChatEntry.Bubble -> CompanionChatBubble(
                            entry = entry,
                            palette = palette,
                            personaName = state.personaName,
                            personaAvatarPath = state.personaAvatarPath,
                            appearance = appearance,
                            readOnlyActions = true,
                            onSpeak = null
                        )
                        is ChatEntry.Media -> CompanionMediaBubble(
                            result = entry.result,
                            palette = palette,
                            onOpenImage = { path, _ -> previewImagePath = path },
                            onPlayAudio = {}
                        )
                        is ChatEntry.Chart -> CompanionChartCard(entry.spec, palette)
                        is ChatEntry.Document -> CompanionDocumentCard(entry.spec, palette)
                        else -> Unit
                    }
                }
            }
        }
    }
    CompanionImagePreviewDialog(previewImagePath, onDismiss = { previewImagePath = null })
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("取消收藏？") },
            text = { Text("确认后会删除私有仓库里的这条收藏快照，无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    unfavoriteRequested = true
                    favoritesViewModel.unfavorite(favoriteId)
                }) { Text("取消收藏", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("再想想") }
            }
        )
    }
}
