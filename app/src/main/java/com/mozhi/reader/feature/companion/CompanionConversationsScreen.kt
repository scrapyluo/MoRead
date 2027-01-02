package com.mozhi.reader.feature.companion

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mozhi.reader.R
import com.mozhi.reader.core.database.entity.FavoriteConversationEntity
import com.mozhi.reader.core.favorites.FavoriteEvent
import com.mozhi.reader.ui.MoReadWindowWidth
import com.mozhi.reader.ui.components.MoReadBoundedContent
import com.mozhi.reader.ui.rememberMoReadWindowWidth
import com.mozhi.reader.ui.theme.navStyle
import com.mozhi.reader.ui.theme.NavStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class FavoriteConversationGroup(
    val key: String,
    val bookTitle: String?,
    val isLibrary: Boolean,
    val latestAt: Long,
    val favorites: List<FavoriteConversationEntity>
)

private fun groupFavorites(favorites: List<FavoriteConversationEntity>): List<FavoriteConversationGroup> =
    favorites.groupBy { it.bookKey }
        .map { (bookKey, list) ->
            FavoriteConversationGroup(
                key = if (bookKey == null) "fav:library" else "fav:book:$bookKey",
                bookTitle = list.first().bookTitle,
                isLibrary = bookKey == null,
                latestAt = list.maxOf { it.updatedAt },
                favorites = list
            )
        }
        .sortedByDescending { it.latestAt }

