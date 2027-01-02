package com.mozhi.reader.feature.companion

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.core.database.entity.MessageEntity
import com.mozhi.reader.core.favorites.FavoriteCodec
import com.mozhi.reader.core.favorites.FavoriteMeta
import com.mozhi.reader.core.favorites.FavoriteRepository
import com.mozhi.reader.core.favorites.FavoriteSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FavoriteConversationUiState(
    val loading: Boolean = true,
    val error: String? = null,
    val snapshot: FavoriteSnapshot? = null,
    val meta: FavoriteMeta? = null,
    val messages: List<MessageEntity> = emptyList(),
    val personaName: String = "伴读",
    val personaAvatarPath: String? = null
)

@HiltViewModel
class FavoriteConversationViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: FavoriteRepository
) : ViewModel() {
    private val _state = MutableStateFlow(FavoriteConversationUiState())
    val state: StateFlow<FavoriteConversationUiState> = _state.asStateFlow()

    fun load(favoriteId: String) {
        if (_state.value.snapshot != null && !_state.value.loading) return
        _state.value = FavoriteConversationUiState(loading = true)
        viewModelScope.launch {
            runCatching { repository.loadSnapshot(favoriteId) }
                .onSuccess { loaded ->
                    val snapshot = loaded.snapshot
                    val avatarId = snapshot.conversation.persona.avatarAsset
                        ?.removePrefix("asset:")
                    val avatar = avatarId?.let { loaded.assetFiles[it] }
                    val messages = FavoriteCodec.toMessageEntities(
                        snapshot = snapshot,
                        assetFiles = loaded.assetFiles,
                        filesDir = context.filesDir
                    )
                    _state.value = FavoriteConversationUiState(
                        loading = false,
                        snapshot = snapshot,
                        meta = loaded.meta,
                        messages = messages,
                        personaName = snapshot.conversation.persona.name.ifBlank { "伴读" },
                        personaAvatarPath = avatar?.absolutePath
                    )
                }
                .onFailure { error ->
                    _state.value = FavoriteConversationUiState(
                        loading = false,
                        error = error.message ?: "加载收藏失败"
                    )
                }
        }
    }
}
