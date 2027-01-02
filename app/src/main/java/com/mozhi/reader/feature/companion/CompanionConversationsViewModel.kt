package com.mozhi.reader.feature.companion

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.ai.persona.PersonaRepository
import com.mozhi.reader.core.database.dao.ChatDao
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

data class LocalConversationItem(
    val id: Long,
    val bookId: Long?,
    val title: String,
    /** null = 角色已删除或未记录。 */
    val personaName: String?,
    val updatedAt: Long,
    val messageCount: Int
)

data class LocalConversationGroup(
    val key: String,
    val bookTitle: String?,
    val isLibrary: Boolean,
    val latestAt: Long,
    val conversations: List<LocalConversationItem>
)

@HiltViewModel
class CompanionConversationsViewModel @Inject constructor(
    chatDao: ChatDao,
    personaRepository: PersonaRepository
) : ViewModel() {

    private val localOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val favoriteOverrides = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** 本地伴读对话按书籍分组；书库伴读（bookId 为空）单独一组，组按最新会话倒序。null = 尚未加载。 */
    val localGroups: StateFlow<List<LocalConversationGroup>?> = combine(
        chatDao.observeLocalCompanionConversations(),
        personaRepository.observePersonas()
    ) { rows, personas ->
        val names = personas.associate { it.id to it.name }
        rows.groupBy { row -> if (row.bookId == null) LIBRARY_GROUP_KEY else "book:${row.bookId}" }
            .map { (key, list) ->
                val latest = list.first()
                LocalConversationGroup(
                    key = key,
                    bookTitle = latest.bookTitle,
                    isLibrary = latest.bookId == null,
                    latestAt = latest.updatedAt,
                    conversations = list.map { row ->
                        LocalConversationItem(
                            id = row.id,
                            bookId = row.bookId,
                            title = row.title,
                            personaName = row.personaId?.let(names::get),
                            updatedAt = row.updatedAt,
                            messageCount = row.messageCount
                        )
                    }
                )
            }
            .sortedByDescending { it.latestAt }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 用户手动展开/收起过的分组；未出现过的 key 跟随默认规则。 */
    val localExpandedOverrides: StateFlow<Map<String, Boolean>> = localOverrides
    val favoriteExpandedOverrides: StateFlow<Map<String, Boolean>> = favoriteOverrides

    fun toggleLocalGroup(key: String, currentlyExpanded: Boolean) {
        localOverrides.update { it + (key to !currentlyExpanded) }
    }

    fun toggleFavoriteGroup(key: String, currentlyExpanded: Boolean) {
        favoriteOverrides.update { it + (key to !currentlyExpanded) }
    }

    companion object {
        const val LIBRARY_GROUP_KEY = "library"
    }
}
