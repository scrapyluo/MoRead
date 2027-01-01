package com.mozhi.reader.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mozhi.reader.core.datastore.SystemPromptStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SystemPromptListUiState(
    val loaded: Boolean = false,
    val overrides: Map<String, String> = emptyMap()
)

data class SystemPromptListEvent(
    val success: Boolean,
    val message: String?
)

@HiltViewModel
class SystemPromptSettingsViewModel @Inject constructor(
    private val store: SystemPromptStore
) : ViewModel() {
    val state = store.overrides
        .map { SystemPromptListUiState(loaded = true, overrides = it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SystemPromptListUiState())

    private val eventChannel = Channel<SystemPromptListEvent>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    fun resetAll() {
        viewModelScope.launch {
            runCatching { store.resetAll() }
                .onSuccess { eventChannel.send(SystemPromptListEvent(success = true, message = null)) }
                .onFailure { eventChannel.send(SystemPromptListEvent(success = false, message = it.message)) }
        }
    }
}
