package com.mozhi.reader.feature.settings

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.core.database.dao.ChatDao
import com.mozhi.reader.core.diag.trace.SessionTraceStore
import com.mozhi.reader.core.diag.trace.TraceCallBody
import com.mozhi.reader.core.diag.trace.TraceCallEntry
import com.mozhi.reader.core.diag.trace.TraceSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class TraceCallsUiState(
    val loading: Boolean = true,
    val title: String = "",
    val summary: TraceSummary? = null,
    val calls: List<TraceCallEntry> = emptyList(),
    val bodies: Map<String, TraceCallBody> = emptyMap(),
    val loadingBodies: Set<String> = emptySet(),
    val error: String? = null
)

@HiltViewModel
class TraceCallsViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val store: SessionTraceStore,
    private val chatDao: ChatDao
) : ViewModel() {
    private val conversationId: Long = savedStateHandle.get<String>("conversationId")?.toLongOrNull()
        ?: savedStateHandle.get<Long>("conversationId")
        ?: 0L
    private val traceId: String = savedStateHandle.get<String>("traceId").orEmpty()

    private val _state = MutableStateFlow(TraceCallsUiState())
    val state: StateFlow<TraceCallsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val summary = store.getSummary(conversationId, traceId)
                    val conversation = runCatching { chatDao.getConversation(conversationId) }.getOrNull()
                    val calls = store.listCalls(conversationId, traceId)
                    Triple(conversation?.title ?: "会话 #$conversationId", summary, calls)
                }
            }.onSuccess { (title, summary, calls) ->
                _state.update {
                    it.copy(
                        loading = false,
                        title = title,
                        summary = summary,
                        calls = calls,
                        error = if (summary == null && calls.isEmpty()) "没有找到这次会话的追踪记录" else null
                    )
                }
            }.onFailure { error ->
                _state.update {
                    it.copy(loading = false, error = error.message ?: "读取追踪记录失败")
                }
            }
        }
    }

    fun loadBody(dirName: String) {
        val current = _state.value
        if (current.bodies.containsKey(dirName) || dirName in current.loadingBodies) return
        _state.update { it.copy(loadingBodies = it.loadingBodies + dirName) }
        viewModelScope.launch {
            val body = withContext(Dispatchers.IO) {
                runCatching { store.loadCallBody(conversationId, traceId, dirName) }
                    .getOrDefault(TraceCallBody(null, null, null))
            }
            _state.update {
                it.copy(
                    bodies = it.bodies + (dirName to body),
                    loadingBodies = it.loadingBodies - dirName
                )
            }
        }
    }
}