@Composable
fun CompanionConversationsScreen(
    contentPadding: PaddingValues,
    onOpenConversation: (bookId: Long?, conversationId: Long) -> Unit,
    onOpenLibraryChat: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenFavorite: (String) -> Unit,
    onOpenCloudSettings: () -> Unit,
    viewModel: CompanionConversationsViewModel = hiltViewModel(),
    favoritesViewModel: FavoritesViewModel = hiltViewModel()
) {
    val localGroupsState by viewModel.localGroups.collectAsStateWithLifecycle()
    val localOverrides by viewModel.localExpandedOverrides.collectAsStateWithLifecycle()
    val favoriteOverrides by viewModel.favoriteExpandedOverrides.collectAsStateWithLifecycle()
    val favoritesState by favoritesViewModel.uiState.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    LaunchedEffect(favoritesViewModel) {
        favoritesViewModel.events.collect { event ->
            if (event is FavoriteEvent.Message) {
                Toast.makeText(context, event.text, Toast.LENGTH_SHORT).show()
            }
        }
    }
    LaunchedEffect(tab) {
        if (tab == 1) favoritesViewModel.refresh()
    }

    val compact = rememberMoReadWindowWidth() == MoReadWindowWidth.COMPACT
    val localGroups = localGroupsState.orEmpty()
    val favoriteGroups = remember(favoritesState.favorites) { groupFavorites(favoritesState.favorites) }
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    val libraryLabel = stringResource(R.string.companion_conversations_library)

    Box(Modifier.fillMaxSize().padding(contentPadding)) {
        MoReadBoundedContent {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 20.dp,
                    top = 18.dp,
                    end = 20.dp,
                    bottom = if (compact) 172.dp else 104.dp
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.nav_companion),
                            style = MaterialTheme.typography.headlineLarge,
                            modifier = Modifier.weight(1f)
                        )
                        if (tab == 1) {
                            IconButton(
                                onClick = favoritesViewModel::refresh,
                                enabled = !favoritesState.refreshing
                            ) {
                                Icon(
                                    Icons.Outlined.Refresh,
                                    contentDescription = stringResource(R.string.companion_conversations_refresh)
                                )
                            }
                        }
                        IconButton(onClick = onOpenStats) {
                            Icon(
                                Icons.Outlined.CalendarMonth,
                                contentDescription = stringResource(R.string.companion_conversations_stats)
                            )
                        }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = tab == 0,
                            onClick = { tab = 0 },
                            label = { Text(stringResource(R.string.companion_conversations_tab_local)) }
                        )
                        FilterChip(
                            selected = tab == 1,
                            onClick = { tab = 1 },
                            label = { Text(stringResource(R.string.companion_conversations_tab_favorites)) }
                        )
                    }
                }
                if (tab == 0) {
                    if (localGroupsState != null && localGroups.isEmpty()) {
                        item { EmptyHint(stringResource(R.string.companion_conversations_empty_local)) }
                    }
                    localGroups.forEachIndexed { index, group ->
                        val expanded = localOverrides[group.key] ?: (index == 0)
                        item(key = "local-header-${group.key}") {
                            ConversationGroupHeader(
                                title = if (group.isLibrary) libraryLabel
                                else group.bookTitle?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.companion_conversations_untitled_book),
                                count = group.conversations.size,
                                expanded = expanded,
                                onToggle = { viewModel.toggleLocalGroup(group.key, expanded) }
                            )
                        }
                        if (expanded) {
                            items(group.conversations, key = { "local-conv-${it.id}" }) { conversation ->
                                LocalConversationRow(conversation, formatter) {
                                    onOpenConversation(conversation.bookId, conversation.id)
                                }
                            }
                        }
                    }
                } else {
                    if (!favoritesState.configured || !favoritesState.hasToken) {
                        item {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        stringResource(R.string.companion_conversations_favorite_not_configured),
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = onOpenCloudSettings) {
                                        Text(stringResource(R.string.companion_conversations_open_settings))
                                    }
                                }
                            }
                        }
                    }
                    if (favoritesState.refreshing) {
                        item {
                            Text(
                                stringResource(R.string.companion_conversations_refreshing),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    if (favoriteGroups.isEmpty() && !favoritesState.refreshing) {
                        item { EmptyHint(stringResource(R.string.companion_conversations_empty_favorites)) }
                    }
                    favoriteGroups.forEachIndexed { index, group ->
                        val expanded = favoriteOverrides[group.key] ?: (favoriteGroups.size == 1)
                        item(key = "fav-header-${group.key}") {
                            ConversationGroupHeader(
                                title = if (group.isLibrary) libraryLabel
                                else group.bookTitle?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.companion_conversations_untitled_book),
                                count = group.favorites.size,
                                expanded = expanded,
                                onToggle = { viewModel.toggleFavoriteGroup(group.key, expanded) }
                            )
                        }
                        if (expanded) {
                            items(group.favorites, key = { "fav-${it.favoriteId}" }) { favorite ->
                                FavoriteConversationRow(favorite, formatter) {
                                    onOpenFavorite(favorite.favoriteId)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 手机悬浮舱右侧已有「新的书库伴读」圆钮，页面里不再另放一枚浮钮。
        if (!(compact && navStyle() == NavStyle.FLOATING_DOCK)) {
            ExtendedFloatingActionButton(
                onClick = onOpenLibraryChat,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = if (compact) 96.dp else 24.dp)
                    .semantics { contentDescription = libraryLabel },
                shape = RoundedCornerShape(22.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                icon = { Icon(Icons.Outlined.AutoAwesome, null) },
                text = { Text(libraryLabel) }
            )
        }
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp)
    )
}

@Composable
private fun ConversationGroupHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(top = 8.dp, bottom = 2.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            if (expanded) Icons.Outlined.ExpandMore else Icons.Outlined.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 2.dp)
        )
        Text(
            stringResource(R.string.companion_conversations_group_count, count),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun LocalConversationRow(
    conversation: LocalConversationItem,
    formatter: SimpleDateFormat,
    onClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Text(
                conversation.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    conversation.personaName?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.companion_conversations_unknown_persona),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.companion_conversations_message_count, conversation.messageCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    formatter.format(Date(conversation.updatedAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun FavoriteConversationRow(
    favorite: FavoriteConversationEntity,
    formatter: SimpleDateFormat,
    onClick: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    favorite.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                val status = when (favorite.syncState) {
                    FavoriteConversationEntity.STATE_PENDING_UPLOAD ->
                        stringResource(R.string.companion_conversations_favorite_pending)
                    FavoriteConversationEntity.STATE_FAILED ->
                        stringResource(R.string.companion_conversations_favorite_failed)
                    else -> null
                }
                if (status != null) {
                    Text(
                        status,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    favorite.personaName.ifBlank {
                        stringResource(R.string.companion_conversations_unknown_persona)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.companion_conversations_message_count, favorite.messageCount),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (favorite.source == "official-markdown") {
                    Text(
                        stringResource(R.string.companion_conversations_favorite_official),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                Text(
                    formatter.format(Date(favorite.updatedAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
