package com.mozhi.reader.feature.companion

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.core.cloud.CloudRepoSettingsStore
import com.mozhi.reader.core.database.entity.FavoriteConversationEntity
import com.mozhi.reader.core.favorites.FavoriteEvent
import com.mozhi.reader.core.favorites.FavoriteRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class FavoritesUiState(
    val favorites: List<FavoriteConversationEntity> = emptyList(),
    val refreshing: Boolean = false,
    val configured: Boolean = false,
    val hasToken: Boolean = false
) {
    /** 本机来源会话 → 收藏记录。 */
    val byConversation: Map<Long, FavoriteConversationEntity>
        get() = favorites.mapNotNull { favorite ->
            favorite.sourceConversationId?.let { it to favorite }
        }.toMap()
}

@HiltViewModel
class FavoritesViewModel @Inject constructor(
    private val repository: FavoriteRepository,
    settingsStore: CloudRepoSettingsStore
) : ViewModel() {
    val events = repository.events

    val uiState: StateFlow<FavoritesUiState> = combine(
        repository.observeVisible(),
        repository.refreshing,
        settingsStore.settings
    ) { favorites, refreshing, settings ->
        FavoritesUiState(
            favorites = favorites,
            refreshing = refreshing,
            configured = settings.configured,
            hasToken = settings.hasToken
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FavoritesUiState())

    fun favorite(conversationId: Long) = repository.favorite(conversationId)

    fun update(favoriteId: String) = repository.update(favoriteId)

    fun unfavorite(favoriteId: String) = repository.unfavorite(favoriteId)

    fun retry(favoriteId: String) = repository.retry(favoriteId)

    fun refresh() = repository.refresh()
}
